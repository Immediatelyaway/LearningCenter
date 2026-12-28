<script setup lang="ts">
import { ClipboardCheck } from 'lucide-vue-next'
import StudyPanels from './StudyPanels.vue'
import { useListeningClip } from './useListeningClip'
import ShadowingDialog from './speaking/ShadowingDialog.vue'
import AskSubtitle from './AskSubtitle.vue'
import type { Line as LessonLine } from '../agent/subtitleLessons'
import GenerateWord from "../vocabulary/GenerateWord.vue"
import { lite, embedded } from '../../app/edition'
import { uniqueId } from '../../app/uniqueId'
import { rememberScene, type StudyScene } from '../agent/studyScene'
import AgentPage from '../agent/AgentPage.vue'
import { playbackDefaults } from '../settings/preferenceOptions'
import { useForeground } from '../../app/useForeground'
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { TabsRoot, TabsList, TabsTrigger, TabsContent } from 'reka-ui'
import { onBeforeRouteLeave, useRoute } from 'vue-router'
import { FileInput, Captions, ChevronLeft, CircleAlert, Crosshair, Download, ImagePlus, LayoutTemplate, ListChecks, NotebookPen, Pencil, Maximize, Minimize, Mic, Pause, Play, Plus, Repeat2, RotateCcw, RotateCw, ScanLine, Search, SkipBack, SkipForward, Sparkles, Rows3, Volume2, X } from 'lucide-vue-next'
import { api, apiPath, query } from '../../api/http'
import { authorizeLocalRecognition, localRecognitionDuration, desktopAudioExcerpt, desktopLocalMedia, extractLocalAudio } from '../../app/localMedia'
import { useSession } from '../../stores/session'
import { useLibrary } from '../../stores/library'
import { useNotices } from '../../stores/notices'
import { useTasks } from '../../stores/tasks'
import { timestamp } from '../../app/format'
import type { Context, Entry, Note, Page, Segment, StudyProgress, Task, TaskEvent, Track, Video, Word } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiDialog from '../../components/UiDialog.vue'
import EmptyState from '../../components/EmptyState.vue'
import { findActiveCue, scrollCueToTop } from './timeline'
import WordInfo from '../vocabulary/WordInfo.vue'
import WordStar from '../vocabulary/WordStar.vue'
import CorpusWordLink from '../vocabulary/CorpusWordLink.vue'
import { lookupWordFavorite, removeWordFavorite } from '../vocabulary/wordFavorites'
import VideoVocabulary from './VideoVocabulary.vue'
import SubtitleImportDialog from './SubtitleImportDialog.vue'
import FavoriteSentenceButton from '../favorites/FavoriteSentenceButton.vue'
import { useSentenceFavorites } from '../favorites/sentenceFavorites'
import { pronunciationBusy, speak } from '../vocabulary/speech'
import { formatPartOfSpeech } from '../vocabulary/partOfSpeech'
import { formatTimecode, parseTimecode } from './timecode'
import StudyOverview from './StudyOverview.vue'
import StudyDictation from './StudyDictation.vue'
import DictationSetup from './DictationSetup.vue'
import type { DictationDeck } from './dictation'
import StudyDictationList from './StudyDictationList.vue'
import StudyTranscript from './StudyTranscript.vue'
import StudyWordLine from './StudyWordLine.vue'
import StudyLayoutDialog from './StudyLayoutDialog.vue'
import { useStudyLayout } from './useStudyLayout'
import TimelineTrack from './TimelineTrack.vue'
import AudioWaveform from './AudioWaveform.vue'
import { useStudyMedia, type Playback } from './useStudyMedia'
import OnlinePlayer from './OnlinePlayer.vue'
import OnlineAudioInput from './OnlineAudioInput.vue'
import { recognitionWindow, type TabClip } from './onlineMedia'
import ClipRangePreview from './ClipRangePreview.vue'
import AgentRecognitionControls, { type AgentStrength } from './AgentRecognitionControls.vue'
import type { TimeRange } from './ranges'
import { subtitleLanguage, subtitleLanguages } from './languages'
import { recognitionPreferences, type RecognitionCapabilities } from './recognitionSettings'
import { useVideoPlaybackActivity } from './useVideoPlaybackActivity'
import { useStudyDictation } from './useStudyDictation'

const route = useRoute()
const session = useSession()
const notices = useNotices()
const tasks = useTasks()
const library = useLibrary()
const sentenceFavorites = useSentenceFavorites()
const videoId = computed(() => String(route.params.videoId))
const fromLessons=computed(()=>route.query.back==='/agent/lessons')
const fromRecent = computed(() => route.query.back === '/recent')
const VideoPractice=defineAsyncComponent(()=>import('../practice/VideoPractice.vue'))
const testOpen=ref(false)
watch(videoId,()=>{testOpen.value=false})
function openPractice() {
  player.value?.pause()
  testOpen.value=true
}
const fromFavorites = computed(() => typeof route.query.back === 'string' && /^\/favorites(?:\?|$)/.test(route.query.back))
const fromCorpus = computed(() => typeof route.query.back === 'string' && /^\/corpus(?:\?|$)/.test(route.query.back))
const fromPlans = computed(() => typeof route.query.back === 'string' && /^\/plans(?:\?date=\d{4}-\d{2}-\d{2}(?:&plan=\d+)?|\?plan=\d+)?$/.test(route.query.back))
const returning = computed(() => {
  if (typeof route.query.back === 'string' && (fromLessons.value || fromRecent.value || fromFavorites.value || fromCorpus.value || fromPlans.value || /^\/library(?:\/|\?|$)/.test(route.query.back))) return route.query.back
  const folder = video.value?.folderId
  return folder && folder !== library.tree.rootId ? '/library/' + folder : '/library'
})
const returnLabel = computed(() => fromLessons.value ? '返回字幕讲解' : fromPlans.value ? '返回学习计划' : fromRecent.value ? '返回最近学习' : fromFavorites.value ? '返回收藏夹'
  : route.query.back && route.query.back!=='/library' ? '返回字幕检索' : '返回资料库')
const player = ref<HTMLMediaElement>()
const playerFrame = ref<HTMLElement>()
const list = ref<HTMLElement>()
const video = ref<Video>()
const isAudio = computed(() => video.value?.mediaKind==='AUDIO')
const onlineOnly = computed(() => !!video.value?.online && !video.value.localFileKey)
const studyTotalMs = useVideoPlaybackActivity(player, () => video.value?.id)
const minuteFormat = new Intl.NumberFormat('zh-CN')
const coverSaving = ref(false)
const {
  media, localHint, locatingLocal, resolveLocalSource, chooseSource, playbackFailed, playbackProblem, retryPosition, retryPlayback,
  waveformLoading, waveformError, waveformAttempt, resetSource,
} = useStudyMedia(video, () => stopListening())
const progress = ref<StudyProgress>()
const track = ref<Track>()
const trackId = computed(() => track.value?.id ?? '')
type StudyCue = Segment & { ownerTrackId: string }
const rows = ref<StudyCue[]>([])
const primaryRows = computed(() => rows.value.filter(row => row.ownerTrackId === trackId.value))
const cueFilter = ref('all')
const expandedCue = ref('')
const expandedRow = computed(() => rows.value.find(row=>row.resourceId===expandedCue.value))
const canEditCue = (row: StudyCue) => row.ownerTrackId===trackId.value && !recognitionRunning.value && ['READY','PARTIAL'].includes(track.value?.status || '')
const canFavoriteCue = (row: StudyCue) => row.status==='final' && canEditCue(row)
function orderedRows(items: StudyCue[]) {
  return items.sort((a,b)=>a.startMs-b.startMs || a.resourceId.localeCompare(b.resourceId))
}
const loadingRows = ref(false)
const openingError = ref(false)
const notes = ref<Note[]>([])
const current = ref(0)
const duration = ref(0)
const playing = ref(false)
const loaded = ref(false)
const volume = ref(1)
const rate = ref(1)
const playbackPreferences = computed(()=>playbackDefaults(session.preferences.preferences))
const overlay = ref(playbackPreferences.value.videoCaptions)
const display = ref(String(session.preferences.preferences.subtitleMode || 'BILINGUAL'))
const sidebarDisplay = ref('BILINGUAL')
const repeatId = ref<string>()
const follow = ref(playbackPreferences.value.followCaptions)
const find = ref('')
const sideTab = ref('captions')
const pinnedTab = ref('')
const visibleTab = (id:string) => sideTab.value===id || pinnedTab.value===id
const dictating = computed(()=>visibleTab('dictation'))
const agentVisited = ref(false)
watch(()=>visibleTab('agent'), visible => { if (visible) agentVisited.value=true })
watch(videoId, () => { agentVisited.value=false })
const dictationDeck = ref<DictationDeck>()
const dictationVisited = ref(false)
const dictation = useStudyDictation(() => primaryRows.value, () => dictationDeck.value)
const canDictate = computed(()=>primaryRows.value.some(cue=>cue.status==='final' && cue.learningText.trim() && cue.endMs>cue.startMs))
watch([trackId,()=>track.value?.revision],()=>{
  dictationVisited.value=dictating.value
  dictationDeck.value=undefined
  dictation.reset()
})
watch(dictationDeck,deck=>{
  if (deck && dictating.value) player.value?.pause()
  dictation.selectedId.value=''
  dictation.activeBlank.value=0
  stopListening()
  dictation.ensureSelection(sidebarCue.value?.resourceId)
})
const { lines:dictationLines, line:dictationLine, index:dictationIndex, attempt:dictationAttempt,
  selectedId:dictationSelected, activeBlank:dictationBlank } = dictation
const dictationEditor = ref<InstanceType<typeof StudyDictation>>()
const dictationLoop = ref(false)
const shadowCue = ref<StudyCue>()
const shadowResume = ref<{ positionMs:number; completed:boolean; repeat?:string }>()
const { listeningClip, stopListening, playListening, clearListeningTimer, checkListeningBoundary } = useListeningClip({
  player, totalTime:()=>totalTime.value, ready:()=>loaded.value && (dictating.value || !!shadowCue.value),
  repeatId, setPlaybackPosition, onError:error=>notices.failed(error),
})
const listeningResume = ref<{ positionMs:number; completed:boolean }>()
const { board, layout, stacked, resize, nudge, applyStudyLayout } = useStudyLayout()
const layoutOpen = ref(false)
const studyFullscreen = ref(false)
const activeTask = ref<Task>()
const percent = ref<number | null>(null)
const streamTaskId = ref('')
const recognitionStatus = ref('')
const recognitionStage = ref('')
const stopRequestedId = ref('')
const progressOpen = ref(false)
const confirmingStop = ref(false)
const stopPending = ref(false)
const stopError = ref('')
const cancelActions = ref<HTMLElement>()
const progressStop = ref<HTMLElement>()
const recognitionStates = ['QUEUED','RUNNING','CANCEL_REQUESTED']
const recognitionTerminal: Record<string,string> = { TASK_SUCCEEDED:'SUCCEEDED',TASK_FAILED:'FAILED',TASK_CANCELLED:'CANCELLED' }
const agentStages = [
  ['AGENT_EVIDENCE', '正在识别音视频'],
  ['AGENT_VERIFY', '正在复核字幕'],
  ['AGENT_RECOGNITION', '正在整理字幕与人物对白'],
  ['AGENT_REVIEW', '正在复核字幕'],
  ['TRANSLATION', '正在生成译文'],
] as const
const recognitionRunning = computed(() => recognitionStates.includes(recognitionStatus.value))
const nativeVideo = computed(() => embedded && desktopAudioExcerpt && !!video.value?.localFileKey && !isAudio.value)
const speechOnly = computed(() => onlineOnly.value || isAudio.value || (!!video.value?.localFileKey && !nativeVideo.value))
const currentRecognitionStage = computed(() => speechOnly.value && recognitionStage.value==='AGENT_EVIDENCE'
  ? '正在分段转写音频' : speechOnly.value && recognitionStage.value==='AGENT_RECOGNITION'
    ? '正在校对文字与断句' : agentStages.find(([stage])=>stage===recognitionStage.value)?.[1] ?? '正在识别中')
const recognitionProgressText = computed(() => recognitionStatus.value==='CANCEL_REQUESTED'
  ? '正在停止识别…' : currentRecognitionStage.value
    + '，已完成 ' + Math.round(percent.value ?? 0) + '%')
watch(recognitionRunning, running => { if (!running) progressOpen.value = false })
watch(progressOpen, open => { if (!open) { confirmingStop.value = false; stopError.value = '' } })
watch(confirmingStop, (confirming, previous) => {
  if (progressOpen.value && (confirming || previous)) {
    const container = confirming ? cancelActions.value : progressStop.value
    container?.querySelector<HTMLButtonElement>('button')?.focus()
  }
}, { flush:'post' })
let stream: EventSource | undefined
let lastEvent = 0
let generation = 0
let capabilityRequest = 0
let segmentGeneration = 0
let lookupGeneration = 0
let refreshPhraseLookup = 0
const waitingForPhrase = ref(false)
let favoriteTermsRequest = 0
let mediaTaskId = ''
let saveTimer = 0

const longest = computed(() => rows.value.reduce((maximum, row) => Math.max(maximum, row.endMs - row.startMs), 0))
const active = computed(() => {
  const selected = expandedRow.value
  if (selected && current.value >= selected.startMs && current.value < selected.endMs) return selected
  return findActiveCue(rows.value, current.value, longest.value)
})
const filtered = computed(() => {
  const term = find.value.trim().toLocaleLowerCase()
  return rows.value.filter(row => {
    if (cueFilter.value==='notes' && !notesBySegment.value.has(row.resourceId)) return false
    if (cueFilter.value==='favorites' && !sentenceFavorites.has(row.resourceId)) return false
    if (cueFilter.value==='untranslated' && (row.nativeText || !row.learningText)) return false
    return !term || row.learningText.toLocaleLowerCase().includes(term) || row.nativeText.toLocaleLowerCase().includes(term)
      || !!notesBySegment.value.get(row.resourceId)?.content.toLocaleLowerCase().includes(term)
  })
})
const sidebarCue = computed(() => active.value ?? findActiveCue(rows.value, current.value, longest.value, true))
const captionGroups = computed(() => {
  if (cueFilter.value !== 'favorites') return filtered.value.map(row => [row])
  const visible = new Set(filtered.value.map(row => row.resourceId))
  const previous = new Map<string, StudyCue[] | undefined>()
  const groups: StudyCue[][] = []
  for (const row of rows.value) {
    const preceding = previous.get(row.ownerTrackId)
    const saved = visible.has(row.resourceId)
    const group = saved ? preceding ?? [] : undefined
    if (group) {
      if (!group.length) groups.push(group)
      group.push(row)
    }
    previous.set(row.ownerTrackId, group)
  }
  return groups
})
const isExpanded = (row: StudyCue) => row.resourceId === sidebarCue.value?.resourceId
function selectCue(row: StudyCue) {
  seek(row.startMs)
  expandedCue.value = row.resourceId
}
const selectedText = () => window.getSelection()?.toString().trim()
const canAskSubtitle=!lite && import.meta.env.MODE!=='apple'
const lessonLine=ref<LessonLine>()
const selectionText=ref('')
const selectionPosition=ref(0)
const agentScene=computed<StudyScene>(() => {
  const selected=context.value
  const focused=selected?.videoId===videoId.value && Math.abs(current.value-selectionPosition.value)<5000
  const row=focused ? rows.value.find(r=>r.id===selected.segmentId && r.ownerTrackId===selected.trackId) : sidebarCue.value
  const index=row ? rows.value.indexOf(row) : -1
  return {id:videoId.value,title:video.value?.title ?? '',time:timestamp(current.value),
    caption:[row?.learningText,row?.nativeText].filter(Boolean).join('\n'),selection:focused && row ? selectionText.value : '',
    before:index>0 ? rows.value[index-1].learningText : '',after:index>=0 ? rows.value[index+1]?.learningText : '',
    playback:onlineOnly.value ? '平台播放器，时间为手动学习位置' : (playing.value?'播放中':'暂停')+' '+rate.value+'×'}
})
function shareScene(){
  if (session.user && video.value?.id===videoId.value) rememberScene(session.user.id,agentScene.value)
}
function applyPlayback(action:string,value:number) {
  const el=player.value
  if(!el || !Number.isFinite(value) || value<0)return false
  if(action==='speed' && [.5,.75,1,1.25,1.5,1.75,2].includes(value)){
    rate.value=value
    setRate()
    return el.playbackRate===value
  }
  if(action==='seek' && value<=totalTime.value && el.readyState>0) {
    seek(value)
    return Math.abs(el.currentTime*1000-value)<300
  }
  return false
}
function changeAgentRate(step:number) {
  if(!player.value) return ''
  rate.value=Math.max(.5,Math.min(2,rate.value+step*.25))
  setRate()
  return '当前播放速度为 '+player.value.playbackRate+'×。'
}
function askSubtitle(){
  if(!context.value)return
  player.value?.pause()
  lookupOpen.value=false
  lessonLine.value={...context.value,focus:selectionText.value}
}
const lookupText = ref('')
const entry = ref<Entry>()
const context = ref<Context>()
const lookupLanguageOverride = ref('')
const lookupLanguage = computed(() => lookupLanguageOverride.value || track.value?.learningLanguage || 'en')
const lookupOpen = ref(false)
const loadingWord = ref(false)
const lookupPoint = ref({ x: 0, y: 0 })
const lookupPanel = ref<HTMLElement>()
let lookupAnchor: HTMLElement | undefined
const savedWordId = ref<string>()
const linkedSentence = ref(false)
async function linkSentence() {
  if (savingWord.value || !savedWordId.value || !context.value) return
  const request=lookupGeneration
  savingWord.value=true
  try {
    await api('/wordbook/'+savedWordId.value+'/contexts',{method:'POST',body:context.value})
    if (request===lookupGeneration) linkedSentence.value=true
    notices.show(lite ? '本句已关联到收藏' : '本句已关联到收藏和自测')
  } catch (e) { notices.failed(e) }
  finally { savingWord.value=false }
}
const wordDetailsOpen = ref(false)
const favoriteTerms = ref<Record<string, ReadonlySet<string>>>({})
const savedTerms = () => favoriteTerms.value[track.value?.learningLanguage || 'en']
const savingWord = ref(false)
const manualOpen = ref(false)
const manualBackToDetails = ref(false)
const definition = ref('')
const noteText = ref('')
const noteEditing = ref<Note>()
const noteSaving = ref(false)
const editorTab = ref('subtitle')
const notesBySegment = computed(() => new Map(notes.value.filter(note=>note.segmentId).map(note=>[note.segmentId!, note])))
const legacyNotes = computed(() => notes.value.filter(note=>!note.segmentId))
const selectionMode = ref(false)
const replaceTrack = ref<Track>()
const replaceActions = ref<HTMLElement>()
const recognizeActions = ref<HTMLElement>()

const importOpen = ref(false)
const learningLanguage = ref(subtitleLanguage(String(session.preferences.preferences.learningLanguage || ''),'en'))
const nativeLanguage = ref(subtitleLanguage(String(session.preferences.preferences.nativeLanguage || ''),'zh-CN'))
const emptyTrackOpen = ref(false)
const emptyTrackTitle = ref('手动编辑字幕')
const exportOpen = ref(false)
const exportTrackId = computed(() => track.value?.status==='READY' || primaryRows.value.length ? trackId.value : '')
const exportFormat = ref('TXT')
function openExport() {
  if (exportTrackId.value) exportOpen.value = true
}
const exportMode = ref('BILINGUAL')
const nativeFirst = ref(false)
const editOpen = ref(false)
const editing = ref<StudyCue>()
const editSaving = ref(false)
const editingStart = ref('00:00')
const editingEnd = ref('00:01')
const editFeedback = ref('')
const editingLearning = ref('')
const editingNative = ref('')
const timelineOpen = ref(false)
const timelinePlayer = ref<HTMLMediaElement>()
function openTimeline() {
  stopListening()
  player.value?.pause()
  timelineOpen.value = true
}
function syncTimelinePlayer() {
  const video = timelinePlayer.value
  if (!video) return
  video.currentTime = current.value / 1000
  video.volume = volume.value
  video.playbackRate = rate.value
}
function updateTimelinePlayhead() {
  if (timelineOpen.value && timelinePlayer.value) current.value = timelinePlayer.value.currentTime * 1000
}
watch(timelineOpen, open => {
  if (!open) {
    seek(current.value)
    saveProgress()
  }
}, {flush:'sync'})
const timelineId = ref('')
const timelineDraft = ref<TimeRange & { resourceId: string; revision: number }>()
const timelineSaving = ref(false)
const timelineCue = computed(() => primaryRows.value.find(row => row.resourceId === timelineId.value))
const timelineClips = computed(() => primaryRows.value.map(row => ({
  id: row.resourceId, startMs: row.startMs, endMs: row.endMs,
  text: row.learningText || row.nativeText,
})))
const timelineRange = computed(() => track.value?.status === 'READY' ? timelineDraft.value ?? timelineCue.value : undefined)
const totalTime = computed(() => Math.floor(duration.value || video.value?.durationMs || 0))
const editingRange = computed(() => validRange(editingStart.value, editingEnd.value))
watch([videoId, trackId], () => { timelineId.value = ''; timelineDraft.value = undefined })
const toolsOpen = ref(false)
const operation = ref<'SPLIT'|'MERGE'>('SPLIT')
const splitTime = ref('00:00')
const batchFeedback = ref('')
const splitLearningFirst = ref('')
const splitLearningSecond = ref('')
const splitNativeFirst = ref('')
const splitNativeSecond = ref('')
const editingSelection = ref<StudyCue[]>([])
watch(filtered, available => {
  if (!editingSelection.value.length) return
  const visible = new Set(available.map(row => row.resourceId))
  editingSelection.value = editingSelection.value.filter(row => visible.has(row.resourceId))
})
const selectionTrack = computed(() => {
  const id = editingSelection.value[0]?.ownerTrackId
  if (id && id===trackId.value && editingSelection.value.every(row=>row.ownerTrackId===id)) return track.value
})
const aiOpen = ref(false)
const tabClip = ref<TabClip>()
const discardClip = ref(false)
function closeRecognition() {
  if (tabClip.value) discardClip.value = !discardClip.value
  else aiOpen.value = false
}
const caps = ref<RecognitionCapabilities>()
const capsError = ref(false)
const recognitionMethod = ref<'WHISPER' | 'OPENAI_ASR' | 'AGENT' | 'TEST'>('WHISPER')
const recognitionDefaults = ref(recognitionPreferences(undefined))
const modelBindings = ref<Record<string,string>>({})
const asrModelId = ref('')
const agentSpeechId = ref('')
const audioAgent = computed(() => speechOnly.value && recognitionMethod.value==='AGENT')
const recognizedSpokenLanguage = ref('en')
const engineMode = ref('ASR')
const textModels = ref<{ id: string; name: string; provider: string; protocol: string; capabilities: string[] }[]>([])
const translatorModels = computed(() => textModels.value.filter(model => model.capabilities.some(value => ['TEXT', 'TRANSLATION'].includes(value))))
const advancedRecognition = ref(false)
const voicePass = computed(() => speechOnly.value || agentStrength.value==='FAST')
const agentModels = computed(() => textModels.value.filter(model => model.protocol==='OPENAI_COMPATIBLE'
  && (voicePass.value || model.capabilities.includes('VISION')) && model.capabilities.includes('TEXT')))
const asrModels = computed(() => textModels.value.filter(model => model.protocol==='OPENAI_COMPATIBLE' && model.capabilities.includes('ASR')))
const modelLoadError = ref(false)
const freeTranslation = 'free'
const translateEnabled = ref(false)
const translationModelId = ref('')
function defaultTranslationSource() {
  return translatorModels.value.find(model=>model.id===modelBindings.value.TRANSLATION)?.id
    || translatorModels.value[0]?.id || (caps.value?.freeTranslationEnabled ? freeTranslation : '')
}
const agentModelId = ref('')
const agentStrength = ref<AgentStrength>('BALANCED')
const selectedAgent = computed(() => agentModels.value.find(m=>m.id===agentModelId.value))
watch(agentStrength, () => {
  if (!selectedAgent.value) {
    agentModelId.value = agentModels.value.length===1 ? agentModels.value[0].id : ''
    if (!agentModelId.value) advancedRecognition.value = true
  }
})
const sourceLanguage = ref('en')
const targetLanguage = ref('')
const draftToReplace = ref<string>()
const recognitionPending = ref(false)
watch(replaceTrack, (track, previous) => {
  if (!aiOpen.value) return
  if (track && !previous) replaceActions.value?.querySelector('button')?.focus()
  if (!track && previous) recognizeActions.value?.querySelector<HTMLButtonElement>('button[type="submit"]')?.focus()
}, { flush:'post' })
watch(aiOpen, open => {
  if (!open) {
    replaceTrack.value = undefined
    tabClip.value = undefined
    discardClip.value = false
  }
})
const rangeMode = ref<'whole' | 'current' | 'custom'>('whole')
const recognitionStart = ref('00:00')
const clipWindow = computed(() => tabClip.value ? recognitionWindow(tabClip.value, recognitionStart.value) : undefined)
const recognitionEnd = ref('')
const recognitionFeedback = ref('')
const customRange = computed(() => validRange(recognitionStart.value, recognitionEnd.value || formatTimecode(totalTime.value)))
watch(editOpen, open => { if (open) player.value?.pause() })
watch([aiOpen, rangeMode], ([open, mode]) => {
  if (open && mode === 'custom') {
    player.value?.pause()
    if (parseTimecode(recognitionStart.value) === totalTime.value) recognitionStart.value = '00:00'
  }
})

watch(recognitionMethod, method => {
  if (method!=='AGENT' && translateEnabled.value && !translationModelId.value) translationModelId.value=defaultTranslationSource()
  recognitionFeedback.value = ''
})
watch(sourceLanguage, language => {
  if (language===targetLanguage.value) targetLanguage.value=''
  recognitionFeedback.value=''
})
watch(translateEnabled, enabled => {
  if (enabled && recognitionMethod.value!=='AGENT' && !translationModelId.value) translationModelId.value=defaultTranslationSource()
  recognitionFeedback.value=''
})
watch([targetLanguage, agentModelId, agentStrength, agentSpeechId], () => { recognitionFeedback.value='' })
watch([rangeMode, recognitionStart, recognitionEnd], () => { recognitionFeedback.value='' })


async function initialize() {
  const request = ++generation
  ++capabilityRequest
  const id = videoId.value
  saveProgress(true)
  stopListening()
  listeningResume.value = undefined
  dictationLoop.value = false
  dictation.reset()
  loaded.value = false
  openingError.value = false
  stream?.close(); stream = undefined; streamTaskId.value = ''; activeTask.value = undefined
  recognitionStatus.value = ''; recognitionStage.value = ''; stopRequestedId.value = ''; percent.value = null; progressOpen.value = false
  lessonLine.value=undefined
  lookupGeneration++
  timelineOpen.value = false; importOpen.value = false; editOpen.value = false
  emptyTrackOpen.value = false; toolsOpen.value = false; exportOpen.value = false; aiOpen.value = false
  lookupOpen.value = false; wordDetailsOpen.value = false; manualOpen.value = false
  savedWordId.value = undefined; loadingWord.value = false; repeatId.value = undefined
  entry.value = undefined; context.value = undefined; lookupText.value = ''
  segmentGeneration++
  track.value = undefined; rows.value = []; expandedCue.value = ''; cueFilter.value = 'all'; find.value = ''; pinnedTab.value = ''; sideTab.value = 'captions'
  duration.value = 0; current.value = 0; playing.value = false; video.value = undefined
  resetSource()
  mediaTaskId = ''
  void Promise.all([sentenceFavorites.ensureVideo(id),loadFavoriteTerms(request)]).catch(notices.failed)
  const [detail, playback, saved, available, noteList] = await Promise.all([
    api<Video>('/videos/' + id), api<Playback>('/videos/' + id + '/playback'),
    api<StudyProgress>('/videos/' + id + '/study-progress'), api<Track[]>('/videos/' + id + '/subtitle-tracks'),
    api<Note[]>('/videos/' + id + '/notes'),
  ])
  if (request !== generation) return
  video.value = detail
  progress.value = saved
  track.value = available[0]
  notes.value = noteList
  rate.value = saved?.lastStudiedAt ? Number(saved.playbackRate) : Number(session.preferences.preferences.playbackRate || 1)
  volume.value = saved?.lastStudiedAt ? saved.volume : playbackPreferences.value.playbackVolume / 100
  media.value = playback
  if (detail.online && !detail.localFileKey) {
    const resume = saved?.lastStudiedAt && playbackPreferences.value.resumePlayback
    const at = Number(route.query.at ?? NaN)
    seek(Number.isFinite(at) && at >= 0 && at <= 604800000 ? at : resume ? saved.positionMs : detail.online.startSeconds * 1000)
    loaded.value = true
  }
  if (detail.localFileKey && desktopLocalMedia) void resolveLocalSource('playback')
  await loadRows()
  if (request === generation) {
    const live = latestRecognition()
    if (live && recognitionStates.includes(live.status)) {
      activeTask.value = live
      connect(live.id)
      applyTaskStatus(live.status, live.progress, live.stage)
    } else connect()
  }
}
async function loadRows(clear = true) {
  const request = ++segmentGeneration
  if (clear) {
    rows.value = []; editingSelection.value = []; selectionMode.value = false
    expandedCue.value = ''; repeatId.value = undefined
    list.value?.scrollTo(0,0)
  }
  const id = trackId.value
  loadingRows.value = !!id
  if (!id) {
    rows.value = []
    return
  }
  try {
    const loaded: StudyCue[] = []
    const size = 1000
    for (let page = 1; request === segmentGeneration; page++) {
      const result = await api<Page<Segment>>('/subtitle-tracks/' + id + '/segments' + query({page,size}))
      loaded.push(...result.items.map(row=>({...row,ownerTrackId:id})))
      if (loaded.length >= result.total || !result.items.length) break
    }
    if (request === segmentGeneration) rows.value = orderedRows(loaded)
  } finally {
    if (request === segmentGeneration) loadingRows.value = false
  }
}
function openStudy() {
  const opening = initialize()
  const request = generation
  void opening.catch(error => {
    if (request !== generation) return
    openingError.value = true
    notices.failed(error)
  })
}
watch(videoId, openStudy, { immediate: true })
function latestRecognition() {
  return tasks.tasks.find(item => item.type === 'AI_RECOGNITION' && (item.videoId || item.resourceId) === videoId.value)
}
watch([() => tasks.version,() => video.value?.id], () => {
  const currentVideo = video.value
  const completedMedia = currentVideo?.mediaStatus!=='READY' && tasks.tasks.find(item=>
    item.type==='MEDIA_PROCESS' && item.status==='SUCCEEDED' && (item.videoId || item.resourceId) === currentVideo?.id)
  if (completedMedia && completedMedia.id!==mediaTaskId && currentVideo) {
    mediaTaskId=completedMedia.id
    void Promise.all([
      api<Video>('/videos/'+currentVideo.id),
      api<Playback>('/videos/'+currentVideo.id+'/playback'),
    ]).then(([detail,playback])=>{
      if (detail.id!==videoId.value) return
      video.value=detail
      media.value=detail.localFileKey ? {...playback,url:media.value?.url} : playback
    }).catch(error=>{ if (currentVideo.id===videoId.value) { mediaTaskId=''; notices.failed(error) } })
  }
  const task = latestRecognition()
  if (!task) return
  const changed = activeTask.value?.id !== task.id || activeTask.value?.status !== task.status
  activeTask.value = task
  const running = recognitionStates.includes(task.status)
  if (running && (task.id !== streamTaskId.value || (changed && !stream))) connect(task.id)
  if (stream?.readyState !== EventSource.OPEN && changed) {
    void Promise.all([updateRecognitionTrack(),refreshNotes()]).catch(notices.failed)
  }
  if (task.id === streamTaskId.value) applyTaskStatus(task.status, task.progress, task.stage)
})
function applyRecognitionStage(stage?: string) {
  if (stage && agentStages.some(([key])=>key===stage)) recognitionStage.value = stage
}
function applyTaskStatus(status: string, progress?: number | null, stage?: string) {
  const stillStopping = stopRequestedId.value === streamTaskId.value && recognitionStates.includes(status)
  recognitionStatus.value = stillStopping ? 'CANCEL_REQUESTED' : status
  if (stream?.readyState !== EventSource.OPEN || !recognitionStage.value) applyRecognitionStage(stage)
  if (progress != null) percent.value = Math.max(percent.value ?? 0,progress)
}
async function refreshTrack(request = generation) {
  if (request !== generation) return false
  const id = videoId.value
  const next = await api<Track[]>('/videos/' + id + '/subtitle-tracks')
  if (request !== generation) return false
  track.value = next[0]
  return true
}
async function updateRecognitionTrack() {
  if (await refreshTrack()) await loadRows(false)
}
function connect(taskOverride?: string) {
  const id = taskOverride || (track.value?.status==='DRAFT' ? track.value.taskId : undefined)
  if (!id || (id === streamTaskId.value && stream)) return
  if (id !== streamTaskId.value || !recognitionRunning.value) {
    recognitionStatus.value = 'QUEUED'; recognitionStage.value = ''; stopRequestedId.value = ''; percent.value = null
  }
  stream?.close(); streamTaskId.value = id; lastEvent = 0
  stream = new EventSource(apiPath('/tasks/' + id + '/events'))
  const update = async (message: MessageEvent<string>) => {
    if (id !== streamTaskId.value) return
    const event = JSON.parse(message.data) as TaskEvent
    if (event.sequence <= lastEvent) return
    lastEvent = event.sequence
    applyRecognitionStage(event.stage)
    if (event.progress != null) percent.value = Math.max(percent.value ?? 0,event.progress)
    if (event.type==='TASK_STATE' && typeof event.payload?.status==='string') applyTaskStatus(event.payload.status)
    const terminal = recognitionTerminal[event.type]
    if (terminal) {
      const visible = progressOpen.value
      applyTaskStatus(terminal)
      stream?.close()
      stream = undefined
      if (visible) {
        notices.show(terminal==='SUCCEEDED' ? '字幕识别已完成' : terminal==='CANCELLED' ? '字幕识别已停止' : '字幕识别失败，可在任务中心查看', terminal==='FAILED')
      }
      await Promise.all([updateRecognitionTrack(),refreshNotes()])
    }
  }
  stream.onmessage = event => { void update(event).catch(notices.failed) }
  stream.onerror = () => {
    void api<Task>('/tasks/' + id).then(async task => {
      if (streamTaskId.value !== id) return
      activeTask.value = task
      applyTaskStatus(task.status, task.progress, task.stage)
      if (!recognitionStates.includes(task.status)) {
        stream?.close()
        stream = undefined
        await Promise.all([updateRecognitionTrack(),refreshNotes()])
      }
    }).catch(() => {})
  }
}
async function stopRecognition() {
  const id = streamTaskId.value
  if (!id || !recognitionRunning.value || stopPending.value) return
  stopPending.value = true
  stopError.value = ''
  try {
    const task = await api<Task>('/tasks/' + id + '/cancel', { method:'POST' })
    if (streamTaskId.value !== id) return
    if (task.status==='CANCEL_REQUESTED') stopRequestedId.value = id
    activeTask.value = task
    applyTaskStatus(task.status,task.progress)
    confirmingStop.value = false
    void tasks.sync().catch(() => {})
  } catch (error) {
    if (streamTaskId.value === id) stopError.value = error instanceof Error ? error.message : '暂时无法停止识别。'
  } finally { stopPending.value = false }
}
function metadata() {
  const el = player.value
  if (!el) return
  duration.value = Number.isFinite(el.duration) ? el.duration * 1000 : (video.value?.durationMs || 0)
  el.playbackRate = rate.value
  el.volume = volume.value
  const at = retryPosition.value ?? (route.query.at != null ? Number(route.query.at) : (playbackPreferences.value.resumePlayback ? progress.value?.positionMs ?? 0 : 0))
  retryPosition.value=undefined
  playbackProblem.value=''
  if (Number.isFinite(at)) seek(at)
  loaded.value = true
}
function seek(ms: number) {
  stopListening()
  setPlaybackPosition(ms)
}
function setPlaybackPosition(ms: number) {
  if (onlineOnly.value && Number.isFinite(ms)) {
    current.value = Math.max(0, ms)
    // A platform iframe emits no pause/timeupdate events. Persist explicit jumps while this page is still active.
    if (loaded.value) void saveProgress(true)
    return
  }
  if (!player.value || !Number.isFinite(ms)) return
  const position = Math.max(0, Math.min(duration.value || video.value?.durationMs || ms, ms))
  player.value.currentTime = position / 1000
  if (timelinePlayer.value && timelinePlayer.value.readyState) timelinePlayer.value.currentTime = position / 1000
  current.value = position
}
function seekVocabulary(startMs: number) {
  if (pinnedTab.value!=='captions') sideTab.value = 'captions'
  seek(startMs)
}
function tick() {
  const el = player.value
  if (!el || timelineOpen.value) return
  current.value = el.currentTime * 1000
  if (listeningClip.value) {
    checkListeningBoundary()
    return
  }
  const looping = repeatId.value && rows.value.find(row => row.resourceId === repeatId.value)
  if (looping && current.value >= looping.endMs) seek(looping.startMs)
}
function toggle() {
  if (playbackProblem.value && player.value) {
    retryPlayback(player.value,current.value)
    return
  }
  if (dictating.value && dictationLine.value) {
    playDictation()
    return
  }
  const el = player.value
  if (el?.paused) void el.play().catch(notices.failed)
  else el?.pause()
}
function jumpCue(direction: -1 | 1) {
  if (!rows.value.length) return
  if (direction === -1) seek(rows.value.findLast(row => row.startMs < current.value - 180)?.startMs ?? rows.value[0].startMs)
  else seek(rows.value.find(row => row.startMs > current.value + 180)?.startMs ?? rows.value.at(-1)!.startMs)
}
function repeatCue() {
  if (dictating.value) {
    dictationLoop.value = !dictationLoop.value
    if (listeningClip.value) listeningClip.value.loop = dictationLoop.value
    else if (dictationLoop.value && dictationLine.value) playListening(dictationLine.value.cue, true)
    return
  }
  if (repeatId.value) { repeatId.value = undefined; return }
  const cue = active.value ?? rows.value.find(row => row.startMs >= current.value)
  if (cue) { repeatId.value = cue.resourceId; seek(cue.startMs); if (player.value?.paused) toggle() }
}
function startShadow(row:StudyCue) {
  stopListening()
  player.value?.pause()
  shadowResume.value = {positionMs:current.value,completed:!!progress.value?.completed || !!player.value?.ended,repeat:repeatId.value}
  repeatId.value=undefined
  shadowCue.value=row
}
function closeShadow(restore=true) {
  if (!shadowCue.value) return
  stopListening()
  const resume=shadowResume.value
  if (restore && resume && !onlineOnly.value) {
    repeatId.value=resume.repeat
    setPlaybackPosition(resume.positionMs)
  }
  shadowResume.value=undefined
  shadowCue.value=undefined
}
watch([videoId,trackId],()=>closeShadow(false), {flush:'sync'})
function focusDictationBlank() {
  if (!dictationAttempt.value?.results) void nextTick(() => dictationEditor.value?.focusBlank(dictationBlank.value))
}
function selectDictation(id: string) {
  dictation.select(id)
  focusDictationBlank()
}
function moveDictation(direction: -1 | 1) {
  dictation.move(direction)
  focusDictationBlank()
}
function playDictation() {
  if (listeningClip.value && player.value && !player.value.paused) stopListening()
  else if (dictationLine.value) {
    playListening(dictationLine.value.cue, dictationLoop.value)
    focusDictationBlank()
  }
}
function submitDictation() {
  dictation.submit()
  stopListening()
}
function retryDictation() {
  dictation.retry()
  focusDictationBlank()
}
function finished() {
  const clip = listeningClip.value
  if (clip?.loop) playListening(clip, true)
  else {
    stopListening()
    paused()
  }
}
watch(dictationLines, () => {
  if (dictating.value) dictation.ensureSelection(sidebarCue.value?.resourceId)
})
watch(dictationLine, (line, previous) => {
  if (line?.cue.resourceId!==previous?.cue.resourceId || line?.cue.revision!==previous?.cue.revision) stopListening()
}, { flush:'sync' })
watch(dictating, (enabled, previous) => {
  if (enabled) {
    dictationVisited.value=true
    listeningResume.value = { positionMs:current.value, completed:!!progress.value?.completed || !!player.value?.ended }
    repeatId.value = undefined
    player.value?.pause()
    dictation.ensureSelection(sidebarCue.value?.resourceId)
  } else if (previous && listeningResume.value) {
    player.value?.pause()
    stopListening()
    setPlaybackPosition(listeningResume.value.positionMs)
    listeningResume.value = undefined
    dictationLoop.value = false
  }
}, { flush:'sync' })
async function fullscreen() {
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else if (document.fullscreenEnabled && playerFrame.value?.requestFullscreen) await playerFrame.value.requestFullscreen()
    else {
      const video = player.value as (HTMLVideoElement & { webkitEnterFullscreen?: () => void }) | undefined
      if (video?.webkitEnterFullscreen) video.webkitEnterFullscreen()
      else studyFullscreen.value = !studyFullscreen.value
    }
  } catch (error) { notices.failed(error) }
}
function setRate() { if (player.value) player.value.playbackRate = rate.value }
function setVolume() { if (player.value) player.value.volume = volume.value }
function saveProgress(keepalive = false) {
  if (!loaded.value || !video.value) return
  return api('/videos/' + video.value.id + '/study-progress', { method: 'PUT', keepalive, body: {
    positionMs: Math.round(listeningResume.value?.positionMs ?? shadowResume.value?.positionMs ?? current.value), playbackRate: rate.value, volume: volume.value,
    activeTrackId: trackId.value || null, completed: listeningResume.value?.completed ?? shadowResume.value?.completed ?? !!player.value?.ended,
  } }).catch(() => {})
}
function paused() { playing.value = false; clearListeningTimer(); saveProgress() }
function leave() { void saveProgress(true) }
// A plan opened immediately after playback must include the final saved position.
let savedForPlan=false
onBeforeRouteLeave(async to=>{
  if (to.path!=='/plans' || !loaded.value) return
  player.value?.pause()
  await saveProgress(true)
  savedForPlan=true
})
function keys(event: KeyboardEvent) {
  const target = event.target instanceof Element ? event.target : undefined
  if (testOpen.value || shadowCue.value || event.defaultPrevented || target?.closest('[role=dialog]')) return
  if (event.key === 'Escape' && !document.fullscreenElement) {
    if (lookupOpen.value) { event.preventDefault(); closeLookup(true); return }
    if (studyFullscreen.value) { event.preventDefault(); studyFullscreen.value = false; return }
  }
  if (event.ctrlKey || event.altKey || event.metaKey || target?.closest('input,textarea,select,button,a,[contenteditable]')) return
  if (event.key === ' ') { event.preventDefault(); toggle() }
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') { event.preventDefault(); seek(current.value + (event.key === 'ArrowLeft' ? -5000 : 5000)) }
  if (event.key.toLowerCase() === 'f') void fullscreen()
}
function scrollToCue() {
  const container = list.value
  const key = sidebarCue.value?.resourceId
  if (!container || !key) return
  const item = container.querySelector<HTMLElement>('[data-cue-resource="' + CSS.escape(key) + '"]')
  if (!item) return
  scrollCueToTop(container, item)
}
watch(current, ms => {
  const row = expandedRow.value
  if (row && (ms < row.startMs || ms >= row.endMs)) expandedCue.value = ''
})
watch(expandedRow, row => { if (!row) expandedCue.value = '' })
watch([find,cueFilter], () => {
  list.value?.querySelector<HTMLElement>('[data-scroll-room]')?.style.removeProperty('height')
  list.value?.scrollTo(0,0)
})
watch([() => sidebarCue.value?.resourceId, sideTab, pinnedTab, playing, captionGroups], () => {
  if (follow.value && visibleTab('captions')) scrollToCue()
}, { flush:'post' })
onMounted(() => {
  saveTimer = window.setInterval(() => { if (playing.value) saveProgress() }, 5000)
  window.addEventListener('keydown', keys)
  window.addEventListener('pointerdown', dismissLookup)
  window.addEventListener('resize', positionLookup)
  window.addEventListener('pagehide', leave)
  window.addEventListener('blur',shareScene)
})
onBeforeUnmount(() => {
  clearTimeout(refreshPhraseLookup)
  lookupGeneration++
  window.removeEventListener('blur',shareScene)
  if(document.hasFocus()) shareScene()
  if (!savedForPlan) leave()
  clearInterval(saveTimer); stream?.close()
  ++generation; ++capabilityRequest; ++segmentGeneration
  stopListening()
  window.removeEventListener('keydown', keys); window.removeEventListener('pagehide', leave)
  window.removeEventListener('pointerdown', dismissLookup); window.removeEventListener('resize', positionLookup)
})
async function lookup(raw: string, row: StudyCue, event: MouseEvent) {
  const word = raw.normalize('NFKC').trim().replace(/\s+/gu,' ').replace(/^[^\p{L}\p{N}]+|[^\p{L}\p{N}]+$/gu, '')
  if (!word) return
  if(raw.trim().length>4000){notices.show('请选择不超过 4000 字的字幕。',true);return}
  selectionPosition.value=current.value
  selectionText.value=raw.trim()
  lookupLanguageOverride.value = ''
  context.value = { videoId: videoId.value, trackId: row.ownerTrackId, segmentId: row.id, startMs: row.startMs, learningText: row.learningText, nativeText: row.nativeText }
  lookupAnchor = event.currentTarget instanceof HTMLElement ? event.currentTarget : undefined
  const rect = lookupAnchor?.getBoundingClientRect()
  lookupPoint.value = { x:event.detail ? event.clientX : rect?.left ?? event.clientX, y:event.detail ? event.clientY : rect?.bottom ?? event.clientY }
  lookupOpen.value = true
  void nextTick(() => { positionLookup(); lookupPanel.value?.focus({ preventScroll:true }) })
  if(word.length>200) {
    lookupGeneration++
    lookupText.value=selectionText.value
    loadingWord.value=false
    entry.value=undefined
    return
  }
  await fetchLookup(word)
}
async function fetchLookup(word: string) {
  linkedSentence.value=false
  clearTimeout(refreshPhraseLookup)
  waitingForPhrase.value = false
  const request = ++lookupGeneration
  lookupText.value = word
  entry.value = undefined; savedWordId.value = undefined; loadingWord.value = true
  try {
    const language = lookupLanguage.value
    const response = await api<Page<Entry> & {phraseImport?:string}>('/dictionary/search' + query({ q: word, language, match: 'EXACT', size: 5 }))
    if (request !== lookupGeneration) return
    entry.value = response.items[0]
    if (!entry.value && word.includes(' ') && response.phraseImport==='IMPORTING') {
      waitingForPhrase.value = true
      refreshPhraseLookup = window.setTimeout(()=>{
        if (lookupOpen.value && request===lookupGeneration && !entry.value) void fetchLookup(word)
      },2500)
    }
    const savedId = await lookupWordFavorite({ entryId:entry.value?.id,lemma:entry.value?.lemma || word,language })
    if (request === lookupGeneration) savedWordId.value = savedId
  } catch (error) { if (request === lookupGeneration) notices.failed(error) }
  finally { if (request === lookupGeneration) { loadingWord.value = false; void nextTick(positionLookup) } }
}
function positionLookup() {
  const box = lookupPanel.value
  if (!box || !lookupOpen.value) return
  const anchor = lookupAnchor?.getBoundingClientRect()
  const x = anchor?.left ?? lookupPoint.value.x
  const below = (anchor?.bottom ?? lookupPoint.value.y) + 6
  const above = (anchor?.top ?? below) - box.offsetHeight - 6
  lookupPoint.value = {
    x:Math.max(8,Math.min(x,window.innerWidth-box.offsetWidth-8)),
    y:below + box.offsetHeight <= window.innerHeight-8 ? below : Math.max(8,above),
  }
}
function closeLookup(returnFocus = false) {
  lookupOpen.value = false
  if (returnFocus && lookupAnchor?.isConnected) lookupAnchor.focus({ preventScroll:true })
}
function dismissLookup(event: PointerEvent) {
  const target = event.target instanceof Element ? event.target : undefined
  if (lookupOpen.value && !target?.closest('.word-popover,.word-token')) closeLookup()
}
useForeground(() => { void loadFavoriteTerms(generation).catch(notices.failed) })
async function loadFavoriteTerms(expectedGeneration: number) {
  const request = ++favoriteTermsRequest
  const terms = await api<Record<string,string[]>>('/wordbook/highlights')
  if (expectedGeneration === generation && request === favoriteTermsRequest) {
    favoriteTerms.value = Object.fromEntries(Object.entries(terms).map(([lang,values]) => [lang,new Set(values)]))
  }
}
async function toggleWord(manual = false) {
  if (savingWord.value || loadingWord.value) return
  const previous = savedWordId.value
  if (!entry.value && !previous && !manual) {
    if (!lookupText.value) return
    definition.value = ''
    manualBackToDetails.value = wordDetailsOpen.value
    wordDetailsOpen.value = false
    lookupOpen.value = false
    await nextTick()
    manualOpen.value = true
    return
  }
  const request = lookupGeneration
  const expectedGeneration = generation
  const selected = entry.value
  const word = lookupText.value
  const language = lookupLanguage.value
  savingWord.value = true
  try {
    if (previous) await removeWordFavorite(previous)
    const saved = previous ? undefined : await api<Word>('/wordbook', {
      method:'POST', body:{entryId:selected?.id,lemma:word,language,customDefinition:manual ? definition.value : undefined,context:context.value},
    })
    if (request === lookupGeneration) {
      savedWordId.value = saved?.id
      linkedSentence.value=!!(saved && context.value)
      manualOpen.value = false
      if (manual) {
        await nextTick()
        if (manualBackToDetails.value) wordDetailsOpen.value = true
        else { lookupOpen.value = true; void nextTick(positionLookup) }
      }
    }
    notices.show(previous ? '已取消收藏单词' : '已收藏单词')
    await loadFavoriteTerms(expectedGeneration)
  } catch (error) { notices.failed(error) }
  finally { savingWord.value = false }
}
async function showDictionary() {
  lookupOpen.value = false
  await nextTick()
  wordDetailsOpen.value = true
}
function vocabularyContext(startMs: number, trackId: string): Context | undefined {
  const row = rows.value.find(cue => cue.ownerTrackId===trackId && cue.startMs===startMs)
  if (!row) return {videoId:videoId.value,trackId,startMs,learningText:'',nativeText:''}
  return { videoId:videoId.value, trackId, segmentId:row.id, startMs, learningText:row.learningText, nativeText:row.nativeText }
}
function openVocabularyWord(word: string, startMs: number, trackId: string, language: string, event: MouseEvent) {
  lookupLanguageOverride.value = language
  context.value = vocabularyContext(startMs, trackId)
  lookupAnchor = event.currentTarget instanceof HTMLElement ? event.currentTarget : undefined
  void fetchLookup(word)
  void showDictionary()
}
async function toggleVocabularyWord(lemma: string, startMs: number, trackId: string, language: string) {
  if (savingWord.value) return
  savingWord.value = true
  const expectedGeneration = generation
  const input = {lemma, language, context:vocabularyContext(startMs, trackId)}
  try {
    const saved = await lookupWordFavorite({lemma, language})
    if (saved) await removeWordFavorite(saved)
    else await api<Word>('/wordbook', {method:'POST', body:input})
    await loadFavoriteTerms(expectedGeneration)
    notices.show(saved ? '已取消收藏单词' : '已收藏单词')
  } catch (error) { notices.failed(error) }
  finally { savingWord.value = false }
}
function audioWord() {
  const pronunciation = String(session.preferences.preferences.pronunciation || 'US')
  const audio = pronunciation === 'UK' ? entry.value?.audioUk : entry.value?.audioUs
  void speak(lookupText.value, entry.value?.language || lookupLanguage.value, audio, pronunciation).catch(notices.failed)
}
async function refreshNotes(id = videoId.value) {
  const result = await api<Note[]>('/videos/' + id + '/notes')
  if (id === videoId.value) notes.value = result
}
async function saveNote() {
  const cue = editing.value
  if (!cue || noteSaving.value) return
  noteSaving.value = true
  try {
    const id = videoId.value
    const saved = await api<Note>('/videos/' + id + '/notes', {
      method: 'POST', body: { segmentId: cue.resourceId, content: noteText.value },
    })
    if (id === videoId.value) {
      notes.value = [...notes.value.filter(note=>note.id!==saved.id),saved]
      noteEditing.value = saved
      notices.show('笔记已保存')
    }
  } catch (error) { notices.failed(error) }
  finally { noteSaving.value = false }
}
async function removeNote(note: Note) {
  try { await api('/study/notes/' + note.id, { method: 'DELETE' }); notes.value = notes.value.filter(item => item.id !== note.id); if (noteEditing.value?.id===note.id) { noteEditing.value=undefined; noteText.value='' } }
  catch (error) { notices.failed(error) }
}
async function createEmptyTrack() {
  const request = generation
  try {
    await api<Track>('/videos/' + videoId.value + '/subtitle-tracks', { method: 'POST', body: { title: emptyTrackTitle.value, learningLanguage: learningLanguage.value, nativeLanguage: nativeLanguage.value, source: 'MANUAL' } })
    if (!(await refreshTrack(request))) return
    await loadRows(false)
    if (request !== generation) return
    emptyTrackOpen.value = false
    notices.show('字幕轨道已创建')
  } catch (error) { if (request === generation) notices.failed(error) }
}
async function onSubtitleImported() {
  const request = generation
  try {
    if (!(await refreshTrack(request))) return
    await Promise.all([loadRows(false),refreshNotes()])
    if (request === generation) notices.show('字幕已导入')
  } catch (error) { if (request === generation) notices.failed(error) }
}
function validRange(start: string, end: string): TimeRange | undefined {
  const startMs = parseTimecode(start)
  const endMs = parseTimecode(end)
  if (startMs === undefined || endMs === undefined || endMs <= startMs || (totalTime.value && endMs > totalTime.value)) return
  return { startMs, endMs }
}
function chooseTimelineCue(id: string) {
  timelinePlayer.value?.pause()
  if (timelineSaving.value || timelineDraft.value && timelineId.value !== id) {
    notices.show('请先保存或取消当前字幕的时间调整')
    return
  }
  timelineId.value = id
  const cue = timelineDraft.value ?? timelineCue.value
  if (cue) { player.value?.pause(); seek(cue.startMs) }
}
function editTimelineCue(id: string) {
  chooseTimelineCue(id)
  if (timelineId.value === id && track.value?.status === 'READY' && timelineCue.value) openEdit(timelineCue.value)
}
function setTimelineRange(value: TimeRange) {
  const cue = timelineCue.value
  if (!cue || timelineSaving.value) return
  timelineDraft.value = value.startMs === cue.startMs && value.endMs === cue.endMs ? undefined
    : { ...value, resourceId: cue.resourceId, revision: timelineDraft.value?.revision ?? cue.revision }
}
function previewTimelineTrim(ms: number, handle: 'start' | 'end') {
  if (timelineSaving.value) return
  timelinePlayer.value?.pause()
  player.value?.pause()
  seek(handle === 'end' ? Math.max(timelineRange.value?.startMs ?? 0, ms - 35) : ms)
}
async function saveTimelineRange() {
  const draft = timelineDraft.value
  if (!draft || timelineSaving.value) return
  const track = trackId.value
  const request = generation
  timelineSaving.value = true
  try {
    const saved = await api<Segment>('/subtitle-segments/' + draft.resourceId, {
      method: 'PATCH', body: { startMs: draft.startMs, endMs: draft.endMs, revision: draft.revision },
    })
    if (request !== generation) return
    if (track === trackId.value) {
      rows.value = rows.value.map(row => row.resourceId === saved.resourceId && row.revision < saved.revision ? {...saved,ownerTrackId:row.ownerTrackId} : row)
        .sort((a,b) => a.startMs - b.startMs || a.id.localeCompare(b.id))
      timelineDraft.value = undefined
      void refreshTrack().catch(notices.failed)
    }
    notices.show('字幕时间已保存')
  } catch (error) { if (request === generation) notices.failed(error) }
  finally { timelineSaving.value = false }
}

function openEdit(row?: StudyCue) {
  timelinePlayer.value?.pause()
  const limit = totalTime.value || Infinity
  const playhead = Math.max(0, Math.min(Math.round(current.value), limit - 1))
  const range = row?.resourceId === timelineDraft.value?.resourceId ? timelineDraft.value ?? row : row
  editing.value = row
  editorTab.value = 'subtitle'
  noteEditing.value = row ? notesBySegment.value.get(row.resourceId) : undefined
  noteText.value = noteEditing.value?.content || ''
  editingStart.value = formatTimecode(range?.startMs ?? playhead)
  editingEnd.value = formatTimecode(range?.endMs ?? Math.min(limit, playhead + 1500))
  editFeedback.value = ''
  editingLearning.value = row?.learningText || ''; editingNative.value = row?.nativeText || ''; editOpen.value = true
}
async function saveEdit(remove = false) {
  if (editSaving.value) return
  const range = editingRange.value
  if (!remove && !range) {
    editFeedback.value = '请输入有效的起止时间，结束时间须晚于开始时间且在视频时长内。'
    return
  }
  editFeedback.value = ''
  editSaving.value = true
  const request = generation
  const id = videoId.value
  try {
    const row = editing.value
    const subtitle = { ...range, learningText: editingLearning.value, nativeText: editingNative.value, revision: row?.revision }
    let target = row?.ownerTrackId ?? trackId.value
    if (!row && !target) {
      const manual = await api<Track>('/videos/' + id + '/subtitle-tracks', {
        method:'POST', body:{title:'手动字幕', learningLanguage:track.value?.learningLanguage || learningLanguage.value, nativeLanguage:track.value?.nativeLanguage || nativeLanguage.value},
      })
      target = manual.id
    }
    await api(row ? '/subtitle-segments/' + row.resourceId : '/subtitle-tracks/' + target + '/segments', {
      method: remove ? 'DELETE' : row ? 'PATCH' : 'POST',
      body: remove ? undefined : subtitle,
    })
    if (request !== generation) return
    if (row?.resourceId === timelineDraft.value?.resourceId) timelineDraft.value = undefined
    editOpen.value = false
    if (!(await refreshTrack(request))) return
    await loadRows(false)
    if (remove && request === generation) await refreshNotes(id)
  } catch (error) { if (request === generation) editFeedback.value=error instanceof Error ? error.message : '无法保存字幕' }
  finally { editSaving.value=false }
}
function selectRow(row: StudyCue) {
  editingSelection.value = editingSelection.value.some(item=>item.resourceId===row.resourceId) ? editingSelection.value.filter(item=>item.resourceId!==row.resourceId) : [...editingSelection.value,row]
}
function batchPanel(value: 'SPLIT'|'MERGE') {
  operation.value = value
  const row = editingSelection.value[0]
  splitTime.value = formatTimecode(row ? (row.startMs + row.endMs) / 2 : 0)
  batchFeedback.value = ''
  splitLearningFirst.value = splitLearningSecond.value = splitNativeFirst.value = splitNativeSecond.value = ''
  toolsOpen.value = true
}
async function batchEdit() {
  const selected = selectionTrack.value
  if (!selected) return
  const split = operation.value === 'SPLIT' ? parseTimecode(splitTime.value) : undefined
  const row = editingSelection.value[0]
  if (operation.value === 'SPLIT' && (!row || split === undefined || split <= row.startMs || split >= row.endMs)) {
    batchFeedback.value = '请选择这条字幕开始与结束之间的时间点。'
    return
  }
  batchFeedback.value = ''
  const request = generation
  try {
    await api('/subtitle-tracks/' + selected.id + '/batch-edit', { method: 'POST', body: { operation: operation.value, revision: selected.revision, resourceIds: editingSelection.value.map(row=>row.resourceId), splitMs: split, firstLearningText: splitLearningFirst.value || undefined, secondLearningText: splitLearningSecond.value || undefined, firstNativeText: splitNativeFirst.value || undefined, secondNativeText: splitNativeSecond.value || undefined } })
    if (request !== generation) return
    editingSelection.value = []; toolsOpen.value = false
    if (await refreshTrack(request)) await Promise.all([loadRows(false),refreshNotes()])
  } catch (error) { if (request === generation) notices.failed(error) }
}
async function updateCover() {
  const frame = player.value
  const id = videoId.value
  if (!(frame instanceof HTMLVideoElement) || frame.readyState < 2 || !frame.videoWidth || frame.seeking) {
    notices.show('等画面加载后即可截取封面')
    return
  }
  coverSaving.value = true
  try {
    const canvas = document.createElement('canvas')
    const scale = Math.min(1, 960 / Math.max(frame.videoWidth, frame.videoHeight))
    canvas.width = Math.round(frame.videoWidth * scale)
    canvas.height = Math.round(frame.videoHeight * scale)
    canvas.getContext('2d')?.drawImage(frame, 0, 0, canvas.width, canvas.height)
    const image = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', .9))
    if (!image) throw new Error('无法截取当前画面')
    const form = new FormData()
    form.set('file', image, 'cover.jpg')
    const result = await api<{ coverUrl: string }>('/videos/' + id + '/cover', { method: 'PUT', body: form })
    if (media.value && videoId.value === id) media.value.coverUrl = result.coverUrl + '?v=' + Date.now()
    notices.show('已将当前画面设为封面')
    await library.refresh()
  } catch (error) { notices.failed(error) }
  finally { coverSaving.value = false }
}

watch([() => route.query.recognize, loaded], ([mode,ready]) => {
  if (ready && mode==='audio' && desktopAudioExcerpt && video.value?.localFileKey) void openAi()
  if (ready && mode==='online' && onlineOnly.value && !aiOpen.value) void openAi()
})
async function openAi() {
  const linked = !!video.value?.localFileKey
  if (recognitionRunning.value) { progressOpen.value = true; return }
  if (linked && !desktopAudioExcerpt) { notices.show('请用新版映语桌面版截取音轨并识别。'); return }
  if (linked && !nativeVideo.value && !media.value?.url) { notices.show('请先重新定位可访问的本地源文件。'); return }
  const request = ++capabilityRequest
  draftToReplace.value = undefined
  aiOpen.value = true
  capsError.value = false
  caps.value = undefined
  textModels.value = []
  modelBindings.value = {}
  modelLoadError.value = false
  translateEnabled.value = false
  translationModelId.value = agentModelId.value = asrModelId.value = agentSpeechId.value = targetLanguage.value = ''
  advancedRecognition.value = false
  agentStrength.value = 'BALANCED'
  const preferences=session.preferences.preferences
  recognitionDefaults.value = recognitionPreferences(preferences.recognition)
  const defaultSource=subtitleLanguage(track.value?.learningLanguage || learningLanguage.value, 'en')
  recognizedSpokenLanguage.value = subtitleLanguage(String(preferences.recognitionSourceLanguage ?? ''),defaultSource)
  sourceLanguage.value = recognizedSpokenLanguage.value
  const defaultTarget=subtitleLanguage(nativeLanguage.value,'zh-CN')
  targetLanguage.value = subtitleLanguage(String(preferences.translationTargetLanguage ?? ''),defaultTarget)
  const onlineRequest = onlineOnly.value && route.query.recognize === 'online'
  if (onlineRequest) {
    const level = String(route.query.strength)
    if (['FAST','BALANCED','PRECISE','ULTRA'].includes(level)) agentStrength.value = level as AgentStrength
    sourceLanguage.value = subtitleLanguage(String(route.query.spoken ?? ''),sourceLanguage.value)
    recognizedSpokenLanguage.value = sourceLanguage.value
    targetLanguage.value = subtitleLanguage(String(route.query.translateTo ?? ''),targetLanguage.value)
  }
  if (targetLanguage.value===sourceLanguage.value) targetLanguage.value=''
  recognitionMethod.value = 'WHISPER'
  engineMode.value = 'ASR'
  rangeMode.value = 'whole'
  recognitionStart.value = formatTimecode(current.value)
  recognitionEnd.value = ''
  if (linked && !nativeVideo.value && totalTime.value > 3_600_000) {
    rangeMode.value = 'custom'
    recognitionEnd.value = formatTimecode(Math.min(Math.floor(current.value) + 3_600_000, totalTime.value))
  }
  recognitionFeedback.value = ''
  if (nativeVideo.value && !totalTime.value && video.value && session.user) {
    const length = await localRecognitionDuration(session.user.id,video.value).catch(()=>0)
    if (request !== capabilityRequest || !aiOpen.value) return
    if (!totalTime.value) duration.value = length
    if (!totalTime.value) recognitionFeedback.value = '无法读取视频时长，请重新关联源文件后重试。'
  }
  let supported: RecognitionCapabilities
  try {
    supported = await api<RecognitionCapabilities>('/ai/recognition-capabilities')
    if (request !== capabilityRequest || !aiOpen.value) return
    if (linked || onlineOnly.value) {
      supported={ ...supported, available:!!supported.audioExcerptEnabled && (supported.whisperEnabled || supported.providerAsrEnabled),
        testEngineEnabled:false, agentEnabled:supported.agentEnabled && (supported.whisperEnabled || supported.providerAsrEnabled),
        modes:supported.modes.filter(mode=>mode==='ASR') }
    } else if (isAudio.value) {
      supported={ ...supported, available:supported.whisperEnabled || supported.providerAsrEnabled || supported.testEngineEnabled,
        agentEnabled:supported.agentEnabled && (supported.whisperEnabled || supported.providerAsrEnabled), modes:supported.modes.filter(mode=>mode==='ASR') }
    }
    if (!supported.available) { caps.value = supported; return }
  } catch {
    if (request === capabilityRequest && aiOpen.value) capsError.value = true
    return
  }
  try {
    const [providers, bindings] = await Promise.all([
      api<{ id: string; name: string; enabled: boolean; apiProtocol: string }[]>('/ai/providers'),
      api<Record<string,string>>('/ai/model-bindings'),
    ])
    const models = await Promise.allSettled(providers.filter(p => p.enabled && ['OPENAI_COMPATIBLE','LIBRETRANSLATE'].includes(p.apiProtocol)).map(async provider => {
      const entries = await api<{ id: string; displayName: string; modelIdentifier: string; enabled: boolean; capabilities: string[] }[]>('/ai/providers/' + provider.id + '/models')
      return entries.filter(model => model.enabled)
        .map(model => ({ id: model.id, name: model.displayName || model.modelIdentifier, provider: provider.name, protocol:provider.apiProtocol, capabilities: model.capabilities }))
    }))
    if (request !== capabilityRequest || !aiOpen.value) return
    textModels.value = models.flatMap(model=>model.status==='fulfilled' ? model.value : [])
    modelLoadError.value = models.some(model=>model.status==='rejected')
    modelBindings.value = bindings
    if (asrModels.value.some(model => model.id === bindings.ASR)) asrModelId.value = bindings.ASR
    agentSpeechId.value = supported.whisperEnabled ? 'whisper' : asrModelId.value
    if (!speechOnly.value && !agentModels.value.length && supported.whisperEnabled &&
        textModels.value.some(m=>m.protocol==='OPENAI_COMPATIBLE' && m.capabilities.includes('TEXT'))) agentStrength.value='FAST'
    const preferredModel = speechOnly.value ? preferences.audioRecognitionModelId ?? preferences.recognitionModelId : preferences.recognitionModelId
    if (typeof preferredModel==='string' && agentModels.value.some(model=>model.id===preferredModel)) {
      agentModelId.value=preferredModel
    } else if (agentModels.value.length===1 && (preferredModel===undefined || onlineOnly.value)) agentModelId.value=agentModels.value[0].id
    if (onlineOnly.value && asrModels.value.length===1 && !asrModelId.value) asrModelId.value=asrModels.value[0].id
    if (asrModels.value.length===1 && !agentSpeechId.value) agentSpeechId.value=asrModels.value[0].id
    advancedRecognition.value = (!agentModelId.value && !!agentModels.value.length) || (speechOnly.value && !agentSpeechId.value)
  } catch {
    if (request !== capabilityRequest || !aiOpen.value) return
    modelLoadError.value = true
  }
  caps.value = supported
  const providerPreferred = recognitionDefaults.value.speechEngine === 'OPENAI_ASR' && supported.providerAsrEnabled
  recognitionMethod.value = supported.agentEnabled && (!onlineOnly.value || agentModels.value.length) ? 'AGENT'
    : providerPreferred ? 'OPENAI_ASR' : supported.whisperEnabled ? 'WHISPER'
    : supported.providerAsrEnabled ? 'OPENAI_ASR' : 'TEST'
  if (onlineRequest && route.query.translateTo && targetLanguage.value && recognitionMethod.value === 'AGENT') {
    translateEnabled.value = true
    advancedRecognition.value = true
  }
}
let idempotency = ''
let submittedRecognition = ''
watch(tabClip, () => { idempotency = ''; recognitionFeedback.value = '' })
async function recognize(confirmed?: Track) {
  if (recognitionPending.value) return
  const method = recognitionMethod.value
  const resource = video.value
  const clip = onlineOnly.value ? tabClip.value : undefined
  if (onlineOnly.value && !clip) { recognitionFeedback.value='请先分享视频标签页声音。'; return }
  const agent = method==='AGENT'
  const start = clip ? clipWindow.value?.start : rangeMode.value === 'current' ? Math.round(current.value)
    : rangeMode.value === 'custom' ? parseTimecode(recognitionStart.value) : 0
  const limit = clip ? clipWindow.value?.end
    : rangeMode.value === 'custom' && recognitionEnd.value.trim() ? parseTimecode(recognitionEnd.value) : null
  if (start === undefined || limit === undefined || (limit ?? totalTime.value) <= start || (limit ?? 0) > (clip ? 604800000 : totalTime.value)) {
    recognitionFeedback.value = '请选择有效时段，结束时间须晚于开始时间且在媒体时长内。'
    return
  }
  if (method === 'OPENAI_ASR' && !asrModelId.value) {
    recognitionFeedback.value = '请先选择供应商语音模型。'
    return
  }
  const translate = translateEnabled.value && method!=='TEST'
  if (audioAgent.value && !(agentSpeechId.value==='whisper' && caps.value?.whisperEnabled)
      && !asrModels.value.some(model=>model.id===agentSpeechId.value)) {
    recognitionFeedback.value = '请先选择语音转写模型。'
    return
  }
  if (agent && !agentModels.value.some(model=>model.id===agentModelId.value)) {
    recognitionFeedback.value = voicePass.value ? '请先选择文本基座模型。' : '请先选择支持图像输入和文本生成的基座模型。'
    return
  }
  if (translate && (!targetLanguage.value || targetLanguage.value===sourceLanguage.value)) {
    recognitionFeedback.value = '请选择与源语言不同的目标语言。'
    return
  }
  if (translate && !agent && !translationModelId.value) {
    recognitionFeedback.value = '请选择翻译源。'
    return
  }
  recognitionFeedback.value = ''
  const id = videoId.value
  const request = generation
  const account = session.user?.id
  const end = resource?.localFileKey ? limit ?? (resource.durationMs || totalTime.value) : limit
  const directVideo = nativeVideo.value && agent
  if (resource?.localFileKey && (!end || end <= start || (!directVideo && end - start > 3_600_000))) {
    recognitionFeedback.value = '桌面音轨单次最多识别 60 分钟，请指定更短的时段。'
    return
  }
  // Do not extract and send a long desktop excerpt twice just to ask for overwrite confirmation.
  if ((clip || resource?.localFileKey) && !confirmed && track.value && primaryRows.value.length) {
    replaceTrack.value = track.value
    return
  }
  const remembered = {
    ...(method!=='TEST' ? {recognitionSourceLanguage:sourceLanguage.value} : {}),
    ...(translate ? {translationTargetLanguage:targetLanguage.value} : {}),
    ...(audioAgent.value ? {audioRecognitionModelId:agentModelId.value} : agent && selectedAgent.value?.capabilities.includes('VISION') ? {recognitionModelId:agentModelId.value} : {}),
  }
  const body = {
    learningLanguage: sourceLanguage.value,
    nativeLanguage: translate ? targetLanguage.value : method === 'TEST' ? subtitleLanguage(nativeLanguage.value, 'zh-CN') : sourceLanguage.value,
    mode: method === 'TEST' ? engineMode.value : agent && !speechOnly.value ? 'ASR_OCR' : 'ASR',
    startMs: start, endMs: end,
    asrModelId: method === 'OPENAI_ASR' ? asrModelId.value
      : audioAgent.value && agentSpeechId.value!=='whisper' ? agentSpeechId.value : undefined,
    translationModelId: translate && !agent && translationModelId.value!==freeTranslation ? translationModelId.value : null,
    options: agent ? { engine: method, agentModelId: agentModelId.value, agentStrength: agentStrength.value,
      ...(translate ? { agentTranslate: 'true' } : {}) }
      : { engine: method },
  }
  if (translate && !agent && translationModelId.value===freeTranslation) Object.assign(body.options,{ translationSource:'MYMEMORY' })
  if (clip && clipWindow.value?.skip) Object.assign(body.options,{clipTrimMs:String(clipWindow.value.skip)})
  if (confirmed) Object.assign(body.options, {replaceTrackId:confirmed.id, replaceRevision:String(confirmed.revision)})
  if (confirmed && draftToReplace.value) Object.assign(body.options, {replaceDraftTaskId:draftToReplace.value})
  const signature = id + JSON.stringify(body)
  if (!idempotency || signature !== submittedRecognition) idempotency = uniqueId()
  submittedRecognition = signature
  recognitionPending.value = true
  try {
    let payload: typeof body | FormData = body
    if (directVideo && resource && account) {
      await authorizeLocalRecognition(account,resource)
      if (session.user?.id !== account || request !== generation) return
    } else if (clip || (resource?.localFileKey && account && end)) {
      const audio = clip ? new File([clip.audio], 'tab.webm', {type:'audio/webm'})
        : await extractLocalAudio(account!,resource!,start,end!)
      if (session.user?.id !== account || request !== generation) return
      const form = new FormData()
      form.append('request',new Blob([JSON.stringify(body)],{type:'application/json'}))
      form.append('audio',audio)
      payload = form
    }
    const result = await api<{taskId:string;trackId:string}>('/videos/' + id + '/recognitions', {
      method: 'POST', headers: { 'Idempotency-Key': idempotency }, body:payload,
    })
    idempotency = ''
    if (account && account===session.user?.id && Object.entries(remembered).some(([key,value])=>session.preferences.preferences[key]!==value)) {
      void session.save({preferences:remembered}).catch(notices.failed)
    }
    if (request === generation) {
      activeTask.value = undefined
      aiOpen.value = false
      connect(result.taskId)
      await nextTick()
      if (request === generation) {
        progressOpen.value = recognitionRunning.value
        if (await refreshTrack(request)) await Promise.all([loadRows(false),refreshNotes(id)])
      }
    }
    notices.show('识别任务已提交')
    await tasks.sync()
  } catch (error) {
    if (error instanceof Error && 'status' in error && Number(error.status) < 500) idempotency = ''
    if (request !== generation) return
    if (error instanceof Error && 'code' in error && (error.code==='RECOGNITION_REPLACE_REQUIRED' || error.code==='RECOGNITION_DRAFT_EXISTS')) {
      const refreshed = await refreshTrack(request).catch(failure => { notices.failed(failure); return false })
      if (refreshed && aiOpen.value) {
        replaceTrack.value = track.value
        draftToReplace.value = error.code==='RECOGNITION_DRAFT_EXISTS' ? track.value?.taskId : undefined
        if (!replaceTrack.value) recognitionFeedback.value = error.message
      }
    } else if (clip || replaceTrack.value || resource?.localFileKey) recognitionFeedback.value = error instanceof Error ? error.message : '提交失败，请重试。'
    else notices.failed(error)
  } finally { recognitionPending.value = false }
}
function highlight(text: string) {
  const term = find.value.trim()
  if (!term) return [{ value: text, match: false }]
  const parts: { value: string; match: boolean }[] = []
  const lower = text.toLocaleLowerCase()
  let offset = 0
  let index = lower.indexOf(term.toLocaleLowerCase())
  while (index >= 0) {
    parts.push({ value: text.slice(offset,index), match: false }, { value: text.slice(index,index+term.length), match: true })
    offset = index+term.length; index = lower.indexOf(term.toLocaleLowerCase(),offset)
  }
  return [...parts,{value:text.slice(offset),match:false}]
}
</script>

<template>
  <div class="page study-page" :class="{ 'is-study-fullscreen':studyFullscreen }">
    <div class="study-header">
    <div class="page-heading">
      <div class="study-title">
        <RouterLink :to="returning" class="ui-button icon" :aria-label="returnLabel" :title="returnLabel"><ChevronLeft :size="22" /></RouterLink>
        <div class="study-title-text">
          <h1>{{ video?.title || '学习工作台' }}</h1>
          <div v-if="video" class="study-time muted" role="group" aria-label="学习时长">
            <span>累计学习 <strong data-study-total>{{ studyTotalMs===null ? '—' : minuteFormat.format(Math.floor(studyTotalMs / 60000)) }}</strong> 分钟</span>
          </div>
        </div>
      </div>
      <div class="heading-actions">
        <UiButton v-if="video && !lite" variant="icon" title="自测" aria-label="自测" aria-haspopup="dialog" @click="openPractice"><ClipboardCheck :size="17" /></UiButton>
        <UiButton v-if="video && !isAudio" variant="icon" title="更改布局" aria-label="更改布局" @click="layoutOpen=true"><LayoutTemplate :size="17" /></UiButton>
        <UiButton v-if="video" variant="icon" :aria-label="studyFullscreen?'退出工作台全屏':'工作台全屏'" :title="studyFullscreen?'退出工作台全屏':'工作台全屏'"
          :aria-pressed="studyFullscreen" @click="studyFullscreen=!studyFullscreen"><component :is="studyFullscreen?Minimize:Maximize" :size="17" /></UiButton>
      </div>
    </div>
    </div>
    <EmptyState v-if="openingError" :icon="Captions" title="无法打开资源"><UiButton @click="openStudy">重试</UiButton></EmptyState>
    <div v-else-if="!video" class="loading-label muted">正在打开资源…</div>
    <template v-else>
      <section v-if="video.localFileKey && (!media?.url || route.query.locate==='1')" class="local-source" aria-label="本地源文件">
        <div>
          <strong>{{ locatingLocal ? (localHint || '正在查找本地文件…') : media?.url ? '已找到本地源文件' : desktopLocalMedia ? '本地链接暂不可用' : '需要关联本机源文件' }}</strong>
          <p class="muted">{{ (!locatingLocal && localHint) || (desktopLocalMedia ? video.originalFilename : '选择「'+video.originalFilename+'」在本页播放，源文件不会上传。') }}</p>
        </div>
        <div v-if="desktopLocalMedia" class="heading-actions">
          <UiButton :disabled="locatingLocal" @click="resolveLocalSource('find')">查找源文件</UiButton>
          <UiButton :disabled="locatingLocal" @click="resolveLocalSource('relink')">手动重新定位</UiButton>
        </div>
        <label v-else class="ui-button default">选择本机源文件<input class="sr-only" type="file" accept="audio/*,video/*,.mkv" @change="chooseSource($event.target as HTMLInputElement)" /></label>
      </section>
      <div ref="board" class="study-board" :class="isAudio ? 'audio-board' : 'captions-'+layout.position"
        :style="{ '--player-ratio':layout.playerRatio+'%', '--caption-height':layout.sidebarHeight+'px' }">
        <div class="player-column">
          <OnlinePlayer v-if="onlineOnly && video.online" :key="video.id" :source="video.online" :video="video"
            :position="current" @updated="openStudy" @seek="seek" @import="importOpen=true" @recognize="openAi" />
          <div v-else class="study-panel player-panel">
            <div v-if="!isAudio || !media?.url" class="panel-head player-panel-actions"><UiButton size="small" variant="ghost" aria-haspopup="dialog" :disabled="!totalTime" @click="openTimeline"><Rows3 :size="15" /> 字幕时间轴</UiButton><UiButton v-if="!isAudio" variant="icon" title="将当前画面设为封面" aria-label="将当前画面设为封面" :disabled="!media?.url || coverSaving" @click="updateCover"><ImagePlus :size="16" /></UiButton></div>
            <div ref="playerFrame" class="player-frame">
              <div v-if="playbackProblem" role="alert" class="media-warning">
                <span>{{ playbackProblem }}</span>
                <UiButton size="small" @click="toggle">重试播放</UiButton>
              </div>
              <template v-if="isAudio">
                <audio v-if="media?.url" ref="player" :src="media.url" :crossorigin="video.localFileKey ? 'anonymous' : undefined" preload="metadata" aria-label="学习音频"
                  @loadedmetadata="metadata" @timeupdate="tick" @play="playing=true" @playing="checkListeningBoundary" @seeked="checkListeningBoundary" @ratechange="checkListeningBoundary"
                  @waiting="clearListeningTimer" @pause="paused" @ended="finished"
                  @error="playbackFailed" />
                <AudioWaveform v-if="media?.url" :key="videoId" :duration-ms="totalTime" :current-ms="current" :playing="playing"
                  :peaks="media.waveform ?? []" :loading="waveformLoading"
                  :error="waveformError" @seek="seek" @retry="waveformAttempt++">
                  <UiButton size="small" variant="ghost" aria-haspopup="dialog" :disabled="!totalTime" @click="openTimeline"><Rows3 :size="15" /> 字幕时间轴</UiButton>
                </AudioWaveform>
                <div v-else class="audio-unavailable">音频暂不可播放 <RouterLink target="_blank" rel="noopener" v-if="!video.localFileKey" to="/tasks">查看任务</RouterLink></div>
              </template>
              <div v-else class="video-viewport">
                <video v-if="media?.url" ref="player" :src="media.url" :crossorigin="video.localFileKey ? 'anonymous' : undefined" :poster="media.coverUrl || video.coverUrl || undefined" playsinline preload="metadata" aria-label="学习视频"
                  @loadedmetadata="metadata" @timeupdate="tick" @play="playing=true" @playing="checkListeningBoundary" @seeked="checkListeningBoundary" @ratechange="checkListeningBoundary"
                  @waiting="clearListeningTimer" @pause="paused" @ended="finished" @click="toggle" @error="playbackFailed" />
                <div v-else class="video-unavailable">{{ locatingLocal ? localHint || '正在打开视频…' : '视频暂不可播放' }} <RouterLink target="_blank" rel="noopener" v-if="!video.localFileKey" to="/tasks">查看任务</RouterLink></div>
                <div v-if="!dictating && overlay && active && display!=='BLIND'" class="video-captions">
                  <div v-if="display!=='NATIVE' && active.learningText">{{ active.learningText }}</div><div v-if="display!=='LEARNING' && active.nativeText">{{ active.nativeText }}</div>
                </div>
              </div>
              <div class="player-controls">
                <input v-if="!isAudio" class="seek-slider" type="range" aria-label="播放进度" :max="duration || 1" min="0" step="100" :value="current" @input="seek(Number(($event.target as HTMLInputElement).value))" />
                <div class="player-control-row">
                  <UiButton variant="icon" :aria-label="playing?'暂停':'播放'" :title="playing?'暂停':'播放'" :disabled="!media?.url" @click="toggle"><component :is="playing ? Pause : Play" :size="19" /></UiButton>
                  <template v-if="!dictating">
                    <UiButton variant="icon" title="后退 5 秒" aria-label="后退 5 秒" @click="seek(current-5000)"><RotateCcw :size="16" /></UiButton>
                    <UiButton variant="icon" title="上一句" aria-label="上一句" @click="jumpCue(-1)"><SkipBack :size="17" /></UiButton>
                    <UiButton variant="icon" title="下一句" aria-label="下一句" @click="jumpCue(1)"><SkipForward :size="17" /></UiButton>
                    <UiButton variant="icon" title="前进 5 秒" aria-label="前进 5 秒" @click="seek(current+5000)"><RotateCw :size="16" /></UiButton>
                  </template>
                  <span class="player-time">{{ timestamp(current) }} <span>/</span> {{ timestamp(duration) }}</span>
                  <span class="toolbar-spacer" />
                  <UiSelect v-if="!isAudio && !dictating" v-model="display" class="player-subtitle-mode" aria-label="字幕显示语言"><option value="BILINGUAL">双语</option><option value="LEARNING">原文</option><option value="NATIVE">译文</option><option value="BLIND">盲听</option></UiSelect>
                  <label class="player-volume" title="音量"><Volume2 :size="16" /><input v-model.number="volume" type="range" min="0" max="1" step=".05" aria-label="音量" @input="setVolume" /></label>
                  <UiSelect v-model="rate" aria-label="播放速度" @change="setRate"><option v-for="value in [.5,.75,1,1.25,1.5,1.75,2]" :key="value" :value="value">{{ value }}×</option></UiSelect>
                  <UiButton :variant="dictating ? 'ghost' : 'icon'" size="small" class="player-repeat"
                    title="循环当前字幕" aria-label="循环当前字幕" :aria-pressed="dictating ? dictationLoop : !!repeatId"
                    :disabled="!media?.url || (dictating ? !dictationLine : !rows.length)" @click="repeatCue">
                    <Repeat2 :size="17" /><span v-if="dictating">循环</span>
                  </UiButton>
                  <UiButton v-if="!isAudio && !dictating" variant="icon" title="字幕覆盖" aria-label="字幕覆盖" :aria-pressed="overlay" @click="overlay=!overlay"><Captions :size="17" /></UiButton>
                  <UiButton v-if="!isAudio" variant="icon" title="全屏" aria-label="全屏" @click="fullscreen"><Maximize :size="17" /></UiButton>
                </div>
              </div>
            </div>
          </div>
          <StudyDictation v-if="dictating && dictationLine" ref="dictationEditor" class="study-dictation-editor"
            :parts="dictationLine.parts" :answers="dictationAttempt?.answers ?? []" :solutions="dictationLine.solutions" :results="dictationAttempt?.results"
            :active-blank="dictationBlank" :has-previous="dictationIndex>0" :has-next="dictationIndex<dictationLines.length-1"
            :ready="loaded && !!media?.url" :playing="!!listeningClip && playing"
            @answer="dictation.answer" @focus="dictationBlank=$event" @submit="submitDictation" @retry="retryDictation" @move="moveDictation" @play="playDictation" />
        </div>
        <div v-if="!isAudio" class="study-resizer" role="separator" :aria-orientation="stacked ? 'horizontal' : 'vertical'"
          aria-label="字幕面板尺寸" tabindex="0" @pointerdown="resize"
          @keydown.left.prevent="nudge(-2,0)" @keydown.right.prevent="nudge(2,0)"
          @keydown.up.prevent="nudge(0,20)" @keydown.down.prevent="nudge(0,-20)"></div>
        <StudyPanels v-model="sideTab" v-model:pinned="pinnedTab" :audio="isAudio" :count="rows.length"
          :agent-visited="agentVisited" :dictation-visited="dictationVisited">
          <template #agent>
            <AgentPage v-if="video" :key="videoId" :visible="visibleTab('agent')" :video-context="agentScene" :adjust-rate="changeAgentRate" :apply-playback="applyPlayback" @words-changed="loadFavoriteTerms(generation).catch(notices.failed)" />
          </template>
          <template #overview>
            <StudyOverview :video="video" :download-url="media?.downloadUrl" @favorite-change="video.favorited=$event" @note-change="video.note=$event">
              <template #extras>
                <details v-if="legacyNotes.length" class="legacy-study-notes">
                  <summary>学习笔记 · {{ legacyNotes.length }}</summary>
                  <div v-for="note in legacyNotes" :key="note.id" class="note-row">
                    <button class="time-button" @click="seek(note.positionMs)">{{ timestamp(note.positionMs) }}</button>
                    <span>{{ note.content }}</span>
                    <UiButton variant="icon" aria-label="删除笔记" @click="removeNote(note)"><X :size="14" /></UiButton>
                  </div>
                </details>
              </template>
            </StudyOverview>
          </template>
          <template #dictation>
            <DictationSetup v-if="track && canDictate" :key="track.id+':'+track.revision"
              v-model="dictationDeck" :track-id="track.id" :revision="track.revision" />
            <StudyDictationList v-if="!canDictate || dictationDeck" :lines="dictationLines" :selected-id="dictationSelected" :active-blank="dictationBlank"
              :loading="loadingRows" :attempt-for="dictation.attemptFor" @select="selectDictation">
              <template #empty>
                <UiButton :disabled="recognitionRunning" @click="importOpen=true"><FileInput :size="16" /> 导入字幕</UiButton>
              </template>
            </StudyDictationList>
          </template>
          <template #vocabulary>
            <VideoVocabulary :video-id="videoId" :favorites="favoriteTerms" :busy="savingWord" @seek="seekVocabulary" @details="openVocabularyWord" @favorite="toggleVocabularyWord" />
          </template>
          <template #transcript>
            <StudyTranscript :rows="rows" :active-id="sidebarCue?.resourceId" v-model:display="sidebarDisplay"
              :loading="loadingRows" :can-export="!!exportTrackId"
              :saved-terms="savedTerms" @seek="selectCue" @lookup="lookup"
              @export="openExport" />
          </template>
          <template #captions>
            <section class="caption-panel" aria-label="字幕面板">
              <div class="caption-tools">
                <div v-if="track" class="caption-tool-row caption-search-row">
                  <div class="search-bar"><Search :size="15" /><input v-model="find" aria-label="当前字幕搜索" placeholder="搜索字幕或笔记" /></div>
                  <UiButton variant="icon" title="新增字幕" aria-label="新增字幕" :disabled="recognitionRunning" @click="openEdit()"><Plus :size="17" /></UiButton>
                  <UiButton variant="icon" :aria-pressed="selectionMode" :title="selectionMode?'完成选择':'选择'" :aria-label="selectionMode?'完成选择':'选择'" @click="selectionMode=!selectionMode; editingSelection=[]"><ListChecks :size="16" /></UiButton>
                </div>
                <div class="caption-tool-row caption-filters">
                  <UiSelect v-if="track" v-model="cueFilter" aria-label="字幕筛选">
                    <option value="all">全部条目</option>
                    <option value="favorites">已收藏</option>
                    <option value="notes">有笔记</option>
                    <option value="untranslated">无译文</option>
                  </UiSelect>
                  <UiSelect v-if="track" v-model="sidebarDisplay" aria-label="侧栏字幕语言"><option value="BILINGUAL">双语</option><option value="LEARNING">原文</option><option value="NATIVE">译文</option></UiSelect>
                  <span v-if="!track" class="muted">字幕</span>
                  <div class="caption-follow-actions">
                    <UiButton variant="icon" title="导入字幕" aria-label="导入字幕" :disabled="recognitionRunning" @click="importOpen=true"><FileInput :size="16" /></UiButton>
                    <UiButton variant="icon" :title="recognitionRunning?'识别进度':'字幕识别'" :aria-label="recognitionRunning?'识别进度':'字幕识别'" @click="openAi"><Sparkles :size="16" /></UiButton>
                    <UiButton v-if="track" variant="icon" title="自动跟随" aria-label="自动跟随" :aria-pressed="follow" @click="follow=!follow; follow && scrollToCue()"><ScanLine :size="16" /></UiButton>
                    <UiButton v-if="track" variant="icon" title="回到当前字幕" aria-label="回到当前字幕" :disabled="!sidebarCue" @click="scrollToCue"><Crosshair :size="16" /></UiButton>
                  </div>
                </div>
                <div v-if="selectionMode" class="caption-tool-row caption-filters"><small>已选 {{ editingSelection.length }} 条</small><UiButton size="small" :disabled="editingSelection.length!==1" @click="batchPanel('SPLIT')">拆分</UiButton><UiButton size="small" :disabled="editingSelection.length<2 || !selectionTrack" @click="batchPanel('MERGE')">合并</UiButton></div>
              </div>
          <div v-if="recognitionRunning" class="recognition-progress">
            <button class="bare-link" type="button" @click="progressOpen=true"><span>{{ recognitionProgressText }}</span></button>
          </div>
          <div v-if="!trackId" class="caption-empty"><EmptyState :icon="Captions" title="还没有字幕"
            :message="onlineOnly ? '可导入字幕，或点「在线识别」分享视频标签页声音。' : '使用上方图标导入或识别字幕。'"><button class="bare-link" :disabled="recognitionRunning" @click="emptyTrackOpen=true">创建空字幕轨道</button></EmptyState></div>
          <div v-else-if="!filtered.length" class="caption-empty muted">{{ loadingRows ? '正在读取字幕…' : find || cueFilter!=='all' ? '没有匹配的字幕' : '暂无字幕条目' }}</div>
          <div v-show="!!filtered.length" ref="list" class="caption-list">
            <div v-for="group in captionGroups" :key="group[0]?.resourceId" :class="{ 'favorite-cue-group':group.length>1 }">
            <div v-for="row in group" :key="row.resourceId" class="caption-row" :class="{ active:isExpanded(row), collapsed:!isExpanded(row) }" :data-cue-resource="row.resourceId">
              <div class="cue-time-tools">
                <button class="time-button" :aria-label="'跳至 '+timestamp(row.startMs)" @click="selectCue(row)">{{ timestamp(row.startMs) }}</button>
                <button v-if="!selectionMode && row.learningText?.trim()" type="button" class="shadow-cue"
                  :aria-label="'跟读 '+timestamp(row.startMs)+' 的台词'" title="台词跟读" @click="startShadow(row)"><Mic :size="15" /></button>
              </div>
              <div class="caption-text">
                <div class="cue-lines">
                  <div v-if="row.learningText && sidebarDisplay!=='NATIVE'" class="learning-line" @click.self="!selectedText() && selectCue(row)">
                    <StudyWordLine :text="row.learningText" :query="find" :saved="savedTerms()"
                      @lookup="(word,event)=>lookup(word,row,event)" @seek="!selectedText() && selectCue(row)" />
                  </div>
                  <div v-if="row.nativeText && sidebarDisplay!=='LEARNING'" class="native-line" @click="!selectedText() && selectCue(row)"><template v-for="(part,key) in highlight(row.nativeText)" :key="key"><mark v-if="part.match">{{ part.value }}</mark><span v-else>{{ part.value }}</span></template></div>
                </div>
                <button v-if="notesBySegment.has(row.resourceId)" type="button" class="cue-note" :title="notesBySegment.get(row.resourceId)?.content" :disabled="selectionMode || !canEditCue(row)" @click="openEdit(row); editorTab='note'"><NotebookPen :size="13" /><span>{{ notesBySegment.get(row.resourceId)?.content }}</span></button>
              </div>
              <div v-if="canEditCue(row)" class="caption-row-tools">
                <template v-if="!selectionMode">
                  <UiButton variant="icon" :aria-label="'编辑 '+timestamp(row.startMs)+' 的字幕'" title="编辑字幕与笔记" @click="openEdit(row)"><Pencil :size="15" /></UiButton>
                  <FavoriteSentenceButton v-if="canFavoriteCue(row)" :video-id="videoId" :segment-id="row.resourceId" :revision="row.revision" icon-only />
                </template>
                <input v-else :checked="editingSelection.some(x=>x.resourceId===row.resourceId)" :aria-label="'选择 '+timestamp(row.startMs)+' 的字幕'" type="checkbox" @change="selectRow(row)" />
              </div>
            </div>
            </div>
            <div data-scroll-room aria-hidden="true" />
          </div>
          </section>
          </template>
        </StudyPanels>
      </div>
    </template>
    <ShadowingDialog v-if="shadowCue" :text="shadowCue.learningText" :translation="shadowCue.nativeText || ''"
      :duration="shadowCue.endMs-shadowCue.startMs" :playable="loaded && !!media?.url && !onlineOnly && !playbackProblem" :playing="!!listeningClip && playing"
      @play="playListening(shadowCue,false)" @stop="stopListening" @close="closeShadow()" />
    <AskSubtitle v-if="lessonLine" :line="lessonLine" @close="lessonLine=undefined"/>
    <div v-if="lookupOpen" ref="lookupPanel" class="word-popover" tabindex="-1" :style="{left:lookupPoint.x+'px',top:lookupPoint.y+'px'}" role="region" aria-label="划词结果" @keydown.esc.stop="closeLookup(true)">
      <div class="word-popover-heading"><h3>{{ entry?.lemma || lookupText }}</h3><UiButton variant="icon" :title="pronunciationBusy ? '正在发音' : '发音'" :aria-label="pronunciationBusy ? '正在发音' : '发音'" :disabled="pronunciationBusy" @click="audioWord" ><Volume2 :size="17" /></UiButton><UiButton variant="icon" title="关闭查词" aria-label="关闭查词" @click="closeLookup(true)"><X :size="16" /></UiButton></div>
      <template v-if="lookupText.length<=200">
      <p v-if="loadingWord" class="muted">正在查询…</p><template v-else-if="entry"><small v-if="entry.phoneticUs || entry.phoneticUk || entry.phoneticUnspecified">{{ entry.phoneticUs || entry.phoneticUk || entry.phoneticUnspecified }}</small><p v-for="(sense,index) in entry.senses.slice(0,2)" :key="index" class="word-sense-preview">{{ formatPartOfSpeech(sense.partOfSpeech) }} {{ sense.definitionNative || sense.definitionLearning }}</p></template><template v-else>
        <p v-if="waitingForPhrase" class="muted">正在导入英语短语，稍后自动重查…</p>
        <p v-else class="muted">词库暂未收录</p>
        <GenerateWord v-if="!waitingForPhrase" :word="lookupText" :language="lookupLanguage" :sentence="context?.learningText" @saved="entry=$event; nextTick(positionLookup)" />
      </template>
      </template>
      <button v-if="savedWordId && context" class="bare-link sentence-link" type="button" :disabled="savingWord || linkedSentence" @click="linkSentence">
        {{ linkedSentence?'已关联本句':'将本句关联到收藏' }}
      </button>
      <div class="word-popover-actions">
        <button v-if="canAskSubtitle && context" class="ask-selection" type="button" title="将选段和当前台词发给文本模型讲解" @click="askSubtitle"><Sparkles :size="14"/>问问 AI</button>
        <template v-if="lookupText.length<=200">
        <WordStar :active="!!savedWordId" :busy="loadingWord || savingWord" @toggle="toggleWord()" />
        <button class="bare-link word-detail-link" type="button" :disabled="loadingWord" @click="showDictionary">详情</button>
        </template>
      </div>
    </div>
    <UiDialog v-model="timelineOpen" title="字幕时间轴" size="xl" :busy="timelineSaving">
      <div v-if="totalTime" class="dialog-timeline">
        <div v-if="media?.url && isAudio" class="timeline-audio">
          <audio ref="timelinePlayer" :src="media.url" controls preload="metadata" aria-label="字幕时间轴音频"
            @loadedmetadata="syncTimelinePlayer" @timeupdate="updateTimelinePlayhead" />
        </div>
        <div v-else-if="media?.url" class="timeline-video">
          <video ref="timelinePlayer" :src="media.url" :poster="media.coverUrl || undefined"
            controls playsinline preload="metadata" aria-label="时间轴视频预览" @loadedmetadata="syncTimelinePlayer" @timeupdate="updateTimelinePlayhead" />
          <div v-if="overlay && active && display!=='BLIND'" class="video-captions">
            <div v-if="display!=='NATIVE' && active.learningText">{{ active.learningText }}</div>
            <div v-if="display!=='LEARNING' && active.nativeText">{{ active.nativeText }}</div>
          </div>
        </div>
            <div class="section-heading">
              <div><strong>{{ track?.title || '字幕轨道' }}</strong><small v-if="timelineRange">{{ formatTimecode(timelineRange.startMs) }} – {{ formatTimecode(timelineRange.endMs) }}</small></div>
              <div class="heading-actions">
                <UiButton v-if="track?.status==='READY'" size="small" variant="ghost" :disabled="recognitionRunning || timelineSaving || !!timelineDraft" @click="openEdit()"><Plus :size="15" /> 新增字幕</UiButton>
                <UiButton v-else-if="!track" size="small" @click="timelinePlayer?.pause(); emptyTrackOpen=true">创建轨道</UiButton>
                <UiButton v-if="timelineCue && track?.status==='READY'" size="small" :disabled="recognitionRunning || timelineSaving" @click="openEdit(timelineCue)">编辑当前字幕</UiButton>
              </div>
            </div>
            <TimelineTrack :key="trackId" :duration-ms="totalTime" :playhead-ms="current" label="单轨字幕时间轴"
              :clips="timelineClips" :active-id="active?.resourceId" :selected-id="timelineId" :range="timelineRange"
              :range-text="timelineClips.find(clip=>clip.id===timelineId)?.text"
              @seek="seek" @select="chooseTimelineCue" @edit="editTimelineCue" @range="setTimelineRange" @trim="previewTimelineTrim" />
            <div v-if="timelineDraft" class="timeline-draft">
              <small>时间调整尚未保存</small>
              <div class="heading-actions"><UiButton size="small" :disabled="timelineSaving" @click="timelineDraft=undefined">取消调整</UiButton><UiButton size="small" variant="primary" :disabled="timelineSaving" @click="saveTimelineRange">保存时间</UiButton></div>
            </div>
      </div>
    </UiDialog>
    <VideoPractice v-if="testOpen" :video-id="videoId" @close="testOpen=false" />
    <StudyLayoutDialog v-model="layoutOpen" :layout="layout" @apply="applyStudyLayout" />
    <UiDialog v-model="wordDetailsOpen" title="单词详情" wide stable :busy="savingWord" :return-focus="lookupAnchor">
      <WordInfo v-if="entry" :entry="entry" :favorite="!!savedWordId" :favorite-disabled="savingWord || loadingWord"
        :pronouncing="pronunciationBusy" @favorite="toggleWord()" @pronounce="audioWord" />
      <p v-else-if="loadingWord" role="status" class="muted">正在查询…</p>
      <template v-else-if="lookupText">
        <div class="section-heading">
          <h2>{{ lookupText }}</h2>
          <WordStar :active="!!savedWordId" :busy="savingWord || loadingWord" @toggle="toggleWord()" />
        </div>
        <p class="muted">{{ loadingWord ? '正在查询…' : '词库暂未收录。' }}</p>
        <GenerateWord :word="lookupText" :language="lookupLanguage" @saved="entry=$event" />
        <CorpusWordLink :term="lookupText" />
      </template>
      <UiButton v-if="savedWordId && context" size="small" :disabled="savingWord || linkedSentence" @click="linkSentence">
        {{ linkedSentence?'已关联本句':'将本句关联到收藏' }}
      </UiButton>
      <RouterLink target="_blank" rel="noopener" class="bare-link word-dictionary-link" :to="{ path:'/dictionary', query:{ q:entry?.lemma || lookupText || undefined } }">
        打开词典
      </RouterLink>
    </UiDialog>
    <UiDialog v-model="manualOpen" title="添加个人词条" :busy="savingWord" :return-focus="lookupAnchor">
      <form class="form-stack" @submit.prevent="toggleWord(true)">
        <strong>{{ lookupText }}</strong>
        <label>备注<textarea v-model.trim="definition" rows="3" /></label>
        <div class="dialog-footer"><UiButton variant="primary" type="submit" :disabled="savingWord">收藏单词</UiButton></div>
      </form>
    </UiDialog>
    <SubtitleImportDialog :key="videoId" v-model="importOpen" :video-id="videoId" :learning-language="learningLanguage"
      :native-language="nativeLanguage" :replaces-track="!!track" @imported="onSubtitleImported" />
    <UiDialog v-model="exportOpen" title="导出文字稿或字幕">
      <div class="form-stack">
        <label>文件格式<UiSelect v-model="exportFormat"><option value="TXT">文字稿（TXT）</option><option>JSON</option><option>SRT</option><option value="VTT">WebVTT</option></UiSelect></label>
        <label>包含语言<UiSelect v-model="exportMode" :disabled="exportFormat==='JSON'"><option value="BILINGUAL">双语</option><option value="LEARNING">仅原文</option><option value="NATIVE">仅译文</option></UiSelect></label>
        <label v-if="exportMode==='BILINGUAL'&&exportFormat!=='JSON'" class="inline-field"><input v-model="nativeFirst" type="checkbox" /> 译文排在原文前</label>
        <div class="dialog-footer"><a v-if="exportTrackId" :href="apiPath('/subtitle-tracks/'+exportTrackId+'/export')+query({format:exportFormat,mode:exportFormat==='JSON'?'BILINGUAL':exportMode,nativeFirst})" class="ui-button primary" @click="exportOpen=false"><Download :size="16" /> 下载文件</a></div>
      </div>
    </UiDialog>
    <UiDialog v-model="editOpen" stable :title="editing?'编辑字幕':'新增字幕'" :busy="editSaving || noteSaving" wide>
      <TabsRoot v-model="editorTab">
        <TabsList v-if="editing" aria-label="字幕详情" class="study-sidebar-tabs editor-tabs">
          <TabsTrigger value="subtitle">编辑字幕</TabsTrigger>
          <TabsTrigger value="note">笔记备注</TabsTrigger>
          <TabsTrigger v-if="editing.metadata?.agent" value="agent">识别详情</TabsTrigger>
        </TabsList>
        <TabsContent value="subtitle">
      <form class="form-stack" @submit.prevent="saveEdit()">
        <ClipRangePreview v-if="editOpen" :audio-only="isAudio" :url="media?.url" :duration-ms="totalTime" :range="editingRange"
          :learning="editingLearning" :native="editingNative"
          @range="editingStart=formatTimecode($event.startMs); editingEnd=formatTimecode($event.endMs)" />
        <div class="form-columns">
          <label>开始时间<input v-model="editingStart" class="timecode-input" placeholder="00:12.5" required /></label>
          <label>结束时间<input v-model="editingEnd" class="timecode-input" placeholder="00:15" required /></label>
        </div>
        <p v-if="editFeedback" class="error-text" role="alert">{{ editFeedback }}</p>
        <label>外语原文<textarea v-model="editingLearning" rows="3" /></label>
        <label>主语言译文<textarea v-model="editingNative" rows="3" /></label>
        <div class="dialog-footer">
          <FavoriteSentenceButton v-if="editing && canFavoriteCue(editing)" :video-id="videoId" :segment-id="editing.resourceId" :revision="editing.revision" />
          <UiButton v-if="editing" variant="danger" @click="saveEdit(true)">删除本条</UiButton>
          <UiButton type="submit" variant="primary">保存字幕</UiButton>
        </div>
      </form>
        </TabsContent>
        <TabsContent v-if="editing?.metadata?.agent" value="agent">
          <div class="form-stack agent-cue-details">
            <p v-if="editing.metadata.agent.needsReview" class="cue-review"><CircleAlert :size="15" /> {{ isAudio ? '可按以下时间回听原声。' : '可按以下时间回看对应画面。' }}</p>
            <p v-if="editing.speaker"><strong>说话者</strong> {{ editing.speaker }}</p>
            <p v-if="editing.metadata.agent.explanation">{{ editing.metadata.agent.explanation }}</p>
            <dl v-if="editing.metadata.agent.terms?.length" class="agent-cue-terms">
              <template v-for="(item,index) in editing.metadata.agent.terms" :key="index">
                <dt>{{ item.term }}</dt><dd>{{ item.explanation }}</dd>
              </template>
            </dl>
            <div v-if="editing.evidenceRefs?.some(ref=>Number.isFinite(ref.atMs))">
              <h3>识别依据</h3>
              <ul class="agent-evidence-list">
                <li v-for="(ref,index) in editing.evidenceRefs.filter(ref=>Number.isFinite(ref.atMs))" :key="index">
                  {{ formatTimecode(ref.atMs) }} · {{ {ASR:'语音识别',OCR:'画面文字',FRAME:'画面抽帧'}[ref.kind] || '素材' }}
                </li>
              </ul>
            </div>
          </div>
        </TabsContent>
        <TabsContent v-if="editing" value="note">
          <form class="form-stack" @submit.prevent="saveNote">
            <p class="muted">{{ timestamp(editing.startMs) }} · {{ editing.learningText || editing.nativeText }}</p>
            <label>笔记内容<textarea v-model.trim="noteText" required rows="6" maxlength="20000" /></label>
            <div class="dialog-footer">
              <UiButton v-if="noteEditing" variant="danger" :disabled="noteSaving" @click="removeNote(noteEditing)">删除笔记</UiButton>
              <UiButton variant="primary" type="submit" :disabled="noteSaving">保存笔记</UiButton>
            </div>
          </form>
        </TabsContent>
      </TabsRoot>
    </UiDialog>
    <UiDialog v-model="toolsOpen" :title="operation==='SPLIT'?'拆分字幕':'合并字幕'">
      <form class="form-stack" @submit.prevent="batchEdit">
        <template v-if="operation==='SPLIT'">
          <label>拆分时间点<input v-model="splitTime" class="timecode-input" placeholder="00:12.5" required /></label>
          <p v-if="editingSelection[0]" class="muted">本条范围 {{ formatTimecode(editingSelection[0].startMs) }} 至 {{ formatTimecode(editingSelection[0].endMs) }}</p>
          <details><summary>手动指定拆分后的文本</summary><div class="form-columns"><label>前段原文<textarea v-model="splitLearningFirst" rows="2" /></label><label>后段原文<textarea v-model="splitLearningSecond" rows="2" /></label><label>前段译文<textarea v-model="splitNativeFirst" rows="2" /></label><label>后段译文<textarea v-model="splitNativeSecond" rows="2" /></label></div></details>
        </template>
        <p v-if="operation==='MERGE'" class="muted">将所选 {{ editingSelection.length }} 条字幕按时间合为一条。</p>
        <p v-if="batchFeedback" class="error-text" role="alert">{{ batchFeedback }}</p>
        <div class="dialog-footer"><UiButton type="submit" variant="primary">应用</UiButton></div>
      </form>
    </UiDialog>
    <UiDialog v-model="progressOpen" :title="confirmingStop?'停止字幕识别？':'字幕识别进度'" :busy="stopPending"
      @escape-key-down="event=>{ if (confirmingStop) { event.preventDefault(); confirmingStop=false; stopError='' } }">
      <div class="form-stack">
        <template v-if="confirmingStop">
          <p>确认停止当前任务？已保存的字幕会保留。</p>
          <p v-if="stopError" class="error-text" role="alert">{{ stopError }}</p>
          <div ref="cancelActions" class="dialog-footer">
            <UiButton :disabled="stopPending" @click="confirmingStop=false; stopError=''">继续识别</UiButton>
            <UiButton variant="danger" :disabled="stopPending" @click="stopRecognition">确认停止</UiButton>
          </div>
        </template>
        <template v-else>
          <p v-if="recognitionRunning" class="recognition-progress dialog-recognition-status" role="status"><span>{{ recognitionProgressText }}</span></p>
          <progress v-if="recognitionRunning" aria-label="字幕识别总进度" :value="percent ?? undefined" max="100" />
          <div class="dialog-footer">
            <span ref="progressStop"><UiButton v-if="recognitionRunning && recognitionStatus!=='CANCEL_REQUESTED'" variant="danger" @click="confirmingStop=true">停止识别</UiButton></span>
            <UiButton variant="primary" @click="progressOpen=false">关闭窗口</UiButton>
          </div>
        </template>
      </div>
    </UiDialog>
    <UiDialog :model-value="aiOpen" @update:model-value="!$event && closeRecognition()" :title="discardClip ? '丢弃未提交的音频？' : replaceTrack ? '覆盖现有字幕？' : onlineOnly ? '在线识别' : '字幕识别'" :busy="recognitionPending"
      :size="discardClip || replaceTrack || !caps?.available ? 'md' : onlineOnly || rangeMode==='custom' ? 'xl' : 'lg'">
      <div v-if="discardClip" class="form-stack">
        <p>关闭后需要重新采集这段声音。</p>
        <div class="dialog-footer">
          <UiButton @click="discardClip=false">继续编辑</UiButton>
          <UiButton variant="danger" @click="aiOpen=false">丢弃并关闭</UiButton>
        </div>
      </div>
      <div v-else-if="replaceTrack" class="form-stack">
        <strong v-if="clipWindow">本次识别范围 {{ formatTimecode(clipWindow.start) }} – {{ formatTimecode(clipWindow.end) }}</strong>
        <p class="muted">{{ tabClip || rangeMode!=='whole' ? '仅替换与所选时段重叠的字幕条目，其他条目保留。跨越区间边界的条目也会被整条替换。' : '识别成功后将替换当前字幕。识别失败会保留原字幕。' }}</p>
        <p v-if="recognitionFeedback" class="error-text" role="alert">{{ recognitionFeedback }}</p>
        <p v-if="draftToReplace" role="alert">新建任务会立即清除未发布的识别草稿。要继续上次识别，请取消并在任务中心重试原任务。</p>
        <div ref="replaceActions" class="dialog-footer">
          <UiButton :disabled="recognitionPending" @click="replaceTrack=undefined; draftToReplace=undefined; recognitionFeedback=''">取消</UiButton>
          <UiButton variant="danger" :disabled="recognitionPending" @click="recognize(replaceTrack)">{{ draftToReplace ? '清除草稿并识别' : '覆盖并识别' }}</UiButton>
        </div>
      </div>
      <div v-else-if="capsError" class="form-stack"><p class="error-text">无法读取识别配置。</p><UiButton @click="openAi">重试</UiButton></div>
      <p v-else-if="!caps" class="muted">正在读取识别配置…</p>
      <template v-else-if="!caps.available"><p class="muted">当前部署尚未启用字幕识别。已持有的字幕可直接导入。</p><div class="dialog-footer"><UiButton variant="primary" @click="aiOpen=false;importOpen=true">导入字幕</UiButton></div></template>
      <form v-else class="form-stack recognition-dialog" :class="{ 'online-recognition':onlineOnly }" @submit.prevent="recognize()">
        <OnlineAudioInput v-if="onlineOnly && video?.online && aiOpen" :key="video.id" :id="video.id"
          :url="video.online.url" :busy="recognitionPending" v-model="tabClip" v-model:start="recognitionStart" />
        <div class="recognition-form" :class="{ 'recognition-form-columns':rangeMode==='custom' }">
          <div class="form-stack recognition-settings">
            <label>识别方式<UiSelect v-model="recognitionMethod">
              <option value="AGENT" :disabled="!caps.agentEnabled">智能体识别（推荐）{{ !caps.agentEnabled ? ' · 未启用' : '' }}</option>
              <option value="WHISPER" :disabled="!caps.whisperEnabled">{{ video?.localFileKey ? '语音识别（Whisper）' : '本地语音识别（Whisper）' }}{{ !caps.whisperEnabled ? ' · 未启用' : '' }}</option>
              <option value="OPENAI_ASR" :disabled="!caps.providerAsrEnabled">供应商语音识别{{ !caps.providerAsrEnabled ? ' · 未配置模型' : '' }}</option>

              <option v-if="caps.testEngineEnabled" value="TEST">测试引擎</option>
            </UiSelect></label>
            <template v-if="recognitionMethod==='AGENT'">
              <AgentRecognitionControls v-model:strength="agentStrength" :audio-only="speechOnly" :disabled="recognitionPending" :whisper="caps.whisperEnabled" />
              <p v-if="selectedAgent" class="muted agent-disclosure">{{ selectedAgent.name }} · {{ selectedAgent.provider }} 将接收{{ voicePass ? '转写文字和时间戳' : '抽取的画面和候选字幕' }}。<template v-if="audioAgent && agentSpeechId && agentSpeechId!=='whisper'">语音供应商将接收所选音轨。</template></p>
              <RouterLink v-if="!agentModels.length" aria-label="配置基座模型" class="bare-link" to="/settings/ai?view=provider" target="_blank" rel="noopener">配置{{ voicePass ? '文本' : '视觉' }}模型</RouterLink>
              <button type="button" class="bare-link agent-options" :aria-expanded="advancedRecognition" @click="advancedRecognition=!advancedRecognition">{{ advancedRecognition ? '收起选项' : onlineOnly ? '模型、语言与翻译' : '模型、语言与识别范围' }}</button>
            </template>
            <p v-else-if="video?.localFileKey" class="muted">桌面版仅提交所选时段的音轨。{{ recognitionMethod==='OPENAI_ASR' ? '映语服务会将音频发往所选供应商。' : '映语服务使用 Whisper 处理临时音频。' }}</p>
            <p v-else-if="recognitionMethod==='TEST'" class="test-engine-label">测试引擎会生成固定样例字幕。</p>

            <p v-else-if="recognitionMethod==='OPENAI_ASR'" class="muted">提交后，选中范围的音轨会发送至所选供应商。</p>
            <p v-else class="muted">使用 {{ caps.whisperModel }} 在{{ embedded ? '本机' : '映语服务端' }}从音轨生成字幕。</p>
            <div v-show="recognitionMethod!=='AGENT' || advancedRecognition" class="form-stack">
              <label v-if="recognitionMethod==='AGENT' && agentModels.length">基座模型<UiSelect v-model="agentModelId" aria-label="基座模型">
                <option disabled value="">选择已配置的模型</option>
                <option v-for="model in agentModels" :key="model.id" :value="model.id">{{ model.name }} · {{ model.provider }}</option>
              </UiSelect></label>
              <template v-if="audioAgent">
                <label>语音转写<UiSelect v-model="agentSpeechId" required>
                  <option value="" disabled>选择转写模型</option>
                  <option v-if="caps.whisperEnabled" value="whisper">本地 Whisper · {{ caps.whisperModel }}</option>
                  <option v-for="model in asrModels" :key="model.id" :value="model.id">{{ model.provider }} · {{ model.name }}</option>
                </UiSelect></label>
                <p class="muted">{{ video?.localFileKey ? '桌面版仅提交所选时段的临时音轨，单次最多 60 分钟。' : '' }}<template v-if="agentSpeechId && agentSpeechId!=='whisper'">所选语音供应商将收到音频片段。{{caps.whisperEnabled?'若转写接口不存在，将自动改用本地 Whisper。':''}}</template>基座模型根据转写文字和时间戳校对、断句。</p>
              </template>
              <div class="form-columns">
                <label>源语言<UiSelect v-model="sourceLanguage"><option v-for="[tag, label] in subtitleLanguages" :key="tag" :value="tag">{{ label }}</option></UiSelect></label>
                <label v-if="recognitionMethod!=='TEST'" class="inline-field translation-toggle"><input v-model="translateEnabled" type="checkbox" /> 翻译字幕</label>
              </div>
              <template v-if="recognitionMethod==='OPENAI_ASR'">
                <label>语音模型<UiSelect v-model="asrModelId" required>
                  <option value="" disabled>请选择带时间戳的语音模型</option>
                  <option v-for="model in asrModels" :key="model.id" :value="model.id">{{ model.provider }} · {{ model.name }}</option>
                </UiSelect></label>
                <RouterLink v-if="!asrModels.length" to="/settings/ai?view=bindings" class="bare-link" target="_blank" rel="noopener">配置语音模型</RouterLink>
              </template>
              <label v-if="recognitionMethod==='TEST'">识别来源<UiSelect v-model="engineMode"><option v-for="mode in caps.modes" :key="mode" :value="mode">{{ {ASR:'语音（ASR）',ASR_OCR:'语音与画面融合'}[mode] || mode }}</option></UiSelect></label>
              <template v-if="recognitionMethod!=='TEST' && translateEnabled">
                <div :class="{ 'form-columns':recognitionMethod!=='AGENT' }">
                  <label>目标语言<UiSelect v-model="targetLanguage" required>
                    <option value="" disabled>请选择目标语言</option>
                    <option v-for="[tag, label] in subtitleLanguages" :key="tag" :value="tag" :disabled="tag===sourceLanguage">{{ label }}</option>
                  </UiSelect></label>
                  <label v-if="recognitionMethod!=='AGENT'">翻译源<UiSelect v-model="translationModelId" required>
                    <option value="" disabled>请选择翻译源</option>
                    <option v-for="model in translatorModels" :key="model.id" :value="model.id">{{ model.provider }} · {{ model.name }}</option>
                    <option v-if="caps.freeTranslationEnabled" :value="freeTranslation">免费翻译（MyMemory）</option>
                  </UiSelect></label>
                </div>
                <p v-if="recognitionMethod==='AGENT'" class="muted">译文由基座模型随字幕一起生成。</p>
                <template v-else>
                  <p v-if="translationModelId===freeTranslation" class="muted">字幕文本会发送至 MyMemory，免费额度有限。</p>
                  <p v-else-if="translationModelId" class="muted">识别后的字幕文本会发送至所选翻译服务。</p>
                  <RouterLink to="/settings/ai?view=bindings" class="bare-link" target="_blank" rel="noopener">配置翻译源及 API</RouterLink>
                </template>
              </template>
              <p v-if="modelLoadError && (translateEnabled || recognitionMethod==='AGENT' || recognitionMethod==='OPENAI_ASR')" class="error-text">部分模型暂时无法加载。</p>
              <label v-if="!onlineOnly">识别范围<UiSelect v-model="rangeMode"><option value="whole">{{ isAudio ? '整段音频' : '整个视频' }}</option><option value="current">从当前播放位置到结尾</option><option value="custom">指定时间范围</option></UiSelect></label>
            </div>
          </div>
          <section v-if="rangeMode==='custom'" class="form-stack recognition-range" aria-label="识别片段预览">
            <h3>片段预览</h3>
            <div class="form-columns">
              <label>开始时间<input v-model="recognitionStart" class="timecode-input" placeholder="00:12.5" required /></label>
              <label>结束时间<input v-model="recognitionEnd" class="timecode-input" placeholder="媒体结束" /></label>
            </div>
            <ClipRangePreview v-if="aiOpen" :audio-only="isAudio" :url="media?.url" :duration-ms="totalTime" :range="customRange"
              @range="recognitionStart=formatTimecode($event.startMs); recognitionEnd=formatTimecode($event.endMs)" />
            <p class="muted">可输入时间码，例如 01:23.5，也可直接输入秒数。</p>
          </section>
        </div>
        <p v-if="recognitionFeedback" class="error-text" role="alert">{{ recognitionFeedback }}</p>
        <div ref="recognizeActions" class="dialog-footer">
          <UiButton :disabled="recognitionPending" @click="closeRecognition">取消</UiButton>
          <UiButton variant="primary" type="submit"
            :disabled="recognitionPending || (onlineOnly && !clipWindow) || (recognitionMethod==='AGENT' && !selectedAgent) || (audioAgent && !agentSpeechId)">
            <Sparkles :size="16" /> {{ recognitionPending ? '正在提交…' : recognitionMethod==='TEST' ? '启动测试识别' : '开始识别' }}
          </UiButton>
        </div>
      </form>
    </UiDialog>
    <UiDialog v-model="emptyTrackOpen" title="创建空字幕轨道">
      <form class="form-stack" @submit.prevent="createEmptyTrack">
        <label>轨道名称<input v-model.trim="emptyTrackTitle" required /></label>
        <div class="form-columns">
          <label>外语<UiSelect v-model="learningLanguage" required><option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option></UiSelect></label>
          <label>主语言<UiSelect v-model="nativeLanguage" required><option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option></UiSelect></label>
        </div>
        <div class="dialog-footer"><UiButton type="submit" variant="primary">创建轨道</UiButton></div>
      </form>
    </UiDialog>
  </div>
</template>

<style scoped>
.local-source { display:flex; gap:10px; align-items:center; justify-content:space-between; flex-wrap:wrap; margin-bottom:12px; padding:10px 14px; border:1px solid var(--border); border-radius:9px; }
.local-source p { margin:3px 0 0; overflow-wrap:anywhere; }

.study-page.is-study-fullscreen { position:fixed; inset:0; z-index:30; width:100%; max-width:none; height:100dvh; margin:0; overflow:auto; overscroll-behavior:contain; background:var(--page); }
:global(.workspace:has(.is-study-fullscreen) > :is(.rail,.resource-sidebar,.mobile-sidebar-backdrop)) { visibility:hidden; }
.study-header { flex:none; }
.study-title { display:flex; min-width:0; align-items:center; gap:5px; }
.study-title h1 { overflow-wrap:anywhere; }
.study-title-text { min-width:0; }
.study-time { display:flex; flex-wrap:wrap; gap:0 12px; margin-top:4px; font-size:.82rem; font-variant-numeric:tabular-nums; }
.study-time strong { font-weight:650; }
.player-panel-actions { justify-content:flex-end; }
.player-repeat[aria-pressed="true"] { background:var(--player-selected); }
.study-dictation-editor { flex:none; }
.study-title > a { flex:none; }
.media-warning { padding:10px 14px; display:flex; flex-wrap:wrap; justify-content:center; align-items:center; gap:8px 16px; background:var(--player-control); color:var(--player-text); font-size:.87rem; overflow-wrap:anywhere }
.media-warning .ui-button { flex:none }
.study-board.audio-board { grid-template-columns:minmax(0,1fr); grid-template-rows:auto minmax(355px,1fr); grid-template-areas:"player" "captions"; gap:12px; }
.study-board.audio-board .player-panel { min-height:0; }
.audio-board .player-controls { padding-top:7px; }
.audio-board .caption-panel { height:100%; }
.audio-unavailable { padding:18px 12px; color:var(--muted); }
.audio-unavailable a { color:var(--accent-ink); margin-inline-start:6px; }
.timeline-audio audio { width:100%; }
.dialog-timeline { display:grid; grid-template-columns:minmax(0,1fr); gap:10px; }
.dialog-timeline .section-heading { flex-wrap:wrap; gap:8px; }
.dialog-timeline .section-heading strong { overflow-wrap:anywhere; }
.dialog-timeline .heading-actions { flex-wrap:wrap; }
.dialog-timeline .section-heading small { margin-left:8px; }
.timeline-video { position:relative; background:#101114; border-radius:8px; overflow:hidden; }
.timeline-video video { display:block; width:100%; height:min(41vh,390px); object-fit:contain; }
.timeline-video .video-captions { bottom:48px; pointer-events:none; }
.study-sidebar-tabs { overflow-x:auto; scrollbar-width:none; }
.study-sidebar-tabs button { flex:none; }
.caption-filters .select-trigger { max-width:130px; }
.caption-list { overflow-anchor:none; }
.favorite-cue-group { background:var(--surface); border-bottom:1px solid var(--border); }
.cue-time-tools { display:flex; align-items:center; flex-direction:column; gap:2px; }
.shadow-cue { display:grid; place-items:center; min-height:26px; min-width:30px; border:0; border-radius:6px; background:none; color:var(--muted); cursor:pointer; }
.shadow-cue:hover, .shadow-cue:focus-visible { background:var(--hover); color:var(--text); }
@media (pointer:fine) {
  .caption-row:not(:hover):not(:focus-within):not(.active) .shadow-cue { opacity:.65; }
}
.favorite-cue-group .caption-row { border-bottom:0; }
.favorite-cue-group .caption-row + .caption-row { padding-top:4px; }
.agent-disclosure { font-size:.82rem; line-height:1.5; overflow-wrap:anywhere; }
.agent-options { justify-self:start; align-self:flex-start; font-size:.85rem; }
.caption-follow-actions { display:flex; align-items:center; gap:3px; margin-inline-start:auto; }
.caption-follow-actions .ui-button.icon { width:29px; height:29px; }
.caption-row.collapsed .learning-line { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; }
.caption-row.collapsed .native-line { white-space:nowrap; text-overflow:ellipsis; overflow:hidden; }
.native-line { white-space:pre-wrap; overflow-wrap:anywhere; }
.word-popover { z-index:38; max-height:calc(100dvh - 16px); overflow:auto; }
.ask-selection { display:inline-flex; align-items:center; gap:5px; padding:7px 10px; background:var(--text); color:var(--surface); border-radius:7px; font-weight:550; font-size:.86rem }
.word-popover-heading h3 { max-height:7em;overflow:auto }
.sentence-link { font-size:.83rem; margin:6px 0; }
.word-popover-actions { display:flex; flex-wrap:wrap; gap:9px; align-items:center; }
.word-detail-link { padding:5px 3px; }
.word-detail-link:disabled { opacity:.5; }
.word-dictionary-link { display:inline-block; margin-top:9px; font-size:.85rem; }
.word-sense-preview { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; }
.dialog-recognition-status { margin:0; font-size:.98rem; }
.recognition-settings,.recognition-range { min-width:0; }
.recognition-dialog { align-items:start }
.recognition-dialog > .recognition-form { min-width:0 }
.online-recognition > :is(.error-text,.dialog-footer) { grid-column:1 / -1 }
.recognition-dialog > .dialog-footer {
  position:sticky; bottom:calc(-1 * var(--dialog-pad)); margin:0; padding:12px 0;
  border-top:1px solid var(--border); background:var(--surface); z-index:2;
}
@media(min-width:820px) {
  .online-recognition { grid-template-columns:minmax(0,1.08fr) minmax(0,1fr); column-gap:24px }
}
.recognition-range { align-content:start; border-top:1px solid var(--border); padding-top:14px; }
.recognition-range h3 { font-size:.97rem; }
.recognition-range > p { font-size:.84rem; }
.recognition-form-columns { display:grid; gap:16px; }
@media (min-width:760px) {
  .recognition-form-columns { grid-template-columns:minmax(0,2fr) minmax(0,3fr); gap:20px; align-items:start; }
  .recognition-range { border-top:0; padding-top:0; border-left:1px solid var(--border); padding-left:20px; }
  .recognition-range :deep(.clip-preview-frame) { height:clamp(160px,30vh,300px); }
}
.cue-review { display:flex; align-items:center; gap:4px; width:max-content; max-width:100%; margin:4px 0; color:var(--accent-ink); font-size:.83rem; }
button.cue-review:hover { text-decoration:underline; }
.agent-cue-details { overflow-wrap:anywhere; }
.agent-cue-details p { white-space:pre-wrap; }
.agent-cue-terms { display:grid; grid-template-columns:minmax(75px,auto) 1fr; column-gap:12px; row-gap:6px; }
.agent-cue-terms dt { font-weight:650; }
.agent-cue-terms dd { margin:0; color:var(--muted); }
.agent-evidence-list { display:flex; flex-wrap:wrap; gap:4px 12px; padding:4px 0; font-size:.83rem; color:var(--muted); font-variant-numeric:tabular-nums; }
.timeline-draft { display:flex; flex-wrap:wrap; gap:6px; justify-content:space-between; align-items:center; }
</style>
