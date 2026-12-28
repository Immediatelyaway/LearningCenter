<script setup lang="ts">
import ChatMenu from './ChatMenu.vue'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { isTabEvent } from '../../app/windowsDesktop'
import { useRouter } from 'vue-router'
import { DialogClose, DialogContent, DialogDescription, DialogOverlay, DialogPortal, DialogRoot, DialogTitle } from 'reka-ui'
import { MessageSquare, Search, Star, X } from 'lucide-vue-next'
import { api, query } from '../../api/http'
import { chatPage, useAgentChats, type AgentChat } from './agentChat'

const open = defineModel<boolean>({ required:true })
const emit = defineEmits<{ action:[chat:AgentChat,kind:'open'|'edit'|'favorite'|'delete']; navigate: [] }>()
const router = useRouter()
const store = useAgentChats()
const search = ref('')
const remote = ref<AgentChat[]>([])
const loading = ref(false)
const error = ref(false)
const retry = ref(0)
const input = ref<HTMLInputElement>()
const results = ref<HTMLElement>()
let opener: HTMLElement | undefined

const term = computed(() => search.value.trim().toLocaleLowerCase())
const groupNames = computed(() => new Map(store.groups.map(group => [group.id,group.name])))
const groupName = (chat: AgentChat) => groupNames.value.get(chat.groupId || '')
const matches = computed(() => {
  if (!term.value) return store.chats.slice(0,12)
  const byId = new Map(remote.value.map(chat => [chat.id,chat]))
  for (const chat of store.chats) {
    if (byId.has(chat.id) || chat.title.toLocaleLowerCase().includes(term.value)
      || groupName(chat)?.toLocaleLowerCase().includes(term.value)) byId.set(chat.id,chat)
  }
  return [...byId.values()].sort((first, second) => second.updatedAt.localeCompare(first.updatedAt))
})

watch(open, value => {
  if (!value) return
  search.value = ''
  opener = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
}, { flush:'sync' })

watch([open,term,retry], ([visible,value],_old,onCleanup) => {
  remote.value = []
  error.value = false
  loading.value = visible && !!value
  if (!visible || !value) return
  const controller = new AbortController()
  const timer = window.setTimeout(async () => {
    try {
      const found = await api<AgentChat[]>('/agent/chats' + query({q:value}), {signal:controller.signal})
      if (!controller.signal.aborted) remote.value = found
    } catch {
      if (!controller.signal.aborted) error.value = true
    } finally {
      if (!controller.signal.aborted) loading.value = false
    }
  }, 180)
  onCleanup(() => {
    window.clearTimeout(timer)
    controller.abort()
  })
})

function shortcut(event: KeyboardEvent) {
  if (event.defaultPrevented || event.repeat || event.isComposing || event.altKey || event.shiftKey
    || !(event.metaKey || event.ctrlKey) || event.key.toLowerCase()!=='k' || open.value
    || document.querySelector('[role="dialog"]')) return
  event.preventDefault()
  open.value = true
}
onMounted(() => document.addEventListener('keydown',shortcut))
onUnmounted(() => document.removeEventListener('keydown',shortcut))

// Rendering the first results can focus the dialog before the autofocus event runs.
watch(input, field => {
  if (!field) return
  void nextTick(() => {
    if (open.value && field === input.value) field.focus({ preventScroll:true })
  })
}, { flush:'post' })
function restoreFocus(event: Event) {
  if (!opener?.isConnected || opener.closest('[inert]')) return
  event.preventDefault()
  opener.focus({ preventScroll:true })
}
function choose(chat: AgentChat, event?: MouseEvent) {
  if (event && (event.defaultPrevented || event.button!==0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey)) return
  event?.preventDefault()
  open.value = false
  void router.push(chatPage(chat.id))
  emit('navigate')
}
function searchKeys(event: KeyboardEvent) {
  if (event.isComposing || !matches.value.length) return
  if (event.key==='ArrowDown' || event.key==='ArrowUp') {
    event.preventDefault()
    const links = results.value?.querySelectorAll<HTMLAnchorElement>('a')
    links?.[event.key==='ArrowDown' ? 0 : links.length-1]?.focus()
  } else if (event.key==='Enter') {
    event.preventDefault()
    choose(matches.value[0])
  }
}
function moveResult(event: KeyboardEvent) {
  if (event.key!=='ArrowDown' && event.key!=='ArrowUp') return
  const links = Array.from(results.value?.querySelectorAll<HTMLAnchorElement>('a') || [])
  const current = links.findIndex(link => link===document.activeElement)
  if (current<0) return
  event.preventDefault()
  const next = current + (event.key==='ArrowDown' ? 1 : -1)
  if (next<0 || next>=links.length) input.value?.focus()
  else links[next]?.focus()
}
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogPortal v-if="open">
      <div class="dialog-layer">
        <DialogOverlay class="dialog-backdrop" />
        <DialogContent class="dialog-card agent-search-card" @interact-outside="isTabEvent($event) && $event.preventDefault()"
          @open-auto-focus.prevent @close-auto-focus="restoreFocus">
          <DialogTitle class="sr-only">搜索聊天</DialogTitle>
          <DialogDescription class="sr-only">查找聊天标题和对话内容</DialogDescription>
          <div class="agent-search-input">
            <Search :size="19" aria-hidden="true" />
            <input ref="input" v-model="search" type="search" aria-label="搜索聊天" maxlength="200"
              placeholder="搜索聊天…" autocomplete="off" @keydown="searchKeys" />
            <DialogClose class="icon-button" title="关闭" aria-label="关闭"><X :size="18" /></DialogClose>
          </div>
          <div class="agent-search-body">
            <h2 v-if="matches.length">{{ term ? '搜索结果' : '最近聊天' }}</h2>
            <ul v-if="matches.length" ref="results" aria-label="聊天搜索结果" @keydown="moveResult">
              <li v-for="chat in matches" :key="chat.id">
                <RouterLink :to="chatPage(chat.id)" custom v-slot="{href}">
                  <ChatMenu :chat="chat" @action="(item,kind)=>emit('action',item,kind)">
                  <a :href="href" @click="choose(chat,$event)">
                    <MessageSquare :size="16" aria-hidden="true" />
                    <span class="agent-search-title">{{ chat.title }}</span>
                    <span v-if="groupName(chat)" class="agent-search-folder">{{ groupName(chat) }}</span>
                    <Star v-if="chat.favorited" :size="13" fill="currentColor" class="agent-search-star" aria-label="已收藏" />
                  </a>
                  </ChatMenu>
                </RouterLink>
              </li>
            </ul>
            <div v-if="error" class="agent-search-empty" role="alert">搜索暂不可用 <button type="button" class="bare-link" @click="retry++">重试</button></div>
            <p v-else-if="loading" class="agent-search-empty" role="status">正在搜索对话…</p>
            <p v-else-if="!matches.length" class="agent-search-empty" role="status">{{ term ? '没有找到相关聊天' : '暂无聊天记录' }}</p>
          </div>
        </DialogContent>
      </div>
    </DialogPortal>
  </DialogRoot>
</template>

<style scoped>
.agent-search-card { top:calc(var(--app-top) + var(--safe-top) + clamp(12px,var(--app-height) * .14,132px)); transform:translateX(-50%); width:min(720px,calc(100% - 28px)); max-height:min(calc(var(--dialog-height) * .8),570px); border-radius:13px; }
.agent-search-input { display:flex; align-items:center; gap:12px; padding:9px 12px 9px 17px; color:var(--muted); border-bottom:1px solid var(--border); }
.agent-search-input input { flex:1; min-width:0; min-height:36px; padding:0; border:0; background:transparent; font-size:1.12rem; }
.agent-search-input input:focus { outline:none; }
.agent-search-input :is(svg,.icon-button) { flex:none; }
.agent-search-body { height:min(calc(var(--app-height) * .5),415px); min-height:0; overflow:auto; scrollbar-gutter:stable; overscroll-behavior:contain; padding:10px 8px; }
.agent-search-body > h2 { padding:2px 10px 6px; color:var(--muted); font-size:.79rem; font-weight:540; }
.agent-search-body ul { display:grid; gap:1px; }
.agent-search-body a { display:flex; align-items:center; gap:9px; min-height:40px; padding:7px 10px; color:var(--text); border-radius:7px; }
.agent-search-body a:hover,.agent-search-body a:focus-visible { background:var(--hover); }
.agent-search-body a:focus-visible { outline-offset:-2px; }
.agent-search-body a svg { flex:none; color:var(--muted); }
.agent-search-body a .agent-search-star { color:#b17d27; }
.agent-search-title,.agent-search-folder { min-width:0; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.agent-search-title { flex:1; }
.agent-search-folder { max-width:30%; color:var(--muted); font-size:.78rem; }
.agent-search-empty { padding:9px 10px; color:var(--muted); font-size:.88rem; }
</style>
