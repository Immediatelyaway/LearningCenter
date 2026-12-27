<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowUpRight, BookOpen, Captions, Download, Eye, EyeOff, Headphones, LayoutGrid, List, Pause, Plus, Search, Star, TextQuote, Volume2 } from 'lucide-vue-next'
import { TabsRoot, TabsList, TabsTrigger, TabsContent } from 'reka-ui'
import { api, errorText, query } from '../../api/http'
import { dateTime, timestamp } from '../../app/format'
import EmptyState from '../../components/EmptyState.vue'
import Pager from '../../components/Pager.vue'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import FavoriteSentenceButton from './FavoriteSentenceButton.vue'
import ExportDialog from './export/ExportDialog.vue'
import { canPlayExcerpt, useMediaExcerpt } from '../../components/useMediaExcerpt'
import { useNotices } from '../../stores/notices'
import { useSession } from '../../stores/session'
import type { Page, Word } from '../../types/model'
import WordInfo from '../vocabulary/WordInfo.vue'
import WordStar from '../vocabulary/WordStar.vue'
import CorpusWordLink from '../vocabulary/CorpusWordLink.vue'
import { removeWordFavorite } from '../vocabulary/wordFavorites'
import { pronunciationBusy, speak } from '../vocabulary/speech'
import ContextCover from '../../components/ContextCover.vue'
import { wordNote } from '../vocabulary/wordNote'
import { useSentenceFavorites, type FavoriteLine } from './sentenceFavorites'

const notices = useNotices()
const session = useSession()
const favorites = useSentenceFavorites()
const route = useRoute()
const router = useRouter()
const tab = computed(() => route.query.tab==='words' ? 'words' : 'lines')
const viewOptions = [
  { value:'list', label:'列表', icon:List },
  { value:'compact', label:'精简', icon:TextQuote },
  { value:'cards', label:'卡片', icon:LayoutGrid },
  { value:'review', label:'复习', icon:Eye },
] as const
type FavoriteView = (typeof viewOptions)[number]['value']
type FavoriteTab = 'lines' | 'words'

const viewStorageKey = session.user ? 'workspace-favorite-views:'+session.user.id : ''
const views = ref(readViews())
const view = computed(() => views.value[tab.value])
const compact = computed(() => view.value==='compact')
const review = computed(() => view.value==='review')
const showMetadata = computed(() => view.value==='list' || view.value==='cards')
const revealed = ref(new Set<string>())

function readViews(): Record<FavoriteTab, FavoriteView> {
  const defaults: Record<FavoriteTab, FavoriteView> = { lines:'list', words:'list' }
  if (!viewStorageKey) return defaults
  try {
    const saved = JSON.parse(localStorage.getItem(viewStorageKey) ?? 'null')
    for (const type of ['lines','words'] as const) {
      const match = viewOptions.find(option=>option.value===saved?.[type])
      if (match) defaults[type]=match.value
    }
  } catch {
    // The views remain usable when browser storage is unavailable.
  }
  return defaults
}

function setView(next: FavoriteView) {
  if (next===view.value) return
  views.value[tab.value]=next
  revealed.value.clear()
  if (!viewStorageKey) return
  try {
    localStorage.setItem(viewStorageKey,JSON.stringify(views.value))
  } catch {
    // Keep the chosen view for this page.
  }
}

function toggleAnswer(id: string) {
  if (revealed.value.has(id)) revealed.value.delete(id)
  else revealed.value.add(id)
}

const routeSearch = () => typeof route.query.q==='string' ? route.query.q.slice(0,200) : ''
const search = ref(routeSearch())
const term = ref(search.value.trim())
const page = ref(1)
const size = 20
const lines = ref<Page<FavoriteLine[]>>()
const words = ref<Page<Word>>()
const wordRows = computed(() => (words.value?.items ?? []).map(item=>{
  const sense = item.entry?.senses[0]
  return { item, definition:sense?.definitionNative || sense?.definitionLearning || wordNote(item) }
}))
const loading = ref(false)
const error = ref('')
const changingLine = ref('')
const cancelledLines = ref(new Set<string>())
const removal = ref<FavoriteLine>()
const removeOpen = computed({ get:() => !!removal.value, set:open => { if (!open) removal.value = undefined } })
const lineDetails = ref<FavoriteLine>()
const lineOpen = computed({ get:() => !!lineDetails.value, set:open => { if (!open) lineDetails.value = undefined } })
const word = ref<Word>()
const changingWord = ref('')
const manualOpen = ref(false)
const exportOpen = ref(false)
const manualTerm = ref('')
const manualNote = ref('')
const draftNote = ref('')
const draftMastery = ref('')
const savingWord = ref(false)
const masteryLabels = { UNLEARNED:'未学', LEARNING:'学习中', MASTERED:'已掌握' }
const cancelledWords = ref(new Set<string>())
const wordOpen = computed({ get:() => !!word.value, set:open => { if (!open) word.value = undefined } })
const pageResult = computed(() => tab.value==='lines' ? lines.value : words.value)
const { audio, preview, audioLoading, readyToPlay, stopAudio, playExcerpt, prepareAudio, startAudio, limitAudio,
  audioError, followPlayback, clearCutoff } = useMediaExcerpt(notices.failed)
let pending: AbortController | undefined
let timer: ReturnType<typeof setTimeout> | undefined
let loadRevision = 0
let active = true

function changeTab(value: string | number) {
  if (value==='lines' || value==='words') void router.replace({ query:{ ...route.query, tab:value==='words' ? value : undefined } })
}

async function load() {
  pending?.abort()
  const request = pending = new AbortController()
  const section = tab.value
  loadRevision++
  cancelledLines.value.clear()
  cancelledWords.value.clear()
  revealed.value.clear()
  loading.value = true
  error.value = ''
  stopAudio()
  try {
    const suffix = query({ q:term.value, page:page.value, size })
    if (section==='lines') {
      const result = await api<Page<FavoriteLine[]>>('/favorite-lines/groups' + suffix, { signal:request.signal })
      if (!request.signal.aborted) {
        if (!result.items.length && page.value>1) page.value=Math.max(1,Math.ceil(result.total/size))
        else lines.value = result
      }
    } else {
      const result = await api<Page<Word>>('/wordbook' + suffix, { signal:request.signal })
      if (!request.signal.aborted) {
        if (!result.items.length && page.value>1) page.value=Math.max(1,Math.ceil(result.total/size))
        else words.value = result
      }
    }
  } catch (failure) {
    if (!request.signal.aborted) error.value = errorText(failure)
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
}

watch(()=>route.query.q, () => { search.value = routeSearch() })
watch(search, value => {
  clearTimeout(timer)
  timer = setTimeout(() => { term.value = value.trim(); page.value = 1 }, 240)
})
watch(tab, () => { page.value = 1; word.value=undefined; lineDetails.value=undefined; removal.value=undefined })
watch([tab, term, page], load, { immediate:true })
onBeforeUnmount(() => { active=false; clearTimeout(timer); pending?.abort() })

function sourceLabel(line: FavoriteLine) {
  const { videoTitle,startMs }=line.snapshot
  if (!videoTitle) return ''
  return [line.videoAvailable ? '' : '视频不可用',videoTitle,startMs==null ? '' : timestamp(startMs)].filter(Boolean).join(' · ')
}

function videoLocation(line: FavoriteLine) {
  const { videoId,startMs,trackId }=line.snapshot
  return { path:'/study/'+videoId,query:{ at:startMs,track:trackId,back:route.fullPath } }
}

function play(line: FavoriteLine, endMs = line.snapshot.endMs) {
  const source = line.snapshot
  if (canPlayExcerpt(line) && source.videoId && source.startMs != null && endMs != null) {
    void playExcerpt({ key:line.id, videoId:source.videoId, startMs:source.startMs, endMs })
  }
}

function pronounce(item: Word) {
  const preference = String(session.preferences.preferences.pronunciation || 'US')
  void speak(item.lemma, item.language, preference==='UK' ? item.entry?.audioUk : item.entry?.audioUs, preference)
    .catch(notices.failed)
}

async function setLineFavorite(line: FavoriteLine, saved: boolean) {
  if (changingLine.value) return
  const revision = loadRevision
  changingLine.value = line.id
  try {
    if (saved) await favorites.restore(line)
    else await favorites.remove(line)
    if (active && revision===loadRevision) {
      if (saved) cancelledLines.value.delete(line.id)
      else cancelledLines.value.add(line.id)
      removal.value = undefined
    } else if (active && tab.value==='lines') void load()
    notices.show(saved ? '已恢复收藏台词' : '已取消收藏台词，可再次收藏')
  } catch (failure) { notices.failed(failure) }
  finally { changingLine.value = '' }
}

function toggleLine(line: FavoriteLine) {
  if (cancelledLines.value.has(line.id)) void setLineFavorite(line,true)
  else removal.value=line
}

function openWord(item: Word) {
  word.value = item
  draftNote.value = wordNote(item)
  draftMastery.value = item.masteryStatus
}

async function addWord() {
  if (savingWord.value || !manualTerm.value) return
  savingWord.value = true
  try {
    await api('/wordbook', { method:'POST', body:{ lemma:manualTerm.value, language:'en', customDefinition:manualNote.value } })
    manualOpen.value = false
    if (search.value) search.value = ''
    else if (page.value !== 1) page.value = 1
    else void load()
    notices.show('已收藏单词')
  } catch (failure) { notices.failed(failure) }
  finally { savingWord.value = false }
}

async function saveWord(item: Word) {
  if (savingWord.value || changingWord.value || cancelledWords.value.has(item.id)) return
  savingWord.value = true
  try {
    const updated = await api<Word>('/wordbook/'+item.id, { method:'PATCH', body:{
      ...(draftNote.value !== wordNote(item) ? { note:draftNote.value, customDefinition:'' } : {}),
      masteryStatus:draftMastery.value,
    } })
    if (words.value) words.value = { ...words.value, items:words.value.items.map(row=>row.id===updated.id ? updated : row) }
    if (word.value?.id===item.id) wordOpen.value = false
    notices.show('单词已更新')
  } catch (failure) { notices.failed(failure) }
  finally { savingWord.value = false }
}

async function toggleWord(item: Word) {
  if (changingWord.value || savingWord.value) return
  const revision = loadRevision
  const restore = cancelledWords.value.has(item.id)
  changingWord.value = item.id
  try {
    if (restore) await api('/wordbook', {method:'POST',body:{entryId:item.entryId,lemma:item.lemma,language:item.language}})
    else await removeWordFavorite(item.id)
    if (active && revision===loadRevision) {
      if (restore) cancelledWords.value.delete(item.id)
      else cancelledWords.value.add(item.id)
    } else if (active && tab.value==='words') void load()
    notices.show(restore ? '已恢复收藏单词' : '已取消收藏单词，可再次收藏')
  } catch (failure) { notices.failed(failure) }
  finally { changingWord.value = '' }
}
</script>

<template>
  <div class="page fill-table-page favorites-page">
    <div class="page-heading">
      <div><h1>收藏夹</h1><p>查看和导出收藏的单词、短语与台词。</p></div>
      <div class="heading-actions">
        <RouterLink class="ui-button" :to="{path:'/review',query:{add:tab==='lines'?'LINE':'WORD'}}"><BookOpen :size="16" /> 加入复习</RouterLink>
        <UiButton @click="exportOpen=true"><Download :size="16" /> 导出</UiButton>
        <UiButton v-if="tab==='words'" @click="manualTerm=''; manualNote=''; manualOpen=true"><Plus :size="16" /> 添加词条</UiButton>
      </div>
    </div>
    <TabsRoot :model-value="tab" class="fill-table-stack" @update:model-value="changeTab">
      <div class="favorite-toolbar">
        <TabsList class="favorite-tabs" aria-label="收藏类型">
          <TabsTrigger value="lines"><Captions :size="16" /> 台词</TabsTrigger>
          <TabsTrigger value="words"><BookOpen :size="16" /> 单词</TabsTrigger>
        </TabsList>
        <div class="search-bar"><Search :size="16" />
          <input v-model="search" aria-label="搜索收藏" placeholder="搜索收藏…" maxlength="200" />
        </div>
        <div class="segmented favorite-views" role="group" aria-label="收藏视图">
          <UiButton v-for="option in viewOptions" :key="option.value" size="small" variant="icon"
            :aria-label="option.label+'视图'" :title="option.label+'视图'" :aria-pressed="view===option.value" @click="setView(option.value)">
            <component :is="option.icon" :size="16" aria-hidden="true" />
            <span aria-hidden="true" class="favorite-view-label">{{ option.label }}</span>
          </UiButton>
        </div>
      </div>
      <p v-if="loading" role="status" class="favorite-status muted">正在载入收藏…</p>
      <p v-else-if="error" role="alert" class="favorite-status error-text">{{ error }} <button class="bare-link" @click="load">重试</button></p>
      <template v-else>
        <TabsContent value="lines" class="favorite-panel fill-table-region" role="tabpanel" aria-label="台词结果">
          <EmptyState v-if="!lines?.items.length" :icon="Captions" :title="term ? '没有匹配的台词' : '还没有收藏台词'"
            :message="term ? '' : '可在视频的字幕或文字稿中点击星标。'" />
          <ul v-else class="favorite-results favorite-lines" :data-view="view" aria-label="收藏的台词">
            <li v-for="group in lines.items" :key="group[0].id" class="favorite-result">
              <ContextCover v-if="view==='list' || (view==='cards' && group[0].coverUrl)" :url="group[0].coverUrl" :audio="group[0].mediaKind==='AUDIO'" />
              <div class="favorite-copy">
                <div v-for="line in group" :key="line.id" class="favorite-group-line">
                  <div class="favorite-line-copy">
                    <button type="button" class="favorite-line-text" @click="lineDetails=line">
                      <strong v-if="line.snapshot.learningText" :lang="line.snapshot.language">{{ line.snapshot.learningText }}</strong>
                      <span v-if="line.snapshot.nativeText && (!compact || !line.snapshot.learningText)"
                        v-show="!review || !line.snapshot.learningText || revealed.has(line.id)"
                        :id="'favorite-translation-'+line.id" :class="{muted:line.snapshot.learningText}">{{ line.snapshot.nativeText }}</span>
                    </button>
                    <UiButton v-if="review && line.snapshot.learningText && line.snapshot.nativeText" variant="ghost" size="small"
                      class="favorite-reveal" :aria-expanded="revealed.has(line.id)" :aria-controls="'favorite-translation-'+line.id"
                      @click="toggleAnswer(line.id)">
                      <component :is="revealed.has(line.id) ? EyeOff : Eye" :size="14" aria-hidden="true" />
                      {{ revealed.has(line.id) ? '隐藏译文' : '显示译文' }}
                    </UiButton>
                  </div>
                  <UiButton variant="icon" :class="{'favorite-star':!cancelledLines.has(line.id)}"
                    :title="cancelledLines.has(line.id) ? '重新收藏台词' : '取消收藏台词'" :aria-label="cancelledLines.has(line.id) ? '重新收藏台词' : '取消收藏台词'"
                    :aria-pressed="!cancelledLines.has(line.id)" :disabled="!!changingLine" @click="toggleLine(line)">
                    <Star :size="16" :fill="cancelledLines.has(line.id) ? 'none' : 'currentColor'" />
                  </UiButton>
                </div>
                <small v-if="showMetadata && sourceLabel(group[0])" class="muted">{{ sourceLabel(group[0]) }}</small>
              </div>
              <div class="favorite-actions">
                <UiButton v-if="canPlayExcerpt(group[0])" variant="icon" :title="!readyToPlay && preview?.key===group[0].id ? '停止原声' : '听原声'"
                  :aria-label="!readyToPlay && preview?.key===group[0].id ? '停止原声' : '听原声'" :aria-pressed="!readyToPlay && preview?.key===group[0].id"
                  :aria-busy="audioLoading===group[0].id" @click="play(group[0], Math.max(...group.map(line=>line.snapshot.endMs ?? 0)))">
                  <Pause v-if="!readyToPlay && preview?.key===group[0].id" :size="16" /><Headphones v-else :size="16" />
                </UiButton>
                <RouterLink v-if="group[0].videoAvailable && group[0].snapshot.videoId" class="ui-button icon" title="打开视频" aria-label="打开视频"
                  :to="videoLocation(group[0])">
                  <ArrowUpRight :size="17" />
                </RouterLink>
              </div>
            </li>
          </ul>
        </TabsContent>
        <TabsContent value="words" class="favorite-panel fill-table-region" role="tabpanel" aria-label="单词结果">
          <EmptyState v-if="!words?.items.length" :icon="BookOpen" :title="term ? '没有匹配的单词' : '还没有收藏单词'"
            :message="term ? '' : '可从词典、字幕或文字稿中收藏单词。'">
            <RouterLink v-if="!term" to="/dictionary" class="ui-button default">打开词典</RouterLink>
          </EmptyState>
          <ul v-else class="favorite-results favorite-words" :data-view="view" aria-label="收藏的单词">
            <li v-for="{item,definition} in wordRows" :key="item.id" class="favorite-result">
              <div class="favorite-copy">
                <button type="button" class="favorite-copy favorite-word" :aria-label="item.lemma" @click="openWord(item)">
                  <strong :lang="item.language">{{ item.lemma }}</strong>
                  <span v-if="!compact && definition" v-show="!review || revealed.has(item.id)"
                    :id="'favorite-definition-'+item.id" class="favorite-word-definition muted">{{ definition }}</span>
                  <small v-if="showMetadata" class="muted">{{ dateTime(item.createdAt) }}</small>
                </button>
                <UiButton v-if="review && definition" variant="ghost" size="small" class="favorite-reveal"
                  :aria-expanded="revealed.has(item.id)" :aria-controls="'favorite-definition-'+item.id" @click="toggleAnswer(item.id)">
                  <component :is="revealed.has(item.id) ? EyeOff : Eye" :size="14" aria-hidden="true" />
                  {{ revealed.has(item.id) ? '隐藏释义' : '显示释义' }}
                </UiButton>
              </div>
              <div class="favorite-actions">
                <UiButton v-if="!compact" variant="icon" :disabled="pronunciationBusy" title="朗读单词" :aria-label="'朗读 '+item.lemma" @click="pronounce(item)">
                  <Volume2 :size="16" />
                </UiButton>
                <WordStar :word="item.lemma" :active="!cancelledWords.has(item.id)" :busy="!!changingWord" @toggle="toggleWord(item)" />
              </div>
            </li>
          </ul>
        </TabsContent>
        <Pager v-if="pageResult" v-model="page" :total="pageResult.total" :size="size" />
      </template>
    </TabsRoot>
    <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
      @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @ratechange="followPlayback"
      @playing="followPlayback" @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />
    <UiDialog v-model="removeOpen" title="取消收藏台词" :busy="!!changingLine">
      <p>将这句台词从收藏夹移除？</p>
      <div class="dialog-footer"><UiButton :disabled="!!changingLine" @click="removeOpen=false">保留台词</UiButton>
        <UiButton variant="danger" :disabled="!!changingLine" @click="removal && setLineFavorite(removal,false)">取消收藏</UiButton></div>
    </UiDialog>
    <UiDialog v-model="lineOpen" title="台词详情">
      <template v-if="lineDetails">
        <div class="favorite-line-details"><ContextCover :url="lineDetails.coverUrl" :audio="lineDetails.mediaKind==='AUDIO'" />
          <div class="favorite-copy">
            <strong v-if="lineDetails.snapshot.learningText" :lang="lineDetails.snapshot.language">{{ lineDetails.snapshot.learningText }}</strong>
            <p v-if="lineDetails.snapshot.nativeText" :class="{muted:lineDetails.snapshot.learningText}">{{ lineDetails.snapshot.nativeText }}</p>
            <small v-if="sourceLabel(lineDetails)" class="muted">{{ sourceLabel(lineDetails) }}</small>
          </div>
        </div>
        <div v-if="canPlayExcerpt(lineDetails) || lineDetails.videoAvailable" class="dialog-footer">
          <UiButton v-if="canPlayExcerpt(lineDetails)" :disabled="audioLoading===lineDetails.id" @click="play(lineDetails)">
            <Pause v-if="!readyToPlay && preview?.key===lineDetails.id" :size="16" /><Headphones v-else :size="16" />{{ !readyToPlay && preview?.key===lineDetails.id ? '停止原声' : '听原声' }}
          </UiButton>
          <RouterLink v-if="lineDetails.videoAvailable && lineDetails.snapshot.videoId" class="ui-button default" :to="videoLocation(lineDetails)">打开视频 <ArrowUpRight :size="16" /></RouterLink>
        </div>
      </template>
    </UiDialog>
    <UiDialog v-model="manualOpen" title="添加个人词条" :busy="savingWord">
      <form class="form-stack" @submit.prevent="addWord">
        <label>单词或短语<input v-model.trim="manualTerm" required maxlength="160" /></label>
        <label>备注<textarea v-model.trim="manualNote" rows="3" maxlength="12000" /></label>
        <div class="dialog-footer"><UiButton type="submit" variant="primary" :disabled="savingWord">收藏单词</UiButton></div>
      </form>
    </UiDialog>
    <ExportDialog v-model="exportOpen" :tab="tab" :search="search.trim()" />
    <UiDialog v-model="wordOpen" title="收藏单词" stable wide :busy="savingWord || !!changingWord">
      <template v-if="word">
        <WordInfo v-if="word.entry" :entry="word.entry" :favorite="!cancelledWords.has(word.id)" :favorite-disabled="!!changingWord" :pronouncing="pronunciationBusy"
          @favorite="toggleWord(word)" @pronounce="pronounce(word)" />
        <template v-else>
          <div class="section-heading"><h2 :lang="word.language">{{ word.lemma }}</h2><WordStar :active="!cancelledWords.has(word.id)" :busy="!!changingWord" @toggle="toggleWord(word)" /></div>
          <CorpusWordLink :term="word.lemma" />
        </template>
        <form class="form-stack" @submit.prevent="saveWord(word)">
          <label>备注<textarea v-model="draftNote" rows="3" maxlength="12000" :readonly="cancelledWords.has(word.id)" /></label>
          <label>掌握状态
            <UiSelect v-model="draftMastery" :disabled="cancelledWords.has(word.id)">
              <option v-for="(label,key) in masteryLabels" :key="key" :value="key">{{ label }}</option>
            </UiSelect>
          </label>
          <h3 v-if="word.contexts.length">视频语境</h3>
          <article v-for="context in word.contexts" :key="context.id" class="word-context">
            <ContextCover :url="context.coverUrl" :audio="context.mediaKind==='AUDIO'" />
            <div>
              <RouterLink v-if="context.videoId && context.videoTitle" class="bare-link" :to="{path:'/study/'+context.videoId,query:{at:context.startMs,track:context.trackId,back:route.fullPath}}">{{ context.videoTitle }} · {{ timestamp(context.startMs) }}</RouterLink>
              <small v-else>视频不可用 · {{ timestamp(context.startMs) }}</small>
              <p>{{ context.learningText }}</p>
              <p v-if="context.nativeText" class="muted">{{ context.nativeText }}</p>
              <FavoriteSentenceButton v-if="context.id && !cancelledWords.has(word.id)" :context-id="context.id" />
            </div>
          </article>
          <div class="dialog-footer">
            <UiButton v-if="!word.entry" :disabled="pronunciationBusy" @click="pronounce(word)"><Volume2 :size="16" /> 朗读</UiButton>
            <UiButton v-if="!cancelledWords.has(word.id)" type="submit" variant="primary" :disabled="savingWord || !!changingWord">保存</UiButton>
          </div>
        </form>
      </template>
    </UiDialog>
  </div>
</template>

<style scoped>
.favorites-page { overflow:hidden; }
.word-context { display:flex; gap:11px; align-items:flex-start; overflow-wrap:anywhere; }
.word-context p { white-space:pre-wrap; }
.favorite-group-line { display:flex; align-items:start; justify-content:space-between; gap:12px; }
.favorite-group-line + .favorite-group-line { margin-top:8px; }
.favorite-line-copy { flex:1; min-width:0; }
.favorite-line-text { min-width:0; max-width:100%; overflow-wrap:anywhere; display:grid; gap:2px; text-align:start; white-space:pre-wrap; }
.favorite-line-text:hover :is(strong,span) { color:var(--accent-ink); text-decoration:underline; }
.favorite-line-details { display:flex; align-items:flex-start; gap:12px; }
.favorite-toolbar { display:flex; align-items:center; flex-wrap:wrap; gap:10px; margin-bottom:14px; }
.favorite-tabs { display:flex; gap:4px; min-height:40px; padding:3px; background:var(--soft); border:1px solid var(--border); border-radius:8px; }
.favorite-tabs button { display:flex; align-items:center; gap:7px; padding:6px 12px; border-radius:5px; color:var(--muted); }
.favorite-tabs button[data-state="active"] { color:var(--accent-ink); background:var(--accent-wash); font-weight:650; }
.favorite-toolbar .search-bar { flex:1; min-width:155px; max-width:330px; min-height:40px; }
.favorite-views { margin-inline-start:auto; min-height:40px; }
.favorite-view-label { display:none; }
@media (min-width:1080px) {
  .favorite-views .ui-button { display:flex; align-items:center; gap:5px; width:auto; padding-inline:8px; }
  .favorite-view-label { display:inline; }
}
.favorite-views button[aria-pressed="true"] { color:var(--accent-ink); background:var(--accent-wash); }
.favorite-status { padding:14px 0; }
.favorite-panel { min-height:0; overflow:auto; overscroll-behavior:contain; }
.favorite-results { min-height:100%; border:1px solid var(--border); border-radius:10px; }
.favorite-result { display:flex; align-items:flex-start; justify-content:space-between; gap:10px; padding:13px 15px; }
.favorite-result + .favorite-result { border-top:1px solid var(--border); }
.favorite-lines[data-view='compact'] .favorite-result { padding-block:7px; }
.favorite-lines[data-view='compact'] .favorite-line-copy { align-self:center; }
.favorite-lines[data-view='compact'] .favorite-line-text strong { font-weight:550; }
.favorite-lines[data-view='compact'] .favorite-group-line + .favorite-group-line { margin-top:1px; }
.favorite-words[data-view='compact'] { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(145px,100%),1fr)); align-content:start; gap:8px; padding:8px; }
.favorite-words[data-view='compact'] .favorite-result { align-items:center; min-width:0; padding:5px 7px 5px 11px; border:1px solid var(--border); border-radius:7px; }
.favorite-results[data-view='cards'] { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(265px,100%),1fr)); align-content:start; gap:12px; border:0; }
.favorite-results[data-view='cards'] .favorite-result { display:grid; gap:11px; min-width:0; padding:14px; border:1px solid var(--border); border-radius:12px; background:var(--surface); }
.favorite-words[data-view='cards'] .favorite-result { grid-template-rows:1fr auto; }
.favorite-lines[data-view='cards'] .favorite-result { grid-template-rows:auto 1fr auto; }
.favorite-lines[data-view='cards'] .favorite-result:not(:has(.context-cover)) { grid-template-rows:1fr auto; }
.favorite-lines[data-view='cards'] .favorite-result > :deep(.context-cover) { width:100%; }
.favorite-results[data-view='cards'] .favorite-actions { justify-content:flex-end; align-self:end; }
.favorite-results[data-view='cards'] strong,.favorite-results[data-view='review'] strong { font-size:1.06rem; }
.favorite-results[data-view='review'] { display:grid; align-content:start; gap:10px; max-width:800px; min-height:0; margin-inline:auto; border:0; }
.favorite-results[data-view='review'] .favorite-result { background:var(--surface); border:1px solid var(--border); border-radius:10px; }
.favorite-reveal { width:fit-content; color:var(--accent-ink); margin-top:4px; }
.favorite-copy { flex:1; display:grid; gap:4px; text-align:left; min-width:0; overflow-wrap:anywhere; }
.favorite-copy :is(p,small,.favorite-word-definition) { white-space:pre-wrap; }
.favorite-word:hover strong { color:var(--accent-ink); text-decoration:underline; }
.favorite-actions { flex:none; display:flex; gap:3px; align-items:center; }
.favorite-star { color:#916312; }
[data-theme="dark"] .favorite-star { color:#f3c85f; }
@media (max-width:540px) {
  .favorite-toolbar .search-bar { order:1; flex-basis:100%; max-width:none; }
  .favorite-result { padding-inline:9px; gap:6px; }
  .favorite-result > :deep(.context-cover) { width:54px; }
  .favorite-group-line { gap:4px; }
}
</style>
