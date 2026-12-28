<script setup lang="ts">
import { lite } from '../../app/edition'
import { authorizeLocalRecognition, desktopLocalMedia } from '../../app/localMedia'
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Activity, ArrowUpRight, ChevronRight, CircleHelp, RotateCw, Square, Upload } from 'lucide-vue-next'
import { api, query } from '../../api/http'
import { useSession } from '../../stores/session'
import { useTasks } from '../../stores/tasks'
import { useUploads } from '../../stores/uploads'
import { useNotices } from '../../stores/notices'
import { dateTime, taskStageLabel, taskStatus } from '../../app/format'
import type { Page, Task, Video } from '../../types/model'
import TableHead from '../../components/TableHead.vue'
import { tableWidth } from '../../components/tableSorting'
import UiSelect from '../../components/UiSelect.vue'
import UiButton from '../../components/UiButton.vue'
import EmptyState from '../../components/EmptyState.vue'
import UiDialog from '../../components/UiDialog.vue'
import Pager from '../../components/Pager.vue'
import UploadPanel from '../library/UploadPanel.vue'

const route = useRoute()
const router = useRouter()
const tasks = useTasks()
const session = useSession()
const uploads = useUploads()
const notices = useNotices()
const status = ref('')
const page = ref(1)
const sort = ref('created,desc')
const columns = [{key:'name',label:'任务'},{key:'status',label:'状态'},{key:'progress',label:'进度'},{key:'created',label:'创建时间'}] as const
const widths = ref([280,112,185,168,55])
const size = 25
const result = ref<Page<Task>>({ items: [], total: 0 })
const selected = ref<string>()
const detailOpen = ref(false)
const detail = ref<Task>()
const failedLinkedAudio = computed(()=>detail.value?.input?.mediaKind==='AUDIO' &&
  detail.value.input.engine==='AGENT' && detail.value.input.audioExcerpt && ['FAILED','CANCELLED'].includes(detail.value.status))
const taskError = computed(()=>{
  const task=detail.value
  if (task?.type === 'AI_RECOGNITION' && task.errorMessage === '字幕模型或凭据已变更，请重新发起识别') {
    return '旧任务的模型配置校验未通过。点击「重试」重新核对配置，通过后将从上次保存的位置继续。'
  }
  if(task?.input?.mediaKind==='AUDIO' && task.stage==='AGENT_EVIDENCE' && task.errorMessage==='供应商返回 HTTP 404'){
    return '语音转写接口返回了 HTTP 404。请在「语音转写」中选择本地 Whisper，基座模型可保持不变。'
  }
  return task?.errorMessage
})
const confirmingStop = ref(false)
const detailAction = ref<HTMLElement>()
const stopConfirmation = ref<HTMLElement>()
const acting = ref(false)
const busy = ref(true)
const activeStates = ['QUEUED','RUNNING','CANCEL_REQUESTED']
const canStop = (task: Task) => task.status === 'QUEUED' || task.status === 'RUNNING'
const percent = (task: Task) => task.progress === null ? null : Math.max(0, Math.min(100, task.progress))
const types: Record<string, string> = { MEDIA_PROCESS: '媒体处理', AI_RECOGNITION: '字幕识别', WORKSPACE_AGENT: '智能体对话', SUBTITLE_IMPORT: '字幕导入', VOCABULARY_IMPORT: '词库导入' }
if (lite) delete types.WORKSPACE_AGENT
else types.DOCUMENT_RECOGNITION='文档识别'
function progressText(task:Task){
  const stage=activeStates.includes(task.status)?taskStageLabel(task.stage,task.input?.mediaKind):''
  const value=percent(task)
  const partial=value===0 && task.type==='AI_RECOGNITION' && (task.processedDurationMs ?? 0)>0
  return [stage,partial?'<1%':value===null?'':value+'%'].filter(Boolean).join(' ') || '—'
}
const category = computed({
  get:() => typeof route.query.category==='string' && (route.query.category==='UPLOAD' || Object.hasOwn(types,route.query.category)) ? route.query.category : '',
  set:(value:string) => { void router.replace({ path:'/tasks',query:{ ...route.query,category:value || undefined } }) },
})
const uploadStates = { waiting: 'QUEUED', uploading: 'RUNNING', paused: 'QUEUED', missing: 'QUEUED', failed: 'FAILED', processing: 'SUCCEEDED', cancelled: 'CANCELLED' }
const showServerTasks = computed(() => category.value !== 'UPLOAD')
const transfers = computed(() => category.value && category.value !== 'UPLOAD' ? [] : uploads.items.filter(item =>
  (category.value === 'UPLOAD' || item.status !== 'processing') && (!status.value || uploadStates[item.status] === status.value)))
const uploadLink = computed(() => ({
  path: typeof route.query.folder === 'string' && /^\d+$/.test(route.query.folder) ? '/library/' + route.query.folder : '/library',
  query: { action: desktopLocalMedia ? 'link-local' : 'upload' },
}))
const typeName = (type: string) => types[type === 'UPLOAD_FINALIZE' ? 'MEDIA_PROCESS' : type] || type
let controller: AbortController | undefined
watch([status, category, sort], () => { page.value = 1 })
watch([status, category, sort, page, () => tasks.version], async () => {
  controller?.abort()
  if (!showServerTasks.value) { busy.value = false; return }
  const request = controller = new AbortController()
  busy.value = true
  try {
    const response = await api<Page<Task>>('/tasks' + query({ status: status.value, type: category.value, sort: sort.value, page: page.value, size }), { signal: request.signal })
    if (!request.signal.aborted) result.value = response
  }
  catch (error) { if (!request.signal.aborted) notices.failed(error) }
  finally { if (!request.signal.aborted) busy.value = false }
}, { immediate: true })
watch(() => route.query.task, id => { if (typeof id === 'string') show(id) }, { immediate: true })
watch(() => tasks.version, () => { if (detailOpen.value && selected.value) void loadDetail(selected.value) })
watch(detailOpen, open => { if (!open) confirmingStop.value = false })
onUnmounted(() => controller?.abort())
const activeCount = computed(() => tasks.active + uploads.running)
async function loadDetail(id: string) {
  try {
    const snapshot = await api<Task>('/tasks/' + id)
    if (selected.value === id) detail.value = snapshot
  } catch (error) { notices.failed(error) }
}
function show(id: string) {
  detail.value = undefined
  confirmingStop.value = false
  selected.value = id
  detailOpen.value = true
  void loadDetail(id)
}
async function confirmStop(value: boolean) {
  confirmingStop.value = value
  await nextTick()
  const target = value ? stopConfirmation : detailAction
  target.value?.querySelector<HTMLButtonElement>('[data-action-focus]')?.focus()
}
function backFromStop(event: KeyboardEvent) {
  if (confirmingStop.value) {
    event.preventDefault()
    void confirmStop(false)
  }
}
async function act(task: Task, action: 'cancel' | 'retry') {
  if (acting.value) return
  acting.value = true
  try {
    if (action === 'retry' && task.type === 'AI_RECOGNITION' && task.input?.linkedVideo) {
      // The native read grant lasts only for the current desktop session.
      const account = session.user?.id
      const id = task.videoId || task.resourceId
      if (!account || !id || !desktopLocalMedia) throw new Error('请在原桌面工作区重试本地视频识别。')
      const media = await api<Video>('/videos/' + id)
      if (session.user?.id !== account) return
      if (!media.localFileKey) throw new Error('请先重新关联本地视频。')
      await authorizeLocalRecognition(account, media)
      if (session.user?.id !== account) return
    }
    const updated = await api<Task>('/tasks/' + task.id + '/' + action, { method: 'POST' })
    if (selected.value === task.id) detail.value = updated
    confirmingStop.value = false
    await tasks.sync()
  } catch (error) { notices.failed(error) }
  finally { acting.value = false }
}
</script>

<template>
  <div class="page tasks-page fill-table-page">
    <div class="page-heading">
      <div><h1>任务中心</h1><p>查看导入、媒体处理和识别进度。</p></div>
      <div class="heading-actions">
        <UiButton @click="tasks.sync().catch(notices.failed)"><RotateCw :size="16" /> 刷新</UiButton>
        <RouterLink class="ui-button primary" :to="uploadLink"><Upload :size="16" /> {{ desktopLocalMedia ? '添加资源' : '上传资源' }}</RouterLink>
      </div>
    </div>
    <div class="toolbar task-filters">
      <UiSelect v-model="category" aria-label="按类别筛选"><option value="">全部类别</option><option value="UPLOAD">文件上传</option><option v-for="(label, key) in types" :key="key" :value="key">{{ label }}</option></UiSelect>
      <UiSelect v-model="status" aria-label="按状态筛选"><option value="">全部状态</option><option v-for="(label, key) in taskStatus" :key="key" :value="key">{{ label }}</option></UiSelect>
      <span v-if="activeCount" class="count-chip">{{ activeCount }} 项运行中</span>
    </div>
    <UploadPanel v-if="transfers.length" :items="transfers" @inspect="show" />
    <p v-if="busy && !result.items.length" class="muted loading-label">正在加载任务…</p>
    <EmptyState v-else-if="!transfers.length && (!showServerTasks || !result.items.length)" :icon="Activity" title="没有任务" :message="category || status ? '没有符合当前筛选条件的任务。' : '上传资源或开始识别后，任务会显示在这里。'" />
    <div v-else-if="showServerTasks && result.items.length" class="table-wrap fill-table-region" tabindex="0" role="region" aria-label="任务表格" :aria-busy="busy">
      <table class="data-table workspace-table" :style="tableWidth(widths)">
        <colgroup><col v-for="(width,index) in widths" :key="index" :style="{width:width+'px'}" /></colgroup>
        <thead><tr>
          <TableHead v-for="(column,index) in columns" :key="column.key" :label="column.label" :column="column.key" :order="sort" :width="widths[index]"
            @sort="sort=$event" @resize="widths[index]=$event" />
          <th scope="col"><span class="sr-only">操作</span></th>
        </tr></thead>
        <tbody><tr v-for="task in result.items" :key="task.id">
          <td><button class="table-title" @click="show(task.id)"><Activity :size="17" /><span><strong>{{ task.name || typeName(task.type) }}</strong><small>{{ typeName(task.type) }}</small></span></button></td>
          <td><span :class="['status-pill', task.status.toLowerCase()]">{{ taskStatus[task.status] || task.status }}</span></td>
          <td><div class="task-meter"><progress v-if="activeStates.includes(task.status)" :value="percent(task) ?? undefined" max="100" :aria-label="task.name + '处理进度'" /><small>{{ progressText(task) }}</small></div></td>
          <td class="muted">{{ dateTime(task.createdAt) }}</td>
          <td><UiButton variant="icon" aria-label="任务详情" title="任务详情" @click="show(task.id)"><ChevronRight :size="16" /></UiButton></td>
        </tr></tbody>
      </table>
    </div>
    <Pager v-if="showServerTasks" v-model="page" :total="result.total" :size="size" />
    <UiDialog v-model="detailOpen" :title="confirmingStop ? '停止字幕识别？' : '任务详情'" :busy="acting" @escape-key-down="backFromStop">
      <div v-if="detail && confirmingStop" ref="stopConfirmation" class="form-stack">
        <p>{{ canStop(detail) ? '确定停止当前字幕识别任务吗？' : '当前识别任务已结束。' }}</p>
        <div class="dialog-footer">
          <UiButton :disabled="acting" data-action-focus @click="confirmStop(false)">返回</UiButton>
          <UiButton v-if="canStop(detail)" :disabled="acting" variant="danger" @click="act(detail, 'cancel')">确认停止</UiButton>
        </div>
      </div>
      <div v-else-if="detail" ref="detailAction" class="form-stack">
        <div class="task-detail-title"><strong>{{ detail.name || typeName(detail.type) }}</strong><span :class="['status-pill', detail.status.toLowerCase()]">{{ taskStatus[detail.status] || detail.status }}</span></div>
        <progress v-if="activeStates.includes(detail.status)" :value="percent(detail) ?? undefined" max="100" />
        <dl class="detail-grid"><dt>进度</dt><dd>{{ progressText(detail) }}<template v-if="detail.type==='AI_RECOGNITION' && detail.segmentCount"> · {{ detail.segmentCount }} 条</template></dd><dt>更新时间</dt><dd>{{ dateTime(detail.updatedAt) }}</dd></dl>
        <p v-if="detail.type==='DOCUMENT_RECOGNITION' && !detail.result?.documentId && detail.status!=='FAILED'" class="muted">{{canStop(detail)?'请保持导入窗口所在的应用运行。':'如未保存，请在 24 小时内重新选择同一 PDF 和模型继续。'}}</p>
        <p v-if="taskError" class="error-text task-error"><CircleHelp :size="16" /> <span>{{ taskError }}</span></p>
        <p v-if="detail.input?.audioExcerpt && ['FAILED','CANCELLED'].includes(detail.status)" class="muted">临时音轨已清理，请在桌面版重新提交识别。</p>
        <div class="dialog-footer">
          <RouterLink target="_blank" rel="noopener" v-if="!lite && detail.type==='DOCUMENT_RECOGNITION' && detail.result?.documentId" class="ui-button default" :to="'/documents/' + detail.result.documentId">打开文稿 <ArrowUpRight :size="15" /></RouterLink>
          <RouterLink target="_blank" rel="noopener" v-if="(detail.videoId || detail.resourceId) && ['AI_RECOGNITION','MEDIA_PROCESS','UPLOAD_FINALIZE'].includes(detail.type)" class="ui-button default" :to="{path:'/study/' + (detail.videoId || detail.resourceId),query:failedLinkedAudio && desktopLocalMedia ? {recognize:'audio'} : {}}">{{failedLinkedAudio && desktopLocalMedia ? '重新设置识别' : detail.input?.mediaKind==='AUDIO' ? '打开音频' : '打开视频'}} <ArrowUpRight :size="15" /></RouterLink>
          <RouterLink target="_blank" rel="noopener" v-if="!lite && detail.type==='WORKSPACE_AGENT' && detail.resourceId" class="ui-button default" :to="'/agent/' + detail.resourceId">打开对话 <ArrowUpRight :size="15" /></RouterLink>
          <UiButton v-if="canStop(detail) && detail.type === 'AI_RECOGNITION'" :disabled="acting" variant="danger" data-action-focus @click="confirmStop(true)"><Square :size="14" /> 停止识别</UiButton>
          <UiButton v-else-if="canStop(detail)" :disabled="acting" variant="danger" @click="act(detail, 'cancel')"><Square :size="14" /> 取消任务</UiButton>
          <UiButton v-if="!['WORKSPACE_AGENT','DOCUMENT_RECOGNITION'].includes(detail.type) && detail.errorCode!=='AI_CONFIG_CHANGED' && !detail.input?.audioExcerpt && ['FAILED','CANCELLED'].includes(detail.status)" :disabled="acting" variant="primary" @click="act(detail, 'retry')"><RotateCw :size="15" /> 重试</UiButton>
        </div>
      </div>
    </UiDialog>
  </div>
</template>
