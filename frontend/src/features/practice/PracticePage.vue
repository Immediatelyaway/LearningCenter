<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Check, ChevronDown, ClipboardList, LoaderCircle, Plus, Star, Trash2, X } from 'lucide-vue-next'
import { errorText } from '../../api/http'
import { dateTime } from '../../app/format'
import { desktopLocalMedia } from '../../app/localMedia'
import type { Page } from '../../types/model'
import MediaGlyph from '../../components/MediaGlyph.vue'
import UiButton from '../../components/UiButton.vue'
import TableHead from '../../components/TableHead.vue'
import { tableWidth } from '../../components/tableSorting'
import { useSession } from '../../stores/session'
import { practiceDefaults, preferredStudyLevels } from '../settings/preferenceOptions'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import LibraryVideoPicker from '../library/LibraryVideoPicker.vue'
import WordCategoryPicker from '../vocabulary/WordCategoryPicker.vue'
import PracticeResults from './PracticeResults.vue'
import PracticeRecordMenu from './PracticeRecordMenu.vue'
import PracticeRound from './PracticeRound.vue'
import type { PracticeMode } from './practiceQuestions'
import { loadPracticeOptions, type PracticeOptions } from './practiceSources'
import { availableQuestions, drawRound, getRound, listRounds, questionLabels, recordsChanged,
  type Material, type RoundSettings, type RoundSummary, type SavedRound } from './practiceRounds'

const route=useRoute()
const router=useRouter()
const session=useSession()
const options=shallowRef<PracticeOptions>()
const loadingOptions=ref(false)
const loadingCards=ref(false)
const opening=ref(false)
const optionsError=ref('')
const loadError=ref('')
function defaultName() {
  const today=new Date()
  return '自测'+today.getFullYear()+String(today.getMonth()+1).padStart(2,'0')+String(today.getDate()).padStart(2,'0')
}
const name=ref(defaultName())
const modes=ref<PracticeMode[]>(['en-zh'])
const sources=ref<Material[]>(['WORDS'])
const materials={WORDS:'词汇',PHRASES:'短语',LINES:'台词'} as const
const hasWords=computed(()=>sources.value.includes('WORDS'))
const hasPhrases=computed(()=>sources.value.includes('PHRASES'))
const hasLines=computed(()=>sources.value.includes('LINES'))
const isLine=computed(()=>!hasWords.value && !hasPhrases.value)
const modeOptions=computed(()=>Object.entries(questionLabels).map(([id,name])=>({
  id:id as PracticeMode,
  name:id==='listen-word' && hasPhrases.value ? (hasWords.value ? '词汇与短语听写' : '听短语写短语') : name,
  disabled:id==='listen-word' ? isLine.value : id==='listen-line' && !hasLines.value,
})))
watch(modeOptions,options=>{
  modes.value=modes.value.filter(mode=>options.some(item=>item.id===mode && !item.disabled))
})
const resultsView=computed(()=>!route.query.round && route.query.view==='results')
const videoIds=ref<string[]>([])
const topicCodes=ref<string[]>([])
const levelCodes=ref(preferredStudyLevels(session.preferences.preferences))
const favoritesOnly=ref(true)
const preferredCount=ref(practiceDefaults(session.preferences.preferences).practiceQuestionCount)
const count=ref<number|''>('')
const round=shallowRef<SavedRound>()
const history=computed(()=>!route.query.round && (route.query.view==='records' || route.query.view==='favorites'))
const favoritesView=computed(()=>route.query.view==='favorites')
const historyPage=ref(1)
const historyOrder=ref('')
const historyColumns=[{key:'title',label:'自测名称'},{key:'count',label:'题数'},{key:'created',label:'抽题时间'},{key:'status',label:'状态'}] as const
const historyWidths=ref([240,90,166,86,190])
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
const selectedVideos=computed(() => {
  const videos=new Map(options.value?.videos.map(video=>[video.id,video]))
  return videoIds.value.map(id=>videos.get(id) ?? { id, title:'不可用的视频', mediaKind:undefined })
})
const topicOptions=computed(()=>options.value?.topics.filter(c=>c.code.startsWith('PHRASE_') ?
  hasPhrases.value && c.code!=='PHRASE_ALL' : hasWords.value) ?? [])
const topics=computed(()=>topicCodes.value.filter(code=>topicOptions.value.some(c=>c.code===code)))
const levels=computed(()=>isLine.value ? [] : levelCodes.value)
const wordFilters=computed(()=>([
  { id:'topics', label:'选择主题', search:'搜索主题', empty:'不限主题', summary:'已选主题',
    categories:topicOptions.value, selection:topics.value },
  { id:'levels', label:'选择级别', search:'搜索级别或词表', empty:'不限级别或词表', summary:'已选级别',
    categories:options.value?.levels ?? [], selection:levels.value },
] as const).map(filter=>{
  const names=new Map(filter.categories.map(category=>[category.code,category.name]))
  return { ...filter, selected:filter.selection.map(code=>({ code,name:names.get(code) ?? code })) }
}))
const scopeText=computed(()=>{
  const labels=videoIds.value.length ? [videoIds.value.length+' 个视频'] :
    [favoritesOnly.value ? '全部收藏' : isLine.value ? '全部视频' : hasLines.value ? '公共词库和全部视频' : '公共词库']
  if (!isLine.value) for (const filter of wordFilters.value) {
    if(filter.selected.length) labels.push(filter.selected.map(item=>item.name).join('、'))
  }
  return labels.join(' · ')
})
const settings=computed<RoundSettings>(()=>({
  sources:[...sources.value],videoIds:[...videoIds.value],topicCodes:[...topics.value],levelCodes:[...levels.value],
  favoritesOnly:favoritesOnly.value,modes:[...modes.value],includeLocalMedia:desktopLocalMedia,
}))
const total=ref(0)
const maximum=computed(()=>Math.min(total.value,5000))
const counting=ref(false)
const countError=ref('')
const refreshCount=ref(0)
const ready=computed(()=>!!name.value.trim() && sources.value.length>0 && modes.value.length>0 &&
  !!options.value && !route.query.round && !history.value && !resultsView.value)
watch([ready,settings,refreshCount],([valid,scope],_old,cleanup)=>{
  countError.value=''
  total.value=0
  count.value=''
  counting.value=valid
  if (!valid) return
  const controller=new AbortController()
  const timer=window.setTimeout(async()=>{
    try {
      const result=await availableQuestions(scope,controller.signal)
      if (controller.signal.aborted) return
      total.value=result.total
      if (maximum.value) count.value=Math.min(maximum.value,preferredCount.value)
    } catch(error) {
      if (!controller.signal.aborted) countError.value=errorText(error)
    } finally { if (!controller.signal.aborted) counting.value=false }
  },250)
  cleanup(()=>{ clearTimeout(timer); controller.abort() })
},{immediate:true})
function chooseCount(value:number) {
  if (!Number.isFinite(value) || value<1) { count.value=''; return }
  preferredCount.value=count.value=Math.min(Math.floor(value),maximum.value)
}
function updateCount(event:Event) {
  const input=event.target as HTMLInputElement
  chooseCount(input.valueAsNumber)
  input.value=String(count.value)
}
const validCount=computed(()=>Number.isInteger(count.value) && +count.value>=1 && +count.value<=maximum.value)
const canStart=computed(()=>ready.value && !loadingCards.value && !counting.value && validCount.value)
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
    const next=await listRounds(historyPage.value,request.signal,historyOrder.value,favoritesView.value)
    if(!request.signal.aborted)historyRows.value=appendPage(historyRows.value,next,historyPage.value,item=>item.id)
  } catch(error) { if (!request.signal.aborted) historyError.value=errorText(error) }
  finally { if (historyRequest===request) historyLoading.value=false }
}
watch(()=>route.query.round,async id=>{
  roundRequest?.abort()
  opening.value=false
  loadError.value=''
  if (typeof id!=='string' || !/^\d+$/.test(id)) {
    if (round.value) name.value=defaultName()
    round.value=undefined
    return
  }
  if (round.value?.summary.id===id) return
  round.value=undefined
  const request=roundRequest=new AbortController()
  opening.value=true
  try {
    const saved=await getRound(id,request.signal)
    if (!request.signal.aborted) round.value=saved
  } catch(error) {
    if (!request.signal.aborted) loadError.value=errorText(error)
  } finally { if (roundRequest===request) opening.value=false }
},{immediate:true})
watch([()=>route.query.view,recordsChanged],()=>{historyPage.value=1})
watch([history,favoritesView,historyPage,historyOrder,recordsChanged],loadHistory,{immediate:true})

async function start() {
  if (!canStart.value) return
  const request=cardsRequest=new AbortController()
  loadingCards.value=true
  loadError.value=''
  try {
    const saved=await drawRound({title:name.value.trim(),judgeMode:'IMMEDIATE',requested:Number(count.value),settings:settings.value},request.signal)
    if (request.signal.aborted) return
    round.value=saved
    await router.push({path:'/practice',query:{round:saved.summary.id}})
    await nextTick()
    document.getElementById('practice-question-title')?.focus({preventScroll:true})
  } catch(error) {
    if (!request.signal.aborted) { loadError.value=errorText(error); refreshCount.value++ }
  }
  finally { if (cardsRequest===request) loadingCards.value=false }
}
function returnToSettings(records=false) {
  void router.push(records ? '/practice?view=records' : '/practice')
}
watch(()=>route.fullPath,()=>{ if (!round.value) cardsRequest?.abort() })
onMounted(loadOptions)
onUnmounted(() => { optionsRequest?.abort(); cardsRequest?.abort(); roundRequest?.abort(); historyRequest?.abort() })
</script>

<template>
  <PracticeResults v-if="resultsView" />
  <div v-else class="page practice-page" :class="{'practice-round-page':round, 'fill-table-page':history && !round, 'practice-create-page':!round && !history && !opening}">
    <header v-if="!round && !opening" class="practice-heading" :class="{'practice-create-heading':!history}">
      <h1 id="practice-page-title" tabindex="-1">{{ history ? favoritesView ? '收藏自测' : '抽题记录' : '创建自测' }}</h1>
      <UiButton v-if="history" variant="primary" @click="returnToSettings()"><Plus :size="16" /> 创建自测</UiButton>
    </header>
    <div v-if="opening" class="practice-notice" role="status"><LoaderCircle :size="16" /> 正在打开自测…</div>
    <p v-if="loadError && route.query.round" class="practice-notice error-text" role="alert">{{ loadError }}
      <UiButton variant="ghost" @click="returnToSettings(true)">查看抽题记录</UiButton>
    </p>
    <PracticeRound v-if="round" :key="round.summary.id" :round="round" @settings="returnToSettings" />
    <section v-else-if="history && !opening" class="practice-records fill-table-stack" aria-labelledby="practice-page-title">
      <p v-if="historyLoading && !historyRows.items.length" class="loading-label muted" role="status">正在加载抽题记录…</p>
      <p v-else-if="historyError" class="loading-label error-text" role="alert">{{ historyError }} <button type="button" class="bare-link" @click="loadHistory">重试</button></p>
      <div v-else-if="!historyRows.items.length" class="empty-state">
        <ClipboardList class="empty-icon" aria-hidden="true" /><p>{{favoritesView ? '还没有收藏的自测。' : '还没有抽题记录。'}}</p>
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
            <tbody><PracticeRecordMenu v-for="row in historyRows.items" :key="row.id" :record="row" v-slot="{toggle,remove,busy}"><tr>
              <th scope="row">{{ row.title }}</th><td>{{ row.questionCount }} / {{ row.requested }}</td>
              <td>{{ dateTime(row.createdAt) }}</td>
              <td><span class="practice-record-status" :class="{complete:row.submitted}">{{ row.submitted ? '已完成' : '进行中' }}</span></td>
              <td><div class="record-actions">
                <UiButton variant="icon" :aria-label="row.favorite ? '取消收藏' : '收藏自测'" :disabled="busy" @click="toggle"><Star :size="16" :class="{marked:row.favorite}" :fill="row.favorite ? 'currentColor' : 'none'"/></UiButton>
                <UiButton variant="icon" aria-label="删除自测" :disabled="busy" @click="remove"><Trash2 :size="16"/></UiButton>
                <UiButton size="small" @click="router.push('/practice?round='+row.id)">{{ row.submitted ? '回顾答题' : '继续答题' }}</UiButton>
              </div></td>
            </tr></PracticeRecordMenu></tbody>
          </table>
          <MoreRows :page="historyPage" :busy="historyLoading" :total="historyRows.total" :size="20" @next="historyPage++" />
        </div>
      </template>
    </section>

    <form v-else-if="!opening && !route.query.round" class="practice-setup" aria-labelledby="practice-page-title" @submit.prevent="start">
      <fieldset :disabled="loadingCards" class="practice-form-fields">
        <legend class="sr-only">抽题设置</legend>
        <div class="practice-form-row">
          <label class="form-label" for="practice-name">自测名称</label>
          <input id="practice-name" v-model="name" required maxlength="100" />
        </div>
        <div class="practice-form-row">
          <span class="form-label" id="material-label">题目来源</span>
          <div>
            <div class="choices" role="group" aria-labelledby="material-label">
              <label v-for="(label,key) in materials" :key="key">
                <input v-model="sources" type="checkbox" :value="key" />
                <span><Check v-if="sources.includes(key)" :size="14"/>{{ label }}</span>
              </label>
            </div>
            <label class="sub-option"><input v-model="favoritesOnly" type="checkbox" /> 仅收藏</label>
          </div>
        </div>
        <details class="practice-scope">
          <summary><ChevronDown :size="16" /><span>抽题范围</span><small class="muted">{{ scopeText }}</small></summary>
          <div class="practice-filters">
            <p v-if="loadingOptions" class="muted" role="status">正在读取视频和词表…</p>
            <div v-if="optionsError"><p class="error-text">{{ optionsError }}</p><UiButton size="small" @click="loadOptions">重新加载</UiButton></div>
            <template v-if="options">
              <div class="practice-filter-row">
                <LibraryVideoPicker v-model="videoIds" :disabled="loadingCards"
                  :description="favoritesOnly ? '可多选视频。清空后从全部收藏抽题。' : isLine ? '可多选视频。清空后从全部视频抽取台词。' : '可多选视频。清空后从公共词库或全部视频抽题。'" />
                <ul v-if="selectedVideos.length" class="practice-selected-videos" role="list" aria-label="已选视频">
                  <li v-for="video in selectedVideos" :key="video.id">
                    <MediaGlyph :audio="video.mediaKind==='AUDIO'" :size="17" /><span>{{ video.title }}</span>
                    <UiButton variant="icon" size="small" :aria-label="'移除视频 '+video.title"
                      @click="videoIds=videoIds.filter(id=>id!==video.id)"><X :size="13" aria-hidden="true" /></UiButton>
                  </li>
                </ul>
                <small v-else class="muted">{{ favoritesOnly ? "不限视频" : isLine ? "全部视频" : hasLines ? "公共词库和全部视频" : "不指定视频时从公共词库抽取" }}</small>
              </div>
              <small v-if="hasLines && !isLine" class="muted">主题和级别只筛选词汇与短语。</small>
              <div v-for="filter in isLine ? [] : wordFilters" :key="filter.id" class="practice-filter-row">
                <WordCategoryPicker :model-value="filter.selection" :categories="filter.categories" :label="filter.label"
                  :search-label="filter.search" :disabled="loadingCards" @update:model-value="setWordFilter(filter.id,$event)" />
                <ul v-if="filter.selected.length" class="practice-filter-tags" role="list" :aria-label="filter.summary">
                  <li v-for="item in filter.selected" :key="item.code">
                    <span>{{ item.name }}</span>
                    <UiButton variant="icon" size="small" :aria-label="'移除 '+item.name"
                      @click="setWordFilter(filter.id,filter.selection.filter(code=>code!==item.code))"><X :size="13" aria-hidden="true" /></UiButton>
                  </li>
                </ul>
                <small v-else class="muted">{{ filter.empty }}</small>
              </div>
            </template>
          </div>
        </details>
        <div class="practice-form-row">
          <span class="form-label" id="type-label">题型</span>
          <div class="choices modes" role="group" aria-labelledby="type-label">
            <label v-for="item in modeOptions" :key="item.id">
              <input v-model="modes" type="checkbox" :value="item.id" :disabled="item.disabled" />
              <span><Check v-if="modes.includes(item.id)" :size="14"/>{{ item.name }}</span>
            </label>
          </div>
        </div>
        <div class="practice-form-row">
          <label class="form-label" for="practice-count">题目数量</label>
          <div>
            <div class="quantity">
              <button v-for="amount in [5,10,20,30]" :key="amount" type="button" :aria-pressed="count===amount"
                :disabled="amount>maximum" :aria-label="amount+' 题'" @click="chooseCount(amount)">{{ amount }}</button>
              <input id="practice-count" :value="count" :disabled="!maximum" @input="updateCount" type="number"
                min="1" :max="maximum" step="1" required aria-describedby="count-note" /><span class="muted">题</span>
              <button type="button" v-if="maximum && ![5,10,20,30].includes(maximum)" :aria-pressed="count===maximum" @click="chooseCount(maximum)">
                {{ total>maximum ? '最大' : '全部' }}
              </button>
            </div>
            <p id="count-note" class="muted count-note" role="status">
              <template v-if="counting">正在统计可用题目…</template>
              <template v-else-if="countError">{{ countError }} <button type="button" class="bare-link" @click="refreshCount++">重试</button></template>
              <template v-else-if="optionsError">请在抽题范围中重新加载。</template>
              <template v-else-if="loadingOptions">正在读取抽题范围…</template>
              <template v-else-if="!ready">请填写自测名称，并至少选择一种来源和题型。</template>
              <template v-else-if="!total">共 0 题。{{ modes.every(m=>m==='en-zh' || m==='zh-en') ? '选择题至少需要两种不同释义。' : '' }}可{{ favoritesOnly ? '取消「仅收藏」、' : '' }}扩大范围或更换题型。</template>
              <template v-else>去重后共 {{ total }} 题，最多可选 {{ maximum }} 题。</template>
            </p>
          </div>
        </div>
      </fieldset>
      <p v-if="loadError" class="error-text" role="alert">{{ loadError }}</p>
      <footer class="practice-form-footer">
        <template v-if="loadingCards"><span role="status">正在准备题目…</span><UiButton @click="cardsRequest?.abort()">取消生成</UiButton></template>
        <UiButton v-else type="submit" variant="primary" :disabled="!canStart">开始练习 <ArrowRight :size="16"/></UiButton>
      </footer>
    </form>
  </div>
</template>

<style scoped>
.practice-page { max-width:1760px; }
.practice-round-page { max-width:none; display:flex; flex-direction:column; height:100%; min-height:0; padding:0; }
.practice-create-page { display:flex; flex-direction:column; justify-content:safe center; }
.practice-heading { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px; margin-bottom:20px; }
.practice-create-heading { display:block; text-align:center; }
.practice-create-heading h1 { font-size:clamp(1.55rem,3vw,2rem); font-weight:670; }
.practice-setup { margin-inline:auto; width:min(100%,760px); padding:6px 12px 28px; }
.practice-form-fields { display:grid; gap:22px; min-width:0; }
.practice-form-row { display:grid; grid-template-columns:90px minmax(0,1fr); align-items:start; gap:18px; }
.form-label { line-height:38px; font-weight:580; }
.practice-form-row > input { width:100%; }
.choices { display:flex; width:fit-content; max-width:100%; padding:4px; border-radius:10px; background:var(--soft); gap:3px; flex-wrap:wrap; }
.choices.modes { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); width:100%; }
.choices label { cursor:pointer; position:relative; }
.choices input { position:absolute; opacity:0; width:100%; height:100%; cursor:pointer; margin:0; inset:0; }
.choices span { display:flex; justify-content:center; align-items:center; gap:5px; min-height:38px; text-align:center; border-radius:7px; padding:8px 13px; font-size:.92rem; color:var(--muted); }
.choices label:hover span { color:var(--text); background:var(--hover); }
.choices input:checked + span { font-weight:620; background:var(--surface); color:var(--accent-ink); box-shadow:0 1px 4px #0002; }
.choices input:focus-visible + span { outline:2px solid var(--accent-fill); }
.quantity,.sub-option,.practice-form-footer { display:flex; gap:8px; align-items:center; flex-wrap:wrap; }
.quantity button { min-width:42px; height:36px; background:var(--soft); color:var(--muted); border-radius:8px; }
.quantity button:hover { background:var(--hover); }
.quantity button[aria-pressed=true] { background:var(--accent-fill); color:var(--on-accent,white); }
.quantity button:disabled,.choices label:has(:disabled) { opacity:.42; cursor:not-allowed; }
.choices input:disabled { cursor:not-allowed; }
.count-note { margin-top:8px; font-size:.86rem; }
.quantity input { width:86px; height:36px; }
.sub-option { margin-top:12px; width:fit-content; font-size:.9rem; cursor:pointer; }
.practice-scope { border-block:1px solid var(--border); }
.practice-scope summary { cursor:pointer; display:flex; align-items:center; gap:9px; padding:15px 0; font-weight:550; }
.practice-scope summary::-webkit-details-marker { display:none; }
.practice-scope summary svg { flex:none; transform:rotate(-90deg); }
.practice-scope[open] summary svg { transform:none; }
.practice-scope summary span { flex:none; }
.practice-scope summary small { margin-left:auto; font-weight:400; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.practice-scope[open] .practice-filters { padding:5px 0 18px; }
.practice-form-footer { margin-top:20px; justify-content:flex-end; }
.practice-form-footer .ui-button { min-width:124px; height:42px; }
.practice-setup > .error-text { margin-top:12px; }
.practice-notice { margin:16px auto; }
.marked { color:#b57c13; }
.practice-records { gap:10px; }
.practice-records th[scope='row'] { text-align:start; font-weight:620; color:var(--text); }
.practice-records td,.practice-records th { white-space:nowrap; }
.record-actions { display:flex; align-items:center; justify-content:flex-end; gap:5px; }
@media (max-width:680px) {
  .practice-setup { padding-inline:0; }
  .practice-form-row { grid-template-columns:minmax(0,1fr); gap:6px; }
  .form-label { line-height:24px; }
  .choices span { padding-inline:10px; }
  .choices.modes { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .quantity button { min-width:36px; }
  .practice-form-fields { gap:16px; }
  .practice-form-footer .ui-button { width:100%; }
}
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
</style>
