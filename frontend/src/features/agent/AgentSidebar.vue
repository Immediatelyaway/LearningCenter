<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import ActionMenu from '../../components/ActionMenu.vue'
import { favoriteDocument } from './favoriteDocument'
import { chatPage } from './agentChat'
import { BookMarked, Captions,Pencil,Trash2,ChevronDown, ChevronRight, Ellipsis, Folder, FolderPlus, Search, SquarePen, Star } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useNotices } from '../../stores/notices'
import { useAgentChats, type AgentChat, type AgentGroup } from './agentChat'
import AgentChatLink from './AgentChatLink.vue'
import AgentChatSearch from './AgentChatSearch.vue'

const emit = defineEmits<{ navigate: [] }>()
const router = useRouter()
const store = useAgentChats()
const notices = useNotices()
const searchOpen = ref(false)
const favoritesOnly = ref(false)
const collapsed = ref<Set<string>>(new Set())
const error = ref(false)
const groupOpen = ref(false)
const removing = ref(false)
const editing = ref<AgentGroup>()
const name = ref('')
const busy = ref(false)
const dragged = ref<string>()
const dropGroup = ref<string>()

const target=ref<AgentChat>()
const chatDialog=ref(false)
const deleting=ref(false)
const title=ref('')
function chatAction(chat:AgentChat,kind:'open'|'edit'|'favorite'|'delete') {
  if(kind==='favorite') return favorite(chat)
  searchOpen.value=false
  if(kind==='open') {
    void router.push(chatPage(chat.id))
    emit('navigate')
    return
  }
  if(chat.busy || busy.value) return
  target.value=chat
  title.value=chat.title
  deleting.value=kind==='delete'
  chatDialog.value=true
}
async function confirmChat() {
  const chat=target.value
  if(!chat || busy.value || (!deleting.value && !title.value.trim())) return
  busy.value=true
  try {
    if(deleting.value) {
      await store.removeChat(chat.id)
      if(router.currentRoute.value.params.chatId===chat.id) await router.replace('/agent')
      notices.show('聊天已永久删除')
    } else await store.update(chat.id,{title:title.value.trim()})
    chatDialog.value=false
  } catch(error) { notices.failed(error) }
  finally { busy.value=false }
}

const filtered = computed(() => store.chats.filter(chat => !favoritesOnly.value || chat.favorited))
const grouped = computed(() => store.groups.map(group => ({
  ...group,
  chats: filtered.value.filter(chat => chat.groupId===group.id),
})).filter(group => group.chats.length || !favoritesOnly.value))
const ungrouped = computed(() => filtered.value.filter(chat => !chat.groupId))

async function load() {
  error.value = false
  try { await store.loadIndex() } catch (failure) { error.value=true; notices.failed(failure) }
}
function newChat(groupId?: string) {
  void router.push({ path:'/agent', query:groupId ? {group:groupId} : {} })
  emit('navigate')
}
function toggle(id: string) {
  const next = new Set(collapsed.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  collapsed.value = next
}
function openGroup(group?: AgentGroup) {
  editing.value = group
  name.value = group?.name || ''
  removing.value = false
  groupOpen.value = true
}
async function saveGroup() {
  if (busy.value || !name.value.trim()) return
  busy.value = true
  try {
    await store.saveGroup(name.value.trim(),editing.value?.id)
    groupOpen.value = false
  } catch (failure) { notices.failed(failure) }
  finally { busy.value = false }
}
async function removeGroup() {
  if (!editing.value || busy.value) return
  busy.value = true
  try {
    await store.removeGroup(editing.value.id)
    groupOpen.value = false
  } catch (failure) { notices.failed(failure) }
  finally { busy.value = false }
}
function favorite(chat: AgentChat) {
  void store.update(chat.id,{favorited:!chat.favorited}).catch(notices.failed)
}
function drag(chat: AgentChat,event: DragEvent) {
  if (!event.dataTransfer) return
  event.dataTransfer.setData('application/x-lingua-chat',chat.id)
  event.dataTransfer.effectAllowed = 'move'
  dragged.value = chat.id
}
function hover(event: DragEvent,id: string) {
  if (!dragged.value || !event.dataTransfer?.types.includes('application/x-lingua-chat')) return
  event.preventDefault()
  event.dataTransfer.dropEffect = 'move'
  dropGroup.value = id
}
function dragEnd() {
  dragged.value = undefined
  dropGroup.value = undefined
}
function drop(event: DragEvent,id: string | null) {
  if (!dragged.value) return
  event.preventDefault()
  const chat = store.chats.find(item => item.id===dragged.value)
  dragEnd()
  if (chat && (chat.groupId || null)!==id) void store.update(chat.id,{groupId:id}).catch(notices.failed)
}
const favoritePath=ref('')
async function prepareFavorites(retry=false) {
  try {
    const doc=await favoriteDocument()
    favoritePath.value='/documents/'+doc.id
  } catch(error) { if(retry) notices.failed(error) }
}

onMounted(() => {
  void load()
  // Provision once on the first agent visit, including for pre-existing accounts.
  void prepareFavorites()
})
</script>

<template>
  <nav class="agent-sidebar" aria-label="聊天记录">
    <div class="agent-sidebar-actions">
      <UiButton variant="ghost" class="agent-new-chat" @click="newChat()"><SquarePen :size="15" /> 新聊天</UiButton>
      <UiButton variant="icon" aria-label="搜索聊天" title="搜索聊天" aria-haspopup="dialog" aria-keyshortcuts="Meta+K Control+K"
        @click="searchOpen=true"><Search :size="16" /></UiButton>
      <UiButton variant="icon" aria-label="只看收藏的聊天" title="只看收藏的聊天" :aria-pressed="favoritesOnly"
        @click="favoritesOnly=!favoritesOnly"><Star :size="15" :fill="favoritesOnly ? 'currentColor' : 'none'" /></UiButton>
      <UiButton variant="icon" aria-label="新建聊天文件夹" title="新建聊天文件夹" @click="openGroup()"><FolderPlus :size="16" /></UiButton>
    </div>
    <RouterLink v-if="favoritePath" class="side-link" :to="favoritePath" target="_blank" rel="noopener"><BookMarked :size="16"/>收藏文档</RouterLink>
    <button v-else class="side-link" @click="prepareFavorites(true)"><BookMarked :size="16"/>加载收藏文档</button>
    <RouterLink class="side-link" active-class="active" to="/agent/lessons" @click="emit('navigate')"><Captions :size="16"/>字幕讲解</RouterLink>
    <p v-if="store.loading && !store.chats.length" class="agent-sidebar-empty" role="status">正在读取聊天…</p>
    <div v-else-if="error" class="agent-sidebar-empty"><p>无法读取聊天。</p><button class="bare-link" @click="load">重试</button></div>
    <p v-else-if="!grouped.length && !ungrouped.length" class="agent-sidebar-empty">
      {{ favoritesOnly ? '暂无收藏的聊天' : '暂无聊天记录' }}
    </p>
    <section v-for="group in grouped" :key="group.id" class="agent-chat-group" :class="{ 'agent-group-drop':dropGroup===group.id }"
      :aria-label="group.name" @dragover="hover($event,group.id)" @drop="drop($event,group.id)">
      <ActionMenu :label="group.name" :actions="[
        {label:'在此新建聊天',icon:SquarePen,run:()=>newChat(group.id)},
        {label:'管理文件夹',icon:Pencil,run:()=>openGroup(group)},
        {label:'删除文件夹',icon:Trash2,danger:true,run:()=>{ openGroup(group); removing=true }},
      ]">
      <div class="agent-group-heading">
        <button type="button" class="agent-group-toggle" :aria-expanded="!collapsed.has(group.id)" :title="group.name" @click="toggle(group.id)">
          <component :is="collapsed.has(group.id) ? ChevronRight : ChevronDown" :size="13" aria-hidden="true" />
          <Folder :size="15" aria-hidden="true" /><span>{{ group.name }}</span>
        </button>
        <button type="button" class="agent-group-options" :aria-label="'管理文件夹 '+group.name" @click="openGroup(group)"><Ellipsis :size="16" /></button>
      </div>
      </ActionMenu>
      <div v-if="!collapsed.has(group.id)" class="agent-group-items">
        <AgentChatLink @action="chatAction" v-for="chat in group.chats" :key="chat.id" :chat="chat"
          @navigate="emit('navigate')" @favorite="favorite" @drag="drag" @drag-end="dragEnd" />
        <button v-if="!group.chats.length && !favoritesOnly" type="button" class="agent-group-new" @click="newChat(group.id)">在此新建聊天</button>
      </div>
    </section>
    <section v-if="ungrouped.length || dragged" aria-label="最近聊天" class="agent-ungrouped"
      :class="{ 'agent-group-drop':dropGroup==='recent' }" @dragover="hover($event,'recent')" @drop="drop($event,null)">
      <h2>{{ favoritesOnly ? '已收藏' : '最近聊天' }}</h2>
      <AgentChatLink @action="chatAction" v-for="chat in ungrouped" :key="chat.id" :chat="chat"
        @navigate="emit('navigate')" @favorite="favorite" @drag="drag" @drag-end="dragEnd" />
    </section>
  </nav>

  <AgentChatSearch @action="chatAction" v-model="searchOpen" @navigate="emit('navigate')" />

  <UiDialog v-model="chatDialog" :busy="busy" :title="deleting?'永久删除聊天？':'重命名聊天'">
    <form class="form-stack" @submit.prevent="confirmChat">
      <p v-if="deleting" style="overflow-wrap:anywhere">将永久删除「{{ target?.title }}」及全部消息，删除后无法恢复。</p>
      <label v-else>聊天名称<input v-model="title" maxlength="120" required /></label>
      <div class="dialog-footer">
        <UiButton type="button" :disabled="busy" @click="chatDialog=false">取消</UiButton>
        <UiButton type="submit" :variant="deleting?'danger':'primary'" :disabled="busy || (!deleting && !title.trim())">{{ deleting?'永久删除':'保存' }}</UiButton>
      </div>
    </form>
  </UiDialog>
  <UiDialog v-model="groupOpen" :busy="busy" :title="removing ? '删除聊天文件夹' : editing ? '管理聊天文件夹' : '新建聊天文件夹'">
    <template v-if="removing">
      <p>删除「{{ editing?.name }}」后，其中的聊天会移入最近聊天。</p>
      <div class="dialog-footer"><UiButton :disabled="busy" @click="removing=false">取消</UiButton><UiButton variant="danger" :disabled="busy" @click="removeGroup">删除文件夹</UiButton></div>
    </template>
    <form v-else class="form-stack" @submit.prevent="saveGroup">
      <label>文件夹名称<input v-model="name" required maxlength="80" /></label>
      <div class="dialog-footer">
        <UiButton v-if="editing" variant="danger" :disabled="busy" @click="removing=true">删除文件夹</UiButton>
        <UiButton v-if="editing" :disabled="busy" @click="newChat(editing.id); groupOpen=false">在此新建聊天</UiButton>
        <UiButton type="submit" variant="primary" :disabled="busy">{{ editing ? '保存' : '创建' }}</UiButton>
      </div>
    </form>
  </UiDialog>
</template>

<style scoped>
.agent-sidebar { display:grid; gap:13px; padding:0 1px 10px; }
.agent-sidebar-actions { display:flex; gap:3px; align-items:center; }
.agent-sidebar-actions .agent-new-chat { flex:1; justify-content:flex-start; min-height:32px; padding:4px; gap:4px; font-size:.88rem; white-space:nowrap; }
.agent-sidebar-actions .icon { flex:0 0 25px; width:25px; height:28px; border-radius:6px; }
.agent-sidebar-actions [aria-pressed="true"] { color:var(--text); background:var(--hover); }
.agent-sidebar-empty { padding:8px; color:var(--muted); font-size:.82rem; }
.agent-chat-group,.agent-ungrouped { min-width:0; border-radius:8px; }
.agent-group-drop { background:var(--accent-wash); outline:1px dashed var(--accent-fill); }
.agent-group-heading { display:flex; gap:3px; align-items:center; color:var(--muted); }
.agent-group-toggle { display:flex; gap:5px; align-items:center; flex:1; min-width:0; min-height:33px; text-align:start; padding-left:4px; }
.agent-group-toggle svg { flex:none; }
.agent-group-toggle span { white-space:nowrap; overflow:hidden; text-overflow:ellipsis; font-size:.88rem; font-weight:550; }
.agent-group-options { width:29px; height:29px; display:grid; place-items:center; border-radius:5px; }
.agent-group-options:hover,.agent-group-toggle:hover { color:var(--text); }
.agent-group-options:hover { background:var(--hover); }
.agent-group-items { padding-inline-start:17px; }
.agent-group-new { padding:6px 5px; color:var(--muted); font-size:.77rem; }
.agent-group-new:hover { color:var(--accent-ink); }
.agent-ungrouped h2 { color:var(--muted); font-size:.79rem; padding:1px 7px 6px; margin:0; font-weight:550; }
</style>
