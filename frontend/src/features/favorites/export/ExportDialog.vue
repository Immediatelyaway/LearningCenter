<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from 'vue'
import { Check, Download, FileSpreadsheet, FileText, Files, ZoomIn, ZoomOut } from 'lucide-vue-next'
import { apiPath, errorText } from '../../../api/http'
import UiButton from '../../../components/UiButton.vue'
import UiDialog from '../../../components/UiDialog.vue'
import { useSession } from '../../../stores/session'
import { fileName, formats, makeBook, materials, readFavorites, templates, type Entry, type Format, type Material, type Options } from './book'
import { canvasMeasure, pages } from './layout'

const props=defineProps<{tab:'words'|'lines'; search:string}>()
const open=defineModel<boolean>({required:true})
const session=useSession()
const selection=ref<Material[]>([])
const filtered=ref(false)
const format=ref<Format>('pdf')
const icons={pdf:Files,docx:FileText,xlsx:FileSpreadsheet}
const mime={
  pdf:'application/pdf',
  docx:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xlsx:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
}
const options=reactive<Options>({title:'',template:'list',source:true,phonetic:true,notes:false})
const wantsWords=computed(()=>selection.value.some(k=>k!=='line'))
const wantsLines=computed(()=>selection.value.includes('line'))
const fullTitle=computed(()=>selection.value.length===1 ? '我的收藏'+materials[selection.value[0]] :
  wantsLines.value ? '我的学习收藏' : '我的单词与短语')
const title=computed(()=>options.title.trim() || fullTitle.value)
const term=computed(()=>filtered.value ? props.search : '')
const entries=shallowRef<Entry[]>([])
const selected=computed(()=>entries.value.filter(e=>selection.value.includes(e.kind)))
const loading=ref(false)
const count=ref(0)
const loadError=ref('')
const exportError=ref('')
const busy=ref(false)
const progress=ref('')
const retry=ref(0)
const answers=ref(false)
const zoom=ref(false)
const measure=canvasMeasure()
const preview=computed(()=>{
  if (!selected.value.length) return []
  const book=makeBook(selected.value,{...options,title:title.value},48)
  return pages(book,book.sheets[answers.value ? 1 : 0] || book.sheets[0],measure).next().value ?? []
})
let job:AbortController|undefined
function cancel() { job?.abort() }
onBeforeUnmount(cancel)
watch(()=>session.user?.id,()=>{ cancel(); open.value=false })
watch(open,visible=>{
  exportError.value=''
  if (!visible) {cancel(); return}
  selection.value=props.tab==='lines' ? ['line'] : ['word','phrase']
  filtered.value=!!props.search
  answers.value=zoom.value=false
  options.title=''
})
watch(()=>options.template,()=>{answers.value=false})
watch([open,wantsLines,wantsWords,term,retry],async ([visible,lines,words,q],_,onCleanup)=>{
  const request=new AbortController()
  onCleanup(()=>request.abort())
  entries.value=[]
  loadError.value=exportError.value=''
  count.value=0
  loading.value=false
  if (!visible || (!lines&&!words)) return
  loading.value=true
  try {
    const all:Entry[]=[]
    for (const type of [true,false]) {
      if (type ? !words : !lines) continue
      const rows=await readFavorites(type,q,request.signal,n=>{count.value=all.length+n})
      request.signal.throwIfAborted()
      for(const row of rows) all.push(row)
    }
    entries.value=all
  } catch(error) {
    if (!request.signal.aborted) loadError.value=errorText(error)
  } finally {
    if (!request.signal.aborted) loading.value=false
  }
})
async function download() {
  if (!selected.value.length || busy.value) return
  const request=job=new AbortController()
  const type=format.value
  busy.value=true
  exportError.value=''
  progress.value='正在生成 '+formats[type]+'…'
  try {
    const book=makeBook(selected.value,{...options,title:title.value})
    let data:Uint8Array
    if (type==='pdf') {
      const {pdfFile}=await import('./pdf')
      data=await pdfFile(book,request.signal,n=>{ progress.value='正在生成 PDF · 第 '+n+' 页' })
    } else {
      const {wordFile,excelFile}=await import('./office')
      request.signal.throwIfAborted()
      data=type==='docx' ? wordFile(book) : excelFile(book)
    }
    request.signal.throwIfAborted()
    const a=document.createElement('a')
    a.download=fileName(book.title,type)
    const url=URL.createObjectURL(new Blob([new Uint8Array(data)],{type:mime[type]}))
    a.href=url
    document.body.appendChild(a)
    try { a.click() }
    finally { a.remove(); setTimeout(()=>URL.revokeObjectURL(url),60000) }
    open.value=false
  } catch (error) {
    if (!request.signal.aborted) exportError.value='导出失败。'+errorText(error)
  } finally {
    busy.value=false
    job=undefined
  }
}
</script>

<template>
  <UiDialog v-model="open" title="导出收藏" size="xl" :busy="busy">
    <div class="export-picker" :class="{zoom}">
      <div class="proof">
        <div class="proof-toolbar">
          <span>{{format==='pdf'?'首页预览':'版式预览'}}</span>
          <button v-if="options.template==='recall'" class="flip" @click="answers=!answers">{{answers?'查看练习':'查看答案'}}</button>
          <button class="icon-button" :aria-label="zoom?'缩小预览':'放大预览'" :title="zoom?'缩小预览':'放大预览'" @click="zoom=!zoom">
            <ZoomOut v-if="zoom" :size="16"/><ZoomIn v-else :size="16"/>
          </button>
        </div>
        <div class="paper">
          <svg v-if="preview.length" viewBox="0 0 595 842" role="img" :aria-label="templates[options.template].name+'预览'">
            <template v-for="(m,i) in preview" :key="i">
              <rect v-if="m.type==='box'" :x="m.x" :y="m.y" :width="m.width" :height="m.height" :fill="m.fill"/>
              <text v-else :x="m.x" :y="m.y" :font-size="m.size" :fill="m.fill" :font-weight="m.bold?600:400">{{m.text}}</text>
            </template>
          </svg>
          <div v-else class="empty" role="status">
            <template v-if="loading">正在读取收藏 · {{count}} 条</template>
            <template v-else-if="loadError">{{loadError}} <button class="flip" @click="retry++">重新加载</button></template>
            <template v-else>{{selection.length?'当前范围没有收藏':'请选择导出内容'}}</template>
          </div>
        </div>
      </div>
      <fieldset v-show="!zoom" class="settings" :disabled="busy">
        <div>
          <h3>文件格式</h3>
          <div class="formats" role="group" aria-label="文件格式">
            <button v-for="(label,key) of formats" :key="key" :aria-pressed="format===key" @click="format=key">
              <component :is="icons[key]" :size="16"/>{{label}}
            </button>
          </div>
        </div>
        <div>
          <h3>选择模板</h3>
          <div class="choices" role="group" aria-label="选择模板">
            <button v-for="(t,key) of templates" :key="key" :aria-label="t.name" :aria-pressed="options.template===key"
              :style="{'--ink':t.ink,'--tint':t.tint}" @click="options.template=key">
              <svg viewBox="0 0 44 54" aria-hidden="true">
                <rect x="1" y="1" width="42" height="52" rx="3" fill="white" stroke="#d4dce6"/>
                <path d="M6 7H23 M6 10H16" stroke="var(--ink)" stroke-width="1.6"/>
                <rect x="6" y="14" width="32" height="4" fill="var(--ink)"/>
                <g v-for="n in 4" :key="n" :transform="'translate(6 '+(12+n*7)+')'">
                  <rect width="32" height="6" fill="var(--tint)"/>
                  <path d="M2 2H10 M2 4H7" stroke="var(--ink)" opacity=".8"/>
                  <path v-if="key==='list'" d="M14 2H30 M14 4H25" stroke="#91a1b6"/>
                  <path v-if="key==='cards'" d="M16 -1V6 M19 2H28 M19 4H24" stroke="var(--ink)"/>
                  <path v-if="key==='recall'" d="M14 4H30" stroke="var(--ink)" stroke-dasharray="1 1"/>
                  <g v-if="key==='review'"><rect v-for="m in 3" :key="m" :x="9+m*6" y="1.4" width="3" height="3" fill="white" stroke="var(--ink)" stroke-width=".6"/></g>
                </g>
              </svg>
              <span>{{t.name}}<small>{{t.subtitle}}</small></span>
              <Check v-if="options.template===key" :size="14" class="tick"/>
            </button>
          </div>
        </div>
        <div>
          <h3>导出内容</h3>
          <div class="checks">
            <label v-for="(label,key) in materials" :key="key"><input v-model="selection" type="checkbox" :value="key"/>{{label}}</label>
          </div>
          <label v-if="search" class="filter"><input v-model="filtered" type="checkbox"/>仅导出搜索“{{search}}”的结果</label>
        </div>
        <div>
          <h3>附加信息</h3>
          <div class="checks">
            <label><input v-model="options.source" type="checkbox"/>出处与时间</label>
            <label v-if="wantsWords"><input v-model="options.phonetic" type="checkbox"/>音标</label>
            <label v-if="wantsWords"><input v-model="options.notes" type="checkbox"/>个人备注</label>
          </div>
        </div>
        <label class="title-input">文档标题<input v-model="options.title" :placeholder="fullTitle" maxlength="40"/></label>
        <div v-if="tab==='words'" class="legacy">全部词条数据
          <a :href="apiPath('/wordbook/export?format=CSV')">下载 CSV</a>
          <a :href="apiPath('/wordbook/export?format=JSON')">下载 JSON</a>
        </div>
      </fieldset>
    </div>
    <p v-if="exportError" class="error-text" role="alert">{{exportError}}</p>
    <template #footer>
      <span class="export-count" role="status">{{busy?progress:loading?'正在读取收藏…':'共 '+selected.length+' 条'}}</span>
      <UiButton v-if="busy" @click="cancel">取消生成</UiButton>
      <template v-else>
        <UiButton v-if="zoom" @click="zoom=false">返回设置</UiButton>
        <UiButton v-else @click="open=false">取消</UiButton>
        <UiButton variant="primary" :disabled="!selected.length" @click="download"><Download :size="16"/>导出 {{formats[format]}}</UiButton>
      </template>
    </template>
  </UiDialog>
</template>

<style scoped>
.export-picker { display:grid; grid-template-columns:minmax(0,1fr) minmax(388px,1.05fr); gap:24px; }
.export-picker.zoom { grid-template-columns:minmax(0,1fr); }
.proof { min-width:0; background:var(--soft); border-radius:10px; padding:0 16px 16px; display:flex; flex-direction:column; align-items:center; }
.proof-toolbar { display:flex; width:100%; gap:12px; align-items:center; height:40px; color:var(--muted); font-size:.83rem; }
.zoom .proof-toolbar { position:sticky; top:0; z-index:1; background:var(--soft); }
.proof-toolbar span,.export-count { margin-inline-end:auto; }
.flip,.legacy a { color:var(--accent-ink); text-decoration:underline; text-underline-offset:3px; }
.paper { width:100%; position:relative; aspect-ratio:595/842; background:white; box-shadow:0 2px 10px #16254112,0 0 0 1px #121d3310; }
.paper svg { width:100%; display:block; font-family:Arial,"Microsoft YaHei",sans-serif; }
.empty { position:absolute; inset:0; display:grid; align-content:center; justify-items:center; padding:16px; font-size:.92rem; color:#516077; }
.empty .flip {color:#264d82;}
.settings { min-width:0; padding:0; margin:0; border:0; display:flex; flex-direction:column; gap:17px; }
.settings h3,.title-input { font-size:.92rem; font-weight:600; }
.settings h3 { margin-bottom:8px; }
.title-input { display:grid; gap:6px; }
.title-input input { min-width:0; font-weight:400; }
.formats { display:grid; grid-template-columns:repeat(3,1fr); gap:5px; background:var(--soft); padding:4px; border-radius:9px; }
.formats button { display:flex; gap:6px; justify-content:center; align-items:center; border-radius:6px; color:var(--muted); min-height:33px; font-size:.9rem; }
.formats button[aria-pressed=true] { background:var(--surface); color:var(--text); box-shadow:0 1px 4px #121d331a; font-weight:600; }
.choices { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:9px; }
.choices button { border:1px solid var(--strong-border); border-radius:9px; display:flex; align-items:center; padding:12px 9px; gap:10px; text-align:start; font-size:.92rem; font-weight:600; position:relative; }
.choices button>svg:first-child { width:39px; flex:none; }
.choices button:hover { background:var(--soft); }
.choices button[aria-pressed=true] { border-color:var(--ink); color:var(--ink); background:var(--tint); box-shadow:0 0 0 .5px var(--ink); }
.choices small { display:block; font-weight:400; font-size:.75rem; margin-top:4px; }
.choices button[aria-pressed=true] small { color:inherit; }
.tick { position:absolute; right:6px; top:7px; }
.checks,.legacy { display:flex; align-items:center; gap:7px 20px; flex-wrap:wrap; }
.checks label,.filter { display:flex; align-items:center; gap:7px; font-size:.9rem; cursor:pointer; min-height:24px; }
.settings input[type=checkbox] { width:15px; height:15px; flex:none; }
.filter { margin-top:7px; overflow-wrap:anywhere; }
.legacy,.export-count { color:var(--muted); font-size:.83rem; }
.legacy { padding-top:10px; border-top:1px solid var(--border); gap:12px; }
@media(prefers-reduced-motion:no-preference) {
  .formats button,.choices button { transition:color .13s,background-color .13s,border-color .13s,box-shadow .13s; }
}
@media(min-width:801px) {
  .export-picker:not(.zoom) .proof { align-self:start; }
  .export-picker:not(.zoom) .paper { width:min(100%,max(196px,calc((var(--app-height,100dvh) - 255px) * .70665))); }
}
@media(min-width:801px) and (min-height:550px) {
  .export-picker:not(.zoom) .proof { position:sticky; top:0; }
}
@media(max-width:800px) {
  .export-picker { grid-template-columns:minmax(0,1fr); gap:16px; }
  .export-picker:not(.zoom) .paper { width:min(100%,clamp(112px,20dvh,188px)); }
  .proof { padding-inline:12px; }
  .choices button { padding:10px 7px; gap:7px; }
  .choices button>svg:first-child { width:30px; }
  .checks { gap:6px 13px; }
}
@media(max-width:420px) {
  .proof-toolbar { gap:5px; }
  .formats button { gap:4px; }
  .choices button { align-items:start; flex-direction:column; }
  .choices button>svg:first-child { width:26px; }
  .settings { gap:13px; }
  .choices small { font-size:.72rem; }
  .tick { top:10px; right:10px; }
}
</style>
