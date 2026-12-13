<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ChevronRight } from 'lucide-vue-next'
import { api, apiPath } from '../../api/http'
import { taskStage, taskStageLabel } from '../../app/format'
import type { Task, TaskEvent } from '../../types/model'
import AgentThread from './AgentThread.vue'
import type { ChatMessage } from './agentChat'

const props = defineProps<{ taskId: string; hideFailure?: boolean }>()
const task = ref<Task>()
const steps = ref<TaskEvent[]>([])
const loading = ref(true)
const error = ref(false)
const detailsOpen = ref(false)
let stream: EventSource | undefined
let request: AbortController | undefined
let latest = 0
const terminal: Record<string,string> = {
  TASK_SUCCEEDED:'SUCCEEDED', TASK_FAILED:'FAILED', TASK_CANCELLED:'CANCELLED',
}
const finished = ref('')
const active = computed(()=>!finished.value && ['QUEUED','RUNNING','CANCEL_REQUESTED'].includes(task.value?.status ?? ''))
const timestamp = new Date(0).toISOString()

async function refresh(id: string) {
  const controller = request
  try {
    const result = await api<Task>('/tasks/'+id,{signal:controller?.signal})
    if (props.taskId!==id || controller?.signal.aborted) return
    task.value=result
    error.value=false
  } catch {
    if (props.taskId===id && !controller?.signal.aborted) error.value=true
  } finally {
    if (props.taskId===id && !controller?.signal.aborted) loading.value=false
  }
}
async function connect(id: string) {
  stream?.close()
  stream=undefined
  request?.abort()
  const controller=request=new AbortController()
  task.value=undefined
  steps.value=[]
  finished.value=''
  latest=0
  loading.value=true
  error.value=false
  detailsOpen.value=false
  await refresh(id)
  if (controller.signal.aborted || !task.value) return
  const events=stream=new EventSource(apiPath('/tasks/'+id+'/events?view=trace'))
  events.onmessage=message=>{
    if (stream!==events) return
    const event=JSON.parse(message.data) as TaskEvent
    if (event.sequence<=latest) return
    latest=event.sequence
    if (event.type==='TASK_STATE' && event.attempt!=null && task.value && event.attempt>=task.value.attempt
        && typeof event.payload?.status==='string') {
      task.value={...task.value,attempt:event.attempt,status:event.payload.status}
      finished.value=''
    }
    if (event.type==='STAGE_CHANGED' && taskStage[event.stage]) steps.value=[...steps.value,event]
    const state=terminal[event.type]
    if (state) {
      if (event.attempt != null && event.attempt>=(task.value?.attempt ?? 0)) {
        finished.value=state
        events.close()
        stream=undefined
      }
      void refresh(id)
    }
  }
  events.onerror=()=>{ if (stream===events) void refresh(id) }
}
watch(()=>props.taskId,id=>void connect(id),{immediate:true})
onUnmounted(()=>{ stream?.close(); request?.abort() })

const status = computed(()=>finished.value || task.value?.status)
const summary = computed(()=>{
  switch (status.value) {
    case 'SUCCEEDED': return '字幕识别已完成。'
    case 'CANCELLED': return '字幕识别已停止。'
    case 'FAILED': return task.value?.errorMessage || '字幕识别未能完成。'
    default:
      if (task.value?.input?.engine!=='AGENT') return '处理所选片段，识别并保存字幕。'
      return task.value.input.mediaKind==='AUDIO'
        ? '正在分段转写音频，校对文字并保存字幕。'
        : '按所选片段提取语音和画面证据，再整理并保存字幕。'
  }
})
const switchedToLocal = computed(()=>steps.value.some(step=>step.stage==='ASR_LOCAL_FALLBACK' &&
  (step.attempt==null || step.attempt===task.value?.attempt)))
const messages = computed<ChatMessage[]>(()=>{
  const current=task.value
  if (!current) return []
  const announced=steps.value.filter(step=>step.attempt==null || step.attempt===current.attempt)
  return announced.map((step,index)=>{
    const last=index===announced.length-1
    const stage = !last || status.value==='SUCCEEDED' ? 'COMPLETE'
      : status.value==='FAILED' ? 'FAILED' : status.value==='CANCELLED' ? 'CANCELLED' : 'RUNNING'
    return {
      id:step.eventId,role:'TOOL',createdAt:timestamp,text:taskStageLabel(step.stage,current.input?.mediaKind),
      details:{tool:step.stage,mediaKind:current.input?.mediaKind,stage,input:step.payload,output:last && !active.value
        ? {progress:current.progress,segmentCount:current.segmentCount,message:stage==='FAILED' ? current.errorMessage : undefined}
        : {progress:step.progress,segmentCount:step.segmentCount}},
    }
  })
})
</script>

<template>
  <div class="recognition-thread" aria-label="字幕识别执行记录">
    <p v-if="loading" class="muted" role="status">正在读取识别记录…</p>
    <p v-else-if="error && !task" role="alert">无法读取识别记录。<button class="bare-link" type="button" @click="connect(taskId)">重试</button></p>
    <template v-else>
      <p v-if="!hideFailure || status!=='FAILED'" :class="{ 'error-text':status==='FAILED' }" role="status">{{ summary }}</p>
      <p v-if="switchedToLocal" class="muted">供应商转写接口不可用，已改用本地 Whisper 转写。校对模型不变。</p>
      <details v-if="messages.length" class="recognition-details" :open="detailsOpen"
        @toggle="detailsOpen=($event.currentTarget as HTMLDetailsElement).open">
        <summary><ChevronRight :size="15" aria-hidden="true" /> 更多信息</summary>
        <AgentThread v-if="detailsOpen" :messages="messages" :working="active" label="识别步骤" />
      </details>
    </template>
  </div>
</template>

<style scoped>
.recognition-thread { min-width:0; overflow-wrap:anywhere; }
.recognition-thread .recognition-details,.recognition-thread :deep(.agent-event > details) { border:0; border-radius:0; padding:0; }
.recognition-thread .recognition-details { margin-block-start:8px; }
.recognition-details > summary { display:flex; align-items:center; gap:5px; width:fit-content; min-height:30px; padding-inline:4px 8px; border-radius:6px; color:var(--muted); list-style:none; }
.recognition-details > summary:hover { color:var(--text); background:var(--hover); }
.recognition-details > summary::-webkit-details-marker { display:none; }
.recognition-details[open] > summary svg { transform:rotate(90deg); }
.recognition-details :deep(.agent-thread-items) { padding-inline-start:17px; }
.recognition-details :deep(.agent-event-content) { background:none; border-radius:0; padding-block:5px; }
.recognition-details :deep(.agent-tool-fields + .agent-tool-fields) { border-block-start:0; }
</style>
