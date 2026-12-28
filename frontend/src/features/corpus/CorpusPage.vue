<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowUpRight, Bookmark, BookOpenText, Headphones, Pause, Search, X } from 'lucide-vue-next'
import { api } from '../../api/http'
import { timestamp } from '../../app/format'
import EmptyState from '../../components/EmptyState.vue'
import Pager from '../../components/Pager.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiButton from '../../components/UiButton.vue'
import { useMediaExcerpt } from '../../components/useMediaExcerpt'
import FavoriteSentenceButton from '../favorites/FavoriteSentenceButton.vue'
import { useLibrary } from '../../stores/library'
import { useNotices } from '../../stores/notices'

type Mode = 'WORD' | 'LEMMA' | 'PHRASE'
interface Match { start: number; end: number; wordStartMs: number | null; wordEndMs: number | null }
interface CorpusContext {
  videoId: string; title: string; folderPath: string; trackId: string; trackRevision: number;
  segmentId: string; resourceId: string; segmentRevision: number; learningLanguage: string;
  startMs: number; endMs: number; learningText: string; nativeText: string; matches: Match[]; playable: boolean
}
interface Result {
  items: CorpusContext[]; total: number; occurrences: number; videoCount: number; coveredVideos: number;
  page: number; size: number; mode: Mode; lemmas: string[]
}

const modes = [
  { value: '', title: '自动匹配' },
  { value: 'WORD', title: '精确词形' },
  { value: 'LEMMA', title: '含已知词形' },
  { value: 'PHRASE', title: '连续短语' },
]
const route = useRoute()
const router = useRouter()
const library = useLibrary()
const notices = useNotices()
const term = ref('')
const mode = ref('')
const folderId = ref('')
const tagId = ref('')
const result = ref<Result>()
const loading = ref(false)
const failed = ref(false)
const saved = ref(new Set<string>())
const saving = ref(new Set<string>())
const pageSize = 20
const videoFilter = computed(() => field(route.query.video))
const folders = computed(() => {
  const byId = new Map(library.tree.items.map(folder => [folder.id, folder]))
  return library.tree.items.filter(folder => folder.id !== library.tree.rootId).map(folder => {
    const path = [folder.name]
    let parent = folder.parentId
    for (let depth = 0; parent && parent !== library.tree.rootId && depth < 35; depth++) {
      const item = byId.get(parent)
      if (!item) break
      path.unshift(item.name)
      parent = item.parentId
    }
    return { id: folder.id, label: path.join(' / ') }
  })
})
let request: AbortController | undefined

function field(value: unknown) { return typeof value === 'string' ? value : '' }
function key(item: CorpusContext) { return item.trackId + ':' + item.resourceId + ':' + item.segmentRevision }
function sourceTime(item: CorpusContext) { return item.matches[0]?.wordStartMs ?? item.startMs }
function studyLink(item: CorpusContext) {
  const back = router.resolve({ path: route.path, query: route.query, hash: '#corpus-cue-' + item.resourceId }).fullPath
  return { path: '/study/' + item.videoId, query: { at: sourceTime(item), track: item.trackId, back } }
}
function update(page = 1, video = videoFilter.value) {
  const q = term.value.trim()
  const query = {
    q: q || undefined, mode: mode.value || undefined, folder: folderId.value || undefined,
    tag: tagId.value || undefined, video: video || undefined, page: page > 1 ? String(page) : undefined,
  }
  const destination = { path: '/corpus', query }
  if (router.resolve(destination).fullPath === route.fullPath) void search()
  else void router.push(destination)
}

async function search() {
  request?.abort()
  stopAudio()
  result.value = undefined
  failed.value = false
  const q = field(route.query.q).trim()
  loading.value = !!q
  if (!q) return
  const params = route.query
  const current = new AbortController()
  request = current
  try {
    const response = await api<Result>('/corpus/search', {
      method: 'POST',
      signal: current.signal,
      body: {
        q, mode: field(params.mode) || undefined,
        folderId: field(params.folder) || undefined,
        tagIds: field(params.tag) ? [field(params.tag)] : undefined,
        videoId: field(params.video) || undefined,
        page: Number(field(params.page)) || 1, size: pageSize,
      },
    })
    if (current.signal.aborted) return
    result.value = response
    if (/^#corpus-cue-\d+$/.test(route.hash)) {
      await nextTick()
      if (!current.signal.aborted) document.getElementById(route.hash.slice(1))?.scrollIntoView({ block: 'nearest' })
    }
  } catch (error) {
    if (current.signal.aborted) return
    failed.value = true
    notices.failed(error)
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}

function mark(text: string, matches: Match[]) {
  const pieces: { text: string; found: boolean }[] = []
  let cursor = 0
  for (const match of matches) {
    if (match.end <= cursor) continue
    if (match.start > cursor) pieces.push({ text: text.slice(cursor, match.start), found: false })
    pieces.push({ text: text.slice(Math.max(cursor, match.start), match.end), found: true })
    cursor = match.end
  }
  if (cursor < text.length) pieces.push({ text: text.slice(cursor), found: false })
  return pieces
}

async function favorite(item: CorpusContext) {
  const id = key(item)
  if (saving.value.has(id) || saved.value.has(id)) return
  saving.value.add(id)
  const matched = item.matches[0]
  const lemma = result.value?.mode === 'LEMMA' ? field(route.query.q) : item.learningText.slice(matched.start, matched.end)
  try {
    await api('/wordbook', { method: 'POST', body: {
      lemma, language: item.learningLanguage,
      context: { videoId: item.videoId, trackId: item.trackId, segmentId: item.segmentId, startMs: item.startMs },
    } })
    saved.value.add(id)
    notices.show('已收藏原句')
  } catch (error) { notices.failed(error) }
  finally { saving.value.delete(id) }
}

const { audio, preview, audioLoading, readyToPlay, stopAudio, playExcerpt, prepareAudio, startAudio, limitAudio,
  audioError, followPlayback, clearCutoff } = useMediaExcerpt(notices.failed)

function play(item: CorpusContext) {
  void playExcerpt({ key: key(item), videoId: item.videoId, startMs: sourceTime(item),
    endMs: item.matches[0]?.wordEndMs ?? item.endMs })
}

watch(() => route.fullPath, () => {
  term.value = field(route.query.q)
  mode.value = field(route.query.mode)
  folderId.value = field(route.query.folder)
  tagId.value = field(route.query.tag)
  void search()
}, { immediate: true })

onBeforeUnmount(() => request?.abort())
</script>

<template>
  <div class="page corpus-page">
    <div class="page-heading"><div><h1>个人语料</h1><p>在自己的视频里查找单词和短语，听原声，收藏原句。</p></div></div>
    <form class="corpus-search" role="search" @submit.prevent="update()">
      <div class="corpus-search-primary">
        <label class="search-bar"><Search :size="17"/><input v-model.trim="term" maxlength="200" type="search"
          aria-label="搜索个人语料" placeholder="输入英文单词或短语，例如 significant" required /></label>
        <UiButton type="submit" variant="primary"><Search :size="16" /> 搜索</UiButton>
      </div>
      <div class="corpus-filters">
        <UiSelect v-model="mode" aria-label="匹配方式" @change="term && update()">
          <option v-for="option in modes" :key="option.value" :value="option.value">{{ option.title }}</option>
        </UiSelect>
        <UiSelect v-model="folderId" aria-label="来源目录" @change="term && update()">
          <option value="">全部目录</option><option v-for="folder in folders" :key="folder.id" :value="folder.id">{{ folder.label }}</option>
        </UiSelect>
        <UiSelect v-model="tagId" aria-label="来源标签" @change="term && update()">
          <option value="">全部标签</option><option v-for="tag in library.tags" :key="tag.id" :value="tag.id">{{ tag.name }}</option>
        </UiSelect>
        <UiButton v-if="videoFilter" size="small" @click="update(1, '')"><X :size="14" /> 取消单视频筛选</UiButton>
      </div>
    </form>
    <p v-if="loading" class="muted corpus-status" role="status">正在检索英语字幕…</p>
    <EmptyState v-else-if="failed" :icon="Search" title="语料查询未完成"><UiButton @click="search">重试</UiButton></EmptyState>
    <template v-else-if="result">
      <div class="corpus-summary" aria-live="polite">
        <span><strong>{{ result.occurrences }}</strong> 次出现</span>
        <span><strong>{{ result.videoCount }}</strong> 个命中视频</span>
        <span><strong>{{ result.coveredVideos }}</strong> 个已纳入视频</span>
      </div>
      <p v-if="result.lemmas.length" class="muted corpus-forms">词形来源 {{ result.lemmas.join('、') }}</p>
      <EmptyState v-if="!result.items.length" :icon="BookOpenText" :title="result.coveredVideos ? '没找到匹配语境' : '此范围还没有英语字幕语料'"
        :message="result.coveredVideos ? '试试调整关键词或来源范围。' : '导入或生成英语字幕后，在工作台将轨道设为资料库索引。'" />
      <div v-else class="corpus-contexts" aria-label="语料命中">
        <article v-for="item in result.items" :id="'corpus-cue-' + item.resourceId" :key="key(item)" class="corpus-context">
          <header class="corpus-context-heading">
            <span class="corpus-title"><strong>{{ item.title }}</strong><small>{{ item.folderPath }}</small></span>
            <span class="time-button">{{ timestamp(sourceTime(item)) }}</span>
          </header>
          <p class="corpus-quote"><template v-for="(part,index) in mark(item.learningText,item.matches)" :key="index"><mark v-if="part.found">{{ part.text }}</mark><template v-else>{{ part.text }}</template></template></p>
          <p v-if="item.nativeText" class="muted corpus-translation">{{ item.nativeText }}</p>
          <div class="corpus-actions">
            <UiButton v-if="item.playable" size="small" :aria-pressed="!readyToPlay && preview?.key === key(item)" :aria-busy="audioLoading === key(item)" @click="play(item)">
              <Pause v-if="!readyToPlay && preview?.key === key(item)" :size="15" /><Headphones v-else :size="15" />
              {{ preview?.key === key(item) ? readyToPlay ? '点击播放原声' : '停止原声' : audioLoading === key(item) ? '加载原声…' : '听原声' }}
            </UiButton>
            <RouterLink target="_blank" rel="noopener" v-if="item.playable" class="ui-button small ghost"
              :to="studyLink(item)">
              打开视频 <ArrowUpRight :size="14" />
            </RouterLink>
            <UiButton size="small" variant="ghost" :disabled="saving.has(key(item)) || saved.has(key(item))" @click="favorite(item)">
              <Bookmark :size="15" /> {{ saved.has(key(item)) ? '已收藏' : '收藏原句' }}
            </UiButton>
            <FavoriteSentenceButton :segment-id="item.resourceId" :revision="item.segmentRevision" :video-id="item.videoId" />
            <UiButton v-if="!videoFilter" size="small" variant="ghost" @click="update(1, item.videoId)">仅此视频</UiButton>
          </div>
        </article>
      </div>
      <Pager :model-value="result.page" :total="result.total" :size="result.size" @update:model-value="update($event)" />
    </template>
    <EmptyState v-else :icon="BookOpenText" title="搜索个人视频语料" message="检索当前资料库索引轨道中的英语原文。" />
    <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
      @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @playing="followPlayback" @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />
  </div>
</template>

<style scoped>
.corpus-search { display: grid; gap: 10px; margin: 0 0 20px; }
.corpus-search-primary, .corpus-filters, .corpus-summary, .corpus-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.corpus-search-primary .search-bar { flex: 1; min-width: min(250px, 100%); }
.corpus-filters select { max-width: min(100%, 270px); }
.corpus-summary { column-gap: 22px; row-gap: 8px; color: var(--muted); margin: 0 0 14px; }
.corpus-summary strong { color: var(--text); }
.corpus-forms, .corpus-status { margin: 10px 0 16px; }
.corpus-contexts { border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
.corpus-context { padding: 15px 16px 13px; }
.corpus-context + .corpus-context { border-top: 1px solid var(--border); }
.corpus-context-heading { display: flex; gap: 12px; align-items: start; justify-content: space-between; }
.corpus-title { min-width: 0; display: grid; gap: 3px; }
.corpus-title strong, .corpus-title small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.corpus-title small { color: var(--muted); }
.corpus-quote { margin: 12px 0 4px; line-height: 1.6; overflow-wrap: anywhere; }
.corpus-quote mark { color: var(--accent-ink); background: var(--accent-wash); border-radius: 3px; }
.corpus-translation { margin: 0 0 8px; overflow-wrap: anywhere; }
.corpus-actions { margin-top: 9px; }
</style>
