<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ChevronDown, ChevronRight, PanelLeft, PanelRight, Search, X } from 'lucide-vue-next'
import { errorText } from '../../../api/http'
import UiButton from '../../../components/UiButton.vue'
import { useNotices } from '../../../stores/notices'
import { useAgentChats } from '../../agent/agentChat'
import { chapterAction, isHiddenByChapter, type ChapterIndex } from '../chapters'
import ReaderNotes from './ReaderNotes.vue'
import ReaderWords from './ReaderWords.vue'
import ReaderAgent from './ReaderAgent.vue'
import ReaderTranslate from './ReaderTranslate.vue'
import type { ReaderTab, Passage, PlacedSelectionTranslation, ReadingBlock, ReadingNote, ReadingWord, Translation, TranslationMode } from './types'

const props=defineProps<{
  documentId:string; title:string; blocks:ReadingBlock[]; currentPos?:number; selection:Passage|null
  chapterIndex:ChapterIndex; collapsedChapters:ReadonlySet<number>
  panelVisible:boolean; onLeft:boolean; translationOpen:boolean
  selectedTranslations:PlacedSelectionTranslation[]
  tab:ReaderTab; notes:ReadingNote[]; words:ReadingWord[]; translations:Translation[]; translationMode:TranslationMode
}>()
const emit=defineEmits<{
  'update:notes':[ReadingNote[]]; 'update:words':[ReadingWord[]]; 'update:translations':[Translation[]]
  'update:translationMode':[TranslationMode]; 'update:tab':[ReaderTab]; jump:[number,string?,number?]; close:[]
  switchSide:[]; 'update:translationOpen':[open:boolean]; translating:[busy:boolean]
  toggleChapter:[pos:number]; locateTranslation:[id:string]
}>()
const tabs:Record<ReaderTab,string>={outline:'目录',notes:'笔记',words:'单词',agent:'智能体'}
const notePanel=ref<InstanceType<typeof ReaderNotes>>()
const wordsPanel=ref<InstanceType<typeof ReaderWords>>()
const agentPanel=ref<InstanceType<typeof ReaderAgent>>()
const translator=ref<InstanceType<typeof ReaderTranslate>>()
const notices=useNotices()
const chats=useAgentChats()
const loadingModels=ref(false)
const modelsUnavailable=ref('')
let modelsReady=false
watch([()=>props.tab,()=>props.translationOpen],async ([tab,open])=>{
  if ((tab!=='agent' && !open) || loadingModels.value || modelsReady) return
  loadingModels.value=true
  modelsUnavailable.value=''
  try { await chats.loadModels();modelsReady=true }
  catch(err) { modelsUnavailable.value=errorText(err) }
  finally { loadingModels.value=false }
},{immediate:true})

const term=ref('')
const outline=ref<HTMLElement>()
const limit=ref(100)
const blocks=computed(()=>props.blocks.filter(b=>b.text.trim()))
const headings=computed(()=>props.chapterIndex.chapters.filter(h=>!isHiddenByChapter(h.pos,props.chapterIndex,props.collapsedChapters)))
const showTree=computed(()=>!term.value.trim() && props.chapterIndex.chapters.length>0)
const current=computed(()=>{
  const sections=headings.value.length ? headings.value : blocks.value
  const pos=props.currentPos ?? 0
  for (let i=sections.length-1;i>=0;i--) if (sections[i].pos<=pos) return sections[i].pos
  return -1
})
const results=computed(()=>{
  const q=term.value.trim().toLowerCase()
  if(!q && showTree.value)return []
  return blocks.value.flatMap(row=>{
    const start=q ? row.text.toLowerCase().indexOf(q) : 0
    if (start<0) return []
    const left=Math.max(0,start-16), right=Math.min(start+q.length+75,row.text.length)
    return [{pos:row.pos,
      before:(left?'…':'')+row.text.slice(left,start),match:row.text.slice(start,start+q.length),
      after:row.text.slice(start+q.length,right)+(right<row.text.length?'…':'')}]
  })
})
watch(term,()=>{ limit.value=100;outline.value?.scrollTo({top:0}) })
function saveNote(note:ReadingNote) {
  emit('update:notes',[note,...props.notes])
  notices.show(note.quote ? '已保存批注' : '已保存笔记')
}
function jump(pos:number,quote?:string,from?:number) { emit('jump',pos,quote,from) }
async function open(tab:ReaderTab) {
  emit('update:tab',tab)
  await nextTick()
}
defineExpose({
  lookup(word:string,rect?:DOMRect) { return wordsPanel.value?.lookup(word,rect) },
  async addNote() { await open('notes'); notePanel.value?.addNote() },
  async showNote(id:string) { await open('notes'); await notePanel.value?.showNote(id) },
  async annotate() { await open('agent'); await agentPanel.value?.annotate() },
  translateSelection() { return translator.value?.translateSelection() },
})
</script>

<template>
  <aside class="reader-tools" aria-label="文档学习工具">
    <nav aria-label="阅读工具">
      <button v-for="(label,key) in tabs" :key="key" type="button" :aria-pressed="tab===key" @click="emit('update:tab',key)">{{ label }}</button>
      <UiButton variant="icon" size="small" :aria-label="onLeft?'将侧栏移到右侧':'将侧栏移到左侧'" :title="onLeft?'将侧栏移到右侧':'将侧栏移到左侧'" @click="emit('switchSide')">
        <PanelRight v-if="onLeft" :size="16"/><PanelLeft v-else :size="16"/>
      </UiButton>
      <UiButton variant="icon" size="small" aria-label="关闭阅读侧栏" title="关闭阅读侧栏" @click="emit('close')"><X :size="16" /></UiButton>
    </nav>
    <section v-show="tab==='outline'" class="tools-outline">
      <label><Search :size="15"/><input v-model="term" type="search" aria-label="查找文档内容" maxlength="120" placeholder="查找文档内容…" /></label>
      <div class="tools-heading">
        <h3>{{ term.trim() ? '匹配段落' : showTree ? '文档目录' : '文档段落' }} <small>{{ showTree ? chapterIndex.chapters.length : results.length }}</small></h3>
      </div>
      <div ref="outline" class="tools-scroll">
        <template v-if="showTree">
          <ul class="outline-tree" aria-label="文档目录">
            <li v-for="row in headings.slice(0,limit)" :key="row.pos" class="outline-branch"
              :style="{'--chapter-depth':row.depth}" :class="{nested:row.depth>0}">
              <button v-if="chapterIndex.branches.has(row.pos)" type="button" class="outline-fold"
                :aria-label="chapterAction(row.text,collapsedChapters.has(row.pos))" :title="chapterAction(row.text,collapsedChapters.has(row.pos))"
                :aria-expanded="!collapsedChapters.has(row.pos)" @click="emit('toggleChapter',row.pos)">
                <component :is="collapsedChapters.has(row.pos) ? ChevronRight : ChevronDown" :size="14"/>
              </button>
              <span v-else class="outline-spacer" aria-hidden="true"/>
              <button class="outline-target" type="button" :class="{major:row.depth===0}"
                :aria-current="current===row.pos?'location':undefined" :title="row.text" @click="jump(row.pos)">
                <span dir="auto">{{ row.text }}</span>
              </button>
            </li>
          </ul>
          <button v-if="limit<headings.length" type="button" class="outline-target tools-link" @click="limit+=100">显示更多</button>
        </template>
        <template v-else>
          <p v-if="!results.length" class="tools-help">{{ term.trim() ? '未找到匹配内容。' : '添加标题后，这里会生成目录。' }}</p>
          <button v-for="row in results.slice(0,limit)" :key="row.pos" type="button" class="outline-target"
            :aria-current="!term.trim() && current===row.pos ? 'location' : undefined" @click="jump(row.pos,row.match || undefined)">
            <span dir="auto">{{ row.before }}<mark v-if="row.match">{{ row.match }}</mark>{{ row.after }}</span>
          </button>
          <button v-if="limit<results.length" type="button" class="outline-target tools-link" @click="limit+=100">显示更多</button>
        </template>
      </div>
    </section>
    <ReaderNotes v-show="tab==='notes'" ref="notePanel" :selection="selection" :notes="notes"
      @update:notes="emit('update:notes',$event)" @jump="jump" />
    <ReaderWords v-show="tab==='words'" ref="wordsPanel" :active="panelVisible && tab==='words'" :selection="selection"
      :blocks="blocks" :translations="translations" :words="words" @update:words="emit('update:words',$event)" @jump="jump" />
    <p v-if="modelsUnavailable && tab==='agent'" class="error-text" role="alert">{{ modelsUnavailable }}</p>
    <ReaderAgent v-show="tab==='agent'" ref="agentPanel" :document-id="documentId" :title="title" :selection="selection"
      :blocks="blocks" :models="chats.models" :loading-models="loadingModels" @save="saveNote" @jump="jump" />
    <ReaderTranslate ref="translator" :models-error="modelsUnavailable"
      @close="emit('update:translationOpen',false)" @translating="emit('translating',$event)" :document-id="documentId" :selection="selection"
      :blocks="blocks" :models="chats.models" :translations="translations" :translation-mode="translationMode"
      :selected-translations="selectedTranslations" :notes="notes" :active="translationOpen" @locate="emit('locateTranslation',$event)" @update:translations="emit('update:translations',$event)"
      @update:translation-mode="emit('update:translationMode',$event)" @save="saveNote" @jump="jump" />
  </aside>
</template>

<style scoped>
.reader-tools { display:flex; flex-direction:column; min-width:0; min-height:0; height:100%; color:var(--text); background:var(--surface); font-size:.92rem; line-height:1.62; }
.reader-tools > nav { flex:none; display:flex; align-items:center; min-height:46px; padding-inline:9px 7px; gap:2px; border-bottom:1px solid var(--border); }
.reader-tools > nav > button[aria-pressed] { flex:1 0 auto; padding:0 4px; height:45px; font-size:.89rem; color:var(--muted); position:relative; }
.reader-tools > nav > button[aria-pressed=true] { font-weight:660; color:var(--accent-ink); }
.reader-tools > nav > button[aria-pressed=true]::after { content:""; position:absolute; inset:auto 7px -1px; height:2px; border-radius:2px; background:currentColor; }
.reader-tools > nav > button:hover { color:var(--text); }
.reader-tools :deep(.tools-scroll),.tools-scroll { flex:1; min-width:0; min-height:0; padding:16px; overflow:auto; overscroll-behavior:contain; scrollbar-width:thin; }
.reader-tools :deep(.tools-heading),.tools-heading { display:flex; align-items:center; justify-content:space-between; gap:6px; margin-bottom:10px; }
.reader-tools :deep(h3) { font-size:.94rem; font-weight:650; }
.reader-tools :deep(h3 small) { margin-inline-start:4px; font-weight:450; font-variant-numeric:tabular-nums; }
.reader-tools :deep(.tools-empty) { display:flex; flex-direction:column; align-items:center; gap:8px; margin:clamp(25px,8vh,84px) auto; padding-inline:12px; max-width:260px; text-align:center; color:var(--muted); font-size:.87rem; }
.reader-tools :deep(.tools-empty strong) { color:var(--text); font-size:.95rem; }
.reader-tools :deep(.tools-help) { color:var(--muted); font-size:.85rem; margin-bottom:9px; }
.reader-tools :deep(.tools-link) { display:inline-flex; align-items:center; gap:4px; color:var(--muted); font-size:.85rem; }
.reader-tools :deep(.tools-link:hover) { color:var(--accent-ink); text-decoration:underline; }
.reader-tools :deep(.tools-quote) { padding-inline-start:10px; border-inline-start:2px solid var(--strong-border); color:var(--muted); overflow-wrap:anywhere; text-align:start; font-size:.88rem; overflow:auto; max-height:8.5em; }
.reader-tools :deep(.error-text) { font-size:.85rem; overflow-wrap:anywhere; margin-block:8px; }
.reader-tools :deep(.select-trigger) { min-height:34px; padding-block:5px; font-size:.89rem; border-radius:8px; }
.reader-tools :deep(textarea) { min-width:0; width:100%; resize:vertical; }
.tools-outline { display:flex; flex-direction:column; min-height:0; }
.tools-outline label { flex:none; display:flex; align-items:center; margin:15px; padding-left:10px; border-radius:8px; background:var(--soft); }
.tools-outline label:focus-within { box-shadow:0 0 0 1px var(--accent-ink); }
.tools-outline label svg { flex:none; color:var(--muted); }
.reader-tools .tools-outline label input[type=search] { flex:1; min-width:0; padding:5px 8px; min-height:34px; font-size:.89rem; background:transparent; border-color:transparent; }
.tools-outline .tools-heading { padding-inline:16px; margin-bottom:4px; }
.tools-outline .tools-scroll { padding:4px 8px 16px; }
.outline-tree { margin:0; padding:0; list-style:none; }
.outline-branch { position:relative; display:flex; gap:1px; align-items:flex-start; min-width:0; margin-inline-start:calc(var(--chapter-depth)*14px); }
.outline-branch.nested::before { content:""; position:absolute; inset-block:0; inset-inline-start:-6px; border-inline-start:1px solid var(--border); pointer-events:none; }
.outline-fold,.outline-spacer { flex:0 0 24px; height:30px; margin-top:1px; }
.outline-fold { display:grid; place-items:center; border-radius:5px; color:var(--muted); }
.outline-target { width:100%; min-width:0; display:block; margin-bottom:2px; padding:6px 8px; border-radius:6px; text-align:start; overflow-wrap:anywhere; }
.outline-target:hover,.outline-fold:hover { background:var(--hover); }
.tools-outline button[aria-current=location] { font-weight:600; color:var(--accent-ink); background:var(--accent-wash); }
.tools-outline button.major { font-weight:650; }
.tools-outline button span { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:3; overflow:hidden; }
.tools-outline mark { background:#fbe89c; color:#503807; }
@media(prefers-reduced-motion:no-preference){
  .reader-tools > nav > button[aria-pressed=true]::after{animation:tool-tab-in 140ms ease-out}
  .reader-tools > nav > button,.outline-target,.outline-fold{transition:color 120ms ease,background-color 120ms ease}
  @keyframes tool-tab-in{from{opacity:0;transform:scaleX(.5)}}
}
</style>
