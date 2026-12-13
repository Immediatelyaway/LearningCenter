<script setup lang="ts">
import { computed, defineAsyncComponent, markRaw, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { FileUp, Check, AlertCircle, LoaderCircle, X, Bot, FileText, ScanText } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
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
  if(rows.value.some(row=>row.review||row.pages))return '文档整理完成，等待核对'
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
const mode=ref<'local'|'agent'|'scan'>('local')
const model=ref('')
const modelsError=ref('')
const pageCount=ref(0)
const repair=ref<import('./import/pdf').PdfRepair>()
const gapsOnly=ref(true)
const figureTables=ref(false)
watch([opened,model,mode],()=>{figureTables.value=false})
const scanMessage=computed(()=>{
  if(!pageCount.value)return '正在本机检查原稿页码和文字层…'
  const gaps=repair.value?.gaps
  const selected=gapsOnly.value && gaps?'第 '+gaps.slice(0,12).join('、')+(gaps.length>12?' 等 '+gaps.length:'')+' 页':'全部 '+pageCount.value+' 页'
  return '点击识别后，将'+selected+'的图片发送给所选视觉模型，可能产生费用。识别后请逐页核对。'
})
const pending=computed(()=>rows.value.filter(r=>!r.result))
const scanAvailable=computed(()=>pending.value.length===1 && /\.pdf$/i.test(pending.value[0].file.name))
const canScan=computed(()=>pageCount.value>0 && chats.models.some(m=>m.vision && m.id===model.value))
const ready=computed(()=>!running.value && pending.value.length && (mode.value!=='scan' || canScan.value))
let controller:AbortController|undefined
let owner:string|undefined
watch([mode,opened,()=>pending.value[0]?.file],async([choice,active,file],_,cleanup)=>{
  if(!active || choice==='local')return
  let canceled=false
  cleanup(()=>{canceled=true})
  modelsError.value=''
  pageCount.value=0
  repair.value=undefined
  gapsOnly.value=true
  try{
    const plan=choice==='scan'&&file?(await import('./import/vision')).scanPlan(file):undefined
    const [pages]=await Promise.all([plan,chats.loadModels()])
    if(canceled)return
    pageCount.value=pages?.count||0
    if(pages?.repair)repair.value=markRaw(pages.repair)
    if(!chats.models.some(item=>item.id===model.value && (choice!=='scan'||item.vision)))model.value=''
  }catch(e){if(!canceled)modelsError.value=errorText(e)}
})
watch(scanAvailable,available=>{if(!available && mode.value==='scan')mode.value='local'})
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
  mode.value=options.agent?'agent':'local'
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
  row.result=await api<DocumentInfo>('/documents?summary=true',{method:'POST',body:{folderId:destination,title:source.title.slice(0,180),format:source.format,content}})
  row.warnings=source.warnings
  row.review=undefined
  row.pages=undefined
  row.repair=undefined
  if(owner===session.user?.id){
    library.version++
    onCreated?.(row.file)
  }
}
function modeName(){
  if(mode.value==='agent')return '整理并预览'
  if(mode.value==='scan')return '识别并核对'
  return pending.value.some(r=>r.error)?'重试未导入的文档':'导入'+(pending.value.length?' '+pending.value.length+' 份':'')
}
async function start(preview=false,hidden=false){
  if(!ready.value)return
  const request=controller=new AbortController()
  running.value=true
  const choice=mode.value
  const extractTables=choice==='agent' && figureTables.value && chats.models.some(m=>m.id===model.value && m.vision)
  if(hidden)minimize()
  const chosen=model.value
  try{
    for(const row of pending.value){
      if(request.signal.aborted||(!opened.value&&!background.value))break
      row.error=''
      row.status='正在解析'
      row.review=undefined
      row.pages=undefined
      row.repair=undefined
      const report=(s:string)=>{valid();row.status=s}
      try{
        if(choice==='scan'){
          const {recognize}=await import('./import/vision')
          row.repair=gapsOnly.value?repair.value:undefined
          row.pages=await recognize(row.file,chosen,request.signal,report,row.repair)
          continue
        }
        const [{importReadingFile},{checkImport},{risky}]=await Promise.all([import('./import'),import('./import/audit'),import('./import/review')])
        const converted=await importReadingFile(row.file)
        valid()
        const original=markRaw(checkImport(converted))
        if(extractTables && converted.format==='PDF'){
          const {recognizeFigureTables}=await import('./import/vision')
          await recognizeFigureTables(original,chosen,request.signal,report)
          valid()
        }
        if(choice==='local'&&!preview&&!risky(original)){
          await persist(row,original)
          continue
        }
        row.review={original,suggestions:[],accepted:[],agent:choice==='agent'}
        if(choice==='agent'){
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
      }finally{row.status=''}
    }
    if((!opened.value&&!background.value) || request.signal.aborted)return
    const first=rows.value[0]
    if(!background.value && rows.value.length===1 && first?.result && !first.warnings?.length)read(first.result.id)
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
      if(!row.pages.every(p=>p.confirmed))return
      if(!row.repair && !row.pages.some(p=>p.text.trim()))throw new Error('文稿没有正文，请补充识别文字。')
      const {scannedDocument}=await import('./import/vision')
      const original=markRaw(scannedDocument(row.file,row.pages,row.repair))
      row.review={original,suggestions:[],accepted:[]}
      return
    }
    if(!row.review)return
    const {reviewedDoc}=await import('./import/review')
    const {readingSchema}=await import('./editing')
    const doc=reviewedDoc(row.review)
    readingSchema.nodeFromJSON(doc).check()
    await persist(row,{...row.review.original,doc})
    reviewing.value=rows.value.find(item=>item.review||item.pages)
    if(!background.value && rows.value.length===1 && row.result && opened.value)read(row.result.id)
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
  <UiDialog v-model="opened" title="导入文档" :description="reviewing?'确认后才会将文稿保存到资料库。':'在本机转换为可编辑的映语文稿，原文件不会上传。'" :busy="running" wide>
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
          <p v-for="warning in row.warnings" :key="warning">{{warning}}</p>
        </li>
      </ul>
      <template v-if="pending.length || !rows.length">
        <div class="mode-bar" role="group" aria-label="选择导入方式">
          <button :disabled="running" :aria-pressed="mode==='local'" @click="mode='local'"><FileText :size="16"/>标准导入</button>
          <button :disabled="running" :aria-pressed="mode==='agent'" @click="mode='agent'"><Bot :size="17"/>智能体整理</button>
          <button v-if="scanAvailable" :disabled="running" :aria-pressed="mode==='scan'" @click="mode='scan'"><ScanText :size="16"/>视觉识别</button>
        </div>
        <p class="format-help" v-if="mode==='local'">自动校验正文与格式。PDF 按文字层重排，扫描件可单独选择「视觉识别」。</p>
        <template v-else>
          <label class="pick-model">处理模型
            <UiSelect v-model="model" :disabled="running" aria-label="文档处理模型">
              <option value="">{{mode==='scan'?'请选择视觉模型':'使用默认智能体模型'}}</option>
              <option v-for="m in chats.models.filter(m=>mode!=='scan'||m.vision)" :key="m.id" :value="m.id">{{m.label}}</option>
            </UiSelect>
          </label>
            <label v-if="mode==='agent' && chats.models.some(m=>m.id===model && m.vision)" class="gap-option"><input type="checkbox" v-model="figureTables" :disabled="running"/>将 PDF 插图发送给所选视觉模型，提取可编辑表格</label>
          <p v-if="mode==='agent'" class="format-help">点击整理后，将可整理的段落文字发送给所选模型。模型只整理版式，保留原文和已有格式。后台导入可关闭此窗口，保留应用运行，有疑点时会等待核对。</p>
          <template v-else>
            <label v-if="repair" class="gap-option"><input type="checkbox" v-model="gapsOnly" :disabled="running"/>仅识别疑似缺字的 {{repair.gaps.length}} 页，其余保留原排版</label>
            <p v-if="!modelsError" class="format-help">{{scanMessage}}{{chats.models.some(m=>m.vision)?'':'请先在设置中添加支持视觉的模型。'}}</p>
          </template>
          <p v-if="modelsError" class="error-text">{{modelsError}}</p>
        </template>
      </template>
    </template>
    <template #footer>
      <template v-if="reviewing">
        <UiButton :disabled="running" @click="reviewing=undefined">返回文件列表</UiButton>
        <UiButton v-if="reviewing.pages && reviewing.review" :disabled="running" @click="reviewing.review=undefined">返回逐页校对</UiButton>
        <UiButton variant="primary" :disabled="running || reviewing.pages?.some(p=>!p.confirmed)" @click="confirm">{{running?'处理中…':reviewing.review?'确认导入':'预览文稿'}}</UiButton>
      </template>
      <template v-else>
        <UiButton v-if="running" :disabled="rows.some(r=>r.status==='正在保存')" @click="controller?.abort()">停止处理</UiButton>
        <UiButton v-if="running && mode==='agent'" @click="minimize">在后台继续</UiButton>
        <UiButton v-else-if="!running" @click="closeJob">{{background && pending.length?'放弃未保存文档':rows.some(r=>r.result)?'完成':'取消'}}</UiButton>
        <UiButton v-if="!running && mode==='agent' && pending.length" :disabled="!ready" @click="start(false,true)">后台导入</UiButton>
        <UiButton v-if="mode==='local' && pending.length" :disabled="!ready" @click="start(true)">校验与预览</UiButton>
        <UiButton v-if="!rows.length || pending.length" variant="primary" :disabled="!ready" @click="start(false)">{{running?'正在处理…':modeName()}}</UiButton>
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
.mode-bar{display:flex;align-items:center;gap:3px;border-radius:10px;background:var(--soft);margin-top:14px;padding:4px}
.mode-bar button{flex:1;display:flex;align-items:center;justify-content:center;gap:6px;border:1px solid transparent;min-height:35px;border-radius:7px;color:var(--muted);font-size:.93rem}
.mode-bar button[aria-pressed=true]{background:var(--surface);border-color:var(--border);color:var(--text);font-weight:600;box-shadow:0 1px 2px #00000008}
.pick-model{display:flex;align-items:center;gap:16px;margin-top:13px;font-size:.93rem}
.gap-option{display:flex;gap:8px;align-items:center;margin-top:12px;font-size:.92rem}
.pick-model :deep(.select-trigger){min-width:0;flex:1}
.format-help,.doc-queue p{font-size:.87rem;color:var(--muted);margin-top:10px;line-height:1.55}
.doc-queue{max-height:30vh;overflow:auto;padding:0;margin-top:12px}
.doc-queue li{border-bottom:1px solid var(--border);padding:6px 0}
.doc-queue li div{display:flex;align-items:center;gap:7px}
.doc-queue strong{flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:.92rem}
.doc-queue p{margin-top:3px}
.doc-queue .error-text{color:var(--danger)}
.spin{animation:reading-spin 1s linear infinite}@keyframes reading-spin{to{transform:rotate(1turn)}}
@media(max-width:460px){.mode-bar button{font-size:.83rem;gap:3px}.mode-bar svg{display:none}}
</style>
