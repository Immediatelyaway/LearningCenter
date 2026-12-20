<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Search, Star } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
import { timestamp } from '../../app/format'
import TableHead from '../../components/TableHead.vue'
import { sortTableRows } from '../../components/tableSorting'
import WordCategoryPicker from '../vocabulary/WordCategoryPicker.vue'
import WordStar from '../vocabulary/WordStar.vue'
import { wordTags, wordTagName } from '../vocabulary/wordTags'

type Usage = { lemma: string; occurrences: number; startMs: number; tagCodes: string[] }
type Tag = { code: string; name: string; groupName: string | null; kind: 'TOPIC' | 'LEVEL'; words: number }
type Distribution = {
  status: 'READY' | 'NO_READY_TRACK' | 'UNSUPPORTED_LANGUAGE'
  trackId: string | null
  language: string | null

  trackTitle: string | null
  totalTokens: number
  uniqueWords: number
  words: Usage[]
  tags: Tag[]
}

const props = defineProps<{
  videoId: string
  favorites: Record<string, ReadonlySet<string>>
  busy: boolean
}>()
const emit = defineEmits<{
  seek: [startMs: number, trackId: string]
  details: [word: string, startMs: number, trackId: string, language: string, event: MouseEvent]
  favorite: [word: string, startMs: number, trackId: string, language: string]
}>()
const distribution = ref<Distribution>()
const loading = ref(false)
const problem = ref('')
const search = ref('')
const favoritesOnly = ref(false)
const filters = ref<string[]>([])
const viewport = ref<HTMLElement>()
const columns=[{key:'word',label:'单词'},{key:'tags',label:'主题 / 级别'},{key:'start',label:'首次出现'}] as const
const widths=ref([108,120,92])
// Reserve the star column and share the remaining width, even after resizing.
const columnWidths=computed(()=>{
  const total=widths.value.reduce((sum,n)=>sum+n,0)
  return widths.value.map(n=>'calc('+(100*n/total)+'% - '+(42*n/total)+'px)')
})
const order=ref('')

let request: AbortController | undefined

const topics = computed(() => distribution.value?.tags.filter(tag => tag.kind === 'TOPIC').slice(0,8) ?? [])
const options = computed(() => distribution.value?.tags.map(tag => ({
  ...tag, groupName:tag.groupName || (tag.kind==='TOPIC' ? '主题' : '级别与词表'),
})) ?? [])
const tagsByCode = computed(() => new Map(distribution.value?.tags.map(tag => [tag.code, tag])))
const words = computed(() => {
  const needle = search.value.normalize('NFKC').trim().toLowerCase()
  const topics = filters.value.filter(code => tagsByCode.value.get(code)?.kind==='TOPIC')
  const levels = filters.value.filter(code => tagsByCode.value.get(code)?.kind==='LEVEL')
  return (distribution.value?.words ?? []).filter(word =>
    (!favoritesOnly.value || isFavorite(word)) &&
    word.lemma.toLowerCase().includes(needle) &&
    (!topics.length || topics.some(code => word.tagCodes.includes(code))) &&
    (!levels.length || levels.some(code => word.tagCodes.includes(code))),
  )
})
function toggleTopic(code: string) {
  filters.value = filters.value.includes(code) ? filters.value.filter(value => value!==code) : [...filters.value,code]
}
const tableRows = computed(() => words.value.map(word => {
  const tags = word.tagCodes.flatMap(code => {
    const tag = tagsByCode.value.get(code)
    return tag ? [tag] : []
  })
  const {highlights,other}=wordTags(tags,filters.value,2)
  return { ...word, visibleTags:[...highlights,...other.filter(tag=>tagsByCode.value.get(tag.code)?.kind==='LEVEL')].slice(0,2) }
}))

const sortedRows=computed(() => sortTableRows(tableRows.value,order.value,(word,key) => {
  if (key==='word') return word.lemma
  if (key==='start') return word.startMs
  return word.visibleTags.map(wordTagName).join(' ') || undefined
}))

async function load() {
  request?.abort()
  const pending = new AbortController()
  request = pending
  loading.value = true
  problem.value = ''
  try {
    const updated = await api<Distribution>('/videos/' + props.videoId + '/vocabulary-distribution', { signal: pending.signal })
    if (pending.signal.aborted) return
    distribution.value = updated
    filters.value = filters.value.filter(code => updated.tags.some(tag => tag.code===code))
  } catch (error) {
    if (!pending.signal.aborted) problem.value = errorText(error)
  } finally {
    if (!pending.signal.aborted) loading.value = false
  }
}

function locate(word: Usage) {
  if (distribution.value?.trackId) emit('seek', word.startMs, distribution.value.trackId)
}

function openDetails(word: Usage, event: MouseEvent) {
  const current = distribution.value
  if (current?.trackId && current.language) emit('details',word.lemma,word.startMs,current.trackId,current.language,event)
}
function favorite(word: Usage) {
  const current = distribution.value
  if (current?.trackId && current.language) emit('favorite',word.lemma,word.startMs,current.trackId,current.language)
}
function isFavorite(word: Usage) {
  return props.favorites[distribution.value?.language || 'en']?.has(word.lemma)
}

watch(() => props.videoId, () => {
  distribution.value = undefined
  search.value = ''
  favoritesOnly.value = false
  filters.value = []
  void load()
}, { immediate: true })
watch([search, filters, order, favoritesOnly], () => viewport.value?.scrollTo({ top: 0 }))
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="video-vocabulary" aria-label="视频词汇分布">
    <p v-if="loading && !distribution" aria-live="polite" class="muted">正在统计字幕词汇…</p>
    <p v-else-if="problem" role="status" class="error-text">{{ problem }}</p>
    <p v-else-if="distribution?.status === 'NO_READY_TRACK'" class="muted">生成或导入字幕后即可统计词汇。</p>
    <p v-else-if="distribution?.status === 'UNSUPPORTED_LANGUAGE'" class="muted">当前支持统计英语字幕。</p>
    <p v-else-if="distribution && !distribution.totalTokens" class="muted">这条字幕轨道没有可统计的英语词汇。</p>
    <template v-else-if="distribution">
      <div class="vocabulary-controls">
        <label class="search-bar">
          <Search :size="15" aria-hidden="true" />
          <input v-model="search" type="search" placeholder="搜索单词…" aria-label="搜索视频词汇" />
        </label>
        <button class="favorite-filter" title="只看已收藏" aria-label="只看已收藏" :aria-pressed="favoritesOnly" @click="favoritesOnly=!favoritesOnly">
          <Star :size="16" :fill="favoritesOnly?'currentColor':'none'" /><span>已收藏</span>
        </button>
        <WordCategoryPicker v-if="options.length" v-model="filters" :categories="options" label="筛选" />
      </div>
      <div v-if="topics.length" class="topic-options" aria-label="高频主题" role="group">
        <button v-for="topic in topics" :key="topic.code" type="button" :aria-pressed="filters.includes(topic.code)"
          @click="toggleTopic(topic.code)">{{ topic.name }}</button>
      </div>
      <div ref="viewport" class="vocabulary-table-scroll" role="region" aria-label="可滚动的视频词汇表" tabindex="0">
        <table class="workspace-table" aria-label="视频词汇表">
          <colgroup><col v-for="(width,index) in columnWidths" :key="index" :style="{width}" /><col style="width:42px" /></colgroup>
          <thead>
            <tr>
              <TableHead v-for="(column,index) in columns" :key="column.key" :label="column.label" :column="column.key"
                :order="order" :width="widths[index]" @sort="order=$event" @resize="widths[index]=$event" />
              <th scope="col"><span class="sr-only">收藏</span></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="word in sortedRows" :key="word.lemma">
              <th scope="row"><button type="button" class="word-name" lang="en" @click="openDetails(word,$event)">{{ word.lemma }}</button></th>
              <td :title="word.visibleTags.map(tag => tag.name).join('、') || undefined">
                <span v-if="word.visibleTags.length" class="word-tags">
                  <span v-for="tag in word.visibleTags" :key="tag.code">{{ wordTagName(tag) }}</span>
                </span>
                <span v-else class="muted">—</span>
              </td>
              <td><button type="button" class="time-button" :aria-label="`跳转到 ${word.lemma} 首次出现的字幕`" @click="locate(word)">{{ timestamp(word.startMs) }}</button></td>
              <td><WordStar :active="isFavorite(word)" :busy="busy" :word="word.lemma" @toggle="favorite(word)" /></td>
            </tr>
            <tr v-if="!tableRows.length"><td colspan="4" class="muted table-empty">没有符合筛选条件的单词。</td></tr>
          </tbody>
        </table>
      </div>

    </template>
  </section>
</template>

<style scoped>
.video-vocabulary { container-type:inline-size; box-sizing:border-box; display:flex; flex-direction:column; gap:9px; height:100%; min-width:0; padding:12px 14px 10px; overflow:auto; overscroll-behavior:contain; }
.vocabulary-controls { display:flex; align-items:center; gap:8px; }
.vocabulary-controls .search-bar { flex:1; min-width:0; gap:6px; padding-inline:8px; }
.vocabulary-controls .search-bar input { min-height:34px; font-size:.84rem; }
.topic-options { display:flex; flex-wrap:wrap; gap:5px; }
.topic-options button { padding:4px 8px; border-radius:6px; background:var(--soft); color:var(--muted); font-size:.77rem; }
.topic-options button:is(:hover,[aria-pressed="true"]) { background:var(--accent-wash); color:var(--accent-ink); }
.word-name { text-align:start; overflow-wrap:anywhere; }
.word-name:hover { color:var(--accent-ink); text-decoration:underline; }
.vocabulary-table-scroll { flex:1; min-height:68px; overflow-y:auto; overflow-x:hidden; scrollbar-gutter:stable; overscroll-behavior:contain; }
.favorite-filter { display:flex; align-items:center; gap:5px; flex:none; font-size:.82rem; padding:0 8px; min-height:36px; border-radius:8px; color:var(--muted); }
.favorite-filter:hover { background:var(--hover); }
.favorite-filter[aria-pressed=true] { color:var(--accent-ink); background:var(--accent-wash); }
.favorite-filter[aria-pressed=true] svg { color:#ac781c; }
@container (max-width:375px) {
  .favorite-filter span { display:none; }
  .vocabulary-controls { gap:4px; }
  .vocabulary-controls .search-bar { overflow:hidden; }
}
table { table-layout:fixed; border-collapse:separate; border-spacing:0; width:100%; font-size:.8rem; }
th,td { padding:6px 4px; text-align:start; overflow-wrap:anywhere; vertical-align:top; border-bottom:1px solid var(--border); }
thead th { position:sticky; top:0; z-index:1; padding-block:7px; background:var(--surface); color:var(--muted); font-size:.72rem; font-weight:600; white-space:nowrap; }
tbody th { font-weight:650; }
tbody td:last-child:not([colspan]) { padding-inline:4px; text-align:center; }
tbody td .time-button { max-width:100%; padding-inline:3px; white-space:normal; overflow-wrap:anywhere; }
@container (max-width:330px) {
  .workspace-table col:nth-child(3) { width:72px !important; }
  .workspace-table col:nth-child(-n+2) { width:calc(50% - 57px) !important; }
  .workspace-table :deep(.table-resize-grip) { display:none; }
  .workspace-table :deep(.table-sort) { gap:2px; }
  .workspace-table :deep(.shared-table-head) { padding-inline:3px; }
}
tbody tr:hover { background:var(--hover); }
.word-tags { display:flex; flex-wrap:wrap; gap:2px; font-size:.72rem; align-items:center; }
.word-tags > span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; max-width:100%; border-radius:3px; background:var(--soft); color:var(--muted); padding-inline:3px; }
.word-tags small { font-size:inherit; }
.time-button { min-width:0; margin:0; font-size:.74rem; }
.table-empty { padding-block:18px; }
</style>
