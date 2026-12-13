<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ArrowLeft, ArrowRight, ChartNoAxesColumn, CircleCheck, ClipboardCheck, Eye, FileText, LayoutList, RotateCcw, Settings2, SquarePen, Square, Volume2 } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import TableHead from '../../components/TableHead.vue'
import { sortTableRows, tableWidth } from '../../components/tableSorting'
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
import { answerLabels, questionLabels, saveRound, type AnswerStatus, type RoundState, type SavedRound } from './practiceRounds'
import type { PracticeCard } from './practiceSources'

const props=defineProps<{ round: SavedRound; retrying?: boolean }>()
const emit=defineEmits<{ settings: [records?: boolean]; again: [] }>()
const session=useSession()
const position=ref(props.round.state.position)
const finished=ref(props.round.summary.submitted)
const responses=ref({...props.round.state.responses})
const statuses=ref({...props.round.state.statuses})
type Panel = 'instructions' | 'answer' | 'overview' | 'analysis' | 'results'
const panel=ref<Panel>(finished.value ? 'results' : 'answer')
const showNavigator=ref(true)
const showLayout=ref(false)
const display=ref<'single'|'multiple'>('single')
const questionList=ref<HTMLElement>()
const layout=ref<'horizontal'|'vertical'>('horizontal')
const split=ref(51)
const examNav = [
  { key:'instructions', label:'考生须知', icon:FileText },
  { key:'answer', label:'答题页面', icon:SquarePen },
  { key:'overview', label:'题目总览', icon:LayoutList },
] as const
const resultNav = [
  { key:'analysis', label:'整体分析', icon:ChartNoAxesColumn },
  { key:'results', label:'练习结果', icon:ClipboardCheck },
] as const
const panelHeadings: Record<Panel,string> = {
  instructions:'practice-instructions-title', answer:'practice-question-title', overview:'practice-overview-round',
  analysis:'practice-analysis-title', results:'practice-results-title',
}
const overviewColumns = [
  { key:'number', label:'序号' }, { key:'type', label:'题型' },
  { key:'prompt', label:'题干' }, { key:'status', label:'作答状态' },
]
const overviewOrder=ref('number,asc')
const overviewWidths=ref([76,126,270,108])
const analysisColumns = [
  { key:'label', label:'题型' }, { key:'total', label:'总题数' }, { key:'correct', label:'答对 / 认识' },
  { key:'incorrect', label:'答错 / 不认识' }, { key:'revealed', label:'看过答案' }, { key:'unanswered', label:'未作答' },
] as const
const analysisOrder=ref('')
const analysisWidths=ref([138,90,114,126,100,90])
const learning=shallowRef<PracticeQuestion>()
const learningFocus=shallowRef<HTMLElement>()
const showLearning=ref(false)
const writing=ref(false)
const finishing=ref(false)
const saveError=ref('')
let revision=props.round.revision
let pending: RoundState | undefined
const questions=props.round.questions
const immediate=props.round.summary.judgeMode==='IMMEDIATE'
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

watch([position,panel,display],stopListening)
onBeforeUnmount(stopListening)
const displayedQuestions=computed(() => display.value==='single' ? [{ question:questions[position.value], index:position.value }]
  : questions.map((question,index)=>({question,index})))
const overviewRows=computed(() => sortTableRows(questions.map((question,index)=>({
  question, index, number:index+1, type:questionLabels[question.mode], prompt:question.prompt,
  status:answerLabels[statuses.value[question.id]] ?? '未作答',
})),overviewOrder.value,(row,key)=>row[key as 'number'|'type'|'prompt'|'status']))
const processed=computed(() => Object.keys(statuses.value).length)
const unanswered=computed(() => questions.length-processed.value)
const analysis=computed(() => Object.entries(questionLabels).map(([mode,label]) => {
  const items=questions.filter(item=>item.mode===mode)
  return {
    label, total:items.length,
    correct:items.filter(item=>['correct','known'].includes(statuses.value[item.id])).length,
    incorrect:items.filter(item=>['incorrect','unknown'].includes(statuses.value[item.id])).length,
    revealed:items.filter(item=>statuses.value[item.id]==='revealed').length,
    unanswered:items.filter(item=>!statuses.value[item.id]).length,
  }
}).filter(item=>item.total))
const analysisRows=computed(() => sortTableRows(analysis.value,analysisOrder.value,
  (row,key)=>row[key as (typeof analysisColumns)[number]['key']]))
const summary=computed(() => {
  const totals = new Map<AnswerStatus,number>()
  for (const state of Object.values(statuses.value)) totals.set(state,(totals.get(state) ?? 0)+1)
  return [...Object.entries(answerLabels).filter(([key])=>key!=='submitted')
    .map(([key,label])=>({label,count:totals.get(key as AnswerStatus) ?? 0})),
  {label:'未作答',count:unanswered.value}].filter(item=>item.count>0)
})
const instructions = {
  'en-zh':'选择最匹配的中文意思。',
  'zh-en':'选择最匹配的英文。',
  fill:'根据中文和首字母，输入完整英文。',
  self:'先回想这段英文的意思，再判断自己是否认识。',
  'listen-word':'播放发音后，输入听到的英文单词。',
  'listen-line':'播放字幕对应的原声，按听到的顺序写出台词。大小写和句末标点不影响判题。',
}

function remember(complete = false) {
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
      if (saved.summary.submitted) {
        finished.value=true
        finishing.value=false
        openPanel('results')
      }
    }
  } catch(error) {
    saveError.value=errorText(error)
  } finally { writing.value=false }
}
function openPanel(target: Panel) {
  panel.value=target
  void nextTick(()=>{
    const heading=document.getElementById(panelHeadings[target])
    if (target==='answer' && display.value==='multiple') {
      heading?.focus({preventScroll:true})
      scrollToCurrentQuestion()
    } else heading?.focus()
  })
}
function scrollToCurrentQuestion() {
  const list=questionList.value
  const current=list?.querySelector('[data-current-question]')
  if (!list || !current) return
  list.scrollTop+=current.getBoundingClientRect().top-list.getBoundingClientRect().top-list.clientTop
}
watch(display, mode=>{
  if (mode==='multiple') scrollToCurrentQuestion()
}, {flush:'post'})
function goTo(index: number) {
  if (finishing.value || index<0 || index>=questions.length) return
  const changed=position.value!==index
  position.value=index
  openPanel('answer')
  if (changed && !finished.value) remember()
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
  if (statuses.value[item.id]==='submitted') delete statuses.value[item.id]
  responses.value[item.id]=value
}
function grade(index: number, answer: string) {
  const item=questions[index]
  if (finishing.value || showAnswer(item) || !answer.trim()) return
  position.value=index
  responses.value[item.id]=answer
  const result=immediate ? outcome(item,answer) : 'submitted'
  statuses.value[item.id]=result
  if (isListeningMode(item.mode)) stopListening()
  remember()
  if (result==='unknown' || result==='incorrect' && !isListeningMode(item.mode)) openLearning(item)
}
function openLearning(item: PracticeQuestion) {
  learning.value=item
  void nextTick(()=>{
    learningFocus.value=document.getElementById(panelHeadings.answer) ?? undefined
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
function finish() {
  if (writing.value || saveError.value || finished.value) return
  finishing.value=true
  for (const item of questions) {
    if (statuses.value[item.id]==='submitted') statuses.value[item.id]=outcome(item,responses.value[item.id])
  }
  remember(true)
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
  <section class="practice-exam" :class="{'has-question-list':panel==='answer' && display==='multiple'}" aria-label="正式答题">
    <nav class="exam-navigation" aria-label="自我检测导航">
      <button v-for="item in examNav" :key="item.key" type="button" :aria-current="panel===item.key ? 'page' : undefined"
        :disabled="finishing" @click="item.key==='answer' ? goTo(position) : openPanel(item.key)">
        <component :is="item.icon" :size="17" aria-hidden="true" /> {{ item.label }}
      </button>
      <template v-if="finished">
        <button v-for="item in resultNav" :key="item.key" type="button" :aria-current="panel===item.key ? 'page' : undefined"
          @click="openPanel(item.key)">
          <component :is="item.icon" :size="17" aria-hidden="true" /> {{ item.label }}
        </button>
      </template>
    </nav>

    <div class="exam-main">
      <header class="exam-toolbar">
        <div class="exam-toolbar-left">
          <UiButton :disabled="writing || finishing || !!saveError" @click="emit('settings')"><ArrowLeft :size="16" /> 返回设置</UiButton>
          <UiButton v-if="panel==='answer'" title="设置答题布局" @click="showLayout=true"><Settings2 :size="16" /> 答题布局</UiButton>
        </div>
        <div class="exam-label">
          <h1>{{ round.summary.title }}</h1>
          <span class="muted">{{ finished ? '已完成' : immediate ? '边做边判题' : '提交后判题' }} · 已处理 {{ processed }} / {{ questions.length }} 题</span>
        </div>
        <div class="exam-toolbar-actions">
          <template v-if="panel==='answer'">
            <UiButton :disabled="position===0 || finishing" @click="goTo(position-1)">上一题</UiButton>
            <UiButton :variant="position+1<questions.length ? 'primary' : 'default'" :disabled="position+1===questions.length || finishing"
              @click="goTo(position+1)">下一题</UiButton>
            <UiButton v-if="!finished" :variant="position+1===questions.length ? 'primary' : 'default'" :disabled="finishing"
              @click="openPanel('overview')">结束练习</UiButton>
          </template>
          <template v-else-if="panel==='overview' && !finished">
            <UiButton :disabled="finishing" @click="goTo(position)">继续答题</UiButton>
            <UiButton variant="primary" :disabled="writing || finishing || !!saveError" @click="finish">提交练习</UiButton>
          </template>
          <UiButton v-else-if="panel==='instructions'" variant="primary" :disabled="finishing" @click="goTo(position)">
            {{ finished ? '回顾答题' : '继续答题' }} <ArrowRight :size="15" />
          </UiButton>
        </div>
      </header>

      <div v-if="saveError" class="exam-notice error-text" role="alert">{{ saveError }}
        <UiButton variant="ghost" size="small" @click="persist">重试保存</UiButton>
        <UiButton variant="ghost" size="small" @click="emit('settings',true)">返回抽题记录</UiButton>
      </div>
      <span v-if="writing" class="sr-only" role="status">正在保存作答…</span>

      <section v-if="panel==='instructions'" class="exam-document" aria-labelledby="practice-instructions-title">
        <h2 id="practice-instructions-title" tabindex="-1">考生须知</h2>
        <dl class="exam-rules">
          <div><dt>本轮题量</dt><dd>{{ questions.length }} 题<span v-if="questions.length<round.summary.requested" class="muted">（设定 {{ round.summary.requested }} 题）</span></dd></div>
          <div><dt>题型</dt><dd>{{ analysis.map(item=>item.label+' '+item.total+' 题').join('、') }}</dd></div>
          <div><dt>判题方式</dt><dd>{{ immediate ? '边做边判题。答错或选「不认识」时会打开学习提升。' : '提交练习后统一判题，提交前可返回修改已确认的答案。' }}</dd></div>
          <div><dt>查看答案</dt><dd>提前查看答案的题目会记为「看过答案」。</dd></div>
          <div><dt>作答记录</dt><dd>可以从自我检测的抽题记录继续未完成的练习。</dd></div>
        </dl>
      </section>

      <section v-else-if="panel==='overview'" class="exam-overview fill-table-stack" aria-labelledby="practice-overview-round">
        <div class="exam-section-heading">
          <h2 id="practice-overview-round" tabindex="-1">题目总览</h2>
          <p class="muted">共 {{ questions.length }} 题，{{ unanswered }} 题未作答。</p>
        </div>
        <div class="table-wrap fill-table-region" tabindex="0" role="region" aria-label="题目总览表格">
          <table class="data-table workspace-table" :style="tableWidth(overviewWidths)">
            <colgroup><col v-for="(width,index) in overviewWidths" :key="index" :style="{width:width+'px'}" /></colgroup>
            <thead><tr>
              <TableHead v-for="(column,index) in overviewColumns" :key="column.key" :label="column.label" :column="column.key"
                :order="overviewOrder" :width="overviewWidths[index]" @sort="overviewOrder=$event" @resize="overviewWidths[index]=$event" />
            </tr></thead>
            <tbody><tr v-for="row in overviewRows" :key="row.question.id">
              <td>{{ row.number }}</td>
              <td>{{ row.type }}</td>
              <td><button type="button" class="bare-link exam-table-question" :disabled="finishing" @click="goTo(row.index)">{{ row.prompt }}</button></td>
              <td><span class="exam-table-status" :data-status="statuses[row.question.id]">{{ row.status }}</span></td>
            </tr></tbody>
          </table>
        </div>
      </section>

      <div v-else-if="panel==='answer'" class="exam-content" :class="{'with-navigator':showNavigator}">
        <PracticeQuestionNavigator v-if="showNavigator" :questions="questions" :position="position" :statuses="statuses" @navigate="goTo" />
        <div ref="questionList" class="exam-questions" :class="{'exam-multiple':display==='multiple'}"
          :role="display==='multiple' ? 'region' : undefined" :aria-label="display==='multiple' ? '题目列表' : undefined">
          <section v-for="{question,index} in displayedQuestions" :key="question.id" class="exam-split"
            :class="display==='multiple' ? 'exam-inline' : 'exam-'+layout"
            :style="display==='single' ? { '--exam-split':split+'%' } : undefined"
            :data-current-question="index===position ? '' : undefined"
            :aria-labelledby="index===position ? 'practice-question-title' : 'practice-question-'+index">
            <div class="exam-question-pane">
              <div v-if="display==='single'" class="exam-pane-title"><h2>题目描述</h2><span class="muted">第 {{ index+1 }} / {{ questions.length }} 题 · {{ questionLabels[question.mode] }}</span></div>
              <h3 :id="index===position ? 'practice-question-title' : 'practice-question-'+index" class="practice-prompt" tabindex="-1">
                <span v-if="display==='multiple'" class="exam-question-number">{{ index+1 }}.</span>
                {{ display==='multiple' ? ' ' : '' }}<span :lang="question.mode==='en-zh' || question.mode==='self' ? 'en' : 'zh-CN'">{{ question.prompt }}</span>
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
                <UiButton v-if="!finished" variant="ghost" :disabled="showAnswer(question) || finishing" @click="reveal(index)"><Eye :size="16" /> 查看答案</UiButton>
              </PracticeAnswerSheet>
              <p v-if="statuses[question.id]==='submitted'" class="exam-question-instruction muted">已记录本题答案，提交练习后查看判题结果。</p>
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

      <section v-else-if="panel==='analysis'" class="exam-overview fill-table-stack" aria-labelledby="practice-analysis-title">
        <div class="exam-section-heading"><h2 id="practice-analysis-title" tabindex="-1">整体分析</h2></div>
        <div class="table-wrap fill-table-region" tabindex="0" role="region" aria-label="题型作答统计">
          <table class="data-table workspace-table" :style="tableWidth(analysisWidths)">
            <colgroup><col v-for="(width,index) in analysisWidths" :key="index" :style="{width:width+'px'}" /></colgroup>
            <thead><tr>
              <TableHead v-for="(column,index) in analysisColumns" :key="column.key" :label="column.label" :column="column.key"
                :order="analysisOrder" :width="analysisWidths[index]" @sort="analysisOrder=$event" @resize="analysisWidths[index]=$event" />
            </tr></thead>
            <tbody><tr v-for="item in analysisRows" :key="item.label">
              <th scope="row">{{ item.label }}</th><td>{{ item.total }}</td><td>{{ item.correct }}</td>
              <td>{{ item.incorrect }}</td><td>{{ item.revealed }}</td><td>{{ item.unanswered }}</td>
            </tr></tbody>
          </table>
        </div>
      </section>

      <section v-else class="exam-document practice-results" aria-labelledby="practice-results-title">
        <div class="practice-completion">
          <CircleCheck :size="44" :stroke-width="1.5" aria-hidden="true" />
          <h2 id="practice-results-title" tabindex="-1">练习小结</h2>
          <p class="muted">本轮 {{ questions.length }} 题</p>
          <dl class="practice-totals">
            <div v-for="item in summary" :key="item.label"><dt>{{ item.label }}</dt><dd>{{ item.count }}</dd></div>
          </dl>
          <UiButton variant="primary" :disabled="retrying" @click="emit('again')"><RotateCcw :size="16" /> 再练一次</UiButton>
        </div>
        <div class="practice-review-list">
          <h3>回顾答案</h3>
          <details v-for="(item,index) in questions" :key="item.id" class="practice-review">
            <summary><span>{{ index+1 }}. {{ item.prompt }}</span><small class="exam-table-status" :data-status="statuses[item.id]">{{ answerLabels[statuses[item.id]] || '未作答' }}</small></summary>
            <div><strong lang="en">{{ item.item.english }}</strong><p lang="zh-CN">{{ item.item.chinese }}</p>
              <p v-if="responses[item.id] && statuses[item.id]==='incorrect'" class="muted">你的答案 · {{ responses[item.id] }}</p>
              <RouterLink v-if="item.item.origin" class="bare-link practice-origin" :to="{path:'/study/'+item.item.origin.videoId,query:{at:item.item.origin.startMs,track:item.item.origin.trackId}}">{{ item.item.origin.videoTitle }}</RouterLink>
            </div>
          </details>
        </div>
      </section>
    </div>
  </section>

  <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
    @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @playing="followPlayback"
    @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />

  <UiDialog v-model="showLayout" title="答题布局">
    <div class="exam-layout-options">
      <div class="exam-layout-row"><span>题目展示</span><div class="segmented" role="group" aria-label="题目展示">
        <button type="button" :class="{ selected:display==='single' }" :aria-pressed="display==='single'" @click="display='single'">单题</button>
        <button type="button" :class="{ selected:display==='multiple' }" :aria-pressed="display==='multiple'" @click="display='multiple'">多题</button>
      </div></div>
      <div class="exam-layout-row"><span>布局方式</span><div class="segmented" role="group" aria-label="布局方式">
        <button type="button" :class="{ selected:layout==='horizontal' }" :aria-pressed="layout==='horizontal'" :disabled="display!=='single'" @click="layout='horizontal'">横向</button>
        <button type="button" :class="{ selected:layout==='vertical' }" :aria-pressed="layout==='vertical'" :disabled="display!=='single'" @click="layout='vertical'">纵向</button>
      </div></div>
      <label class="exam-layout-row"><span>显示题号侧栏</span><input v-model="showNavigator" type="checkbox" /></label>
    </div>
  </UiDialog>
  <PracticeLearningDialog v-if="learning" v-model="showLearning" :item="learning.item" :response="responses[learning.id]" :fallback-focus="learningFocus" />
</template>

<style scoped>
.practice-exam { width:100%; min-height:0; height:100%; display:grid; grid-template-columns:145px minmax(0,1fr); background:var(--page); }
.exam-navigation { display:flex; flex-direction:column; gap:3px; border-right:1px solid var(--border); background:var(--sidebar); padding:12px 7px; }
.exam-navigation button { display:flex; align-items:center; gap:9px; padding:12px 10px; text-align:left; white-space:nowrap; color:var(--muted); font-weight:550; border-radius:5px; }
.exam-navigation button:hover { background:var(--hover); }
.exam-navigation button[aria-current] { color:var(--accent-ink); background:var(--accent-wash); }
.exam-main { display:flex; flex-direction:column; min-width:0; min-height:0; container-type:inline-size; }
.exam-toolbar { display:grid; grid-template-columns:minmax(min-content,1fr) minmax(146px,auto) minmax(min-content,1fr); align-items:center; justify-items:center; gap:12px; min-height:76px; padding:12px 19px; border-bottom:1px solid var(--border); background:var(--surface); }
.exam-toolbar-left,.exam-toolbar-actions { display:flex; align-items:center; flex-wrap:wrap; gap:7px; }
.exam-toolbar-left { justify-self:start; }
.exam-toolbar-actions { justify-self:end; justify-content:flex-end; }
.exam-toolbar :deep(button) { white-space:nowrap; }
.exam-label { max-width:350px; text-align:center; overflow-wrap:anywhere; }
.exam-label h1 { font-size:1.13rem; line-height:1.25; margin-bottom:2px; }
.exam-label span { font-size:.82rem; }
.exam-notice { padding:6px 16px; background:var(--surface); border-bottom:1px solid var(--border); }
.exam-content { min-height:0; flex:1; display:grid; grid-template-columns:minmax(0,1fr); gap:9px; padding:10px; }
.exam-content.with-navigator { grid-template-columns:clamp(196px,23%,245px) minmax(0,1fr); }
.exam-questions { min-height:0; min-width:0; display:grid; }
.exam-questions.exam-multiple {
  display:flex; flex-direction:column; overflow:auto; overscroll-behavior-y:contain;
  background:var(--surface); border:1px solid var(--border);
}
.exam-split { min-height:0; min-width:0; display:grid; gap:0; }
.exam-split.exam-horizontal { grid-template-columns:minmax(0,var(--exam-split)) 8px minmax(0,1fr); grid-template-rows:minmax(0,1fr); }
.exam-split.exam-vertical { grid-template-columns:minmax(0,1fr); grid-template-rows:minmax(0,var(--exam-split)) 8px minmax(0,1fr); }
.exam-split.exam-inline {
  display:block; flex:none; padding:clamp(15px,2vw,26px); border-bottom:1px solid var(--border);
}
.exam-split.exam-inline:last-child { border-bottom:0; }
.exam-inline[data-current-question] { box-shadow:inset 2px 0 var(--accent-fill); }
.exam-question-pane,.exam-answer-pane { min-width:0; min-height:0; overflow:auto; background:var(--surface); border:1px solid var(--border); padding:clamp(12px,1.8vw,24px); }
.exam-inline .exam-question-pane,.exam-inline .exam-answer-pane { overflow:visible; padding:0; border:0; background:transparent; }
.exam-inline .exam-answer-pane { margin-top:14px; }
.exam-inline .practice-prompt { margin-top:0; font-size:clamp(1rem,1.45vw,1.23rem); }
.exam-question-number { margin-inline-end:.5em; font-variant-numeric:tabular-nums; }
.exam-pane-title { display:flex; align-items:baseline; flex-wrap:wrap; gap:4px 12px; padding-bottom:11px; border-bottom:1px solid var(--border); }
.exam-pane-title h2 { font-size:1.03rem; font-weight:650; }
.exam-pane-title span { margin-left:auto; font-size:.78rem; }
.exam-splitter { display:grid; place-items:center; border-radius:4px; touch-action:none; cursor:col-resize; }
.exam-vertical .exam-splitter { cursor:row-resize; }
.exam-splitter::after { content:''; width:2px; height:26px; border-radius:2px; background:var(--strong-border); }
.exam-vertical .exam-splitter::after { width:26px; height:2px; }
.exam-splitter:hover,.exam-splitter:focus-visible { background:var(--accent-wash); }
.exam-splitter:hover::after,.exam-splitter:focus-visible::after { background:var(--accent-fill); }
.practice-prompt { font-size:clamp(1.16rem,1.65vw,1.63rem); line-height:1.55; white-space:pre-line; overflow-wrap:anywhere; margin:19px 0 7px; }
.exam-question-instruction { font-size:.86rem; margin-top:8px; }
.practice-answer { padding:12px; margin-top:15px; background:var(--soft); display:grid; gap:4px; white-space:pre-line; overflow-wrap:anywhere; }
.practice-answer-status,.exam-table-status { font-size:.88rem; }
[data-status='correct'] .practice-answer-status,[data-status='known'] .practice-answer-status,.exam-table-status:is([data-status='correct'],[data-status='known']) { color:var(--success); }
[data-status='incorrect'] .practice-answer-status,[data-status='unknown'] .practice-answer-status,.exam-table-status:is([data-status='incorrect'],[data-status='unknown']) { color:var(--danger); }
.practice-answer-actions { display:flex; flex-wrap:wrap; gap:7px; align-items:center; }
.practice-listening { display:grid; justify-items:start; gap:7px; margin-top:14px; }
.listening-incorrect { color:var(--danger); }
.listening-reference { color:var(--success); }
.practice-origin { font-size:.85rem; width:fit-content; }
.exam-document,.exam-overview { min-height:0; flex:1; margin:10px; padding:clamp(14px,2vw,24px); border:1px solid var(--border); background:var(--surface); overflow:auto; }
.exam-document h2,.exam-section-heading h2 { font-size:1.16rem; }
.exam-document .table-wrap { margin-top:16px; }
.exam-section-heading { padding-bottom:13px; }
.exam-section-heading p { font-size:.86rem; margin-top:5px; }
.exam-table-question { text-align:start; max-width:100%; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.exam-rules { margin-top:16px; max-width:760px; }
.exam-rules div { display:grid; gap:9px; grid-template-columns:105px minmax(0,1fr); border-top:1px solid var(--border); padding:12px 0; }
.exam-rules dt { font-weight:650; }
.exam-rules dd { margin:0; }
.practice-completion { display:grid; justify-items:center; gap:8px; text-align:center; padding:clamp(16px,4vh,38px) 0 25px; }
.practice-completion > svg { color:var(--success); margin-bottom:4px; }
.practice-totals { display:flex; justify-content:center; flex-wrap:wrap; gap:1px; margin:5px 0 12px; }
.practice-totals div { display:grid; min-width:86px; gap:4px; padding:9px 13px; background:var(--soft); }
.practice-totals dt { color:var(--muted); font-size:.82rem; }
.practice-totals dd { margin:0; font-weight:670; font-size:1.22rem; }
.practice-review-list { max-width:960px; margin:0 auto; }
.practice-review-list h3 { margin:0 0 8px; font-size:1.03rem; }
.practice-review { border-top:1px solid var(--border); padding:10px 0; overflow-wrap:anywhere; }
.practice-review summary small { margin-inline-start:8px; }
.practice-review div { margin-top:6px; white-space:pre-line; }
.exam-layout-options { display:grid; gap:12px; }
.exam-layout-row { min-height:37px; display:flex; align-items:center; justify-content:space-between; gap:12px; }
.exam-layout-row .segmented button { min-width:56px; }
@container (max-width:950px) {
  .exam-toolbar { grid-template-columns:minmax(0,1fr) minmax(0,1fr); min-height:0; }
  .exam-toolbar .exam-label { grid-area:1 / 1 / 2 / -1; }
}
@container (max-width:810px) {
  .exam-split.exam-horizontal { grid-template-columns:minmax(0,1fr); grid-template-rows:auto auto; gap:8px; }
  .exam-horizontal .exam-splitter { display:none; }
  .exam-questions { overflow:auto; align-content:start; }
}
@media(max-width:740px) {
  .practice-exam { display:flex; flex-direction:column; height:auto; min-height:100%; }
  .practice-exam.has-question-list { height:100%; }
  .has-question-list .exam-main { flex:1; }
  .exam-navigation { flex-direction:row; overflow:auto; gap:2px; padding:4px; border-right:0; border-bottom:1px solid var(--border); }
  .exam-navigation button { padding:9px 7px; font-size:.84rem; }
  .exam-toolbar { padding:8px; gap:8px; }
  .exam-toolbar-left,.exam-toolbar-actions { gap:4px; }
  .exam-toolbar :deep(.ui-button) { min-height:32px; padding-inline:6px; font-size:.78rem; }
  .exam-content.with-navigator { grid-template-columns:minmax(0,1fr); }
  .has-question-list .exam-content { grid-template-rows:minmax(0,1fr); }
  .has-question-list .exam-content.with-navigator { grid-template-rows:auto minmax(0,1fr); }
  .exam-content { padding:6px; }
  .exam-content > :first-child:not(.exam-questions) { max-height:210px; }
  .exam-split.exam-vertical { grid-template-rows:auto auto; gap:8px; }
  .exam-splitter { display:none; }
  .exam-overview .table-wrap { max-height:60vh; }
}
@media(max-width:440px) {
  .exam-toolbar { grid-template-columns:minmax(0,1fr); justify-items:start; }
  .exam-toolbar .exam-label { justify-self:center; }
  .exam-toolbar-actions { justify-self:start; justify-content:flex-start; }
}
</style>
