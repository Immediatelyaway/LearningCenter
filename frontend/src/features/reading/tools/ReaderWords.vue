<script setup lang="ts">
import GenerateWord from "../../vocabulary/GenerateWord.vue"
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { ArrowUpRight, BookOpen, LocateFixed, Search, Volume2, X } from 'lucide-vue-next'
import { api, errorText, query } from '../../../api/http'
import UiButton from '../../../components/UiButton.vue'
import UiSelect from '../../../components/UiSelect.vue'
import { useSession } from '../../../stores/session'
import { useNotices } from '../../../stores/notices'
import type { Entry, Page, Word } from '../../../types/model'
import { subtitleLanguages, subtitleLanguage } from '../../study/languages'
import WordInfo from '../../vocabulary/WordInfo.vue'
import WordStar from '../../vocabulary/WordStar.vue'
import { lookupWordFavorite, removeWordFavorite } from '../../vocabulary/wordFavorites'
import { pronunciationBusy, speak } from '../../vocabulary/speech'
import { documentFavorites, readingWordIndex, type ReadingTerm } from './readingWords'
import type { ReadingBlock, ReadingWord, Passage, Translation } from './types'

const props=defineProps<{
  active:boolean; words:ReadingWord[]; selection:Passage|null; blocks:ReadingBlock[]; translations:Translation[]
}>()
const emit=defineEmits<{ 'update:words':[ReadingWord[]]; jump:[number,string?] }>()
const session=useSession()
const notices=useNotices()
const controller=new AbortController()
const favorites=shallowRef<ReadingTerm[]>([])
const index=computed(()=>readingWordIndex(favorites.value))
const words=computed(()=>props.active ? documentFavorites(props.blocks,index.value) : [])
const loadingIndex=ref(false)
const indexError=ref('')
let refresh=0

async function reconcile(){
  if(!props.active)return
  const id=++refresh
  loadingIndex.value=true
  indexError.value=''
  try {
    const saved=await api<ReadingTerm[]>('/wordbook/reading-index',{signal:controller.signal})
    if(id===refresh)favorites.value=saved
  } catch(err) {
    if(id===refresh && !controller.signal.aborted)indexError.value=errorText(err)
  } finally { if(id===refresh)loadingIndex.value=false }
}
watch(()=>props.active,active=>{if(active)void reconcile()},{immediate:true})

type Lookup={word:string; language:string; pos:number; quote:string; entry?:Entry; savedId?:string}
const term=ref('')
const language=ref(subtitleLanguage(String(session.preferences.preferences.learningLanguage || 'en'),'en'))
const result=ref<Lookup>()
const definition=ref('')
const busy=ref(false)
const saving=ref(false)
const error=ref('')
const panel=ref<HTMLElement>()
const open=ref(false)
let anchor:DOMRect|undefined
let returnFocus:HTMLElement|undefined
let request=0
let lookupController:AbortController|undefined

function position(){
  const el=panel.value
  if(!el || !open.value)return
  const {innerWidth:w,innerHeight:h}=window
  const box=anchor ?? new DOMRect(w/2,h/3,0,0)
  const below=h-box.bottom-16, above=box.top-16
  const lower=below>=Math.min(400,above)
  const gap=lower?below:above
  el.style.maxHeight=Math.min(500,h-16,Math.max(220,gap))+'px'
  const left=box.left+box.width/2-el.offsetWidth/2
  const top=lower?box.bottom+8:box.top-8-el.offsetHeight
  el.style.left=Math.max(8,Math.min(left,w-el.offsetWidth-8))+'px'
  el.style.top=Math.max(8,Math.min(top,h-el.offsetHeight-8))+'px'
}

function clearResult(){
  ++request
  lookupController?.abort()
  result.value=undefined
  busy.value=false
  error.value=''
}
function dismiss(restoreFocus=false){
  if(!open.value)return false
  open.value=false
  clearResult()
  if(restoreFocus && returnFocus?.isConnected)returnFocus.focus({preventScroll:true})
  return true
}

function outside(event:PointerEvent){
  if(open.value && event.target instanceof Element && !panel.value?.contains(event.target) && !event.target.closest('.select-menu'))dismiss()
}
function scroll(event:Event){
  if(open.value && event.target instanceof Element && event.target.matches('.reading-stage,.reading-edit-area,.reader-tools .tools-scroll'))dismiss()
}
function escape(event:KeyboardEvent){
  if(!open.value || event.key!=='Escape' || event.isComposing || document.querySelector('.select-menu'))return
  event.preventDefault()
  event.stopPropagation()
  dismiss(true)
}
watch(panel,(element,_,cleanup)=>{
  if(!element)return
  position()
  const observer=new ResizeObserver(position)
  observer.observe(element)
  cleanup(()=>observer.disconnect())
},{flush:'post'})

async function lookup(raw:string,rect?:DOMRect,saved?:ReadingWord){
  // Preserve literal dictionary spellings such as C++ or .NET when opened
  // from a saved entry or typed into the search field.
  const word=saved || !rect ? raw.trim() : raw.trim().replace(/^[^\p{L}\p{N}.]+|[^\p{L}\p{N}\p{M}+#]+$/gu,'')
  if(!word || saving.value)return
  if(!open.value || rect){
    anchor=rect
    returnFocus=document.activeElement instanceof HTMLElement?document.activeElement:undefined
    open.value=true
    void nextTick(()=>{position();panel.value?.focus({preventScroll:true})})
  }
  if(saved)language.value=saved.language
  term.value=word
  clearResult()
  if(word.length>200){error.value='请选择不超过 200 个字符的单词或短语。';return}
  const lang=language.value
  const selection=props.selection
  const selected=selection && selection.text.trim()===raw.trim() ? selection : undefined
  const occurrence=saved ?? (selected ? {pos:selected.pos,quote:word} :
    documentFavorites(props.blocks,readingWordIndex([{id:'lookup',lemma:word,forms:[],language:lang,definition:''}]))[0])
  const current=request
  lookupController=new AbortController()
  const {signal}=lookupController
  busy.value=true
  try{
    const response=await api<Page<Entry>>('/dictionary/search'+query({q:word,language:lang,match:'EXACT',size:5}),{signal})
    if(current!==request)return
    const entry=response.items[0]
    const savedId=await lookupWordFavorite({entryId:entry?.id,lemma:entry?.lemma||word,language:lang})
    if(current!==request)return
    const detail=savedId && !entry ? await api<Word>('/wordbook/'+savedId,{signal}) : undefined
    if(current!==request)return
    definition.value=detail?.customDefinition || ''
    result.value={word,language:lang,pos:occurrence?.pos??0,quote:occurrence?.quote??'',entry,savedId}
  }catch(err){if(current===request)error.value=errorText(err)}
  finally{if(current===request)busy.value=false}
}

function lookupSaved(word:ReadingWord,event:MouseEvent){
  const rect=(event.currentTarget as HTMLElement).getBoundingClientRect()
  void lookup(word.lemma,rect,word)
}
async function toggle(){
  const item=result.value
  if(!item || saving.value || busy.value)return
  saving.value=true
  try{
    if(item.savedId){
      const id=item.savedId
      await removeWordFavorite(id)
      favorites.value=favorites.value.filter(w=>w.id!==id)
      if(props.words.some(w=>w.id===id))emit('update:words',props.words.filter(w=>w.id!==id))
      item.savedId=undefined
      notices.show('已取消收藏单词')
    }else{
      const paragraph=props.blocks.find(b=>b.pos===item.pos && !!item.quote)?.text
      const translation=paragraph && props.translations.find(t=>!t.selection && t.pos===item.pos && t.source===paragraph)?.text
      const context=paragraph ? {learningText:paragraph.slice(0,12000),nativeText:translation?.slice(0,12000) ?? ''} : undefined
      const saved=await api<Word>('/wordbook',{method:'POST',body:{
        entryId:item.entry?.id,lemma:item.word,language:item.language,customDefinition:definition.value.trim()||undefined,context,
      }})
      item.savedId=saved.id
      const entry=saved.entry || item.entry
      const info={id:saved.id,lemma:saved.lemma,language:saved.language,
        definition:saved.customDefinition || entry?.senses[0]?.definitionNative || entry?.senses[0]?.definitionLearning || ''}
      favorites.value=[{...info,forms:entry?.forms?.map(f=>f.form)??[]},...favorites.value.filter(w=>w.id!==saved.id)]
      if(item.quote)emit('update:words',[{...info,pos:item.pos,quote:item.quote},...props.words.filter(w=>w.id!==saved.id)])
      notices.show('已收藏单词')
    }
    if(props.active)void reconcile()
  }catch(err){notices.failed(err)}
  finally{saving.value=false}
}
function read(text:string,lang:string,entry?:Entry){
  const voice=String(session.preferences.preferences.pronunciation || 'US')
  void speak(text,lang,voice==='UK' ? entry?.audioUk : entry?.audioUs,voice,controller.signal).catch(notices.failed)
}
function pronounce(){
  const item=result.value
  if(item)read(item.entry?.lemma||item.word,item.language,item.entry)
}

onMounted(()=>{
  window.addEventListener('focus',reconcile)
  window.addEventListener('resize',position)
  window.addEventListener('pointerdown',outside,true)
  window.addEventListener('scroll',scroll,true)
  window.addEventListener('keydown',escape,true)
})
onUnmounted(()=>{
  ++refresh
  clearResult()
  controller.abort()
  window.removeEventListener('focus',reconcile)
  window.removeEventListener('resize',position)
  window.removeEventListener('pointerdown',outside,true)
  window.removeEventListener('scroll',scroll,true)
  window.removeEventListener('keydown',escape,true)
})
defineExpose({lookup,dismiss})
</script>

<template>
  <section class="tools-scroll reader-word-list">
    <header class="tools-heading">
      <h3>本文收藏 <small>{{ words.length }}</small></h3>
      <RouterLink target="_blank" rel="noopener" class="tools-link" to="/favorites?tab=words">全部收藏 <ArrowUpRight :size="13" /></RouterLink>
    </header>
    <p v-if="indexError" class="error-text" role="alert">{{ indexError }} <button class="tools-link" @click="reconcile">重试</button></p>
    <p v-else-if="loadingIndex && !words.length" role="status" class="tools-help">正在匹配本文收藏…</p>
    <div v-else-if="!words.length" class="tools-empty">
      <BookOpen :size="25" aria-hidden="true" /><strong>本文暂无收藏单词</strong>
      <p>点击正文单词后可用星标收藏。在其他地方收藏过的单词，出现在本文时也会显示。</p>
    </div>
    <ul>
      <li v-for="word in words" :key="word.id">
        <button type="button" class="term" :disabled="saving" @click="lookupSaved(word,$event)">
          <strong dir="auto">{{ word.lemma }}</strong><small v-if="word.definition">{{ word.definition }}</small>
        </button>
        <UiButton variant="icon" size="small" :aria-label="'朗读 '+word.lemma" title="发音" :disabled="pronunciationBusy"
          @click="read(word.lemma,word.language)"><Volume2 :size="15" /></UiButton>
        <UiButton variant="icon" size="small" title="定位到原文" :aria-label="'定位到 '+word.lemma"
          @click="emit('jump',word.pos,word.quote)"><LocateFixed :size="15"/></UiButton>
      </li>
    </ul>
    <Teleport to="body">
      <section v-if="open" ref="panel" role="region" aria-label="单词详情" class="word-popover reader-word-popover" tabindex="-1"
        @keydown.left.right.home.end.page-up.page-down.stop>
        <form @submit.prevent="lookup(term)">
          <UiSelect v-model="language" aria-label="查词语言" :disabled="saving" @change="term.trim() && lookup(term)">
            <option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option>
          </UiSelect>
          <input v-model="term" type="search" placeholder="查单词或短语" aria-label="查询词典" maxlength="200"
            :disabled="saving" @input="clearResult" />
          <UiButton type="submit" variant="icon" aria-label="查词" title="查词" :disabled="busy || saving || !term.trim()">
            <Search :size="17"/>
          </UiButton>
          <UiButton variant="icon" title="关闭查词" aria-label="关闭查词" @click="dismiss(true)"><X :size="16"/></UiButton>
        </form>
        <p v-if="busy" role="status" class="muted">正在查词…</p>
        <p v-else-if="error" role="alert" class="error-text">{{ error }}</p>
        <div v-else-if="result" class="word-detail">
          <WordInfo v-if="result.entry" :entry="result.entry" :favorite="!!result.savedId" :favorite-disabled="saving"
            :pronouncing="pronunciationBusy" @favorite="toggle" @pronounce="pronounce" />
          <template v-else>
            <header>
              <h3 dir="auto">{{ result.word }}</h3>
              <UiButton variant="icon" :disabled="pronunciationBusy" aria-label="发音" title="发音" @click="pronounce"><Volume2 :size="17" /></UiButton>
              <WordStar :active="!!result.savedId" :busy="saving" @toggle="toggle" />
            </header>
            <GenerateWord :word="result.word" :language="result.language" @saved="result.entry=$event; nextTick(position)" />
            <p v-if="result.savedId && definition">{{ definition }}</p>
            <template v-else>
              <p class="muted">词库暂未收录。{{ result.savedId ? '已保存到收藏夹。' : '仍可点击星标收藏。' }}</p>
              <textarea v-if="!result.savedId" v-model="definition" rows="2" maxlength="12000" aria-label="自定义释义" placeholder="添加释义（可选）" :disabled="saving" />
            </template>
          </template>
        </div>
      </section>
    </Teleport>
  </section>
</template>

<style scoped>
.reader-word-popover{position:fixed;z-index:38;width:min(390px,calc(100vw - 16px));padding:12px;overflow:hidden;grid-template-rows:auto minmax(0,1fr);font-size:.92rem;line-height:1.55;color:var(--text)}
.reader-word-popover:focus{outline:none}
form{display:grid;grid-template-columns:minmax(70px,31%) minmax(0,1fr) auto auto;align-items:center;gap:4px}
form :deep(.select-trigger),form input[type=search]{min-width:0;padding-inline:7px;min-height:33px;font-size:.88rem}
.word-detail{overflow:auto;overscroll-behavior:contain;scrollbar-width:thin;overflow-wrap:anywhere;padding:2px 4px}
.word-detail header{display:flex;align-items:center}
.word-detail h3{flex:1}
.word-detail textarea{width:100%;margin-top:5px}
.word-detail :deep(.section-heading),.word-detail :deep(.word-sense){gap:5px}
.word-detail :deep(.heading-actions){gap:0}
.word-detail :deep(.word-sense small){max-width:30%}
li{display:flex;gap:2px;align-items:center;padding:9px 0;content-visibility:auto;contain-intrinsic-size:auto 56px}
li+li{border-top:1px solid var(--border)}
.term{min-width:0;flex:1;text-align:start;overflow-wrap:anywhere}
.term:hover strong{text-decoration:underline}
.term small{display:block;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
</style>
