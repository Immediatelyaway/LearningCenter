<script setup lang="ts">
import MediaGlyph from '../../components/MediaGlyph.vue'
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { BookOpen, Captions, ClipboardList, Film, Headphones, LoaderCircle, Plus, Star, X } from 'lucide-vue-next'
import { errorText } from '../../api/http'
import { dateTime } from '../../app/format'
import { desktopLocalMedia } from '../../app/localMedia'
import type { Page } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import TableHead from '../../components/TableHead.vue'
import { tableWidth } from '../../components/tableSorting'
import { useSession } from '../../stores/session'
import { practiceDefaults, preferredStudyLevels } from '../settings/preferenceOptions'
import Pager from '../../components/Pager.vue'
import LibraryVideoPicker from '../library/LibraryVideoPicker.vue'
import WordCategoryPicker from '../vocabulary/WordCategoryPicker.vue'
import PracticeRound from './PracticeRound.vue'
import { generateQuestions, isListeningMode, type PracticeMode } from './practiceQuestions'
import { loadPracticeCards, loadPracticeOptions, type PracticeOptions, type PracticeSource } from './practiceSources'
import { createRound, drawRound, getRound, listRounds, questionLabels, type JudgeMode, type RoundSettings, type RoundSummary, type SavedRound } from './practiceRounds'

const sourceOptions = [
  { id:'VIDEO_WORDS', name:'视频词汇', icon:Film },
  { id:'FAVORITE_WORDS', name:'收藏单词', icon:Star },
  { id:'FAVORITE_LINES', name:'收藏台词', icon:Captions },
  { id:'DICTIONARY', name:'公共词库', icon:BookOpen },
  { id:'VIDEO_LINES', name:'视频台词', icon:Headphones },
] as const
const modeOptions=Object.entries(questionLabels).map(([id,name])=>({id:id as PracticeMode,name}))
const defaultCounts=[5,10,20,30]
const route=useRoute()
const router=useRouter()
const session=useSession()
const options=shallowRef<PracticeOptions>()
const loadingOptions=ref(false)
const loadingCards=ref(false)
const opening=ref(false)
const optionsError=ref('')
const loadError=ref('')
const progress=ref<{completed:number;total:number}>()
const name=ref('英语自测')
const defaults=practiceDefaults(session.preferences.preferences)
const judge=ref<JudgeMode>(defaults.practiceJudgeMode)
const sources=ref<PracticeSource[]>(['VIDEO_WORDS'])
const modes=ref<PracticeMode[]>(['en-zh'])
const videoIds=ref<string[]>([])
const topicCodes=ref<string[]>([])
const levelCodes=ref(preferredStudyLevels(session.preferences.preferences))
const favoritesOnly=ref(false)
const count=ref<number|''>(defaults.practiceQuestionCount)
const custom=ref(false)
const counts=ref<Partial<Record<PracticeMode,number|''>>>({})
const round=shallowRef<SavedRound>()
const title=ref<HTMLElement>()
const history=computed(()=>route.query.view==='records' && !route.query.round)
const historyPage=ref(1)
const historyOrder=ref('')
const historyColumns=[{key:'title',label:'自测名称'},{key:'count',label:'题数'},{key:'judge',label:'判题方式'},{key:'created',label:'抽题时间'},{key:'status',label:'状态'}] as const
const historyWidths=ref([210,82,125,165,82,104])
const historyLoading=ref(false)
const historyError=ref('')
const historyRows=shallowRef<Page<RoundSummary>>({items:[],total:0})
let optionsRequest: AbortController|undefined
let cardsRequest: AbortController|undefined
let roundRequest: AbortController|undefined
let historyRequest: AbortController|undefined

watch(() => session.preferences.preferences, (current,previous) => {
  const before=preferredStudyLevels(previous)
  if (!round.value && !opening.value && before.length===levelCodes.value.length && before.every(code=>levelCodes.value.includes(code))) {
    levelCodes.value=preferredStudyLevels(current)
  }
})

const wordSources=computed(() => sources.value.some(source=>source==='VIDEO_WORDS' || source==='FAVORITE_WORDS' || source==='DICTIONARY'))
const videoScope=computed(() => sources.value.some(source=>source!=='DICTIONARY'))
const selectedModes=computed(()=>custom.value ? modeOptions.filter(mode=>Number(counts.value[mode.id])>0).map(mode=>mode.id) : [...modes.value])
const hasLineSource=computed(()=>sources.value.includes('VIDEO_LINES') || sources.value.includes('FAVORITE_LINES'))
const sentenceListening=computed(()=>selectedModes.value.includes('listen-line'))
watch(sentenceListening,enabled=>{
  if (enabled && !hasLineSource.value) sources.value=[...sources.value,'VIDEO_LINES']
})
const sourceIssue=computed(()=>{
  if (sentenceListening.value && !hasLineSource.value) return '听台词写句子需要选择视频台词或收藏台词。'
  if (selectedModes.value.includes('listen-word') && !wordSources.value) return '听单词写单词需要选择视频词汇、收藏单词或公共词库。'
  if (sources.value.length===1 && sources.value[0]==='VIDEO_LINES' && !sentenceListening.value) return '视频台词用于「听台词写句子」。'
  return ''
})
const selectedVideos=computed(() => {
  const videos=new Map(options.value?.videos.map(video=>[video.id,video]))
  return videoIds.value.map(id=>videos.get(id) ?? { id, title:'不可用的视频', mediaKind:undefined })
})
const wordFilters=computed(()=>([
  { id:'topics', label:'选择主题', search:'搜索主题', empty:'不限主题', summary:'已选主题',
    categories:options.value?.topics ?? [], selection:topicCodes.value },
  { id:'levels', label:'选择级别', search:'搜索级别或词表', empty:'不限级别或词表', summary:'已选级别',
    categories:options.value?.levels ?? [], selection:levelCodes.value },
] as const).map(filter=>{
  const names=new Map(filter.categories.map(category=>[category.code,category.name]))
  return { ...filter, selected:filter.selection.map(code=>({ code,name:names.get(code) ?? code })) }
}))
const requested=computed(() => custom.value
  ? modeOptions.reduce((total,mode)=>total+Number(counts.value[mode.id] || 0),0)
  : Number(count.value || 0))
const validCount=computed(() => Number.isInteger(requested.value) && requested.value>=1 && requested.value<=100 &&
  (!custom.value || modeOptions.every(mode => Number.isInteger(Number(counts.value[mode.id] || 0)) && Number(counts.value[mode.id] || 0)>=0)))
const canStart=computed(() => !!options.value && !loadingCards.value && !opening.value && name.value.trim() &&
  sources.value.length>0 && selectedModes.value.length>0 && !sourceIssue.value && validCount.value)

function setWordFilter(id:'topics'|'levels', selection:string[]) {
  if (id==='topics') topicCodes.value=selection
  else levelCodes.value=selection
}
async function loadOptions() {
  optionsRequest?.abort()
  const request=optionsRequest=new AbortController()
  loadingOptions.value=true
  optionsError.value=''
  try {
    const data=await loadPracticeOptions(request.signal)
    if (!request.signal.aborted) options.value=data
  } catch(error) { if (!request.signal.aborted) optionsError.value=errorText(error) }
  finally { if (optionsRequest===request) loadingOptions.value=false }
}
async function loadHistory() {
  historyRequest?.abort()
  if (!history.value) return
  const request=historyRequest=new AbortController()
  historyLoading.value=true
  historyError.value=''
  try {
    historyRows.value=await listRounds(historyPage.value,request.signal,historyOrder.value)
  } catch(error) { if (!request.signal.aborted) historyError.value=errorText(error) }
  finally { if (historyRequest===request) historyLoading.value=false }
}
function setConfiguration(saved: SavedRound) {
  const config=saved.settings
  name.value=saved.summary.title
  judge.value=saved.summary.judgeMode
  sources.value=[...config.sources]
  videoIds.value=[...config.videoIds]
  topicCodes.value=[...config.topicCodes]
  levelCodes.value=[...config.levelCodes]
  favoritesOnly.value=config.favoritesOnly
  modes.value=[...config.modes]
  count.value=saved.summary.requested
  custom.value=!!config.quotas
  counts.value={...config.quotas}
}
function focusRound(submitted: boolean) {
  void nextTick(() => document.getElementById(submitted?'practice-results-title':'practice-question-title')?.focus())
}
watch(()=>route.query.round,async id => {
  roundRequest?.abort()
  opening.value=false
  if (typeof id!=='string' || !/^\d+$/.test(id)) {
    round.value=undefined
    return
  }
  if (round.value?.summary.id===id) return
  round.value=undefined
  const request=roundRequest=new AbortController()
  opening.value=true
  loadError.value=''
  try {
    const saved=await getRound(id,request.signal)
    if (request.signal.aborted) return
    setConfiguration(saved)
    round.value=saved
    focusRound(saved.summary.submitted)
  } catch(error) {
    if (!request.signal.aborted) loadError.value=errorText(error)
  } finally { if (roundRequest===request) opening.value=false }
},{immediate:true})
watch([history,historyPage,historyOrder],loadHistory,{immediate:true})

async function start() {
  if (!canStart.value || !options.value) return
  const request=cardsRequest=new AbortController()
  const total=requested.value
  const title=name.value.trim()
  const judgeMode=judge.value
  const attemptModes=selectedModes.value
  const quotas=custom.value ? Object.fromEntries(attemptModes.map(mode=>[mode,Number(counts.value[mode])])) : undefined
  const config: RoundSettings={sources:[...sources.value],videoIds:videoScope.value ? [...videoIds.value] : [],topicCodes:[...topicCodes.value],levelCodes:[...levelCodes.value],
    favoritesOnly:sources.value.includes('VIDEO_WORDS') && favoritesOnly.value,modes:attemptModes,quotas,
    includeLocalMedia:desktopLocalMedia}
  loadingCards.value=true
  loadError.value=''
  progress.value=undefined
  try {
    const input={title,judgeMode,requested:total,settings:config}
    let saved: SavedRound
    if (config.sources.includes('DICTIONARY') || attemptModes.some(isListeningMode)) {
      saved=await drawRound(input,request.signal)
    } else {
      const cards=await loadPracticeCards(options.value,config,request.signal,(completed,total) => {
        if (!request.signal.aborted) progress.value={completed,total}
      })
      if (request.signal.aborted) return
      const questions=generateQuestions(cards,attemptModes,total,Math.random,quotas)
      if (!questions.length) {
        loadError.value=cards.length
          ? '所选材料无法生成所选题型。请选择其他题型，或扩大抽题范围。'
          : '没有找到符合条件且有中文释义或译文的题目。可以更换题源，或放宽筛选。'
        return
      }
      saved=await createRound({...input,questions},request.signal)
    }
    if (request.signal.aborted) return
    round.value=saved
    await router.replace({path:'/practice',query:{round:saved.summary.id}})
    focusRound(false)
  } catch(error) { if (!request.signal.aborted) loadError.value=errorText(error) }
  finally { if (cardsRequest===request) loadingCards.value=false }
}

function openRound(id: string) {
  void router.replace({path:'/practice',query:{round:id}})
}
async function returnToSettings(records=false) {
  cardsRequest?.abort()
  loadError.value=''
  await router.replace({path:'/practice',query:{view:records ? 'records' : undefined}})
  void nextTick(()=>title.value?.focus())
}
onMounted(loadOptions)
onUnmounted(() => { optionsRequest?.abort(); cardsRequest?.abort(); roundRequest?.abort(); historyRequest?.abort() })
</script>

<template>
  <div class="page practice-page" :class="{'practice-round-page':round, 'fill-table-page':history && !round, 'practice-create-page':!round && !history && !opening}">
    <header v-if="!round && !opening" class="practice-heading" :class="{'practice-create-heading':!history}">
      <h1 id="practice-page-title" ref="title" tabindex="-1">{{ history ? '抽题记录' : '创建自测' }}</h1>
      <UiButton v-if="history" variant="primary" @click="returnToSettings()"><Plus :size="16" aria-hidden="true" /> 创建自测</UiButton>
    </header>

    <div v-if="loadingCards || opening" class="practice-notice" role="status">
      <LoaderCircle aria-hidden="true" :size="16" />
      <span v-if="opening">正在打开练习…</span>
      <span v-else-if="progress && progress.total">正在读取视频词汇（{{ progress.completed }} / {{ progress.total }}）</span>
      <span v-else>正在准备题目…</span>
      <UiButton v-if="loadingCards" variant="ghost" size="small" @click="cardsRequest?.abort()">取消生成</UiButton>
    </div>
    <p v-if="loadError" class="practice-notice error-text" role="alert">{{ loadError }}</p>

    <PracticeRound v-if="round" :key="round.summary.id" :round="round" :retrying="!canStart" @settings="returnToSettings" @again="start" />
    <section v-else-if="history && !opening" class="practice-records fill-table-stack" aria-labelledby="practice-page-title">
      <p v-if="historyLoading && !historyRows.items.length" class="loading-label muted" role="status">正在加载抽题记录…</p>
      <p v-else-if="historyError" class="loading-label error-text" role="alert">{{ historyError }} <button type="button" class="bare-link" @click="loadHistory">重试</button></p>
      <div v-else-if="!historyRows.items.length" class="empty-state">
        <ClipboardList class="empty-icon" aria-hidden="true" /><p>还没有抽题记录。</p>
      </div>
      <template v-else>
        <div class="table-wrap fill-table-region" tabindex="0" role="region" aria-label="抽题记录表格" :aria-busy="historyLoading">
          <table class="data-table workspace-table" :style="tableWidth(historyWidths)">
            <colgroup><col v-for="(width,index) in historyWidths" :key="index" :style="{width:width+'px'}" /></colgroup>
            <thead><tr>
              <TableHead v-for="(column,index) in historyColumns" :key="column.key" :label="column.label" :column="column.key"
                :order="historyOrder" :width="historyWidths[index]" @sort="historyOrder=$event; historyPage=1" @resize="historyWidths[index]=$event" />
              <th scope="col"><span class="sr-only">操作</span></th>
            </tr></thead>
            <tbody><tr v-for="row in historyRows.items" :key="row.id">
              <th scope="row">{{ row.title }}</th><td>{{ row.questionCount }} / {{ row.requested }}</td>
              <td>{{ row.judgeMode==='IMMEDIATE' ? '边做边判题' : '提交后判题' }}</td><td>{{ dateTime(row.createdAt) }}</td>
              <td><span class="practice-record-status" :class="{complete:row.submitted}">{{ row.submitted ? '已完成' : '进行中' }}</span></td>
              <td><UiButton :variant="row.submitted ? 'default' : 'primary'" size="small" @click="openRound(row.id)">{{ row.submitted ? '查看结果' : '继续答题' }}</UiButton></td>
            </tr></tbody>
          </table>
        </div>
        <Pager v-model="historyPage" :total="historyRows.total" :size="20" />
      </template>
    </section>

    <form v-else-if="!opening" class="practice-setup" aria-labelledby="practice-page-title" @submit.prevent="start">
      <fieldset :disabled="loadingCards" class="practice-form-fields">
        <legend class="sr-only">抽题设置</legend>
        <div class="practice-form-row">
          <label class="form-label" for="practice-name">自测名称</label>
          <input id="practice-name" v-model="name" required maxlength="100" placeholder="例如 本周的听力词汇" />
        </div>
        <fieldset class="practice-form-row">
          <legend class="form-label">判题方式</legend>
          <div class="practice-form-choices">
            <label class="practice-choice"><input v-model="judge" type="radio" value="IMMEDIATE" /> 边做边判题</label>
            <label class="practice-choice"><input v-model="judge" type="radio" value="AFTER_SUBMIT" /> 提交后判题</label>
          </div>
        </fieldset>
        <fieldset class="practice-form-row practice-form-separator">
          <legend class="form-label">题目来源</legend>
          <div>
            <div class="practice-form-choices">
              <label v-for="source in sourceOptions" :key="source.id" class="practice-choice">
                <input v-model="sources" type="checkbox" :value="source.id" /><component :is="source.icon" :size="15" aria-hidden="true" />{{ source.name }}
              </label>
            </div>
            <label v-if="sources.includes('VIDEO_WORDS')" class="sub-option"><input v-model="favoritesOnly" type="checkbox" /> 只抽已收藏单词</label>
          </div>
        </fieldset>
        <div class="practice-form-row">
          <span class="form-label">抽题范围</span>
          <div class="practice-filters">
            <p v-if="loadingOptions" class="muted" role="status">正在读取视频和词表…</p>
            <div v-if="optionsError" class="practice-form-choices">
              <p class="error-text" role="alert">{{ optionsError }}</p><UiButton size="small" @click="loadOptions">重新加载</UiButton>
            </div>
            <template v-if="options">
              <div v-if="videoScope" class="practice-filter-row">
                <LibraryVideoPicker v-model="videoIds" :disabled="loadingCards" />
                <ul v-if="selectedVideos.length" class="practice-selected-videos" role="list" aria-label="已选视频">
                  <li v-for="video in selectedVideos" :key="video.id">
                    <MediaGlyph :audio="video.mediaKind==='AUDIO'" :size="17" /><span>{{ video.title }}</span>
                    <UiButton variant="icon" size="small" :aria-label="'移除视频 '+video.title"
                      @click="videoIds=videoIds.filter(id=>id!==video.id)"><X :size="13" aria-hidden="true" /></UiButton>
                  </li>
                </ul>
                <small v-else class="muted">全部视频</small>
              </div>
              <div v-for="filter in wordFilters" :key="filter.id" class="practice-filter-row">
                <WordCategoryPicker :model-value="filter.selection" :categories="filter.categories" :label="filter.label"
                  :search-label="filter.search" :disabled="loadingCards || !wordSources" @update:model-value="setWordFilter(filter.id,$event)" />
                <ul v-if="wordSources && filter.selected.length" class="practice-filter-tags" role="list" :aria-label="filter.summary">
                  <li v-for="item in filter.selected" :key="item.code">
                    <span>{{ item.name }}</span>
                    <UiButton variant="icon" size="small" :aria-label="'移除 '+item.name"
                      @click="setWordFilter(filter.id,filter.selection.filter(code=>code!==item.code))"><X :size="13" aria-hidden="true" /></UiButton>
                  </li>
                </ul>
                <small v-else class="muted">{{ wordSources ? filter.empty : '仅用于词汇' }}</small>
              </div>
              <small v-if="wordSources && hasLineSource">台词按视频筛选。主题与级别只用于词汇。</small>
            </template>
          </div>
        </div>
        <fieldset class="practice-form-row practice-form-separator">
          <legend class="form-label">题型与题量</legend>
          <div>
            <label class="sub-option allocation"><input v-model="custom" type="checkbox" /> 按题型指定数量</label>
            <div v-if="custom" class="type-quotas">
              <label v-for="mode in modeOptions" :key="mode.id"><span>{{ mode.name }}</span>
                <input v-model.number="counts[mode.id]" type="number" min="0" max="100" step="1" :aria-label="mode.name+'题数'" placeholder="0" />
              </label>
            </div>
            <div v-else class="practice-form-choices">
              <label v-for="mode in modeOptions" :key="mode.id" class="practice-choice"><input v-model="modes" type="checkbox" :value="mode.id" /> {{ mode.name }}</label>
            </div>
            <p v-if="sourceIssue" class="muted practice-source-hint">{{ sourceIssue }}</p>
          </div>
        </fieldset>
        <div class="practice-form-row">
          <label v-if="!custom" class="form-label" for="practice-count">题目数量</label><span v-else class="form-label">合计</span>
          <div><div v-if="!custom" class="practice-form-choices quantity">
            <button v-for="amount in defaultCounts" :key="amount" type="button" :aria-pressed="count===amount" :aria-label="amount+' 题'" @click="count=amount">{{ amount }}</button>
            <input id="practice-count" v-model.number="count" type="number" min="1" max="100" step="1" required /><span class="muted">题</span>
          </div><strong v-else>{{ requested }} 题</strong>
            <p v-if="!validCount" class="error-text">总题数须为 1 到 100 之间的整数。</p>
          </div>
        </div>
      </fieldset>
      <footer class="practice-form-footer"><UiButton type="submit" variant="primary" :disabled="!canStart">开始练习</UiButton></footer>
    </form>
  </div>
</template>

<style scoped>
.practice-page { max-width:1760px; }
.practice-round-page { max-width:none; display:flex; flex-direction:column; height:100%; padding:0; }
.practice-create-page { display:flex; flex-direction:column; justify-content:safe center; }
.practice-heading { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px; margin-bottom:16px; }
.practice-create-heading { display:block; margin-bottom:20px; text-align:center; }
.practice-create-heading h1 { font-size:clamp(1.7rem,4vw,2.4rem); font-weight:670; line-height:1.2; }
.practice-form-choices { display:flex; flex-wrap:wrap; align-items:center; gap:8px 21px; }
.practice-setup { margin-inline:auto; width:min(100%,1200px); background:var(--surface); border:1px solid var(--border); border-radius:10px; padding:clamp(16px,2.6vw,28px); min-width:0; --label-width:118px; }
.practice-form-fields { min-width:0; }
.practice-form-row { display:grid; grid-template-columns:var(--label-width) minmax(0,1fr); align-items:start; gap:12px; padding:8px 0; min-width:0; }
fieldset.practice-form-row { position:relative; display:block; padding-inline-start:calc(var(--label-width) + 12px); }
fieldset.practice-form-row > legend { position:absolute; inset-inline-start:0; inset-block-start:8px; }
.practice-form-separator { margin-top:8px; border-top:1px solid var(--border); padding-top:16px; }
fieldset.practice-form-separator > legend { inset-block-start:16px; }
.form-label { padding-top:7px; font-weight:550; justify-self:end; text-align:end; }
.practice-source-hint { margin-top:7px; font-size:.85rem; }
fieldset .form-label { width:var(--label-width); }
.practice-form-row > input:not([type]) { width:100%; }
.practice-choice { display:flex; min-height:32px; align-items:center; gap:7px; cursor:pointer; }
.practice-choice:has(:checked) { color:var(--accent-ink); }
.practice-choice input,.practice-choice svg { flex:none; }
.sub-option { display:flex; width:fit-content; gap:7px; align-items:center; margin-top:8px; font-size:.88rem; color:var(--muted); cursor:pointer; }
.allocation { margin:6px 0 8px; }
.practice-filters { display:grid; min-width:0; gap:10px; }
.practice-filter-row { display:grid; grid-template-columns:minmax(130px,max-content) minmax(0,1fr); align-items:start; min-width:0; gap:5px 12px; }
.practice-filter-row + .practice-filter-row { padding-top:10px; border-top:1px solid var(--border); }
.practice-filter-row > :deep(.ui-button) { justify-self:start; }
.practice-filter-row > small { align-self:center; overflow-wrap:anywhere; }
.practice-selected-videos,.practice-filter-tags { list-style:none; min-width:0; padding:0; margin:0; }
.practice-selected-videos { display:grid; gap:4px; max-height:170px; overflow:auto; overscroll-behavior:contain; }
.practice-selected-videos li,.practice-filter-tags li { display:flex; min-width:0; align-items:center; gap:6px; color:var(--muted); font-size:.88rem; }
.practice-selected-videos li { min-height:36px; padding-inline:8px 3px; background:var(--soft); border-radius:6px; }
.practice-selected-videos li > svg,.practice-selected-videos li button,.practice-filter-tags li button { flex:none; }
.practice-selected-videos li > span,.practice-filter-tags li > span { min-width:0; overflow-wrap:anywhere; }
.practice-selected-videos li button { margin-inline-start:auto; }
.practice-filter-tags { display:flex; flex-wrap:wrap; align-items:center; gap:5px; }
.practice-filter-tags li { max-width:100%; min-height:30px; padding-inline:8px 2px; background:var(--accent-wash); color:var(--accent-ink); border-radius:7px; }
.practice-filter-tags button.small.icon { width:24px; height:24px; color:inherit; }
.type-quotas { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,160px),1fr)); gap:7px 12px; }
.type-quotas label { display:flex; align-items:center; justify-content:space-between; gap:5px; }
.quantity { gap:6px; }
.quantity input,.type-quotas input { width:66px; }
.quantity button { width:36px; height:36px; border:1px solid var(--strong-border); border-radius:7px; }
.quantity button[aria-pressed='true'] { color:var(--accent-ink); background:var(--accent-wash); border-color:var(--accent-fill); }
.practice-form-footer { margin-top:16px; }
.practice-form-footer .ui-button { width:100%; min-height:40px; }
.practice-records { gap:10px; }
.practice-records th[scope='row'] { text-align:start; font-weight:650; background:transparent; color:var(--text); font-size:.94rem; border-top:1px solid var(--border); }
.practice-records td,.practice-records th { white-space:nowrap; }
.practice-record-status { display:inline-block; padding:2px 7px; border-radius:5px; max-width:100%; background:var(--accent-wash); color:var(--accent-ink); font-size:.85em; }
.practice-record-status.complete { background:var(--success-wash); color:var(--success); }
.practice-notice { display:flex; align-items:center; gap:8px; flex-wrap:wrap; color:var(--muted); margin:0 0 12px; }
.practice-notice svg { animation:practice-spin 1s linear infinite; }
@keyframes practice-spin { to { transform:rotate(360deg); } }
@media(prefers-reduced-motion:reduce) { .practice-notice svg { animation:none; } }
@media(max-width:760px) {
  .practice-form-row { grid-template-columns:1fr; gap:4px; }
  .form-label { padding-top:0; text-align:start; justify-self:start; }
  fieldset.practice-form-row { padding-inline-start:0; }
  fieldset.practice-form-row > legend { position:static; margin-bottom:5px; }
}
@media(max-width:540px) { .practice-filter-row { grid-template-columns:minmax(0,1fr); } }
</style>
