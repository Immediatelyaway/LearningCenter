<script setup lang="ts">
import { computed, ref } from 'vue'
import AgentMarkdown from './AgentMarkdown.vue'
import AgentMessage from './AgentMessage.vue'
import { useReadingVoice } from '../reading/useReadingVoice'
import AgentReplyActions from './AgentReplyActions.vue'
import type { AgentChat, ChatMessage } from './agentChat'

const props = defineProps<{ messages: ChatMessage[]; chatId?: string; working?: boolean; partial?: string; label?: string; pending?:boolean }>()
const emit=defineEmits<{branch:[AgentChat]}>()
const activity = computed(()=>{
  const last = props.messages.at(-1)
  return props.working && last?.role==='TOOL' ? last.id : undefined
})
const displayed = computed(()=>{
  const messages: ChatMessage[] = []
  const callRows = new Map<string,number>()
  for (const message of props.messages) {
    const details = message.details as { stage?:string; tool?:string; callId?:string } | undefined
    if (message.role==='TOOL') {
      if (details?.stage==='PLANNING' && message.id!==activity.value) continue
      if (details?.callId) {
        const index = callRows.get(details.callId)
        if (index != null) {
          const started = messages[index]
          messages[index] = {...message,id:started.id,details:{...(started.details as Record<string,unknown>),...details}}
          continue
        }
        callRows.set(details.callId,messages.length)
      }
      const previous = messages.at(-1)
      const prior = previous?.details as { stage?:string; tool?:string; callId?:string } | undefined
      if (!details?.callId && details?.stage==='COMPLETE' && previous?.role==='TOOL' && !prior?.callId
          && prior?.stage==='RUNNING' && prior.tool===details.tool) {
        messages[messages.length-1] = {...message, id:previous.id, details:{...prior,...details}}
        continue
      }
    }
    messages.push(message)
  }
  return messages
})
const reading=ref<ChatMessage>()
const voice=useReadingVoice(computed(()=>[{pos:0,text:reading.value?.text ?? ''}]),()=>{},'en')
function readReply(message:ChatMessage){
  const stop=reading.value?.id===message.id && voice.speaking.value!==undefined
  voice.stop()
  reading.value=message
  if(!stop)voice.read(0)
}
const turns=computed(()=>{
  const groups:{user?:ChatMessage;steps:ChatMessage[];answer?:ChatMessage;elapsed?:string}[]=[]
  for(const message of displayed.value){
    const newTurn=message.role==='USER' && (message.details as {phase?:string})?.phase!=='DECISION'
    if(newTurn || !groups.length)groups.push({steps:[]})
    const group=groups[groups.length-1]
    if(newTurn)group.user=message
    else group.steps.push(message)
  }
  for(const [index,group] of groups.entries()){
    const last=group.steps.at(-1)
    if(!props.chatId || !last || last.role!=='ASSISTANT' || (last.details as {phase?:string})?.phase==='PLAN'
      || index===groups.length-1 && (props.working || props.pending))continue
    group.answer=group.steps.pop()
    if(group.user){
      const seconds=Math.max(0,Math.round((Date.parse(last.createdAt)-Date.parse(group.user.createdAt))/1000))
      if(Number.isFinite(seconds))group.elapsed=seconds<1?'不足 1 秒':seconds<60?seconds+' 秒':Math.floor(seconds/60)+' 分 '+seconds%60+' 秒'
    }
  }
  return groups
})
</script>

<template>
  <div class="agent-thread-items" :aria-label="label ?? '对话消息'">
    <template v-for="group in turns" :key="group.user?.id || group.steps[0]?.id || group.answer?.id">
      <AgentMessage v-if="group.user" :message="group.user" :chat-id="chatId" />
      <details v-if="group.answer && group.steps.length" class="turn-history">
        <summary>用时 {{ group.elapsed }}</summary>
        <AgentMessage v-for="step in group.steps" :key="step.id" :message="step" :chat-id="chatId" />
      </details>
      <template v-else>
        <AgentMessage v-for="step in group.steps" :key="step.id" :message="step" :chat-id="chatId" :working="activity===step.id" />
        <small v-if="group.answer && group.elapsed" class="turn-time">用时 {{ group.elapsed }}</small>
      </template>
      <AgentMessage v-if="group.answer" :id="'reply-'+group.answer.id" :message="group.answer" :chat-id="chatId" />
      <AgentReplyActions v-if="chatId && group.answer" :chat-id="chatId" :message="group.answer" :speaking="voice.speaking.value!==undefined && reading?.id===group.answer.id" @read="readReply(group.answer)" @branch="emit('branch',$event)" />
    </template>
    <article v-if="partial" class="agent-reply agent-partial" aria-label="正在生成回复">
      <AgentMarkdown :text="partial" />
    </article>
  </div>
</template>

<style scoped>
.agent-thread-items { display:grid; min-width:0; line-height:1.67; }
.agent-thread-items > * + * { margin-block-start:16px; }
.agent-thread-items > .agent-event + .agent-event { margin-block-start:2px; }
.agent-partial { min-width:0; overflow-wrap:anywhere; }
.agent-partial::after { content:""; display:inline-block; width:6px; height:6px; margin-inline-start:2px; border-radius:50%; background:var(--accent-fill); animation:agent-caret 1.25s ease-in-out infinite; }
@keyframes agent-caret { 50% { opacity:.27; } }
@media (prefers-reduced-motion:reduce) { .agent-partial::after { animation:none; } }
.turn-history summary,.turn-time { color:var(--muted); font-size:.84rem; }
.turn-history summary { cursor:pointer; }
.turn-history > article { margin-top:8px; }
.agent-thread-items > .reply-actions { margin-block-start:4px; }
</style>
