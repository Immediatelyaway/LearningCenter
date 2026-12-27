<script setup lang="ts">
import { computed, defineAsyncComponent, markRaw, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { FileUp, Check, AlertCircle, LoaderCircle, X, FileText } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
import { useTasks } from '../../stores/tasks'
import { useLibrary } from '../../stores/library'
import { useNotices } from '../../stores/notices'
import type { ImportOptions } from './documentIntake'
import { useSession } from '../../stores/session'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useAgentChats } from '../agent/agentChat'
import { acceptDocs, initialContent, type DocumentInfo } from './model'
import type { ImportItem } from './import/review'
import type { CheckedImport } from './import/audit'

const ImportReview=defineAsyncComponent(()=>import('./ImportReview.vue'))
let destination:string|undefined
let onCreated:ImportOptions['onCreated']
const library=useLibrary()
const notices=useNotices()
const background=ref(false)
const hiddenJob=computed(()=>background.value&&!opened.value)
const savedCount=computed(()=>rows.value.filter(row=>row.result).length)
const activeRow=computed(()=>rows.value.find(row=>row.status))
const jobText=computed(()=>{
  if(running.value)return activeRow.value?.status || '正在准备导入…'
  if(rows.value.some(row=>row.pages))return '识别完成，等待确认导入'
  if(rows.value.some(row=>row.review))return '文档整理完成，等待核对'
  if(rows.value.some(row=>row.error))return savedCount.value ? '部分文档已导入' : '文档导入未完成'
  return '已导入 '+savedCount.value+' 份文档'
})
const destinationPath=()=>destination ? '/library/'+destination : '/library'
const opened=ref(false)
const rows=ref<ImportItem[]>([])
const running=ref(false)
const reviewing=ref<ImportItem>()
const input=ref<HTMLInputElement>()
const session=useSession()
const router=useRouter()
const chats=useAgentChats()
const tasks=useTasks()
const agent=ref(false)
const model=ref('')
const modelsError=ref('')
const loadingModels=ref(false)
const pending=computed(()=>rows.value.filter(r=>!r.result))
const queue=computed(()=>pending.value.filter(r=>!r.pages&&!r.review))
const pdf=(row:ImportItem)=>/\.pdf$/i.test(row.file.name)
const scan=computed(()=>queue.value.some(pdf))
const models=computed(()=>chats.models.filter(m=>!scan.value||m.vision))
const ready=computed(()=>!running.value && queue.value.length>0 && !loadingModels.value &&
  (!scan.value || models.value.some(m=>m.id===model.value)))
let controller:AbortController|undefined
let owner:string|undefined
watch([opened,scan,agent],async([active,visual,organize],_,cleanup)=>{
  loadingModels.value=false
  if(!active || running.value || (!visual&&!organize))return
  let canceled=false
  cleanup(()=>{canceled=true})
  modelsError.value=''
  loadingModels.value=true
  try{
    await chats.loadModels()
    if(canceled)return
    if(!models.value.some(m=>m.id===model.value)){
      model.value=visual?(models.value.find(m=>m.id===session.preferences.preferences.agentModelId)??models.value[0])?.id||'':''
    }
  }catch(e){if(!canceled)modelsError.value=errorText(e)}
  finally{if(!canceled)loadingModels.value=false}
})
watch(()=>tasks.version,()=>{
  const current=activeRow.value?.task
  if(current && tasks.tasks.some(t=>t.id===current.id && t.status==='CANCELLED' && t.attempt===current.attempt))controller?.abort()
})
function reset(){
  rows.value=[]
  reviewing.value=undefined
  background.value=false
  onCreated=undefined
}
watch(opened,active=>{if(!active&&!background.value){controller?.abort();reset()}})
watch(()=>session.user?.id,id=>{if(opened.value && owner!==id)opened.value=false})
onBeforeUnmount(()=>controller?.abort())
function add(files:File[]) {
  if(running.value)return
  for(const file of files){
    if(!rows.value.some(item=>item.file.name===file.name && item.file.size===file.size && item.file.lastModified===file.lastModified))rows.value.push({file})
  }
}
function open(files:File[]=[],options:ImportOptions={}){
  if(running.value || background.value && rows.value.some(row=>!row.result)){
    opened.value=true
    notices.show('请先完成当前文档导入，再添加其他文档。')
    return
  }
  reset()
  destination=options.folderId
  onCreated=options.onCreated
  owner=session.user?.id
  agent.value=!!options.agent
  model.value=options.modelId||''
  add(files)
  opened.value=true
}
defineExpose({open, hasWork:computed(() => running.value || pending.value.length > 0)})
function changed(){
  if(input.value){add(Array.from(input.value.files || []));input.value.value=''}
}
function read(id:string){opened.value=false;void router.push('/documents/'+id)}
function minimize() {
  background.value=true
  opened.value=false
}
function viewInLibrary() {
  const path=destinationPath()
  const revealDocument=rows.value.find(row=>row.result)?.result?.id
  reset()
  void router.push({path,query:{revealDocument}})
}
function closeJob() {
  reset()
  opened.value=false
}
function valid(){
  if(!owner || session.user?.id!==owner||(!opened.value&&!background.value))throw new Error('导入会话已结束。')
  controller?.signal.throwIfAborted()
}
async function persist(row:ImportItem,source:CheckedImport){
  const content=initialContent(source.doc)
  if(new Blob([JSON.stringify(content)]).size>16*1024*1024)throw new Error('转换后超过 16 MiB，请拆分文档或压缩内嵌图片。')
  valid()
  row.status='正在保存'
  const body={folderId:destination,title:source.title.slice(0,180),format:source.format,content}
  if(row.task){
    const {saveScan}=await import('./import/vision')
    valid()
    const request=controller=new AbortController()
    try{row.result=await saveScan(row.task,body,request.signal)}
    finally{controller=undefined}
  }else row.result=await api<DocumentInfo>('/documents?summary=true',{method:'POST',body})
  row.review=undefined
  row.pages=undefined
  row.task=undefined
  if(owner===session.user?.id){
    library.version++
    onCreated?.(row.file)
  }
}
function previewScan(row:ImportItem,convert:typeof import('./import/vision').scannedDocument){
  if(!row.pages?.some(p=>p.text.trim()||p.figures?.length))throw new Error('没有识别到正文，请对照原页补充文字。')
  if(row.pages.reduce((n,p)=>n+p.text.length,0)>2_000_000)throw new Error('文稿超过 200 万字，请拆分后导入。')
  row.review={original:markRaw(convert(row.file,row.pages)),suggestions:[],accepted:[]}
}
function modeName(){
  if(scan.value)return queue.value.some(r=>r.error)?'继续识别':'开始识别'
  if(agent.value)return '整理并预览'
  return queue.value.some(r=>r.error)?'重试未导入的文档':'导入'+(queue.value.length?' '+queue.value.length+' 份':'')
}
async function start(preview=false,hidden=false){
  if(!ready.value)return
  const request=controller=new AbortController()
  running.value=true
  const organizeText=agent.value && !scan.value
  if(hidden)minimize()
  const chosen=model.value
  try{
    for(const row of queue.value){
      if(request.signal.aborted||(!opened.value&&!background.value))break
      row.error=''
      row.status='正在解析'
      row.task=undefined
      const report=(s:string)=>{valid();row.status=s}
      try{
        if(pdf(row)){
          const {recognize,scannedDocument}=await import('./import/vision')
          row.pages=await recognize(row.file,chosen,request.signal,report,task=>{row.task=task;void tasks.sync().catch(()=>{})})
          valid()
          previewScan(row,scannedDocument)
          continue
        }
        const [{importReadingFile},{checkImport},{risky}]=await Promise.all([import('./import'),import('./import/audit'),import('./import/review')])
        const converted=await importReadingFile(row.file)
        valid()
        const original=markRaw(checkImport(converted))
        if(!organizeText&&!preview&&!risky(original)){
          await persist(row,original)
          continue
        }
        row.review={original,suggestions:[],accepted:[],agent:organizeText}
        if(organizeText){
          try{
            const {organize}=await import('./import/organize')
            const changes=await organize(original.doc,original.format,chosen,request.signal,report,{
              pageBlocks:original.pageBlocks, protectedBreaks:original.protectedBreaks, warn:message=>{ if(row.review)row.review.message=message },
            })
            row.review.suggestions=changes
            row.review.accepted=changes.map(change=>change.index)
            if(background.value && !risky(original) && !row.review.message){
              const [{reviewedDoc},{readingSchema}]=await Promise.all([import('./import/review'),import('./editing')])
              const doc=reviewedDoc(row.review)
              readingSchema.nodeFromJSON(doc).check()
              await persist(row,{...original,doc})
            }
          }catch(e){
            if(row.review)row.review.message=(request.signal.aborted?'已停止整理。':errorText(e))+' 可保留本机解析结果。'
          }
        }
      }catch(e){
        row.error=request.signal.aborted?'已停止处理，未写入这份文档。':errorText(e)
      }finally{row.status='';if(row.task && owner===session.user?.id)void tasks.sync().catch(()=>{})}
    }
    if((!opened.value&&!background.value) || request.signal.aborted)return
    const first=rows.value[0]
    if(!background.value && rows.value.length===1 && first?.result)read(first.result.id)
    else reviewing.value=rows.value.find(row=>row.review||row.pages)
  }finally{running.value=false;controller=undefined}
}
async function confirm(){
  const row=reviewing.value
  if(!row || running.value)return
  running.value=true
  row.error=''
  try{
    if(row.pages && !row.review){
      const {scannedDocument}=await import('./import/vision')
      previewScan(row,scannedDocument)
      return
    }
    if(!row.review)return
    const {reviewedDoc}=await import('./import/review')
    const {readingSchema}=await import('./editing')
    const doc=reviewedDoc(row.review)
    readingSchema.nodeFromJSON(doc).check()
    await persist(row,{...row.review.original,doc})
    reviewing.value=rows.value.find(item=>item.review||item.pages)
    if(rows.value.length===1 && row.result && opened.value && (!background.value || pdf(row))){
      background.value=false
      read(row.result.id)
    }
  }catch(e){row.error=errorText(e)}
  finally{running.value=false;row.status=''}
}
</script>
<template>
  <Teleport to="body">
    <section v-if="hiddenJob" class="import-job" aria-label="后台文档导入">
      <LoaderCircle v-if="running" class="spin" :size="17" aria-hidden="true"/>
      <FileText v-else :size="17" aria-hidden="true"/>
      <div class="job-summary" role="status"><strong>{{jobText}}</strong><small v-if="running && activeRow">{{activeRow.file.name}}</small></div>
      <UiButton size="small" @click="opened=true">{{running?'查看进度':'查看详情'}}</UiButton>
      <UiButton v-if="!running && savedCount===rows.length" size="small" variant="primary" @click="viewInLibrary">在资料库查看</UiButton>
      <button v-if="!running && savedCount===rows.length" class="icon-button" aria-label="关闭导入通知" @click="reset"><X :size="15"/></button>
    </section>
  </Teleport>
  <UiDialog v-model="opened" title="导入文档" :description="reviewing?'确认后才会将文稿保存到资料库。':'将文档转换为可编辑的映语文稿。'" :busy="running" :size="reviewing?'xl':'lg'">
    <template v-if="reviewing">
      <ImportReview :key="rows.indexOf(reviewing)" :item="reviewing"/>
      <p v-if="reviewing.error" class="error-text" role="alert">{{reviewing.error}}</p>
    </template>
    <template v-else>
      <input class="sr-only" ref="input" type="file" multiple :accept="acceptDocs" aria-label="选择文档" :disabled="running" @change="changed" />
      <button type="button" class="doc-drop" :disabled="running" @click="input?.click()" @dragover.prevent @drop.stop.prevent="add(Array.from($event.dataTransfer?.files || []))">
        <FileUp :size="21"/><strong>{{rows.length?'继续添加文档':'选择或拖入文档'}}</strong><small>Word (.docx) · PDF · Markdown · TXT</small>
      </button>
      <ul v-if="rows.length" class="doc-queue">
        <li v-for="(row,i) in rows" :key="i">
          <div><LoaderCircle v-if="row.status" class="spin" :size="15" /><Check v-else-if="row.result" :size="15"/><AlertCircle v-else-if="row.error" :size="15"/><FileText v-else :size="15"/>
            <strong>{{row.file.name}}</strong>
            <small v-if="row.status" role="status">{{row.status}}</small>
            <button v-if="row.result" class="bare-link" :disabled="running" @click="read(row.result.id)">打开</button>
            <template v-else>
              <button v-if="row.review||row.pages" class="bare-link" :disabled="running" @click="reviewing=row">继续核对</button>
              <button class="icon-button" :disabled="running" :aria-label="'移除 '+row.file.name" @click="rows.splice(i,1)"><X :size="14"/></button>
            </template>
          </div>
          <p v-if="row.error" class="error-text">{{row.error}}</p>

        </li>
      </ul>
      <template v-if="queue.length && !running">
        <label v-if="!scan" class="gap-option"><input type="checkbox" v-model="agent"/>智能体整理</label>
        <template v-if="scan || agent">
          <label class="pick-model">{{scan?'视觉模型':'处理模型'}}
            <UiSelect v-model="model" :disabled="loadingModels || !models.length" aria-label="文档处理模型">
              <option v-if="!scan || !model" value="">{{scan?'请选择视觉模型':'使用默认智能体模型'}}</option>
              <option v-for="m in models" :key="m.id" :value="m.id">{{m.label}}</option>
            </UiSelect>
          </label>
          <p v-if="modelsError" class="error-text">{{modelsError}}</p>
          <p v-else-if="scan && !loadingModels && !models.length" class="error-text">请先在设置中添加支持视觉识别的模型。</p>
          <p v-else-if="scan" class="format-help">PDF 将逐页发送图片给所选模型，可能产生费用。识别草稿暂存 24 小时，重新选择原文件和同一模型可继续。其他格式在本机导入。</p>
          <p v-else class="format-help">将段落文字发送给所选模型整理版式。</p>
        </template>
      </template>
      <p v-if="running && scan" class="format-help">可在任务中心查看进度。请保持应用运行。</p>
    </template>
    <template #footer>
      <template v-if="reviewing">
        <UiButton :disabled="running" @click="reviewing=undefined">返回文件列表</UiButton>
        <UiButton v-if="reviewing.pages && reviewing.review" :disabled="running" @click="reviewing.review=undefined">逐页校对</UiButton>
        <UiButton variant="primary" :disabled="running" @click="confirm">{{running?'处理中…':reviewing.review?'确认导入':'预览文稿'}}</UiButton>
      </template>
      <template v-else>
        <UiButton v-if="running" :disabled="rows.some(r=>r.status==='正在保存')" @click="controller?.abort()">停止处理</UiButton>
        <UiButton v-if="running" @click="minimize">在后台继续</UiButton>
        <UiButton v-else-if="!running" @click="closeJob">{{background && pending.length?'放弃未保存文档':rows.some(r=>r.result)?'完成':'取消'}}</UiButton>
        <UiButton v-if="!running && agent && !scan && queue.length" :disabled="!ready" @click="start(false,true)">后台导入</UiButton>
        <UiButton v-if="!running && !scan && !agent && queue.length" :disabled="!ready" @click="start(true)">校验与预览</UiButton>
        <UiButton v-if="!running && queue.length" variant="primary" :disabled="!ready" @click="start(false)">{{modeName()}}</UiButton>
      </template>
    </template>
  </UiDialog>
</template>
<style scoped>
.import-job{position:fixed;z-index:30;bottom:18px;left:calc(var(--rail-width,56px) + 14px);max-width:calc(100vw - 90px);display:flex;align-items:center;gap:9px;background:var(--surface);border:1px solid var(--border);border-radius:11px;box-shadow:var(--shadow);padding:8px 12px}
.job-summary{display:grid;gap:3px;min-width:0}
.job-summary small{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:32ch;color:var(--muted)}
@media(max-width:560px){.import-job{left:12px;max-width:calc(100vw - 24px);flex-wrap:wrap}}
.doc-drop{display:flex;align-items:center;justify-content:center;flex-wrap:wrap;gap:9px;width:100%;border-radius:10px;border:1px dashed var(--strong-border);padding:20px 8px;background:var(--soft)}
.doc-drop:hover{border-color:var(--accent-ink)}
.doc-drop small{width:100%;color:var(--muted)}
.pick-model{display:flex;align-items:center;gap:16px;margin-top:13px;font-size:.93rem}
.gap-option{display:flex;gap:8px;align-items:center;margin-top:12px;font-size:.92rem}
.pick-model :deep(.select-trigger){min-width:0;flex:1}
.format-help,.doc-queue p{font-size:.87rem;color:var(--muted);margin-top:10px;line-height:1.55}
.doc-queue{max-height:30vh;overflow:auto;padding:0;margin-top:12px}
.doc-queue li{border-bottom:1px solid var(--border);padding:6px 0}
.doc-queue li div{display:flex;align-items:center;gap:7px}
.doc-queue strong{flex:1;min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:.92rem}
.doc-queue [role=status]{max-width:52%;overflow-wrap:anywhere}
.doc-queue p{margin-top:3px}
.doc-queue .error-text{color:var(--danger)}
@media(prefers-reduced-motion:no-preference){
  .doc-drop{transition:background-color 140ms ease,border-color 140ms ease}
  .spin{animation:reading-spin 1s linear infinite}
  @keyframes reading-spin{to{transform:rotate(1turn)}}
}
</style>
