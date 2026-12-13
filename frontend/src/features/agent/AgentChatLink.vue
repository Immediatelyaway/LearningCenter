<script setup lang="ts">
import ChatMenu from './ChatMenu.vue'
import { Star } from 'lucide-vue-next'
import { chatPage, type AgentChat } from './agentChat'

defineProps<{ chat: AgentChat }>()
const emit = defineEmits<{ action:[chat:AgentChat,kind:'open'|'edit'|'favorite'|'delete'];
  navigate: []
  favorite: [chat: AgentChat]
  drag: [chat: AgentChat,event: DragEvent]
  dragEnd: []
}>()
</script>

<template>
  <ChatMenu :chat="chat" @action="(item,kind)=>emit('action',item,kind)">
  <div class="agent-history-row">
    <RouterLink :to="chatPage(chat.id)" class="agent-history-link" exact-active-class="active" :title="chat.title"
      draggable="true" @click="emit('navigate')" @dragstart="emit('drag',chat,$event)" @dragend="emit('dragEnd')">
      <span>{{ chat.title }}</span>
      <span v-if="chat.busy" class="agent-history-status" aria-label="执行中" />
    </RouterLink>
    <button type="button" class="agent-history-star" :class="{ starred:chat.favorited }"
      :aria-label="chat.favorited ? '取消收藏 '+chat.title : '收藏 '+chat.title" :aria-pressed="chat.favorited"
      @click="emit('favorite',chat)">
      <Star :size="13" :fill="chat.favorited ? 'currentColor' : 'none'" />
    </button>
  </div>
  </ChatMenu>
</template>

<style scoped>
.agent-history-row { position:relative; display:flex; align-items:center; }
.agent-history-link { display:flex; min-width:0; flex:1; align-items:center; gap:7px; min-height:32px; padding:4px 29px 4px 7px; color:var(--text); border-radius:7px; }
.agent-history-link > span:first-of-type { min-width:0; text-overflow:ellipsis; overflow:hidden; white-space:nowrap; font-size:.9rem; }
.agent-history-link:hover { background:var(--hover); color:var(--text); }
.agent-history-link.active { color:var(--text); background:var(--hover); font-weight:610; }
.agent-history-star { display:grid; place-items:center; position:absolute; inset-inline-end:3px; width:25px; height:25px; color:var(--muted); opacity:0; border-radius:5px; }
.agent-history-star:is(:focus-visible,.starred),.agent-history-row:is(:hover,:focus-within) .agent-history-star { opacity:1; }
.agent-history-star:hover { background:var(--hover); }
.agent-history-star.starred { color:#a16b08; }
.agent-history-status { width:6px; height:6px; flex:none; border-radius:50%; background:var(--accent-fill); }
:global([data-theme="dark"]) .agent-history-star.starred { color:#f1ba52; }
@media (pointer:coarse) { .agent-history-star { opacity:1; } }
</style>
