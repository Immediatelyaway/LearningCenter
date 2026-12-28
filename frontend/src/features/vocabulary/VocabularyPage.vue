<script setup lang="ts">
import GenerateWord from "./GenerateWord.vue"
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { BookOpen, Search, Volume2, X } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Category, Entry, Page } from '../../types/model'
import TableHead from '../../components/TableHead.vue'
import { tableWidth } from '../../components/tableSorting'
import EmptyState from '../../components/EmptyState.vue'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import UiSelect from '../../components/UiSelect.vue'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import WordInfo from './WordInfo.vue'
import WordCategoryPicker from './WordCategoryPicker.vue'
import WordStar from './WordStar.vue'
import { lookupWordFavorite, removeWordFavorite } from './wordFavorites'
import { wordTags, wordTagName } from './wordTags'
import { pronunciationBusy, speak } from './speech'
import { formatPartOfSpeech } from './partOfSpeech'

const session = useSession()
const notices=useNotices()
const route=useRoute()
const initialQuery=typeof route.query.q==='string' ? route.query.q.slice(0,200) : ''
const dictionaryTerm=ref(initialQuery)
const dictionaryQuery=ref(initialQuery.trim())
const dictionaryCategory=ref<string[]>(import.meta.env.MODE==='apple' && route.query.saved ? ['saved'] : [])
const match=ref('SMART')
const categories=ref<Category[]>([])
const page=ref(1)
const dictionaryColumns=['词条','释义','操作'] as const
const dictionaryWidths=ref([200,360,106])
const size=25
type SearchResults = Page<Entry> & { phraseImport?: 'IMPORTING'|'READY'|'FAILED' }
const entries=ref<SearchResults>({items:[],total:0})
const favorites=ref(new Set<string>())
const dictionaryError=ref('')
const savingFavorite=ref(false)
const busy=ref(true)
const showing=ref<Entry>()
const panel=ref(false)
const detailsTrigger=ref<HTMLElement>()
const searchInput=ref<HTMLInputElement>()
const resultsScroller=ref<HTMLElement>()
let dictionaryDebounce=0
let refreshImport=0
let request:AbortController|undefined
const popularCategories=computed(()=>['cet4','cet6','ielts','toefl'].flatMap(code=>{
  const item=categories.value.find(value=>value.code.toLowerCase()===code)
  return item ? [item] : []
}))
const phraseCategories=computed(()=>['PHRASE_ALL','PHRASE_DAILY','PHRASE_VERB','PHRASE_GENERAL','PHRASE_TERM'].flatMap(code=>{
  const item=categories.value.find(value=>value.code===code)
  return item ? [item] : []
}))
const phraseFilter=computed(()=>dictionaryCategory.value.length===1 ? dictionaryCategory.value[0] : '')
const browsingDictionary=computed(()=>!!(dictionaryQuery.value || dictionaryCategory.value.length))
const dictionaryResults=computed(()=>{
  const search=dictionaryQuery.value.normalize('NFKC').toLowerCase()
  return entries.value.items.map(entry=>({
    entry,
    sense:entry.senses.find(sense=>search && sense.definitionNative?.normalize('NFKC').toLowerCase().includes(search)) || entry.senses[0],
    highlights:wordTags(entry.categories,dictionaryCategory.value).highlights,
  }))
})
function chooseCategory(code: string) {
  dictionaryCategory.value=code ? [code] : []
}
async function load(refresh=false) {
  clearTimeout(refreshImport)
  request?.abort()
  const next=request=new AbortController()
  if (!refresh && page.value===1) resultsScroller.value?.scrollTo(0,0)
  busy.value=true
  dictionaryError.value=''
  try {
    if (!browsingDictionary.value) {
      entries.value={items:[],total:0}
      favorites.value=new Set()
    }
    else {
      const result = await api<SearchResults>('/dictionary/search'+query({q:dictionaryQuery.value,category:dictionaryCategory.value.join(','),match:match.value,language:'en',page:page.value,size}),{signal:next.signal})
      if (next.signal.aborted) return
      entries.value = appendPage(entries.value,result,page.value,item=>item.id)
      if (result.phraseImport==='IMPORTING') refreshImport=window.setTimeout(()=>void load(true),3000)
      const ids = result.items.map(entry => entry.id).join(',')
      const saved = ids ? await api<string[]>('/wordbook/favorites'+query({entryIds:ids}),{signal:next.signal}) : []
      if (!next.signal.aborted) favorites.value = new Set(page.value===1?saved:[...favorites.value,...saved])
    }
  } catch(error) {
    if (next.signal.aborted) return
    dictionaryError.value=errorText(error)
  }
  finally { if(!next.signal.aborted)busy.value=false }
}
function submitDictionarySearch(retry = false) {
  clearTimeout(dictionaryDebounce)
  const search=dictionaryTerm.value.trim()
  if (retry && dictionaryQuery.value===search && page.value===1 && dictionaryError.value) void load()
  dictionaryQuery.value=search
  if (retry) page.value=1
}
watch(dictionaryTerm,()=>{
  clearTimeout(dictionaryDebounce)
  dictionaryDebounce=window.setTimeout(submitDictionarySearch,260)
})
watch(()=>route.query.q,value=>{
  panel.value=false
  dictionaryTerm.value=typeof value==='string' ? value.slice(0,200) : ''
  if (dictionaryTerm.value) {
    dictionaryCategory.value=[]
    match.value='SMART'
  }
  submitDictionarySearch(true)
})
watch([dictionaryQuery,dictionaryCategory,match],()=>{page.value=1})
watch([dictionaryQuery,dictionaryCategory,match,page],()=>load(),{immediate:true})
onMounted(()=>{void api<Category[]>('/dictionary/categories').then(result=>{categories.value=result}).catch(notices.failed)})
onUnmounted(()=>{clearTimeout(dictionaryDebounce);clearTimeout(refreshImport);request?.abort()})
function open(entry:Entry, event:MouseEvent) {
  showing.value=entry
  detailsTrigger.value=event.currentTarget as HTMLElement
  panel.value=true
}
function pronounce(entry:Entry) {
  const preference=String(session.preferences.preferences.pronunciation||'US')
  const source=preference==='UK'?entry.audioUk:entry.audioUs
  void speak(entry.lemma,entry.language,source,preference).catch(notices.failed)
}
async function favorite(entry:Entry) {
  if (savingFavorite.value) return
  savingFavorite.value = true
  try {
    if (favorites.value.has(entry.id)) {
      const id = await lookupWordFavorite({ entryId:entry.id,lemma:entry.lemma,language:entry.language })
      if (id) await removeWordFavorite(id)
      favorites.value.delete(entry.id)
      notices.show('已取消收藏单词')
      return
    }
    await api('/wordbook',{method:'POST',body:{entryId:entry.id,lemma:entry.lemma,language:entry.language}})
    favorites.value.add(entry.id)
    notices.show('已收藏单词')
  } catch(error) { notices.failed(error) }
  finally { savingFavorite.value = false }
}
</script>
<template>
  <div class="page vocabulary-page">
    <div class="page-heading"><div><h1>词典</h1><p>查询公共词库的英文单词、短语和中文释义。</p></div></div>
    <form class="vocab-toolbar dictionary-toolbar" role="search" aria-label="公共词库搜索" @submit.prevent="submitDictionarySearch(true)">
      <div class="search-bar vocab-search">
        <Search :size="19" aria-hidden="true" />
        <input ref="searchInput" v-model="dictionaryTerm" aria-label="查找英文或中文释义" placeholder="查找英文或中文释义…" maxlength="200" autocomplete="off" spellcheck="false" />
        <UiButton v-if="dictionaryTerm" variant="icon" title="清空搜索" aria-label="清空搜索" @click="dictionaryTerm=''; submitDictionarySearch(); searchInput?.focus()"><X :size="16" /></UiButton>
      </div>
      <UiButton variant="primary" type="submit">搜索</UiButton>
      <div class="dictionary-controls">
        <UiSelect v-model="match" aria-label="词库匹配方式"><option value="SMART">智能匹配</option><option value="EXACT">精确英文</option><option value="MEANING">中文释义</option></UiSelect>
        <WordCategoryPicker v-model="dictionaryCategory" :categories="categories" label="词表筛选" />
      </div>
    </form>
    <div v-if="phraseCategories.length" class="phrase-shortcuts" role="group" aria-label="短语与搭配">
      <UiButton v-for="item in phraseCategories" :key="item.code" size="small"
        :variant="phraseFilter===item.code ? 'primary' : 'ghost'" :aria-pressed="phraseFilter===item.code"
        @click="chooseCategory(phraseFilter===item.code ? '' : item.code)">{{ item.name }}</UiButton>
      <UiButton v-if="phraseFilter.startsWith('PHRASE_')" variant="ghost" size="small" @click="chooseCategory('')"><X :size="13"/> 清除筛选</UiButton>
    </div>
    <p v-if="entries.phraseImport==='IMPORTING'" class="dictionary-count muted" role="status">正在导入英语短语，结果会自动刷新…</p>
    <p v-else-if="entries.phraseImport==='FAILED'" class="dictionary-count muted" role="status">部分短语未能导入，下次启动服务时会继续。</p>
    <p v-if="busy && !entries.items.length" class="loading-label muted" role="status">正在读取词汇…</p>
    <template v-else-if="dictionaryError">
      <EmptyState :icon="BookOpen" title="暂时无法查询" :message="dictionaryError"><UiButton @click="load()">重试</UiButton></EmptyState>
    </template>
    <template v-else-if="!browsingDictionary">
      <EmptyState :icon="BookOpen" title="查词或浏览词表" message="例如输入 went 查找 go，或输入中文释义查找英文表达。">
        <div v-if="popularCategories.length" class="tag-list dictionary-shortcuts">
          <UiButton v-for="item in popularCategories" :key="item.code" size="small" @click="chooseCategory(item.code)">{{ item.name }}</UiButton>
        </div>
      </EmptyState>
    </template>
    <template v-else-if="!entries.items.length && entries.phraseImport!=='IMPORTING'">
      <EmptyState :icon="Search" title="没有找到词条" :message="dictionaryCategory.length ? '尝试在全部词表中查询。' : '可以换一个词形或缩短释义关键词。'">
        <UiButton v-if="dictionaryCategory.length" @click="chooseCategory('')">搜索全部词表</UiButton>
        <GenerateWord v-else-if="match!=='MEANING' && /[a-z]/i.test(dictionaryQuery)" :word="dictionaryQuery" language="en" @saved="load()" />
      </EmptyState>
    </template>
    <template v-else-if="entries.items.length">
      <p class="dictionary-count muted" role="status">{{ entries.total.toLocaleString('zh-CN') }} 个词条</p>
      <div ref="resultsScroller" class="table-wrap vocab-results" tabindex="0" role="region" aria-label="词典结果表格" :aria-busy="busy">
        <table class="data-table workspace-table dictionary-results" aria-label="词库搜索结果" :style="tableWidth(dictionaryWidths)">
          <colgroup><col v-for="(width,index) in dictionaryWidths" :key="index" :style="{width:width+'px'}" /></colgroup>
          <thead><tr><TableHead v-for="(label,index) in dictionaryColumns" :key="label" :label="label" :width="dictionaryWidths[index]" @resize="dictionaryWidths[index]=$event" /></tr></thead>
          <tbody>
            <tr v-for="{entry,sense,highlights} in dictionaryResults" :key="entry.id">
              <td><button class="dictionary-word" @click="open(entry,$event)">
                <strong>{{ entry.lemma }}</strong>
                <small v-if="entry.phoneticUs || entry.phoneticUk || entry.phoneticUnspecified" class="muted">{{ entry.phoneticUs || entry.phoneticUk || entry.phoneticUnspecified }}</small>
              </button></td>
              <td><div class="dictionary-definition">
                <p><small v-if="formatPartOfSpeech(sense?.partOfSpeech)" :title="sense?.partOfSpeech" class="muted">{{ formatPartOfSpeech(sense?.partOfSpeech) }}</small> {{ sense?.definitionNative || sense?.definitionLearning || '暂无释义' }}</p>
                <div v-if="highlights.length" class="tag-list" role="group" aria-label="主要标签">
                  <span v-for="item in highlights" :key="item.code" class="tag" :title="item.description || item.name">{{ wordTagName(item) }}</span>
                </div>
              </div></td>
              <td><div class="dictionary-actions">
                <UiButton variant="icon" title="发音" :aria-label="'发音 '+entry.lemma" :disabled="pronunciationBusy" @click="pronounce(entry)"><Volume2 :size="16" /></UiButton>
                <WordStar :word="entry.lemma" :active="favorites.has(entry.id)" :busy="savingFavorite" @toggle="favorite(entry)" />
              </div></td>
            </tr>
          </tbody>
        </table>
        <MoreRows v-if="!dictionaryError && entries.phraseImport!=='IMPORTING'" :page="page" :size="size" :busy="busy" :total="entries.total" @next="page++"/>
      </div>
    </template>
    <UiDialog v-model="panel" stable title="词条详情" wide :return-focus="detailsTrigger" :fallback-focus="searchInput">
      <WordInfo v-if="showing" :entry="showing" :favorite="favorites.has(showing.id)" :favorite-disabled="savingFavorite"
        :pronouncing="pronunciationBusy" @favorite="favorite(showing)" @pronounce="pronounce(showing)" />
    </UiDialog>
  </div>
</template>

<style scoped>
.vocabulary-page { display:flex; flex-direction:column; height:100%; min-height:0; min-width:0; overflow:hidden; }
.vocabulary-page > :not(.vocab-results) { flex-shrink:0; }
.vocabulary-page > .empty-state { flex:1; min-height:0; overflow:auto; }
.vocab-results { flex:1 1 0; min-height:0; min-width:0; overscroll-behavior:contain; }
.vocab-toolbar { --filter-height:40px; display:flex; flex-wrap:wrap; align-items:center; gap:8px; margin-bottom:13px; }
.vocab-toolbar > :is(.search-bar,.ui-button,.select-trigger), .dictionary-controls > :deep(:is(.ui-button,.select-trigger)) { height:var(--filter-height); min-height:var(--filter-height); }
.vocab-search { flex:1 1 235px; max-width:325px; min-width:0; padding-inline:11px 4px; }
.vocab-search > svg { flex-shrink:0; }
.dictionary-toolbar .vocab-search { flex-basis:300px; max-width:620px; }
.dictionary-controls { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
.phrase-shortcuts { display:flex; align-items:center; flex-wrap:wrap; gap:4px; margin:0 0 12px; }
.phrase-shortcuts button { min-height:32px; padding-inline:10px; }
.dictionary-count { margin:0 0 8px; font-size:.84rem; font-variant-numeric:tabular-nums; }
.dictionary-results td { padding-block:8px; vertical-align:middle; white-space:normal; }
.dictionary-word { color:var(--text); display:grid; justify-items:start; gap:2px; min-width:0; padding:3px 0; text-align:left; }
.dictionary-word strong { overflow-wrap:anywhere; }
.dictionary-word:hover strong { color:var(--accent-ink); text-decoration:underline; }
.dictionary-word small { overflow-wrap:anywhere; }
.dictionary-definition { display:grid; gap:5px; min-width:0; }
.dictionary-definition p { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; margin:2px 0; line-height:1.5; overflow-wrap:anywhere; }
.dictionary-definition p small { margin-right:4px; }
.dictionary-definition .tag-list, .dictionary-shortcuts { flex-wrap:wrap; }
.dictionary-actions { display:flex; gap:2px; flex-wrap:wrap; }
.dictionary-results :is(td,th):last-child { position:sticky; right:0; }
.dictionary-results td:last-child { background:var(--surface); }
.dictionary-results thead tr th:last-child { z-index:3; }
@media (max-width:680px) {
  .vocabulary-page .page-heading { align-items:flex-start; flex-wrap:wrap; gap:9px; margin-bottom:14px; }
  .vocab-toolbar .vocab-search { flex-basis:52%; max-width:none; }
  .dictionary-controls { flex-basis:100%; }
  .dictionary-results { min-width:100% !important; }
  .dictionary-results col { width:30% !important; }
  .dictionary-results col:nth-child(2) { width:46% !important; }
  .dictionary-results col:last-child { width:24% !important; }
  .dictionary-results :is(th,td):is(:first-child,:last-child) { padding-inline:6px; }
  .dictionary-results :deep(.table-resize-grip) { display:none; }
  .dictionary-actions :deep(button) { width:29px; }
}
</style>
