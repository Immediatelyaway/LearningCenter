<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import DocumentExport from './export/DocumentExport.vue'
import type { Source } from './export/content'
import { Download, Maximize, Minimize, ArrowLeft, BookOpen, BookOpenText, Bot, Check, ChevronDown, FileText, Highlighter, Languages, NotebookPen, PanelLeft, PanelRight, Pause, PencilLine, Play, ScrollText, Square, Type, Volume2, X } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'
import { EditorState } from '@tiptap/pm/state'
import { useSession } from '../../stores/session'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import ReadingDivider from './ReadingDivider.vue'
import ReadingFlow from './ReadingFlow.vue'
import ReadingEditor from './ReadingEditor.vue'
import ReaderTools from './tools/ReaderTools.vue'
import { useDocument } from './useDocument'
import { placeSelectionTranslations, withDocumentText } from './passages'
import { useReadingVoice } from './useReadingVoice'
import { indexChapters, isHiddenByChapter, revealChapter } from './chapters'
import type { ReaderTab, Passage, TranslationMode } from './tools/types'
import './reading.css'

const props=defineProps<{documentId:string}>()
const session=useSession()
const {folderId,title,doc,rows,blocks,notes,words,translations,dirty,saving,error,failure,conflict,load,save,copy,touch,update}=useDocument(props.documentId)
const prefKey='lingua.reader.'+session.user?.id
function readPreference(key:string){
  try{return JSON.parse(localStorage.getItem(key)||'{}')||{}}catch{return {}}
}
function remember(key:string,data:unknown){try{localStorage.setItem(key,JSON.stringify(data))}catch{/* Private browsing. */}}
const pref=readPreference(prefKey)
const markKey=prefKey+'.'+props.documentId
const mark=readPreference(markKey)
const position=ref<number>(Number(mark.pos)||0)
const flow=ref<InstanceType<typeof ReadingFlow>>()
const editor=ref<InstanceType<typeof ReadingEditor>>()
const tools=ref<InstanceType<typeof ReaderTools>>()
const area=ref<HTMLElement>()
const settings=ref<HTMLElement>()
const renameInput=ref<HTMLInputElement>()
const renaming=ref(false)
const confirmReload=ref(false)
const reloading=ref(false)
async function discardChanges(){
  if(reloading.value)return
  reloading.value=true
  await load()
  reloading.value=false
  confirmReload.value=false
  if(!error.value && !conflict.value)finishEdit()
}
const newTitle=ref('')
const stylesOpen=ref(false)
const exportButton=ref<HTMLButtonElement>()
const exportSource=shallowRef<Source>()
const exportSelected=ref(false)
const focused=ref(false)
let previousPanel=false
function toggleFocus(){
  if(focused.value)panel.value=previousPanel && !narrow.value
  else {previousPanel=panel.value;panel.value=false}
  focused.value=!focused.value
  stylesOpen.value=false
  popup.value=undefined
}
function openExport(selected=false){
  if(!doc.value)return
  exportSelected.value=selected && !!selection.value
  exportSource.value={title:title.value,doc:doc.value,notes:notes.value,words:words.value,translations:translations.value,selection:selection.value}
  stylesOpen.value=false
  popup.value=undefined
}
const router=useRouter()
const route=useRoute()
const editing=ref(route.query.edit==='1')
const formulaPos=ref<number>()
const tab=ref<ReaderTab>('outline')
const narrow=ref(window.innerWidth<920)
const panel=ref(!narrow.value && !editing.value)
const translationOpen=ref(false)
const translating=ref(false)
const columns=ref<HTMLElement>()
const paneKey=prefKey+'.pane'
const pane=readPreference(paneKey)
const panelLeft=ref(pane.side==='left')
const minWidth=290, defaultWidth=356
const preferredWidth=ref(Number(pane.width)||defaultWidth)
const available=ref(window.innerWidth)
const maxWidth=computed(()=>Math.max(minWidth,Math.min(760,Math.floor(available.value*.6),available.value-400)))
const panelWidth=computed(()=>Math.round(Math.max(minWidth,Math.min(maxWidth.value,preferredWidth.value))))
function adjustWidth(width:number){preferredWidth.value=Math.round(Math.max(minWidth,Math.min(maxWidth.value,width)))}
function rememberPane(){remember(paneKey,{width:preferredWidth.value,side:panelLeft.value?'left':'right'})}
watch(panelLeft,rememberPane)
watch(columns,(el,_,onCleanup)=>{
  if(!el)return
  available.value=el.clientWidth
  const observer=new ResizeObserver(()=>{if(el.clientWidth){available.value=el.clientWidth; resize()}})
  observer.observe(el)
  onCleanup(()=>observer.disconnect())
},{flush:'post'})
let selectionRect:DOMRect|undefined
const selection=ref<Passage|null>(null)
const chapterIndex=computed(()=>indexChapters(rows.value))
const collapsedChapters=shallowRef<ReadonlySet<number>>(new Set())
const visibleRows=computed(()=>collapsedChapters.value.size?
  rows.value.filter(row=>!isHiddenByChapter(row.pos,chapterIndex.value,collapsedChapters.value)):rows.value)
const popup=ref<{top:number;left:number}>()
const layouts=[{value:'scroll',name:'连续滚动',icon:ScrollText},{value:'single',name:'单页',icon:FileText},{value:'spread',name:'双页',icon:BookOpen}] as const
const fonts=[
  {name:'宋体',value:'Georgia, "Songti SC", "Noto Serif CJK SC", SimSun, serif'},
  {name:'黑体',value:'var(--ui-font)'},
  {name:'楷体',value:'Georgia, Kaiti SC, STKaiti, KaiTi, serif'},
  {name:'系统',value:'system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif'},
]
const themes=[
  {name:'跟随系统',key:'system',color:'linear-gradient(120deg,#fff 50%,#282b30 50%)'},
  {name:'白纸',key:'light',color:'#fff'},
  {name:'浅米黄',key:'warm',color:'#faf5e6'},
  {name:'夜间',key:'night',color:'#25272a'},
]
const layout=ref<'scroll'|'single'|'spread'>(layouts.find(l=>l.value===pref.layout)?.value||'scroll')
// Old clients also saved the untouched type defaults when changing the paper or layout.
const legacyDefaults=!pref.typographyVersion && pref.font===0 && pref.size===19 && pref.leading===1.8
const font=ref<number>(!legacyDefaults && Number.isInteger(pref.font) && fonts[pref.font]?pref.font:3)
const theme=ref(themes.find(t=>t.key===pref.theme)?.key || (document.documentElement.dataset.theme==='dark'?'system':'warm'))
const size=ref(legacyDefaults?16:Math.max(14,Math.min(30,Number(pref.size)||16)))
const leading=ref(!legacyDefaults && [1.5,1.8,2.1].includes(pref.leading)?Number(pref.leading):1.5)
const measures=[{name:'紧凑',value:31},{name:'标准',value:39},{name:'宽松',value:54}]
const measure=ref<number>(measures.some(m=>m.value===pref.measure)?pref.measure:39)
function resetType(){measure.value=39;font.value=3;size.value=16;leading.value=1.5}
const selectedTranslations=computed(()=>doc.value ? placeSelectionTranslations(doc.value,translations.value) : [])
const translationMode=ref<TranslationMode>(['parallel','below'].includes(mark.mode)?mark.mode:'off')
const typography=computed(()=>[font.value,size.value,leading.value,measure.value].join('-'))
const styled=computed(()=>({'--reading-font':fonts[font.value].value,'--reading-size':size.value+'px','--reading-leading':leading.value,'--measure':Math.min(1200,size.value*measure.value)+'px'}))
const total=computed(()=>blocks.value.reduce((n,row)=>n+row.text.length,0))
const status=computed(()=>failure.value?'保存失败':saving.value?'保存中…':dirty.value?'待保存':'已保存')
const heading=computed(()=>{
  for(let i=blocks.value.length-1;i>=0;i--){const b=blocks.value[i];if(b.level && b.pos<=position.value)return b.text}
  return ''
})
const readingWord=computed(()=>!!selection.value && selection.value.text.length<=100 && /[\p{L}]/u.test(selection.value.text))
watch([layout,font,theme,size,leading,measure],()=>remember(prefKey,{typographyVersion:2,measure:measure.value,layout:layout.value,font:font.value,theme:theme.value,size:size.value,leading:leading.value}))
watch([position,translationMode],()=>remember(markKey,{pos:position.value,mode:translationMode.value}))
function reveal(pos:number){
  const expanded=revealChapter(pos,chapterIndex.value,collapsedChapters.value)
  if(expanded)collapsedChapters.value=expanded
  return !!expanded
}
function jumpInReading(pos:number,quote?:string,from?:number,translationKey?:string){
  if(reveal(pos)||translationKey)void nextTick(()=>flow.value?.jump(pos,quote,from,translationKey,true))
  else flow.value?.jump(pos,quote,from)
}
function locateTranslation(id:string){
  translationOpen.value=false
  const item=selectedTranslations.value.find(row=>row.selection.id===id)
  if(!item)return
  if(editing.value)finishEdit()
  if(narrow.value)panel.value=false
  popup.value=undefined
  reveal(item.pos)
  jumpInReading(item.endPos,undefined,undefined,id)
}
function toggleChapter(pos:number){
  if(!chapterIndex.value.branches.has(pos))return
  const updated=new Set(collapsedChapters.value)
  if(updated.has(pos))updated.delete(pos)
  else updated.add(pos)
  collapsedChapters.value=updated
  if(selection.value && isHiddenByChapter(selection.value.pos,chapterIndex.value,updated))select(null)
}
function jump(pos:number,quote?:string,from?:number){
  if(narrow.value)panel.value=false
  popup.value=undefined
  if(editing.value){reveal(pos);editor.value?.jump(pos,quote,from)}
  else jumpInReading(pos,quote,from)
}
const {speaking,paused,speed,changeSpeed,stop,pause,read}=useReadingVoice(blocks,jumpInReading,String(session.preferences.preferences.learningLanguage||'en'))
const voiceRate=computed({get:()=>speed.value,set:changeSpeed})
function setLayout(next:typeof layout.value){
  if(next==='spread' && area.value && area.value.clientWidth<660)panel.value=false
  layout.value=next
  stylesOpen.value=false
}
function select(value:Passage|null,rect?:DOMRect){
  if(value && doc.value)value=withDocumentText(doc.value,value)
  selectionRect=rect
  selection.value=value
  popup.value=value && rect?{
    left:Math.max(10,Math.min(window.innerWidth-370,rect.left+rect.width/2-180)),
    top:rect.top<62?Math.min(rect.bottom+10,window.innerHeight-52):rect.top-48,
  }:undefined
}
function show(next:ReaderTab){
  popup.value=undefined
  stylesOpen.value=false
  tab.value=next
  panel.value=true
}
function lookup(value:Passage){
  stop()
  selection.value=value
  popup.value=undefined
  void tools.value?.lookup(value.text,selectionRect)
}
function note(id?:string){
  show('notes')
  void nextTick(()=>id?tools.value?.showNote(id):tools.value?.addNote())
}
function openTranslation(){
  popup.value=undefined
  stylesOpen.value=false
  translationOpen.value=true
}
function translateSelection(){
  openTranslation()
  void nextTick(()=>tools.value?.translateSelection())
}
function annotate(){
  show('agent')
  void nextTick(()=>tools.value?.annotate())
}
function highlight(){
  const range=selection.value
  if(!range || !doc.value)return
  const state=EditorState.create({doc:doc.value})
  const mark=state.schema.marks.highlight
  const tr=state.tr
  if(state.doc.rangeHasMark(range.from,range.to,mark))tr.removeMark(range.from,range.to,mark)
  else tr.addMark(range.from,range.to,mark.create({color:'#ffeb95'}))
  if(tr.docChanged)update(tr)
  select(null)
  window.getSelection()?.removeAllRanges()
}
const editOffset=ref(0)
function startEdit(at?:number){
  const anchor=flow.value?.editingAnchor()
  editOffset.value=anchor?.offset ?? 0
  if(anchor)position.value=anchor.pos
  stop()
  select(null)
  collapsedChapters.value=new Set()
  formulaPos.value=at
  editing.value=true
  stylesOpen.value=false
}
function finishEdit(){
  select(null)
  collapsedChapters.value=new Set()
  editing.value=false
  formulaPos.value=undefined
  if(route.query.edit==='1')void router.replace({query:{...route.query,edit:undefined}})
  void save()
}
function rename(){
  newTitle.value=title.value
  renaming.value=true
  void nextTick(()=>renameInput.value?.select())
}
function applyTitle(){
  if(!newTitle.value.trim())return
  if(newTitle.value.trim()!==title.value){title.value=newTitle.value.trim();touch();void save()}
  renaming.value=false
}
function shortcut(e:KeyboardEvent){
  if(e.defaultPrevented || document.querySelector('[role="dialog"]'))return
  if(e.key==='Escape'){if(stylesOpen.value)stylesOpen.value=false;else if(popup.value)select(null);else if(focused.value)toggleFocus();else panel.value=false}
  if(e.metaKey || e.ctrlKey){
    if(editing.value && e.key.toLowerCase()==='h'){e.preventDefault();editor.value?.openFind();return}
    if(e.key.toLowerCase()==='s'){e.preventDefault();void save()}
    if(e.key.toLowerCase()==='f'){
      e.preventDefault();show('outline')
      void nextTick(()=>document.querySelector<HTMLInputElement>('.tools-outline input')?.focus())
    }
  }
}
function outside(e:Event){
  if(!(e.target instanceof Element))return
  if(!settings.value?.contains(e.target))stylesOpen.value=false
  if(!e.target.closest('.passage-menu'))popup.value=undefined
}
function dismissPop(){popup.value=undefined}
function resize(){
  const small=available.value<920
  if(small && !narrow.value)panel.value=false
  narrow.value=small
  dismissPop()
}
onMounted(()=>{
  window.addEventListener('keydown',shortcut)
  window.addEventListener('resize',resize)
  document.addEventListener('pointerdown',outside)
  document.addEventListener('scroll',dismissPop,true)
})
onBeforeUnmount(()=>{
  window.removeEventListener('keydown',shortcut)
  window.removeEventListener('resize',resize)
  document.removeEventListener('pointerdown',outside)
  document.removeEventListener('scroll',dismissPop,true)
})
</script>
<template>
  <div class="reader-root" :class="{focused}">
    <header class="reading-top">
      <RouterLink class="icon-button" :to="folderId ? '/library/'+folderId : '/library'" aria-label="返回资料库" title="返回资料库" ><ArrowLeft :size="18"/></RouterLink>
      <template v-if="doc">
        <div class="reading-title">
          <button class="rename-title" @click="rename" :title="title+' · 点击重命名'"><span>{{title}}</span><ChevronDown :size="12"/></button>
          <small><span v-if="heading && heading!==title">{{heading}}</span><button type="button" @click="save" title="立即保存">{{status}}</button></small>
        </div>
        <div class="view-edit" aria-label="文稿模式">
          <button aria-label="阅读" :aria-pressed="!editing" @click="editing && finishEdit()"><BookOpenText :size="15"/><span>阅读</span></button>
          <button aria-label="编辑" :aria-pressed="editing" @click="!editing && startEdit()"><PencilLine :size="15"/><span>编辑</span></button>
        </div>
        <div class="reading-actions">
          <button class="read-action" title="朗读正文" aria-label="朗读正文" :aria-pressed="speaking!=null" @click="speaking!=null ? stop() : read(position)"><Volume2/><span>朗读</span></button>
          <button class="read-action" title="翻译与对照" aria-label="翻译与对照" aria-haspopup="dialog" :aria-expanded="translationOpen" :aria-pressed="translationMode!=='off'" @click="openTranslation"><Languages/><span>{{translating?'翻译中…':'翻译'}}</span></button>
          <div class="reading-settings" ref="settings">
            <button class="read-action" title="阅读设置" aria-label="阅读设置" :aria-expanded="stylesOpen" @click="stylesOpen=!stylesOpen"><Type/></button>
            <section class="type-pop" v-if="stylesOpen" aria-label="字体与页面">
              <header><strong>阅读设置</strong><button class="icon-button" aria-label="关闭阅读设置" @click="stylesOpen=false"><X :size="15"/></button></header>
              <div class="layout-modes" v-if="!editing"><button v-for="l in layouts" :key="l.value" :aria-pressed="layout===l.value" @click="setLayout(l.value)"><component :is="l.icon" :size="19"/>{{l.name}}</button></div>
              <small v-if="!editing && layout==='spread' && narrow">可用宽度不足时自动显示单页。</small>
              <div class="setting-line"><span>纸张</span><button v-for="t in themes" :key="t.key" :title="t.name" :aria-label="t.name" class="paper-dot" :style="{background:t.color}" :aria-pressed="theme===t.key" @click="theme=t.key"><Check v-if="theme===t.key" :size="14" :color="t.key==='night'?'white':'#252736'"/></button></div>
              <div class="setting-line"><span>字体</span><button v-for="(item,i) in fonts" :key="i" :style="{fontFamily:item.value}" :aria-pressed="font===i" @click="font=i">{{item.name}}</button></div>
              <label class="setting-line"><span>字号</span><input v-model.number="size" type="range" min="14" max="30" aria-label="正文字号"/><output>{{size}}</output></label>
              <div class="setting-line"><span>行宽</span><button v-for="m in measures" :key="m.value" :aria-pressed="measure===m.value" @click="measure=m.value">{{m.name}}</button></div>
              <div class="setting-line"><span>行距</span><button v-for="value in [1.5,1.8,2.1]" :key="value" :aria-pressed="leading===value" @click="leading=value">{{value}}</button></div>
              <div class="type-footer"><small>{{total.toLocaleString()}} 字符 · {{blocks.length}} 个段落</small><button type="button" @click="resetType">恢复默认排版</button></div>
            </section>
          </div>
          <button ref="exportButton" class="read-action" title="导出文档" aria-label="导出文档" aria-haspopup="dialog" @mousedown.prevent @click="openExport()"><Download/><span>导出</span></button>
          <button class="read-action" :title="focused?'退出专注模式 (Esc)':'专注模式'" :aria-label="focused?'退出专注模式':'专注模式'" :aria-pressed="focused" @click="toggleFocus"><Minimize v-if="focused"/><Maximize v-else/></button>
          <button class="read-action" :title="panel?'收起阅读侧栏':'打开阅读侧栏'" :aria-label="panel?'收起阅读侧栏':'打开阅读侧栏'" :aria-expanded="panel" @click="panel=!panel"><PanelLeft v-if="panelLeft"/><PanelRight v-else/></button>
        </div>
      </template>
    </header>
    <div v-if="failure" class="save-error" role="alert">
      <span>{{failure}}</span>
      <button v-if="!conflict" @click="save">重试</button>
      <button @click="copy" :disabled="saving">另存为副本</button>
      <button v-if="conflict" @click="confirmReload=true">放弃本地更改并重载</button>
    </div>
    <div v-if="error" class="empty-state"><p class="error-text">{{error}}</p><UiButton @click="load">重新加载</UiButton></div>
    <div v-else-if="!doc" class="empty-state" role="status">正在打开文档…</div>
    <div ref="columns" class="reading-columns" :class="{'on-left':panelLeft}" :style="{'--pane-width':panelWidth+'px'}" v-else>
      <div ref="area" class="reading-sheet" :data-paper="theme" :style="styled">
        <div v-if="speaking!=null" class="speech-bar">
          <Volume2 :size="16"/><span>{{paused?'已暂停':'正在朗读'}}</span>
          <button class="icon-button" :aria-label="paused?'继续朗读':'暂停朗读'" @click="pause"><Play v-if="paused" :size="15"/><Pause v-else :size="15"/></button>
          <UiSelect aria-label="朗读速度" v-model="voiceRate">
            <option v-for="rate in [.7,.85,1,1.2,1.5,2]" :key="rate" :value="rate">{{rate}}×</option>
          </UiSelect>
          <button class="icon-button" aria-label="停止朗读" @click="stop"><Square :size="14"/></button>
        </div>
        <ReadingEditor v-if="editing" ref="editor" :doc="doc" :initial-pos="position" :initial-offset="editOffset" :math-pos="formulaPos" @changed="update" @select="select" @position="position=$event" @save="save"/>
        <ReadingFlow v-else ref="flow" :rows="visibleRows" :branches="chapterIndex.branches" :collapsed-chapters="collapsedChapters" :notes="notes" :translations="translations" :selected-translations="selectedTranslations" :translation-mode="translationMode" :layout="layout" :typography="typography" :initial-pos="position" :spoken="speaking"
          @position="position=$event" @select="select" @lookup="lookup" @note="note" @formula="startEdit" @toggle-chapter="toggleChapter"/>
      </div>
      <button v-if="panel && narrow" type="button" aria-label="返回正文" class="reading-scrim" @click="panel=false"/>
      <ReadingDivider v-if="panel && !narrow" :width="panelWidth" :min="minWidth" :max="maxWidth" :default-width="defaultWidth"
        :left="panelLeft" @resize="adjustWidth" @commit="rememberPane"/>
      <ReaderTools ref="tools" v-show="panel" :panel-visible="panel" :on-left="panelLeft" @switch-side="panelLeft=!panelLeft"
        v-model:translation-open="translationOpen" @translating="translating=$event" :key="documentId" :document-id="documentId" :title="title" :blocks="blocks" :current-pos="position"
        :chapter-index="chapterIndex" :collapsed-chapters="collapsedChapters" @toggle-chapter="toggleChapter"
        :selection="selection" v-model:tab="tab" :selected-translations="selectedTranslations" :notes="notes" :words="words" :translations="translations" :translation-mode="translationMode"
        @update:notes="notes=$event;touch()" @update:words="words=$event;touch()" @update:translations="translations=$event;touch()"
        @update:translation-mode="translationMode=$event;if(editing && $event!=='off')finishEdit()"
        @jump="jump" @locate-translation="locateTranslation" @close="panel=false" class="reader-aside"/>
    </div>
    <div v-if="popup && selection" role="toolbar" aria-label="选中文字工具" class="passage-menu" @mousedown.prevent :style="{top:popup.top+'px',left:popup.left+'px'}">
      <button v-if="readingWord" title="查词" @click="lookup(selection)"><BookOpen :size="15"/>查词</button>
      <button title="翻译选中内容" aria-label="翻译选中内容" @click="translateSelection"><Languages :size="15"/>翻译</button>
      <button title="添加批注" @click="note()"><NotebookPen :size="15"/>批注</button>
      <button title="切换高亮" aria-label="切换高亮" @click="highlight"><Highlighter :size="15"/></button>
      <button title="朗读选中内容" aria-label="朗读选中内容" @click="read(position,selection);popup=undefined"><Volume2 :size="15"/></button>
      <button title="导出选段" aria-label="导出选段" @click="openExport(true)"><Download :size="15"/></button>
      <button title="智能体批注" aria-label="智能体批注" @click="annotate"><Bot :size="16"/></button>
    </div>
    <DocumentExport v-if="exportSource" :source="exportSource" :selected="exportSelected" :dirty="dirty" :return-focus="exportButton" @close="exportSource=undefined"/>
    <UiDialog v-model="confirmReload" title="放弃本地更改？" :busy="reloading">
      <p>重新加载会丢弃当前未保存的修改。你可以先导出文稿，或另存为副本。</p>
      <template #footer>
        <UiButton :disabled="reloading" @click="confirmReload=false">取消</UiButton>
        <UiButton :disabled="reloading" @click="confirmReload=false;openExport()">先导出</UiButton>
        <UiButton variant="primary" :disabled="reloading" @click="discardChanges">确认重载</UiButton>
      </template>
    </UiDialog>
    <UiDialog v-model="renaming" title="重命名文档"><input ref="renameInput" v-model="newTitle" style="width:100%" aria-label="文档标题" maxlength="240" @keydown.enter.prevent="applyTitle"/>
      <template #footer><UiButton @click="renaming=false">取消</UiButton><UiButton variant="primary" :disabled="!newTitle.trim()" @click="applyTitle">保存</UiButton></template>
    </UiDialog>
  </div>
</template>
<style scoped>
.reader-root.focused{position:fixed;inset:0;z-index:26;height:100dvh;background:var(--surface);padding:env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left)}
.reader-root{container:reader / inline-size;min-width:0;display:flex;flex-direction:column;height:100%;min-height:0;--ui-font:Inter,ui-sans-serif,system-ui,"PingFang SC","Microsoft YaHei",sans-serif}
.reading-top,.reading-actions,.read-action,.view-edit,.view-edit button,.reading-title small,.rename-title,.speech-bar,.passage-menu,.passage-menu button{display:flex;align-items:center}
.reading-top{position:relative;z-index:5;gap:12px;flex:none;height:64px;padding:0 20px 0 14px;background:var(--surface);border-bottom:1px solid var(--border)}
.reading-title{min-width:0;flex:1}
.reading-title small{font-size:.77rem;margin-top:2px;gap:9px;color:var(--muted)}
.reading-title small span,.rename-title span{white-space:nowrap;text-overflow:ellipsis;overflow:hidden}
.reading-title small button{flex:none}
.reading-title small button:hover{text-decoration:underline}
.rename-title{font-weight:650;font-size:1.04rem;gap:5px;max-width:100%}
.rename-title svg{flex:none;color:var(--muted)}
.view-edit{gap:2px;border-radius:9px;padding:3px;background:var(--soft);border:1px solid var(--border)}
.view-edit button,.read-action{height:29px;white-space:nowrap;gap:6px;padding-inline:10px;color:var(--muted);font-size:.89rem;border-radius:6px}
.view-edit button[aria-pressed=true]{background:var(--surface);box-shadow:0 1px 4px #2027381a;color:var(--text);font-weight:600}
.reading-actions{gap:4px;margin-inline-start:8px}
.read-action{height:33px;padding-inline:8px;font-weight:550}
.read-action:hover,.read-action[aria-pressed=true],.read-action[aria-expanded=true]{color:var(--text);background:var(--hover)}
.read-action svg{width:17px;height:17px}
.reading-columns{display:flex;flex:1;min-height:0;position:relative}
.reading-columns.on-left{flex-direction:row-reverse}
.reader-aside{width:var(--pane-width);flex:none;background:var(--surface);min-height:0}
.reading-sheet{min-width:0;flex:1;min-height:0;display:flex;flex-direction:column;background:var(--sheet);--sheet:var(--page);--ink:var(--text);--ink-secondary:color-mix(in srgb,var(--ink) 70%,var(--sheet));--line:color-mix(in srgb,var(--ink) 16%,var(--sheet));--voice-wash:color-mix(in srgb,var(--ink) 7%,var(--sheet));--reading-link:#4975b1}
.reading-sheet[data-paper=warm]{--sheet:#fcf8ed;--ink:#342f27;--reading-link:#37687e;color-scheme:light}
.reading-sheet[data-paper=light]{--sheet:#fff;--ink:#20232d;color-scheme:light}
.reading-sheet[data-paper=night]{--sheet:#202329;--ink:#e4e1d8;--reading-link:#9fcaff;color-scheme:dark}
.speech-bar{justify-content:center;gap:10px;color:var(--ink-secondary);font-size:.87rem;border-bottom:1px solid var(--line);min-height:42px}
.speech-bar .icon-button{color:inherit;background:none}
.speech-bar :deep(.select-trigger){padding:2px 7px;min-height:29px}
.reading-settings{position:relative}
.type-pop{max-height:calc(100dvh - 122px);overflow:auto;overscroll-behavior:contain;position:absolute;right:0;top:44px;width:360px;display:grid;grid-template-columns:minmax(0,1fr);gap:14px;padding:12px 18px 16px;border-radius:14px;box-shadow:var(--shadow);background:var(--surface);border:1px solid var(--border)}
.type-pop header,.setting-line,.layout-modes{display:flex;align-items:center;justify-content:space-between;gap:7px}
.setting-line>span{font-size:.91rem;color:var(--muted);flex:none;width:46px}
.setting-line button,.layout-modes button{flex:1;border-radius:7px;min-height:30px;font-size:.91rem}
.layout-modes button{display:flex;flex-direction:column;align-items:center;gap:6px;padding:8px 0}
.type-pop button:hover,.type-pop button[aria-pressed=true]{background:var(--hover);font-weight:600}
.setting-line .paper-dot{flex:none;display:grid;place-items:center;width:29px;border-radius:50%;border:1px solid var(--strong-border)}
.paper-dot[aria-pressed=true]{outline:1px solid var(--text);outline-offset:2px}
.setting-line input{flex:1;min-width:0}
.setting-line output{min-width:2em;text-align:end}
.type-footer{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.type-footer button{font-size:.8rem;color:var(--muted);padding:3px 5px;border-radius:5px}
.type-pop small{color:var(--faint);font-size:.8rem}
.passage-menu{position:fixed;z-index:30;gap:1px;border-radius:10px;background:#242632;color:white;padding:4px;box-shadow:0 4px 16px #151a2826;max-width:calc(100vw - 16px);overflow-x:auto}
.passage-menu button{height:32px;gap:4px;padding:0 8px;flex:none;font-size:12px;border-radius:6px}
.passage-menu button:hover{background:#ffffff24}
.save-error{display:flex;flex-wrap:wrap;max-height:30dvh;overflow:auto;gap:12px;align-items:center;overflow-wrap:anywhere;padding:9px 18px;background:var(--danger-wash);color:var(--danger);font-size:.9rem}
.save-error button{text-decoration:underline}
@container reader (max-width:919px){
  .reader-aside{position:absolute;z-index:4;inset:0 0 0 auto;width:min(350px,94%);box-shadow:var(--shadow)}
  .on-left .reader-aside{inset:0 auto 0 0}
  .reading-scrim{position:absolute;inset:0;background:var(--sidebar-scrim);z-index:3}
  .read-action span{display:none}
}
@container reader (max-width:750px){
  .reading-top{padding:0 6px;gap:3px;height:57px}
  .read-action,.view-edit button{padding-inline:6px;min-width:34px;justify-content:center}
  .reading-actions{margin:0;gap:0}
  .view-edit button span,.reading-title small span{display:none}
  .reading-settings{position:static}
  .type-pop{right:8px;top:calc(100% + 4px);width:min(360px,calc(100% - 16px))}
}
@container reader (max-width:540px){
  .reading-top{height:auto;flex-wrap:wrap;padding-block:6px}
  .reading-title{max-width:calc(100% - 42px);flex:1 0 75%}
  .view-edit{margin-left:8px}
  .view-edit button span{display:inline}
  .reading-actions{margin-left:auto}
  .type-pop{max-height:calc(100dvh - 160px);padding:10px 14px 14px;gap:11px}
  .setting-line button,.read-action{min-height:34px}
}
@container reader (max-width:398px){
  .view-edit button span{display:none}
  .view-edit{margin-left:0}
}
@container reader (max-width:340px){
  .setting-line{gap:4px}
  .setting-line>span{width:38px}
  .passage-menu button{padding-inline:6px}
}
@media(prefers-reduced-motion:no-preference){
  .read-action,.view-edit button,.type-pop button,.passage-menu button{transition:background-color 130ms ease,color 130ms ease}
  .reading-sheet{transition:background-color 160ms ease}
  .type-pop,.speech-bar{animation:reader-reveal 140ms ease-out}
  .reader-aside,.reading-scrim,.passage-menu{animation:reader-fade 130ms ease-out}
  @keyframes reader-reveal{from{opacity:0;transform:translateY(-4px)}}
  @keyframes reader-fade{from{opacity:0}}
}
</style>
