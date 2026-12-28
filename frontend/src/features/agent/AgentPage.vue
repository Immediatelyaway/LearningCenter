<script setup lang="ts">
import { agentOptions, optionsKey } from './agentOptions'
import { mediaPath, openPath, recentScene, speedIntent, type StudyScene } from './studyScene'
import { authorizeLocalRecognition } from '../../app/localMedia'
import { useLibrary } from './workspace'
import type { Video } from '../../types/model'
import MediaGlyph from '../../components/MediaGlyph.vue'
import { isAudioFile, isSupportedMediaFile, mediaFileAccept } from '../../app/mediaFiles'
import { defaultAgentStrength } from '../settings/preferenceOptions'
import { windowsDesktop } from '../../app/windowsDesktop'
import { recentRelink, windowsFolder } from './relinkRequest'
import { desktopDirectFolder, desktopFolderRelink, relinkFolder, desktopLocalMedia, desktopLocalFiles, onDesktopFilePaste, readDesktopFiles, pickLocalMedia } from '../../app/localMedia'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Activity, BookOpenText, ChevronDown, CircleAlert, FolderOpen, LoaderCircle, ShieldCheck, Star, Trash2, Upload } from 'lucide-vue-next'
import { api, apiPath, errorText } from '../../api/http'
import { fileSize } from '../../app/format'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useNotices } from '../../stores/notices'
import { useSession } from '../../stores/session'
import AgentComposer from './AgentComposer.vue'
import AgentProgress from './AgentProgress.vue'
import { agentName, quickActions, moreActions, workspaceMedia, useDocumentIntake, isReadingFile } from './workspace'
import AgentThread from './AgentThread.vue'
import type { TaskEvent } from '../../types/model'
import AgentSubtitleFiles from './AgentSubtitleFiles.vue'
import { collectAgentFiles, packAgentFiles, localAttachment, maxAgentFiles, isSubtitleFile, type AgentFile } from './agentFiles'
import { chatPage, chatUrl, useAgentChats,
  type AgentChat, type Approval, type ChatDetail, type ChatPrompt, type ChatStrength } from './agentChat'

const props = withDefaults(defineProps<{ videoContext?: StudyScene; adjustRate?:(step:number)=>string; applyPlayback?:(action:string,value:number)=>boolean; visible?:boolean }>(), {visible:true})
const emit=defineEmits<{ wordsChanged:[] }>()
const library=useLibrary()
const embeddedChatId = ref('')
const route = useRoute()
const router = useRouter()
const store = useAgentChats()
const notices = useNotices()
const session = useSession()
const viewport = ref<HTMLElement>()
const composer = ref<InstanceType<typeof AgentComposer>>()
const chatId = computed(() => props.videoContext ? embeddedChatId.value : typeof route.params.chatId==='string' ? route.params.chatId : '')
const detail = ref<ChatDetail>()
const partial = ref('')
const recognitionProgress = ref<number>()
const loading = ref(false)
const active = ref(false)
const failed = ref('')
const operationError = ref('')
const draft = ref('')
const files = ref<AgentFile[]>([])
const chatModelSelection = ref('')
const newChatModelChoice = ref<string>()
const checkingRememberedModel = ref(Boolean(session.preferences.preferences.agentModelId))
const rememberedModel = computed(() => store.models.find(model=>model.id===session.preferences.preferences.agentModelId)?.id ?? '')
const modelSelection = computed(() => chatId.value ? chatModelSelection.value : newChatModelChoice.value ?? (rememberedModel.value || (store.models.length===1 ? store.models[0].id : '')))
const approval = ref<Approval>('CHANGES')
const strength = ref<ChatStrength>('BALANCED')
const question = ref('')
const manualFiles = ref<AgentFile[]>([])
const managing = ref(false)
const deleting = ref(false)
const titleEdit = ref('')
const groupEdit = ref('')
const showMoreActions = ref(false)
let interval: number | undefined
let stream: EventSource | undefined
let request: AbortController | undefined
let readToken = 0
let stale = false
let updatingStrength = Promise.resolve()

const pending = computed(() => detail.value?.pending || undefined)
const showWelcome = computed(() => !loading.value && !failed.value && !active.value &&
  !detail.value?.chat.busy && !detail.value?.messages.length && !pending.value)
const batchVideos = computed(() => {
  const value=pending.value?.data?.batchVideos
  return Array.isArray(value) ? value.filter((item):item is {id:string;title:string} =>
    !!item && typeof item.id==='string' && typeof item.title==='string') : []
})
const handoff = computed(() => store.handoffs[chatId.value])
const uploadRows = computed(() => handoff.value ? store.rowsFor(handoff.value) : [])
const uploadRetryable = computed(() => handoff.value?.state==='error' || uploadRows.value.some(row=>row.status==='failed' || row.status==='paused'))
const approvedVideoNames = computed(() => {
  const names = pending.value?.data?.videoNames
  return Array.isArray(names) ? names.filter((name):name is string => typeof name==='string') : []
})
const availableVideos = computed(() => manualFiles.value.length ? manualFiles.value : store.filesFor(chatId.value,approvedVideoNames.value))
const canSend = computed(() => !loading.value && !failed.value && !active.value && !detail.value?.chat.busy && !pending.value &&
  !!(chatId.value || !checkingRememberedModel.value) &&
  (!modelSelection.value || store.models.some(model=>model.id===modelSelection.value)) && !!(draft.value.trim() || files.value.length))
const groupName = computed(() => store.groups.find(group=>group.id===(detail.value?.chat.groupId || route.query.group))?.name)
const tailActivity = computed(()=>{
  const last = detail.value?.messages.at(-1)
  return detail.value?.chat.busy && last?.role==='TOOL' ? last.id : undefined
})

function openBranch(chat:AgentChat) {
  store.updateIndex(chat)
  if(props.videoContext)embeddedChatId.value=chat.id
  else void router.push(chatPage(chat.id))
}
watch([()=>route.hash,()=>detail.value?.chat.id],async ([hash])=>{
  if(props.videoContext || !/^#reply-\d+$/.test(hash))return
  await nextTick()
  document.getElementById(hash.slice(1))?.scrollIntoView({block:'center'})
},{flush:'post'})
function atBottom() { return !viewport.value || viewport.value.scrollHeight-viewport.value.scrollTop-viewport.value.clientHeight<120 }
function scrollDown() { void nextTick(() => viewport.value?.scrollTo({top:viewport.value.scrollHeight})) }
function clearRefresh() { window.clearTimeout(interval); interval=undefined }
function schedule(delay = stream?.readyState===EventSource.OPEN ? 2400 : 900) {
  clearRefresh()
  if (!stale && chatId.value && (detail.value?.chat.busy || pending.value?.kind==='CLIENT_UPLOAD' && handoff.value?.state==='reporting')) {
    interval=window.setTimeout(()=>void refresh(),delay)
  }
}
watch(() => detail.value?.chat.busy ? detail.value.activeTaskId : undefined, id => {
  stream?.close()
  stream=undefined
  partial.value=''
  recognitionProgress.value=undefined
  if (!id || stale) return
  const events=stream=new EventSource(apiPath('/tasks/'+id+'/events'))
  let sequence=0
  events.onmessage=message=>{
    if (stream!==events || detail.value?.activeTaskId!==id) return
    const event=JSON.parse(message.data) as TaskEvent
    if (event.sequence<=sequence) return
    sequence=event.sequence
    if (event.type==='AGENT_TEXT_DELTA' && typeof event.payload?.delta==='string') {
      const jump=atBottom()
      partial.value+=event.payload.delta
      if (jump) scrollDown()
    } else if(event.type==='AGENT_GRAPH_PROGRESS' && typeof event.payload?.progress==='number') {
      recognitionProgress.value=event.payload.progress
    } else if (event.type==='AGENT_TEXT_RESET') {
      partial.value=''
    } else if (event.type==='AGENT_CHAT_CHANGED' || /^TASK_(SUCCEEDED|FAILED|CANCELLED)$/.test(event.type)) schedule(45)
  }
  events.onerror=()=>{ if (stream===events) schedule(320) }
}, {flush:'sync'})
function apply(result: ChatDetail) {
  if (result.chat.id!==chatId.value) return
  const jump = atBottom()
  if(detail.value?.chat.busy && !result.chat.busy && props.videoContext) emit('wordsChanged')
  detail.value = result
  store.updateIndex(result.chat)
  if (!active.value) {
    chatModelSelection.value = result.chat.modelId || ''
    approval.value = result.chat.approval || 'CHANGES'
    strength.value = result.chat.strength || 'BALANCED'
  }
  if (jump) scrollDown()
  schedule()
}
async function refresh(reset = false) {
  const id = chatId.value
  clearRefresh()
  request?.abort()
  if (!id) return
  const read = ++readToken
  const controller = request = new AbortController()
  if (reset) loading.value = true
  try {
    const result = await api<ChatDetail>(chatUrl(id), {signal:controller.signal})
    if (stale || controller.signal.aborted || read!==readToken || chatId.value!==id) return
    failed.value = ''
    apply(result)
  } catch (failure) {
    if (!stale && !controller.signal.aborted && read===readToken) failed.value = errorText(failure)
  } finally {
    if (read===readToken) loading.value=false
    if (read===readToken && !controller.signal.aborted) schedule()
  }
}
watch(chatId, () => {
  request?.abort()
  clearRefresh()
  readToken++
  detail.value=undefined
  loading.value=false
  failed.value=''
  operationError.value=''
  draft.value=''
  files.value=[]
  question.value=''
  manualFiles.value=[]
  chatModelSelection.value=''
  newChatModelChoice.value=undefined
  approval.value='CHANGES'
  strength.value=defaultAgentStrength(session.preferences.preferences)
  if (chatId.value) void refresh(true)
}, {immediate:true})
watch(() => store.chats.find(item=>item.id===chatId.value), chat=>{
  if(chat && detail.value?.chat.id===chat.id) {
    detail.value.chat.title=chat.title
    detail.value.chat.favorited=chat.favorited
  }
})
watch(() => store.refreshVersion,()=>void refresh())
watch(() => pending.value?.id,() => { question.value=''; manualFiles.value=[] })
onMounted(() => { void store.loadModels().catch(notices.failed).finally(()=>{ checkingRememberedModel.value=false }) })
onUnmounted(() => { stale=true; request?.abort(); stream?.close(); clearRefresh() })

function attach(selected: AgentFile[], skipped=0) {
  if (!workspaceMedia && selected.some(file=>isSupportedMediaFile(file.name))) {
    operationError.value='当前应用未接入音视频资料库，请选择文本、文档或图片。'
    return
  }
  const supported=desktopLocalMedia ? selected.filter(file=>'local' in file || !isSupportedMediaFile(file.name)) : selected
  const result=collectAgentFiles(files.value,supported)
  files.value=result.files
  operationError.value=[
    result.error,
    skipped ? skipped+' 个文件因格式、大小或数量限制未添加。' : '',
    supported.length!==selected.length ? '请用桌面版的「＋」选择音视频，或从访达复制后粘贴，以链接本地文件。' : '',
  ].filter(Boolean).join(' ')
}
let removePaste: (()=>void) | undefined
onMounted(()=>{
  removePaste=onDesktopFilePaste(token=>{
    if (props.visible===false || document.querySelector('[role="dialog"]') || active.value || loading.value || failed.value || detail.value?.chat.busy
        || pending.value && pending.value.kind!=='CLIENT_UPLOAD') return false
    void selectLocal(token)
    return true
  })
})
onUnmounted(()=>removePaste?.())
async function selectLocal(token?: string) {
  const account=session.user?.id
  const path=route.fullPath
  const prompt=pending.value?.id
  if (!account || active.value) return
  active.value=true
  try {
    const batch=desktopLocalFiles ? await readDesktopFiles(account,token)
      : {media:await pickLocalMedia(account) || [],documents:[],skipped:0}
    if (stale || account!==session.user?.id || path!==route.fullPath || pending.value?.id!==prompt) return
    const media=batch.media.map(localAttachment)
    if (pending.value?.kind==='CLIENT_UPLOAD') {
      selectForUpload(media)
      if (batch.skipped || batch.documents.length) operationError.value+=' 这里只能添加音视频文件。'
    } else {
      const ordered:AgentFile[]=[...media,...batch.documents]
      const order=(file:AgentFile)=>('local' in file ? file.local.index : (file as File & {index?:number}).index) ?? 0
      attach(ordered.sort((a,b)=>order(a)-order(b)),batch.skipped)
    }
  } catch(failure) {
    if (route.fullPath===path) operationError.value=errorText(failure)
  } finally {
    active.value=false
    if (!stale && route.fullPath===path) void nextTick(()=>composer.value?.focus())
  }
}
function prefill(action: { prompt: string; example?: string; pickFile?: boolean }) {
  if (desktopLocalMedia && !desktopLocalFiles && action.prompt==='上传视频') {
    void router.push({path:'/library',query:{action:'link-local'}})
    return
  }
  draft.value=desktopLocalMedia && action.prompt==='上传视频' ? '添加本地资源' : action.prompt
  void nextTick(()=>composer.value?.focus(action.example))
  if (action.pickFile) composer.value?.pick()
}
const openDocumentImport=useDocumentIntake()
function importDocuments(){
  const docs=files.value.filter((file):file is File=>file instanceof File && isReadingFile(file.name))
  if(docs.length && docs.length===files.value.length)openDocumentImport(docs,{agent:true,modelId:modelSelection.value,onCreated:documentAdded})
}
function documentAdded(file:File){
  files.value=files.value.filter(item=>item!==file)
  if(!files.value.length)draft.value=''
}
function requestsImport(message:string){
  if(!message || !files.value.length || !files.value.every(file=>file instanceof File && isReadingFile(file.name)))return false
  if(/(?:别|先不|不要|不用|无需|不必|不想|如何|怎么|能否|可以吗|是否|do not|don't|how (?:do|to))|[?？]/i.test(message))return false
  return /导入|存入(?:阅读|文档|资料)|加入(?:阅读|文档|资料)|整理(?:一下|这些|这份|一下这份)?(?:排版|格式|文档|文件|附件)|\bimport\b/i.test(message)
}
async function send() {
  if (!canSend.value) return
  if(requestsImport(draft.value.trim())){importDocuments();return}
  active.value=true
  operationError.value=''
  const selectedFiles = [...files.value]
  const previousText = draft.value
  const requested = draft.value.trim()
  const fallback = selectedFiles.some(file=>isSupportedMediaFile(file.name)) ? (desktopLocalMedia ? '添加本地资源' : '上传视频')
    : workspaceMedia && selectedFiles.every(isSubtitleFile) ? '先检查这些字幕和同名资源的匹配情况' : '总结附件'
  let text = requested || fallback
  const account=session.user?.id
  let video = props.videoContext ?? (account && !selectedFiles.length ? recentScene(account,requested) : undefined)
  const chosenModel = modelSelection.value
  let id = chatId.value
  const startingRoute = route.fullPath
  try {
    const path=mediaPath(requested)
    const speed=speedIntent(requested)
    const recognize=/(?:生成|识别|转写|补|加).{0,15}字幕|转写音频/.test(requested) && !/不要|不用|如何|怎么|无需|[?？]/.test(requested)
    let linked:Video|undefined
    if(path && account){
      const file=await openPath(account,path)
      if(stale || account!==session.user?.id || route.fullPath!==startingRoute) return
      text=requested.replace(path,'').replace(/^[\s"'“”「」，、,。:：\x60]+|[\s"'“”「」，、,。:：\x60]+$/g,'')
      if(file instanceof File){
        selectedFiles.push(file)
        if(!text || recognize) text='检查附件字幕与同名视频的匹配'
      } else {
        if(!library) throw new Error('当前版本没有本地资料库。')
        const result=await library.linkLocalFiles([file])
        linked=result.linked[0]
        if(!linked) throw result.error ?? new Error('本地文件未能链接。')
        video={id:linked.id,title:linked.title}
        if(!text) text='查看视频详情 /study/'+linked.id
      }
    }
    if(!path && recognize && selectedFiles.length===1 && 'local' in selectedFiles[0] && library){
      if(approval.value!=='AUTO' && !window.confirm('将「'+selectedFiles[0].name+'」链接到本机资料库，继续识别字幕？')) return
      const result=await library.linkLocalFiles([selectedFiles[0].local])
      linked=result.linked[0]
      if(!linked) throw result.error ?? new Error('本地文件未能链接。')
      video={id:linked.id,title:linked.title}
      selectedFiles.length=0
    }
    const review=/(?:画面|视觉|逐帧|看图).{0,12}(?:复核|核对|校正|校对)|(?:复核|核对|校正|校对).{0,12}(?:画面|视觉)/.test(requested) && !/不要|不用|如何|怎么|无需|[?？]/.test(requested)
    if ((recognize || review) && desktopLocalMedia && account && !selectedFiles.some(isSubtitleFile)) {
      const previous=detail.value?.messages.slice().reverse().map(m=>(m.details as {scene?:{videoId?:string}})?.scene?.videoId).find(Boolean)
      const target=text.match(/\/study\/(\d+)/)?.[1] ?? video?.id ?? previous
      if(target && (!linked || linked.id===target)) {
        const item=linked ?? await api<Video>('/videos/'+target)
        if(stale || account!==session.user?.id) return
        if(item.localFileKey) await authorizeLocalRecognition(account,item)
        if(video?.id!==target) video={id:item.id,title:item.title}
      }
    }
    const attachments=await packAgentFiles(selectedFiles)
    if(stale || account!==session.user?.id || route.fullPath!==startingRoute) return
    if(video && props.videoContext?.id===video.id) video={...video,player:!!props.applyPlayback,capturedAt:Date.now()}
    if (!chosenModel && speed && props.adjustRate && video && !path && !attachments.length) {
      const playback=props.adjustRate(speed)
      if(playback) video={...video,playback}
    }
    await updatingStrength
    const created = !id
    if (created) {
      const groupId = typeof route.query.group==='string' ? route.query.group : undefined
      const title=Array.from(text.replace(/\s+/g,' ')).slice(0,60).join('')
      id=(await store.create({title,groupId,approval:approval.value,modelId:chosenModel || null,strength:strength.value})).id
      if (!stale && route.fullPath===startingRoute) {
        if (props.videoContext) embeddedChatId.value=id
        else await router.replace(chatPage(id))
      }
    }
    store.rememberFiles(id,selectedFiles)
    const result=await api<ChatDetail>(chatUrl(id)+'/turns', {method:'POST',body:{text,attachments,contextVideoId:video?.id,scene:video,options:agentOptions(optionsKey(account,chosenModel))}})
    if (!stale && chatId.value===id) {
      request?.abort()
      loading.value=false
      chatModelSelection.value=result.chat.modelId || ''
      approval.value=result.chat.approval || 'CHANGES'
      strength.value=result.chat.strength || strength.value
      draft.value=''
      files.value=[]
      apply(result)
      scrollDown()
    } else store.updateIndex(result.chat)
  } catch (failure) {
    operationError.value=errorText(failure)
    if (chatId.value===id) {
      draft.value=previousText
      files.value=selectedFiles
    }
  } finally {
    active.value=false
    schedule()
  }
}
async function setModel(model: string) {
  const current=detail.value?.chat
  const account=session.user?.id
  if (current) {
    if ((current.modelId || '')===model) return
    chatModelSelection.value=model
    active.value=true
    try {
      const chat = await store.update(current.id,{modelId:model || null})
      if (detail.value?.chat.id===chat.id) detail.value={...detail.value,chat}
    } catch (failure) {
      if (detail.value?.chat.id===current.id) chatModelSelection.value=current.modelId || ''
      notices.failed(failure)
      return
    } finally { active.value=false }
  } else newChatModelChoice.value=model
  if (account && account===session.user?.id) {
    void session.save({preferences:{agentModelId:model}}).catch(notices.failed)
  }
}
async function setApproval(mode: Approval) {
  const current=detail.value?.chat
  if (!current || current.approval===mode) return
  active.value=true
  try {
    const chat = await store.update(current.id,{approval:mode})
    if (detail.value?.chat.id===chat.id) detail.value={...detail.value,chat}
  } catch (failure) { approval.value=current.approval; notices.failed(failure) }
  finally { active.value=false }
}
function setStrength(value: ChatStrength) {
  strength.value=value
  const id = detail.value?.chat.id
  if (!id) return
  updatingStrength=updatingStrength.then(async ()=>{
    if (id!==chatId.value || strength.value!==value || detail.value?.chat.strength===value) return
    try {
      const chat=await store.update(id,{strength:value})
      if (detail.value?.chat.id===id) detail.value={...detail.value,chat}
    } catch (failure) {
      if (detail.value?.chat.id===id && strength.value===value) strength.value=detail.value.chat.strength || 'BALANCED'
      notices.failed(failure)
    }
  })
}
const directoryHint=computed(()=>windowsDesktop
  ? pending.value?.data?.directory || windowsFolder(recentRelink(detail.value?.messages ?? []))
  : pending.value?.data?.directory)
const attemptedFolder=ref('')
const matchingDirectory=ref(false)
const folderReceipt=ref<{pendingId:string;decision:string}>()
watch([()=>pending.value?.id,active,()=>props.visible],()=>{
  const prompt=pending.value
  if (!desktopDirectFolder || props.visible===false || active.value || !prompt?.id || prompt.id===attemptedFolder.value
      || prompt.tool!=='RELINK_FOLDER' || !prompt.data?.files || !directoryHint.value) return
  attemptedFolder.value=prompt.id
  void resolve('direct-directory')
},{flush:'post'})
async function resolve(decision: string) {
  const action = pending.value
  const id = chatId.value
  if (!action || !id || active.value || !decision.trim()) return
  matchingDirectory.value=decision==='direct-directory'
  operationError.value=''
  active.value=true
  try {
    if(decision==='played'){
      const info=action.data
      if(!info || props.videoContext?.id!==info.videoId || !props.visible ||
          !props.applyPlayback?.(String(info.action),Number(info.value))) {
        throw new Error('播放器尚未就绪或位置已失效，可返回对应视频重试或取消。')
      }
    }
    if (action.tool==='RELINK_FOLDER' && ['direct-directory','pick-directory','report-directory'].includes(decision)) {
      if (folderReceipt.value?.pendingId!==action.id) {
        const linked=await relinkFolder(session.user!.id,action.data?.files,directoryHint.value,decision==='direct-directory')
        if (linked===null) return
        folderReceipt.value={pendingId:action.id,decision:linked}
      }
      decision=folderReceipt.value.decision
    }
    if (action.kind==='CLIENT_UPLOAD' && decision==='decline') {
      await store.stopUpload(id)
      store.releaseFiles(id)
    }
    const result=await api<ChatDetail>(chatUrl(id)+'/resolve',{method:'POST',body:{pendingId:action.id,decision:decision.trim()}})
    if (id===chatId.value) apply(result)
    else store.updateIndex(result.chat)
  } catch (failure) { operationError.value=errorText(failure) }
  finally { matchingDirectory.value=false; active.value=false; schedule() }
}
function chooseUpload(event: Event) {
  const control=event.target as HTMLInputElement
  selectForUpload(Array.from(control.files||[]).filter(file=>isSupportedMediaFile(file.name)))
  control.value=''
}
function selectForUpload(selected:AgentFile[]) {
  operationError.value=''
  if (selected.length>maxAgentFiles) {
    operationError.value='每次最多选择 '+maxAgentFiles+' 个文件。'
    return
  }
  if (approvedVideoNames.value.length && selected.some(file=>!approvedVideoNames.value.includes(file.name))) {
    operationError.value='请选择这条聊天中已确认的视频附件。'
    manualFiles.value=[]
  } else {
    manualFiles.value=selected
  }
}
async function beginUpload(action: ChatPrompt) {
  const id=chatId.value
  if (!id || active.value || !availableVideos.value.length || handoff.value) return
  active.value=true
  operationError.value=''
  try {
    if (desktopLocalMedia) {
      const result=await store.linkFiles(id,action,availableVideos.value)
      if (result && chatId.value===id) apply(result)
    } else {
      await store.beginUpload(id,action,availableVideos.value.filter((file):file is File=>!('local' in file)))
    }
  }
  catch (failure) { operationError.value=errorText(failure) }
  finally { active.value=false }
}
function openManage() {
  const chat=detail.value?.chat
  if (!chat) return
  titleEdit.value=chat.title
  groupEdit.value=chat.groupId || 'recent'
  deleting.value=false
  managing.value=true
}
async function saveChanges() {
  const chat=detail.value?.chat
  if (!chat || active.value || !titleEdit.value.trim()) return
  active.value=true
  try {
    const updated=await store.update(chat.id,{title:titleEdit.value.trim(),groupId:groupEdit.value==='recent' ? null : groupEdit.value})
    if (detail.value?.chat.id===chat.id) detail.value={...detail.value,chat:updated}
    managing.value=false
  } catch (failure) { notices.failed(failure) }
  finally { active.value=false }
}
async function removeChat() {
  const chat=detail.value?.chat
  if (!chat || active.value || chat.busy || pending.value) return
  active.value=true
  try {
    await store.removeChat(chat.id)
    managing.value=false
    if (chatId.value===chat.id) {
      if (props.videoContext) embeddedChatId.value=''
      else await router.replace('/agent')
    }
  } catch (failure) { notices.failed(failure) }
  finally { active.value=false }
}
async function favoriteChat() {
  const chat=detail.value?.chat
  if (!chat || active.value) return
  active.value=true
  try {
    const updated=await store.update(chat.id,{favorited:!chat.favorited})
    if (detail.value?.chat.id===chat.id) detail.value={...detail.value,chat:updated}
  } catch (failure) { notices.failed(failure) }
  finally { active.value=false }
}
</script>

<template>
  <section class="agent-page" :class="{'agent-page-start':showWelcome,'agent-embedded':!!videoContext}" :aria-label="agentName">
    <header v-if="!showWelcome || detail" class="agent-page-heading">
      <div class="agent-heading-title">
        <p v-if="groupName" class="muted">{{ groupName }}</p>
        <h1>{{ detail?.chat.title || '新聊天' }}</h1>
      </div>
      <div v-if="detail" class="agent-heading-actions">
        <UiButton variant="icon" :aria-label="detail.chat.favorited ? '取消收藏聊天' : '收藏聊天'" :aria-pressed="detail.chat.favorited"
          :class="{favorite:detail.chat.favorited}" :disabled="active" @click="favoriteChat"><Star :size="17" :fill="detail.chat.favorited ? 'currentColor' : 'none'" /></UiButton>
        <UiButton variant="icon" aria-label="整理聊天" title="重命名或移动到文件夹" :disabled="active" @click="openManage"><FolderOpen :size="17" /></UiButton>
      </div>
    </header>

    <div v-if="!showWelcome" ref="viewport" class="agent-viewport">
      <div class="agent-thread">
        <p v-if="loading" class="agent-inline-status" role="status"><LoaderCircle :size="16" /> 正在读取聊天…</p>
        <div v-if="failed" class="agent-inline-error" role="alert"><CircleAlert :size="16" /> {{ failed }} <button type="button" class="bare-link" @click="refresh()">重试</button></div>

        <AgentThread v-if="detail?.messages.length" :messages="detail.messages" :chat-id="chatId" :pending="!!pending" @branch="openBranch" :working="detail.chat.busy" :partial="partial" />
        <div v-if="detail?.chat.busy && recognitionProgress!==undefined" class="agent-inline-status" role="status">
          正在识别字幕 <progress max="100" :value="recognitionProgress" /> {{ recognitionProgress }}%
        </div>
        <AgentProgress v-if="(detail?.chat.busy || (!detail && active)) && !tailActivity && !partial" />

        <section v-if="pending" class="agent-prompt" aria-label="待你处理">
          <div class="agent-prompt-title">
            <component :is="pending.kind==='CLIENT_UPLOAD' ? Upload : pending.kind==='APPROVAL' ? ShieldCheck : BookOpenText" :size="18" aria-hidden="true" />
            <h2>{{ matchingDirectory ? '正在匹配本地视频' : desktopLocalMedia && pending.kind==='CLIENT_UPLOAD' ? '链接本地资源' : pending.title }}</h2>
          </div>
          <p v-if="matchingDirectory">{{ pending.data?.directory }}</p>
          <p v-else-if="pending.description">{{ pending.description }}</p>
          <div v-if="pending.tool==='APPLY_CHANGES' && pending.data?.preview" class="change-preview" tabindex="0">{{ pending.data.preview }}</div>
          <AgentSubtitleFiles v-if="pending.data?.subtitleFiles" :key="pending.id" :rows="pending.data.subtitleFiles" editable :disabled="active" @rematch="resolve" />
          <details v-if="batchVideos.length" class="agent-batch-preview">
            <summary>本批处理的视频（{{ batchVideos.length }} 个）</summary>
            <ul><li v-for="video in batchVideos" :key="video.id">{{ video.title }}</li></ul>
          </details>

          <div v-if="pending.tool==='RELINK_FOLDER' && pending.data?.files" class="agent-prompt-actions">
            <UiButton v-if="!matchingDirectory" :disabled="active" @click="resolve('decline')">跳过</UiButton>
            <UiButton v-if="folderReceipt?.pendingId===pending.id" variant="primary" :disabled="active" @click="resolve('report-directory')">提交匹配结果</UiButton>
            <template v-else-if="desktopFolderRelink && !matchingDirectory">
              <UiButton v-if="desktopDirectFolder && directoryHint" :disabled="active" @click="resolve('direct-directory')">使用原路径</UiButton>
              <UiButton variant="primary" :disabled="active" @click="resolve('pick-directory')">选择目录并匹配</UiButton>
            </template>
            <span v-else-if="matchingDirectory">正在匹配本地目录…</span>
            <span v-else-if="!matchingDirectory">当前环境无法访问本地目录。请在支持目录匹配的桌面版中打开此对话。</span>
          </div>
          <template v-else-if="pending.kind==='CLIENT_UPLOAD'">
            <template v-if="handoff">
              <ul class="agent-upload-list" aria-label="聊天上传进度">
                <li v-for="row in uploadRows" :key="row.key">
                  <strong>{{ row.name }}</strong>
                  <span>{{ row.status==='processing' ? '已提交处理' : row.status==='failed' ? (row.error || '上传失败') : fileSize(row.confirmed)+' / '+fileSize(row.size) }}</span>
                  <progress :aria-label="row.name+' 上传进度'" :value="row.confirmed" :max="row.size" />
                </li>
              </ul>
              <p v-if="handoff.error" class="agent-inline-error" role="alert">{{ handoff.error }}</p>
              <div class="agent-prompt-actions">
                <UiButton v-if="uploadRetryable" @click="store.resumeUpload(chatId)">继续上传</UiButton>
                <UiButton v-if="handoff.state!=='reporting'" variant="danger" :disabled="active" @click="resolve('decline')">停止上传</UiButton>
                <span v-else class="muted" role="status">正在向智能体确认上传结果…</span>
              </div>
            </template>
            <template v-else>
              <div v-if="availableVideos.length" class="agent-selected-videos">
                <span v-for="(file,index) in availableVideos" :key="file.name+index"><MediaGlyph :audio="isAudioFile(file.name)" :size="14" />{{ file.name }}</span>
              </div>
              <div class="agent-prompt-actions">
                <UiButton v-if="desktopLocalMedia" :disabled="active" @click="selectLocal()">{{ availableVideos.length ? '更换文件' : '选择本地文件' }}</UiButton>
                <label v-else class="ui-button default agent-upload-picker">
                  <Upload :size="15" />{{ availableVideos.length ? '更换视频' : '选择视频' }}
                  <input class="sr-only" type="file" multiple :accept="mediaFileAccept" aria-label="选择要上传的视频" :disabled="active" @change="chooseUpload" />
                </label>
                <UiButton :disabled="active" @click="resolve('decline')">{{ desktopLocalMedia ? '取消' : '不上传' }}</UiButton>
                <UiButton variant="primary" :disabled="active || !availableVideos.length" @click="beginUpload(pending)">{{ desktopLocalMedia ? (active ? '正在链接…' : '链接到资料库') : '开始上传' }}</UiButton>
              </div>
            </template>
          </template>

          <div v-else-if="pending.options?.length" class="agent-prompt-actions">
            <UiButton v-for="option in pending.options" :key="option.value" :variant="option.value==='approve' ? (pending.tool==='IMPORT_SUBTITLES' && option.label.includes('替换') ? 'danger' : 'primary') : 'default'"
              :disabled="active" @click="resolve(option.value)">{{ option.label }}</UiButton>
          </div>
          <div v-else-if="pending.kind==='APPROVAL'" class="agent-prompt-actions">
            <UiButton :disabled="active" @click="resolve('decline')">拒绝</UiButton>
            <UiButton :disabled="active" variant="primary" @click="resolve('approve')">批准</UiButton>
          </div>
          <form v-else class="agent-answer" @submit.prevent="resolve(question)">
            <input v-model="question" required maxlength="2000" aria-label="回答智能体" placeholder="输入回答" />
            <UiButton :disabled="active" @click="resolve('decline')">跳过</UiButton>
            <UiButton type="submit" variant="primary" :disabled="active || !question.trim()">提交回答</UiButton>
          </form>
        </section>
      </div>
    </div>

    <footer class="agent-composer-region">
      <div v-if="showWelcome" class="agent-welcome">
        <p v-if="groupName && !detail" class="muted">{{ groupName }}</p>
        <component :is="detail ? 'h2' : 'h1'">{{ videoContext ? '关于这个视频，想了解什么？' : '需要帮助吗？' }}</component>
      </div>
      <p v-if="operationError" class="agent-inline-error agent-composer-note" role="alert"><CircleAlert :size="16" /> {{ operationError }}</p>
      <AgentComposer ref="composer" v-model:draft="draft" :model-id="modelSelection" :approval="approval" :strength="strength" :files="files"
        :models="store.models" :working="active || detail?.chat.busy || loading" :blocked="!!pending || !!failed" :can-send="canSend" :landing="showWelcome"
        @update:model-id="setModel" @update:approval="approval=$event; setApproval($event)"
        @update:strength="setStrength" @import-documents="importDocuments" @attach="attach" @pick="selectLocal()" @clear="files=[]; operationError=''" @remove="files.splice($event,1)" @send="send" />
      <section v-if="showWelcome && !videoContext" class="agent-suggestions" aria-label="试试这些任务">
        <div class="agent-quick-actions">
          <button v-for="action in quickActions" :key="action.title" type="button" @click="prefill(action)">
            <component :is="action.icon" :size="17" aria-hidden="true" />
            {{ action.title }}
          </button>
          <button v-if="moreActions.length" type="button" :aria-expanded="showMoreActions" aria-controls="agent-more-actions" @click="showMoreActions=!showMoreActions">
            <ChevronDown :size="17" aria-hidden="true" /> 更多任务
          </button>
        </div>
        <div v-show="showMoreActions" id="agent-more-actions" class="agent-quick-actions agent-more-actions">
          <button v-for="action in moreActions" :key="action.title" type="button" @click="prefill(action)">
            <component :is="action.icon" :size="17" aria-hidden="true" />
            {{ action.title }}
          </button>
        </div>
      </section>
    </footer>
  </section>

  <UiDialog v-model="managing" :busy="active" :title="deleting ? '删除聊天' : '整理聊天'">
    <template v-if="deleting">
      <p>删除「{{ detail?.chat.title }}」及其消息记录？删除后无法恢复。</p>
      <div class="dialog-footer"><UiButton :disabled="active" @click="deleting=false">取消</UiButton><UiButton :disabled="active" variant="danger" @click="removeChat">删除聊天</UiButton></div>
    </template>
    <form v-else class="form-stack" @submit.prevent="saveChanges">
      <label>聊天名称<input v-model="titleEdit" required maxlength="120" /></label>
      <label>聊天文件夹
        <UiSelect v-model="groupEdit" aria-label="聊天文件夹">
          <option value="recent">最近聊天</option>
          <option v-for="group in store.groups" :key="group.id" :value="group.id">{{ group.name }}</option>
        </UiSelect>
      </label>
      <div class="dialog-footer">
        <UiButton v-if="!detail?.chat.busy && !pending" variant="danger" :disabled="active" @click="deleting=true"><Trash2 :size="15" /> 删除聊天</UiButton>
        <UiButton type="submit" variant="primary" :disabled="active || !titleEdit.trim()">保存</UiButton>
      </div>
    </form>
  </UiDialog>
</template>

<style scoped>
.agent-page { min-width:0; height:100%; min-height:0; display:grid; grid-template-rows:auto minmax(0,1fr) auto; --agent-width:940px; }
.agent-page-heading { display:flex; align-items:center; gap:10px; padding:9px 30px; padding-inline-start:var(--agent-heading-start,30px); min-height:71px; }
.agent-heading-title { min-width:0; }
.agent-heading-title p { margin:0; font-size:.75rem; }
.agent-heading-title h1 { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; margin:0; font-size:1rem; font-weight:670; }
.agent-heading-actions { display:flex; flex:none; gap:3px; margin-inline-start:auto; }
.agent-heading-actions .favorite { color:#a16b08; }
[data-theme="dark"] .agent-heading-actions .favorite { color:#f1ba52; }
.agent-viewport { overflow:auto; overscroll-behavior:contain; min-height:0; background:var(--page); }
.agent-thread,.agent-composer-region { width:min(100%,var(--agent-width)); margin-inline:auto; padding-inline:clamp(10px,2.4vw,22px); }
.agent-thread { padding-block:clamp(18px,4vh,38px) 20px; font-size:.98rem; }
.agent-composer-region { padding-block:8px max(12px,env(safe-area-inset-bottom)); min-width:0; }
.agent-page-start { display:flex; flex-direction:column; overflow:auto; }
.agent-page-start .agent-composer-region { margin-block:auto; padding-block:clamp(56px,8vh,80px); }
.agent-welcome { margin:0 0 20px; text-align:center; }
.agent-welcome p { font-size:.83rem; margin:0 0 5px; }
.agent-welcome :is(h1,h2) { font-size:clamp(1.7rem,4vw,2.4rem); font-weight:670; line-height:1.2; margin:0; }
.agent-suggestions { margin-top:14px; }
.agent-quick-actions { display:flex; flex-wrap:wrap; gap:6px; }
.agent-quick-actions button { display:flex; gap:6px; padding:5px 10px; min-height:34px; align-items:center; color:var(--muted); background:var(--soft); border-radius:8px; font-size:.84rem; }
.agent-quick-actions button:hover { background:var(--accent-wash); color:var(--accent-ink); }
.agent-quick-actions svg { flex:none; }
.agent-quick-actions button[aria-expanded="true"] svg { transform:rotate(180deg); }
.agent-more-actions { margin-top:6px; }
.agent-inline-status,.agent-inline-error { display:flex; align-items:center; gap:7px; margin:8px 0; color:var(--muted); font-size:.84rem; }
.agent-inline-error { color:var(--danger); }
.agent-inline-status > svg,.agent-inline-error > svg { flex:none; }
.agent-prompt { margin-top:14px; border-radius:10px; padding:12px; background:var(--soft); }
.agent-batch-preview { margin-top:8px; }
.agent-batch-preview ul { max-height:180px; overflow:auto; margin:6px 0; padding-inline-start:20px; list-style:disc; }
.agent-prompt-title { display:flex; align-items:center; gap:7px; color:var(--accent-ink); }
.agent-prompt-title svg { flex:none; }
.agent-prompt-title h2 { font-size:.94rem; margin:0; }
.agent-prompt p { white-space:pre-wrap; overflow-wrap:anywhere; margin:5px 0; }
.agent-prompt-actions,.agent-answer { display:flex; flex-wrap:wrap; gap:6px; align-items:center; margin-top:9px; }
.agent-answer input { flex:1; min-width:140px; }
.agent-selected-videos { max-height:22dvh; overflow:auto; display:flex; flex-wrap:wrap; gap:6px; font-size:.82rem; margin-top:7px; color:var(--muted); }
.agent-selected-videos span { display:inline-flex; gap:5px; align-items:center; padding:3px 5px; background:var(--soft); border-radius:5px; overflow-wrap:anywhere; }
.agent-selected-videos svg { flex:none; }
.agent-upload-picker { cursor:pointer; }
.agent-upload-picker:focus-within { outline:2px solid var(--accent-fill); }
.agent-upload-list { max-height:30dvh; overflow:auto; display:grid; gap:8px; padding:0; margin:7px 0; list-style:none; font-size:.82rem; }
.agent-upload-list li { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:3px 8px; }
.agent-upload-list strong { overflow-wrap:anywhere; }
.agent-upload-list progress { display:block; grid-column:1/-1; width:100%; }
.agent-composer-note { margin:0 0 5px; }
@media(max-width:540px) { .agent-page-heading { padding-inline:var(--agent-heading-start,14px) 14px; } }
.agent-embedded .agent-page-heading,.agent-embedded .agent-composer-region { padding:12px; }
.agent-embedded .agent-welcome h1 { font-size:1.1rem; }
.agent-embedded.agent-page-start .agent-composer-region { margin-block:auto 0; }
.change-preview { max-height:min(35dvh,340px); overflow:auto; white-space:pre-wrap; overflow-wrap:anywhere; padding:10px 14px; background:var(--surface); border-radius:10px; line-height:1.65; font-size:.9rem; }
</style>
