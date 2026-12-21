<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ChartNoAxesColumn, ChevronLeft, ChevronRight, Columns2, Columns3, Eye, Maximize, Minimize, PanelsTopLeft, Rows2, Square, Star, Volume2 } from 'lucide-vue-next'
import { useNotices } from '../../stores/notices'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { timestamp } from '../../app/format'
import { api, errorText } from '../../api/http'
import { desktopLocalMedia, openLocalMedia } from '../../app/localMedia'
import { useMediaExcerpt } from '../../components/useMediaExcerpt'
import { useSession } from '../../stores/session'
import type { Video } from '../../types/model'
import { pronunciationBusy, speak } from '../vocabulary/speech'
import { isListeningMode, isPracticeAnswer, type PracticeQuestion } from './practiceQuestions'
import PracticeAnswerSheet from './PracticeAnswerSheet.vue'
import PracticeQuestionNavigator from './PracticeQuestionNavigator.vue'
import PracticeLearningDialog from './PracticeLearningDialog.vue'
import { answerLabels, bookmark, questionLabels, saveRound, type AnswerStatus, type RoundState, type SavedRound } from './practiceRounds'
import type { PracticeCard } from './practiceSources'

const props=defineProps<{ round: SavedRound }>()
const emit=defineEmits<{ settings: [records?: boolean] }>()
const session=useSession()
const route=useRoute()
const target=Number(route.query.question)
const position=ref(Number.isInteger(target) && target>0 && target<=props.round.questions.length
  ? target-1 : props.round.state.position)
const finished=ref(props.round.summary.submitted)
const responses=ref({...props.round.state.responses})
const statuses=ref({...props.round.state.statuses})
const showLayout=ref(false)
const showSummary=ref(false)
const focusMode=ref(false)
const compact=window.matchMedia('(max-width: 760px)')
const narrow=ref(compact.matches)
const preferenceKey='practice-layout:'+session.user?.id
const display=ref<'single'|'multiple'>('single')
const layout=ref<'horizontal'|'vertical'>('horizontal')
const columns=ref(2)
const showNavigator=ref(!narrow.value)
try {
  const saved=JSON.parse(localStorage.getItem(preferenceKey)||'{}')
  if (saved.display==='multiple') display.value='multiple'
  if (saved.layout==='vertical') layout.value='vertical'
  if ([1,2,3].includes(saved.columns)) columns.value=saved.columns
  if (!narrow.value && typeof saved.navigator==='boolean') showNavigator.value=saved.navigator
} catch { /* Defaults work when storage is unavailable. */ }
watch([display,layout,columns,showNavigator],()=>{
  try {
    localStorage.setItem(preferenceKey,JSON.stringify({display:display.value,layout:layout.value,columns:columns.value,
      navigator:narrow.value ? undefined : showNavigator.value}))
  } catch { /* Layout remains usable for this session. */ }
})
function resize() {
  narrow.value=compact.matches
  showNavigator.value=!narrow.value
}
function escape(event:KeyboardEvent) {
  if (event.key!=='Escape' || event.defaultPrevented || document.querySelector('[role="dialog"]')) return
  if (narrow.value && showNavigator.value) showNavigator.value=false
  else focusMode.value=false
}
onMounted(()=>{
  compact.addEventListener('change',resize)
  window.addEventListener('keydown',escape)
  if (!finished.value && processed.value===questions.length) remember()
  if (display.value==='multiple') scrollToCurrentQuestion()
})
onBeforeUnmount(()=>{
  compact.removeEventListener('change',resize)
  window.removeEventListener('keydown',escape)
  flushDraft()
})
const questionList=ref<HTMLElement>()
const split=ref(51)
const notices=useNotices()
const favorites=ref(new Set(props.round.favoriteQuestions ?? []))
const marking=ref(new Set<number>())
async function star(number:number) {
  if (marking.value.has(number)) return
  const active=favorites.value.has(number)
  marking.value.add(number)
  try {
    await bookmark(props.round.summary.id,number,!active)
    if (active) favorites.value.delete(number)
    else favorites.value.add(number)
  } catch(error) { notices.failed(error) }
  finally { marking.value.delete(number) }
}
const learning=shallowRef<PracticeQuestion>()
const learningFocus=shallowRef<HTMLElement>()
const showLearning=ref(false)
const writing=ref(false)
const finishing=ref(false)
const saveError=ref('')
let revision=props.round.revision
let pending: RoundState | undefined
const questions=props.round.questions
const listeningId=ref('')
const listeningError=ref('')
const speechRequest=shallowRef<AbortController>()
const { audio, preview, audioLoading, readyToPlay, playExcerpt, stopAudio, prepareAudio, startAudio, limitAudio,
  followPlayback, clearCutoff, audioError }=useMediaExcerpt(error=>{ listeningError.value=errorText(error) }, {
  resolveUrl: async (id,signal)=>{
    const source=await api<{url?:string | null;localFileKey?:string | null}>('/videos/'+id+'/playback',{signal})
    if (!source.localFileKey) return source.url
    if (!desktopLocalMedia || !session.user) throw new Error('请在保存该文件的桌面版中播放原声。')
    const video=await api<Video>('/videos/'+id,{signal})
    signal.throwIfAborted()
    const url=await openLocalMedia(session.user.id,video,'playback')
    if (!url) throw new Error('请打开来源资源，重新定位本地文件。')
    return url
  },
  retryWithGesture:true,
})

function playingQuestion(id:string) {
  return listeningId.value===id && (!!speechRequest.value || audioLoading.value===id || preview.value?.key===id && !readyToPlay.value)
}

function stopListening() {
  speechRequest.value?.abort()
  speechRequest.value=undefined
  stopAudio()
  listeningId.value=''
  listeningError.value=''
}

async function playQuestion(question:PracticeQuestion<PracticeCard>) {
  if (playingQuestion(question.id)) {
    stopListening()
    return
  }
  if (question.mode==='listen-line' && preview.value?.key===question.id && readyToPlay.value) {
    await startAudio()
    return
  }
  stopListening()
  listeningId.value=question.id
  if (question.mode==='listen-line') {
    const origin=question.item.origin
    if (origin?.startMs==null || origin.endMs==null) {
      listeningError.value='该题的原声片段暂不可用。'
      return
    }
    await playExcerpt({key:question.id,videoId:origin.videoId,startMs:origin.startMs,endMs:origin.endMs})
    return
  }
  const request=speechRequest.value=new AbortController()
  const preference=String(session.preferences.preferences.pronunciation || 'US')
  const source=preference==='UK' ? question.item.audioUk || question.item.audioUs : question.item.audioUs || question.item.audioUk
  try { await speak(question.item.english,'en',source ?? undefined,preference,request.signal) }
  catch (error) { if (!request.signal.aborted) listeningError.value=errorText(error) }
  finally { if (speechRequest.value===request) speechRequest.value=undefined }
}

watch([position,showSummary,display],stopListening)
onBeforeUnmount(stopListening)
const batchSize=60
const batchStart=computed(()=>Math.floor(position.value/batchSize)*batchSize)
const batchEnd=computed(()=>Math.min(batchStart.value+batchSize,questions.length))
const displayedQuestions=computed(() => display.value==='single' ? [{ question:questions[position.value], index:position.value }]
  : questions.slice(batchStart.value,batchEnd.value).map((question,index)=>({question,index:batchStart.value+index})))

// Small grid tracks let each card start as soon as a column has space.
// Observe the actual height because answers, font loading and width changes all affect it.
const masonry=new ResizeObserver(entries=>{
  for (const entry of entries) {
    const el=entry.target as HTMLElement
    if (el.classList.contains('exam-inline') && el.offsetHeight) setSpan(el)
  }
})
function setSpan(el:HTMLElement) {
  const span='span '+Math.ceil((el.getBoundingClientRect().height+12)/4)
  if (el.style.gridRowEnd!==span) el.style.gridRowEnd=span
}
const vTile={
  mounted(el:HTMLElement) { masonry.observe(el); if (el.classList.contains('exam-inline')) setSpan(el) },
  updated(el:HTMLElement) {
    if (el.classList.contains('exam-inline')) {
      if (!el.style.gridRowEnd) setSpan(el)
    } else el.style.gridRowEnd=''
  },
  unmounted(el:HTMLElement) { masonry.unobserve(el) },
}
onBeforeUnmount(()=>masonry.disconnect())
// Older rounds may have pending grades from the previous deferred mode.
for (const question of questions) {
  if (statuses.value[question.id]==='submitted') {
    const answer=responses.value[question.id]
    if (answer) statuses.value[question.id]=outcome(question,answer)
    else delete statuses.value[question.id]
  }
}
const processed=computed(()=>questions.filter(q=>statuses.value[q.id]).length)
const results=computed(()=>questions.map((q,index)=>({index,status:statuses.value[q.id]})))
const stats=computed(()=>[
  {label:'答对 / 认识',color:'var(--success)',items:results.value.filter(q=>q.status==='correct' || q.status==='known')},
  {label:'答错 / 不认识',color:'var(--danger)',items:results.value.filter(q=>q.status==='incorrect' || q.status==='unknown')},
  {label:'看过答案',color:'#c68a25',items:results.value.filter(q=>q.status==='revealed')},
  {label:'未作答',color:'var(--border)',items:results.value.filter(q=>!q.status)},
])
const accuracy=computed(()=>{
  const [right,wrong]=stats.value
  const graded=right.items.length+wrong.items.length
  return graded ? Math.round(right.items.length*100/graded)+'%' : '—'
})
const chart=computed(()=>{
  let offset=0
  return 'conic-gradient('+stats.value.map(part=>{
    const start=offset
    offset+=part.items.length*100/questions.length
    return part.color+' '+start+'% '+offset+'%'
  }).join(',')+')'
})
const types=computed(()=>[...new Set(questions.map(q=>labelFor(q)))].join('、'))
function labelFor(question:PracticeQuestion) {
  return question.mode==='listen-word' && question.item.english.includes(' ') ? '听短语写短语' : questionLabels[question.mode]
}
const instructions = {
  'en-zh':'选择最匹配的中文意思。',
  'zh-en':'选择最匹配的英文。',
  fill:'根据中文和首字母，输入完整英文。',
  self:'先回想这段英文的意思，再判断自己是否认识。',
  'listen-word':'播放发音后，输入听到的英文。',
  'listen-line':'播放字幕对应的原声，按听到的顺序写出台词。大小写和句末标点不影响判题。',
}

let draftTimer=0
function flushDraft() {
  if(!draftTimer) return
  clearTimeout(draftTimer)
  draftTimer=0
  if (!finished.value && !finishing.value) remember()
}
function remember() {
  clearTimeout(draftTimer)
  draftTimer=0
  if (finished.value || finishing.value) return
  const complete=processed.value===questions.length
  finishing.value=complete
  pending={position:position.value,responses:{...responses.value},statuses:{...statuses.value},finished:complete}
  void persist()
}
async function persist() {
  if (writing.value || !pending) return
  writing.value=true
  saveError.value=''
  try {
    while (pending) {
      const state: RoundState=pending
      const saved=await saveRound(props.round.summary.id,revision,state)
      revision=saved.revision
      if (pending===state) pending=undefined
      if (saved.submitted) {
        finished.value=true
        finishing.value=false
        stopListening()
      }
    }
  } catch(error) {
    saveError.value=errorText(error)
  } finally { writing.value=false }
}
function scrollToCurrentQuestion() {
  const list=questionList.value
  const current=list?.querySelector('[data-current-question]')
  if (!list || !current) return
  list.querySelectorAll<HTMLElement>('.exam-inline').forEach(setSpan)
  list.scrollTop+=current.getBoundingClientRect().top-list.getBoundingClientRect().top-list.clientTop
}
watch([display,columns], ()=>{
  if (display.value==='multiple') scrollToCurrentQuestion()
}, {flush:'post'})
function goTo(index:number) {
  if (finishing.value || index<0 || index>=questions.length) return
  if (narrow.value) showNavigator.value=false
  showSummary.value=false
  const changed=position.value!==index
  position.value=index
  void nextTick(()=>{
    document.getElementById('practice-question-title')?.focus({preventScroll:true})
    if(display.value==='multiple') scrollToCurrentQuestion()
  })
  if(changed && !finished.value) remember()
}
function outcome(item: PracticeQuestion, value: string): AnswerStatus {
  if (item.mode==='self') return value==='known' ? 'known' : 'unknown'
  return isPracticeAnswer(item,value) ? 'correct' : 'incorrect'
}
function showAnswer(item: PracticeQuestion) {
  const status=statuses.value[item.id]
  return finished.value || (!!status && status!=='submitted')
}
function draft(item: PracticeQuestion, value: string) {
  if (responses.value[item.id]===value) return
  responses.value[item.id]=value
  clearTimeout(draftTimer)
  draftTimer=window.setTimeout(flushDraft,500)
}
function grade(index: number, answer: string) {
  const item=questions[index]
  if (finishing.value || showAnswer(item) || !answer.trim()) return
  position.value=index
  responses.value[item.id]=answer
  const result=outcome(item,answer)
  statuses.value[item.id]=result
  if (isListeningMode(item.mode)) stopListening()
  remember()
}
function openLearning(item: PracticeQuestion) {
  learning.value=item
  void nextTick(()=>{
    learningFocus.value=document.getElementById('practice-question-title') ?? undefined
  })
  showLearning.value=true
}
function reveal(index: number) {
  const item=questions[index]
  if (finishing.value || showAnswer(item)) return
  position.value=index
  statuses.value[item.id]='revealed'
  remember()
}
function updateSplit(value: number) {
  split.value=Math.min(70,Math.max(30,Math.round(value)))
}
function moveSplit(event: PointerEvent) {
  const handle=event.currentTarget as HTMLElement
  if (!handle.hasPointerCapture(event.pointerId) || !handle.parentElement) return
  const bounds=handle.parentElement.getBoundingClientRect()
  const proportion=layout.value==='horizontal' ? (event.clientX-bounds.left)/bounds.width : (event.clientY-bounds.top)/bounds.height
  updateSplit(proportion*100)
}
function splitKey(event: KeyboardEvent) {
  const [less,more]=layout.value==='horizontal' ? ['ArrowLeft','ArrowRight'] : ['ArrowUp','ArrowDown']
  if (event.key!==less && event.key!==more) return
  event.preventDefault()
  updateSplit(split.value+(event.key===less ? -4 : 4))
}
</script>

<template>
  <section class="practice-exam" :class="{'is-focus':focusMode}" aria-label="正式答题">
    <header class="exam-toolbar">
      <div class="tools">
        <UiButton variant="icon" :title="focusMode ? '退出专注模式' : '全屏专注'" :aria-label="focusMode ? '退出专注模式' : '全屏专注'"
          :aria-pressed="focusMode" @click="focusMode=!focusMode"><component :is="focusMode ? Minimize : Maximize" :size="17"/></UiButton>
        <UiButton variant="icon" title="答题布局" aria-label="答题布局" @click="showLayout=true"><PanelsTopLeft :size="18"/></UiButton>
      </div>
      <div class="exam-label">
        <h1 :title="round.summary.title">{{ round.summary.title }}</h1>
      </div>
      <UiButton class="summary-trigger" variant="icon" title="自测概要" aria-label="自测概要" @click="showSummary=true"><ChartNoAxesColumn :size="19"/></UiButton>
      <div class="progress-line">
        <span class="muted">{{ finished ? '已完成' : '已作答' }} {{ processed }} / {{ questions.length }}</span>
        <div class="completion-bar" role="progressbar" aria-label="答题进度" :aria-valuenow="processed"
          aria-valuemin="0" :aria-valuemax="questions.length"><div :style="{width:(processed/questions.length*100)+'%'}"/></div>
      </div>
    </header>
    <div v-if="saveError" class="exam-notice error-text" role="alert">{{ saveError }}
      <UiButton variant="ghost" size="small" @click="persist">重试保存</UiButton>
      <UiButton variant="ghost" size="small" @click="emit('settings',true)">返回抽题记录</UiButton>
    </div>
    <span v-if="writing" role="status" class="sr-only">正在保存作答…</span>
    <div class="exam-content" :class="{expanded:showNavigator}">
      <button v-if="narrow && showNavigator" class="shade" aria-label="关闭题号面板" @click="showNavigator=false"/>
      <PracticeQuestionNavigator v-show="showNavigator" id="practice-numbers" :questions="questions" :position="position"
        :statuses="statuses" :favorites="favorites" :multiple="display==='multiple'" @navigate="goTo" />
      <button class="fold" :aria-label="showNavigator ? '收起题号栏' : '展开题号栏'" :title="showNavigator ? '收起题号栏' : '展开题号栏'"
        :aria-expanded="showNavigator" aria-controls="practice-numbers" @click="showNavigator=!showNavigator">
        <component :is="showNavigator ? ChevronLeft : ChevronRight" :size="15"/>
      </button>
      <div ref="questionList" class="exam-questions" :class="{'exam-multiple':display==='multiple'}"
        :style="{'--columns':columns}" role="region" :aria-label="display==='multiple' ? '题目列表' : '当前试题'">
        <section v-tile v-for="{question,index} in displayedQuestions" :key="question.id" class="exam-split"
          :class="display==='multiple' ? 'exam-inline' : 'exam-'+layout"
          :style="display==='single' ? { '--exam-split':split+'%' } : undefined"
          :data-current-question="index===position ? '' : undefined"
          :aria-labelledby="index===position ? 'practice-question-title' : 'practice-question-'+index">
          <div class="exam-question-pane">
            <div class="question-head">
              <span>第 {{index+1}} 题 · {{labelFor(question)}}</span>
              <UiButton variant="icon" :aria-pressed="favorites.has(index+1)" :disabled="marking.has(index+1)"
                :aria-label="(favorites.has(index+1) ? '取消收藏第 ' : '收藏第 ')+(index+1)+' 题'"
                :title="favorites.has(index+1) ? '取消收藏试题' : '收藏试题'" @click="star(index+1)">
                <Star :size="16" :class="{gold:favorites.has(index+1)}" :fill="favorites.has(index+1)?'currentColor':'none'"/>
              </UiButton>
              <div v-if="display==='single'" class="arrows">
                <UiButton variant="icon" aria-label="上一题" title="上一题" :disabled="position===0 || finishing" @click="goTo(position-1)"><ChevronLeft :size="18"/></UiButton>
                <UiButton variant="icon" aria-label="下一题" title="下一题" :disabled="position===questions.length-1 || finishing" @click="goTo(position+1)"><ChevronRight :size="18"/></UiButton>
              </div>
            </div>
            <h3 :id="index===position ? 'practice-question-title' : 'practice-question-'+index" class="practice-prompt" tabindex="-1">
              <span :lang="question.mode==='en-zh' || question.mode==='self' ? 'en' : 'zh-CN'">{{ question.prompt }}</span>
            </h3>
            <p class="exam-question-instruction muted">{{ instructions[question.mode] }}</p>
            <div v-if="isListeningMode(question.mode)" class="practice-listening">
              <UiButton :disabled="question.mode==='listen-word' && pronunciationBusy && !playingQuestion(question.id)"
                @click="playQuestion(question)">
                <Square v-if="playingQuestion(question.id)" :size="16" aria-hidden="true" />
                <Volume2 v-else :size="17" aria-hidden="true" />
                {{ playingQuestion(question.id) ? '停止播放' : question.mode==='listen-word' ? '播放发音' : '播放原声' }}
              </UiButton>
              <p v-if="listeningId===question.id && listeningError" class="error-text" role="alert">{{ listeningError }}</p>
            </div>
            <p v-if="index===0 && questions.length<round.summary.requested" class="exam-question-instruction muted">本轮共抽到 {{ questions.length }} 题，设定 {{ round.summary.requested }} 题。</p>
          </div>

          <div v-if="display==='single'" class="exam-splitter" role="separator" tabindex="0"
            :aria-orientation="layout==='horizontal' ? 'vertical' : 'horizontal'" aria-label="调整题目和答题卡的比例"
            :aria-valuenow="split" aria-valuemin="30" aria-valuemax="70"
            @pointerdown.left.prevent="($event.currentTarget as HTMLElement).setPointerCapture($event.pointerId)"
            @pointermove="moveSplit" @keydown="splitKey" @dblclick="split=51" />

          <div class="exam-answer-pane">
            <PracticeAnswerSheet :model-value="responses[question.id] ?? ''" :question="question" :status="statuses[question.id]" :show-answer="showAnswer(question)"
              :disabled="showAnswer(question) || finishing" @update:model-value="draft(question,$event)" @submit="grade(index,$event)">
              <UiButton v-if="!showAnswer(question)" variant="ghost" :disabled="finishing" @click="reveal(index)"><Eye :size="16" /> 查看答案</UiButton>
            </PracticeAnswerSheet>
            <div v-if="showAnswer(question)" class="practice-answer" role="status" :data-status="statuses[question.id]">
              <strong class="practice-answer-status">{{ statuses[question.id] && statuses[question.id]!=='revealed' ? answerLabels[statuses[question.id]] : '参考答案' }}</strong>
              <template v-if="isListeningMode(question.mode)">
                <p v-if="responses[question.id] && statuses[question.id]==='incorrect'">你的答案 <span lang="en" class="listening-incorrect">{{ responses[question.id] }}</span></p>
                <p>参考答案 <strong lang="en" class="listening-reference">{{ question.item.english }}</strong></p>
              </template>
              <div v-else lang="en">{{ question.item.english }}</div>
              <p v-if="question.item.chinese" lang="zh-CN">{{ question.item.chinese }}</p>
              <div class="practice-answer-actions">
                <RouterLink v-if="question.item.origin" class="bare-link practice-origin" :to="{path:'/study/'+question.item.origin.videoId,query:{at:question.item.origin.startMs,track:question.item.origin.trackId}}">
                  {{ question.item.origin.videoTitle }}<template v-if="question.item.origin.startMs != null"> · {{ timestamp(question.item.origin.startMs) }}</template>
                </RouterLink>
                <UiButton v-if="statuses[question.id]==='incorrect' || statuses[question.id]==='unknown'" variant="ghost" size="small" @click="openLearning(question)">学习提升</UiButton>
              </div>
            </div>
          </div>
        </section>
      </div>
    </div>
    <div v-if="display==='multiple' && questions.length>batchSize" class="batch-nav">
      <UiButton variant="icon" aria-label="上一组" :disabled="!batchStart" @click="goTo(batchStart-batchSize)"><ChevronLeft :size="16"/></UiButton>
      第 {{batchStart+1}}–{{batchEnd}} 题
      <UiButton variant="icon" aria-label="下一组" :disabled="batchEnd===questions.length" @click="goTo(batchEnd)"><ChevronRight :size="16"/></UiButton>
    </div>
  </section>

  <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
    @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @playing="followPlayback"
    @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />

  <UiDialog v-model="showLayout" title="答题布局">
    <div class="layouts">
      <div role="group" aria-label="题目展示" class="layout-group">
        <button :aria-pressed="display==='single'" @click="display='single'">单题</button>
        <button :aria-pressed="display==='multiple'" @click="display='multiple'">多题</button>
      </div>
      <div v-if="display==='single'" role="group" aria-label="单题布局" class="layout-group">
        <button :aria-pressed="layout==='horizontal'" @click="layout='horizontal'"><Columns2 :size="22"/>左右</button>
        <button :aria-pressed="layout==='vertical'" @click="layout='vertical'"><Rows2 :size="22"/>上下</button>
      </div>
      <div v-else role="group" aria-label="多题布局" class="layout-group">
        <button v-for="(value,index) in ['单栏','双栏','三栏']" :key="value" :aria-pressed="columns===index+1" @click="columns=index+1">
          <component :is="[Square,Columns2,Columns3][index]" :size="21"/>{{value}}
        </button>
      </div>
      <small class="muted">窗口较窄时自动减少栏数。</small>
    </div>
  </UiDialog>
  <UiDialog v-model="showSummary" title="自测概要">
    <div class="summary">
      <h3>{{ round.summary.title }}</h3>
      <p class="muted">{{types}} · 共 {{ questions.length }} 题<span v-if="round.summary.requested>questions.length">（计划 {{round.summary.requested}} 题）</span></p>
      <div class="breakdown">
        <div class="chart" :style="{background:chart}" role="img" :aria-label="'正确率 '+accuracy">
          <div><strong>{{accuracy}}</strong><small class="muted">正确率</small></div>
        </div>
        <div class="totals">
          <div v-for="part in stats" :key="part.label"><i :style="{background:part.color}"/>{{part.label}}<b>{{part.items.length}}</b></div>
          <div><Star :size="13" class="gold" fill="currentColor"/>已收藏<b>{{ favorites.size }}</b></div>
        </div>
      </div>
      <small class="muted">正确率只计算已判定的题目，认识计为答对。点击题号可以回顾。</small>
      <div v-for="part in stats.filter(s=>s.items.length)" :key="part.label" class="review-group">
        <span>{{part.label}}</span>
        <div>
          <button v-for="item in part.items" :key="item.index" :aria-label="'查看第 '+(item.index+1)+' 题'" @click="goTo(item.index)">
            {{item.index+1}}<Star v-if="favorites.has(item.index+1)" class="gold" fill="currentColor" :size="10"/>
          </button>
        </div>
      </div>
    </div>
    <template #footer>
      <UiButton variant="ghost" :disabled="writing || !!saveError" @click="emit('settings',true)">抽题记录</UiButton>
      <UiButton variant="ghost" :disabled="writing || !!saveError" @click="emit('settings')">新建自测</UiButton>
      <UiButton variant="primary" @click="showSummary=false">{{ finished ? '回顾答题' : '继续答题' }}</UiButton>
    </template>
  </UiDialog>
  <PracticeLearningDialog v-if="learning" v-model="showLearning" :item="learning.item" :response="responses[learning.id]" :fallback-focus="learningFocus" />
</template>

<style scoped>
.practice-exam { display:flex; flex-direction:column; width:100%; height:100%; min-height:0; background:var(--surface); }
.practice-exam.is-focus { position:fixed; inset:0; height:100dvh; z-index:30; padding:env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left); }
:global(.workspace:has(.practice-exam.is-focus) .rail), :global(.workspace:has(.practice-exam.is-focus) .desktop-tabs) { visibility:hidden; }
.exam-toolbar { position:relative; display:grid; grid-template-columns:78px minmax(0,1fr) 78px; align-items:center; padding:10px clamp(10px,2vw,26px); gap:8px; }
.tools,.arrows,.question-head { display:flex; align-items:center; gap:4px; }
.summary-trigger { justify-self:end; }
.exam-label { text-align:center; min-width:0; }
.exam-label h1 { font-size:1.03rem; line-height:1.45; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.progress-line,.batch-nav,.question-head { font-variant-numeric:tabular-nums; font-size:.8rem; color:var(--muted); }
.progress-line { grid-column:1/-1; display:flex; align-items:center; gap:14px; }
.batch-nav { display:flex; justify-content:center; align-items:center; gap:12px; padding:4px; border-top:1px solid var(--border); }
.completion-bar { flex:1; height:5px; background:var(--border); overflow:hidden; border-radius:6px; }
.completion-bar div { height:100%; background:var(--accent-fill); transition:width .18s; }
.exam-notice { padding:8px 16px; }
.exam-content { container-name:exam; container-type:inline-size; --nav:180px; min-height:0; flex:1; display:flex; position:relative; }
.question-navigator { flex:0 0 var(--nav); width:var(--nav); }
.fold { display:grid; place-items:center; position:absolute; top:50%; transform:translateY(-50%); left:0; height:56px; width:19px; border:1px solid var(--border); border-left:0; background:var(--surface); border-radius:0 9px 9px 0; z-index:3; color:var(--muted); }
.expanded .fold { left:var(--nav); }
.fold:hover { background:var(--soft); color:var(--text); }
.exam-questions { flex:1; display:grid; grid-template-rows:minmax(0,1fr); min-width:0; min-height:0; overflow:auto; overscroll-behavior:contain; container-type:inline-size; padding-inline:20px 4px; }
.exam-questions.exam-multiple { grid-template-rows:none; grid-auto-rows:4px; grid-template-columns:repeat(var(--columns),minmax(0,1fr)); align-content:start; align-items:start; column-gap:12px; padding:12px 14px 12px 24px; background:var(--soft); }
.exam-split { min-width:0; min-height:0; display:grid; background:var(--surface); }
.exam-horizontal { grid-template-columns:minmax(0,var(--exam-split)) 8px minmax(0,1fr); grid-template-rows:minmax(0,1fr); }
.exam-vertical { grid-template-columns:minmax(0,1fr); grid-template-rows:minmax(0,var(--exam-split)) 8px minmax(0,1fr); }
.exam-inline { display:block; border-radius:12px; padding:clamp(14px,1.5vw,24px); overflow-wrap:anywhere; }
.exam-inline .practice-prompt:focus { outline:none; }
.exam-question-pane,.exam-answer-pane { padding:clamp(15px,2.5vw,38px); min-height:0; min-width:0; overflow:auto; }
.exam-inline .exam-question-pane,.exam-inline .exam-answer-pane { overflow:visible; padding:0; }
.exam-inline .exam-answer-pane { margin-top:14px; }
.exam-inline .practice-prompt { margin-top:8px; font-size:1.1rem; }
.question-head { min-height:36px; }
.question-head > span { margin-right:3px; }
.arrows { margin-left:auto; }
.gold { color:#bc8118; }
.exam-splitter { display:grid; place-items:center; touch-action:none; cursor:col-resize; background:linear-gradient(90deg,transparent 3px,var(--border) 3px 4px,transparent 4px); }
.exam-vertical .exam-splitter { cursor:row-resize; background:linear-gradient(transparent 3px,var(--border) 3px 4px,transparent 4px); }
.exam-splitter::after { content:''; width:3px; height:36px; border-radius:2px; background:var(--strong-border); }
.exam-vertical .exam-splitter::after { width:36px; height:3px; }
.exam-splitter:hover::after,.exam-splitter:focus-visible::after { background:var(--accent-fill); }
.practice-prompt { font-size:clamp(1.16rem,1.65vw,1.63rem); line-height:1.55; white-space:pre-line; overflow-wrap:anywhere; margin:19px 0 7px; }
.exam-question-instruction { font-size:.86rem; margin-top:8px; }
.practice-answer { padding:12px; margin-top:15px; background:var(--soft); display:grid; gap:4px; white-space:pre-line; overflow-wrap:anywhere; }
.practice-answer-status { font-size:.88rem; }
[data-status='correct'] .practice-answer-status,[data-status='known'] .practice-answer-status { color:var(--success); }
[data-status='incorrect'] .practice-answer-status,[data-status='unknown'] .practice-answer-status { color:var(--danger); }
.practice-answer-actions { display:flex; flex-wrap:wrap; gap:7px; align-items:center; }
.practice-listening { display:grid; justify-items:start; gap:7px; margin-top:14px; }
.listening-incorrect { color:var(--danger); }
.listening-reference { color:var(--success); }
.practice-origin { font-size:.85rem; width:fit-content; }
.layouts { display:grid; gap:16px; }
.layout-group { display:flex; gap:6px; padding:4px; background:var(--soft); border-radius:12px; }
.layout-group button { flex:1; display:flex; flex-wrap:wrap; align-items:center; justify-content:center; gap:9px; padding:12px 4px; color:var(--muted); border-radius:9px; }
.layout-group button[aria-pressed=true] { background:var(--surface); box-shadow:0 1px 5px #0002; color:var(--accent-ink); font-weight:650; }
.summary { overflow-wrap:anywhere; }
.summary p { font-size:.87rem; margin-top:5px; }
.breakdown { padding:24px 0; display:flex; align-items:center; justify-content:space-evenly; flex-wrap:wrap; gap:20px; }
.chart { border-radius:50%; display:grid; place-items:center; width:142px; aspect-ratio:1; }
.chart > div { width:80%; aspect-ratio:1; border-radius:50%; background:var(--surface); display:grid; align-content:center; justify-items:center; }
.chart strong { font-size:1.65rem; }
.totals { display:grid; gap:9px; min-width:160px; }
.totals div { display:flex; gap:10px; align-items:center; font-size:.88rem; }
.totals i { border-radius:3px; width:12px; height:12px; }
.totals b { margin-left:auto; }
.review-group { border-top:1px solid var(--border); padding-top:13px; margin-top:15px; font-size:.87rem; }
.review-group div { display:flex; flex-wrap:wrap; gap:5px; margin-top:7px; }
.review-group button { display:inline-flex; align-items:center; justify-content:center; gap:3px; padding:6px; min-width:32px; background:var(--soft); border-radius:6px; }
.review-group button:hover { background:var(--accent-wash); }
@container (max-width:670px) {
  .exam-split:not(.exam-inline) { display:block; overflow:auto; }
  .exam-splitter { display:none; }
  .exam-answer-pane,.exam-question-pane { overflow:visible; padding:14px 12px; }
}
@container exam (max-width:1120px) {
  .expanded > .exam-questions.exam-multiple { grid-template-columns:repeat(min(2,var(--columns)),minmax(0,1fr)); }
}
@container exam (max-width:940px) {
  .exam-questions.exam-multiple { grid-template-columns:repeat(min(2,var(--columns)),minmax(0,1fr)); }
}
@container exam (max-width:820px) {
  .expanded > .exam-questions.exam-multiple { grid-template-columns:minmax(0,1fr); }
}
@container exam (max-width:640px) {
  .exam-questions.exam-multiple { grid-template-columns:minmax(0,1fr); }
}
@media (max-width:760px) {
  .question-navigator { position:absolute; inset:0 auto 0 0; z-index:3; box-shadow:4px 0 16px #0001; }
  .shade { position:absolute; inset:0; z-index:2; background:#0002; }
  .exam-toolbar { grid-template-columns:70px minmax(0,1fr) 40px; padding:6px; }
  .exam-label h1 { font-size:.94rem; }
  .exam-content { --nav:192px; }
}
</style>
