<script setup lang="ts">
import { lite, embedded } from './edition'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter, RouterLink } from 'vue-router'
import { Activity, Bot, BookOpen, BookOpenCheck, CalendarDays, Captions, ChevronDown, ChevronRight, ClipboardCheck, Clock3, Film, FileText, FolderOpen, House, LogOut, PanelLeft, Settings2, Star, Trash2, Upload, UserRound, Monitor, Palette, Sparkles } from 'lucide-vue-next'
import DesktopTabs from './DesktopTabs.vue'
import DesktopNavigation from './DesktopNavigation.vue'
import { windowsDesktop } from './windowsDesktop'
import { desktopGuestAvailable } from './desktopGuest'
import { useSession } from '../stores/session'
import { useLibrary } from '../stores/library'
import { useTasks } from '../stores/tasks'
import { useNotices } from '../stores/notices'
import { useUploads } from '../stores/uploads'
import SidebarFolderLink from '../features/library/SidebarFolderLink.vue'
import AgentSidebar from '../features/agent/AgentSidebar.vue'
import SidebarLinks from '../components/SidebarLinks.vue'
import PlanSidebar from '../features/plans/PlanSidebar.vue'
import PracticeSidebar from '../features/practice/PracticeSidebar.vue'

const route = useRoute()
const router = useRouter()
const session = useSession()
const library = useLibrary()
const tasks = useTasks()
const uploads = useUploads()
const notices = useNotices()
const mobile = matchMedia('(max-width: 880px)')
const collapsed = ref(mobile.matches || session.preferences.layout.sideCollapsed === true)
const sidebarWidth = ref(Number(session.preferences.layout.sideWidth ?? 236))
const expandToggle = ref<HTMLButtonElement>()
const collapseToggle = ref<HTMLButtonElement>()
const resizing = ref(false)
const homeOpen = ref(true)
const expanded = ref(new Set<string>())
const avatarOpen = ref(false)
const canUpdate = ref(false)
if (windowsDesktop) void windowsDesktop.postMessage({action:'version'}).then(value => { canUpdate.value = value === true }).catch(notices.failed)
function checkVersion() {
  avatarOpen.value = false
  void windowsDesktop?.postMessage({action:'update'}).catch(notices.failed)
}
// Ignore an earlier save completing after another tap or a rotation.
let pendingSidebar: { sideCollapsed:boolean; sideWidth:number } | undefined
const pendingKey = 'lingua.sidebar.pending.' + session.user?.id
function restorePendingSidebar() {
  // A full navigation can cancel the PATCH before it reaches the server.
  try {
    const saved = JSON.parse(sessionStorage.getItem(pendingKey) || 'null')
    if (typeof saved?.sideCollapsed !== 'boolean' || !Number.isFinite(saved.sideWidth)) return
    persistSidebar({ sideCollapsed:saved.sideCollapsed, sideWidth:saved.sideWidth })
    updateSidebar()
  } catch { /* Private browsing can disable session storage. */ }
}
function updateSidebar() {
  const layout = pendingSidebar ?? session.preferences.layout
  collapsed.value = mobile.matches || layout.sideCollapsed === true
  sidebarWidth.value = Math.min(340, Math.max(172, Number(layout.sideWidth ?? 236)))
}
watch(() => session.preferences.layout, (next, previous) => {
  if (next.sideCollapsed !== previous.sideCollapsed || next.sideWidth !== previous.sideWidth) updateSidebar()
})
const settings = computed(() => route.path.startsWith('/settings'))
const agent = computed(() => route.path==='/agent' || route.path.startsWith('/agent/'))
const section = computed(() => {
  if (agent.value) return 'agent'
  if (settings.value) return 'settings'
  if (route.path==='/favorites') return 'favorites'
  if (route.path==='/practice') return 'practice'
  if (route.path==='/plans') return 'plans'
  if (route.path==='/tasks') return 'tasks'
  return 'library'
})
const homeSection = computed(() => section.value==='library' || section.value==='favorites')
const subtitleSearch = computed(() => route.matched.some(record => record.path==='/library/:folderId?') && route.query.search==='subtitle')
const mainView = ref<HTMLElement>()
watch(() => route.path, () => {
  avatarOpen.value = false
  navClick()
  mainView.value?.scrollTo(0,0)
}, { flush:'post' })
const sectionTitle = { agent:'智能体',settings:'设置',favorites:'映语',practice:'自我检测',plans:'学习计划',tasks:'任务中心',library:'映语' }
const practiceRound = computed(() => route.path==='/practice' && typeof route.query.round==='string' && /^\d+$/.test(route.query.round))
const focusedPage = computed(()=>practiceRound.value || !!route.params.documentId)
const taskLink = computed(() => ({ path: '/tasks', query: {
  folder: typeof route.params.folderId === 'string' ? route.params.folderId : undefined,
} }))
const ongoing = computed(() => tasks.active + uploads.running)
const libraryLinks = computed(() => [
  { label:'今日复习',icon:BookOpen,to:'/review',active:route.path==='/review' },
  { label:'最近学习',icon:Clock3,to:'/recent',active:route.path==='/recent' },
  { label:'收藏夹',icon:Star,to:section.value==='favorites' ? route.fullPath : '/favorites',active:section.value==='favorites' },
  { label:'搜索字幕',icon:Captions,to:subtitleSearch.value ? route.fullPath : {path:'/library',query:{search:'subtitle'}},active:subtitleSearch.value },
  { label:'公共词库',icon:BookOpenCheck,to:'/dictionary',active:route.path==='/dictionary' },
])
const taskCategories = [
  { label:'全部任务',icon:Activity,value:'' },{ label:'文件上传',icon:Upload,value:'UPLOAD' },
  { label:'媒体处理',icon:Film,value:'MEDIA_PROCESS' },{ label:'字幕识别',icon:Captions,value:'AI_RECOGNITION' },
  { label:'字幕导入',icon:Captions,value:'SUBTITLE_IMPORT' },{ label:'词库导入',icon:BookOpen,value:'VOCABULARY_IMPORT' },
  ...lite ? [] : [{ label:'文档识别',icon:FileText,value:'DOCUMENT_RECOGNITION' },{ label:'智能体对话',icon:Bot,value:'WORKSPACE_AGENT' }],
]
const taskLinks = computed(() => taskCategories.map(({label,icon,value})=>({
  label,icon,active:value===(route.query.category || ''),
  to:{path:'/tasks',query:{ folder:route.query.folder,category:value || undefined }},
})))
const settingsNav = [
  { icon: UserRound, name: '个人资料', href: '/settings/profile' },
  { icon: Palette, name: '外观', href: '/settings/appearance' },
  { icon: Monitor, name: '学习偏好', href: '/settings/general' },
  { icon: Sparkles, name: 'AI 供应商', href: '/settings/ai' },
]
const treeRows = computed(() => {
  const children = new Map<string | null, typeof library.tree.items>()
  for (const item of library.tree.items) {
    const group = children.get(item.parentId) ?? []
    group.push(item)
    children.set(item.parentId, group)
  }
  const rows: { item: typeof library.tree.items[number]; depth: number }[] = []
  function visit(parentId: string | null, depth: number) {
    for (const item of children.get(parentId) ?? []) {
      if (item.id === library.tree.rootId || depth > 35) continue
      rows.push({ item, depth })
      if (expanded.value.has(item.id)) visit(item.id, depth + 1)
    }
  }
  visit(library.tree.rootId, 0)
  return rows
})
function toggleFolder(id: string) {
  if (expanded.value.has(id)) expanded.value.delete(id)
  else expanded.value.add(id)
}
function persistSidebar(choice: { sideCollapsed:boolean; sideWidth:number }) {
  pendingSidebar = choice
  try { sessionStorage.setItem(pendingKey, JSON.stringify(choice)) } catch { /* storage unavailable */ }
  void session.save({layout:{ ...session.preferences.layout, ...choice }}).catch(notices.failed).finally(() => {
    if (choice !== pendingSidebar) return
    pendingSidebar = undefined
    try { sessionStorage.removeItem(pendingKey) } catch { /* storage unavailable */ }
  })
}
function rememberSidebar() {
  if (!mobile.matches) persistSidebar({ sideCollapsed:collapsed.value, sideWidth:sidebarWidth.value })
}
function toggleSidebar() {
  collapsed.value = !collapsed.value
  rememberSidebar()
  void nextTick(() => (collapsed.value ? expandToggle.value : collapseToggle.value)?.focus({ preventScroll:true }))
}
function resize(event: PointerEvent) {
  const start = event.clientX
  const width = sidebarWidth.value
  const target = event.currentTarget as HTMLElement
  resizing.value = true
  target.setPointerCapture(event.pointerId)
  const move = (next: PointerEvent) => { sidebarWidth.value = Math.round(Math.min(340, Math.max(172, width + next.clientX - start))) }
  const done = () => {
    target.removeEventListener('pointermove', move)
    target.removeEventListener('pointerup', done)
    target.removeEventListener('pointercancel', done)
    resizing.value = false
    rememberSidebar()
  }
  target.addEventListener('pointermove', move)
  target.addEventListener('pointerup', done, { once: true })
  target.addEventListener('pointercancel', done, { once: true })
}
function navClick() { if (mobile.matches) collapsed.value = true }
function dismissSidebar() {
  if (!collapsed.value) toggleSidebar()
}
async function logout() {
  try {
    await session.logout()
    if (desktopGuestAvailable) window.location.assign('/login')
    else await router.replace('/login')
  } catch (error) { notices.failed(error) }
}
onMounted(() => {
  restorePendingSidebar()
  void library.refresh().catch(notices.failed)
  mobile.addEventListener('change', updateSidebar)
  tasks.connect()
  uploads.restore(session.user!.id)
})
onUnmounted(() => { mobile.removeEventListener('change', updateSidebar); tasks.disconnect(); uploads.detach() })
</script>

<template>
  <div class="workspace" :class="{ immersive: focusedPage || !!route.params.videoId }" :style="{ '--sidebar-width': sidebarWidth + 'px' }">
    <button v-if="avatarOpen" class="account-dismiss" aria-label="关闭账户菜单" @click="avatarOpen=false" />
    <nav class="rail" aria-label="主导航">
      <RouterLink to="/library" class="rail-link rail-home" title="映语资料库" aria-label="映语资料库" :aria-current="homeSection ? 'location' : undefined"
        :class="{ selected:homeSection, 'folder-drop-target':library.dropTarget==='rail-root' }" @click="navClick"
        @dragover="library.hoverDrop($event,library.tree.rootId,'rail-root')" @dragleave="library.leaveDrop($event,'rail-root')"
        @drop="library.drop($event,library.tree.rootId)"><House :size="19" :stroke-width="1.75" /><span class="tab-label">资料库</span></RouterLink>
      <div class="rail-links rail-primary">
        <RouterLink to="/plans" class="rail-link" active-class="selected" title="学习计划" aria-label="学习计划" @click="navClick">
          <CalendarDays :size="19" :stroke-width="1.75" /><span class="tab-label">计划</span>
        </RouterLink>
        <RouterLink v-if="!lite" to="/practice" class="rail-link" active-class="selected" title="自我检测" aria-label="自我检测" @click="navClick">
          <ClipboardCheck :size="19" :stroke-width="1.75" /><span class="tab-label">自测</span>
        </RouterLink>
        <RouterLink v-if="!lite" to="/agent" class="rail-link" :class="{ selected:agent }" title="智能体" aria-label="智能体" @click="navClick">
          <Bot :size="19" :stroke-width="1.75" /><span class="tab-label">智能体</span>
        </RouterLink>
        <DesktopNavigation v-if="embedded && (collapsed || focusedPage || sidebarWidth < 218)" />
      </div>
      <div class="rail-links bottom">
        <RouterLink :to="taskLink" class="rail-link" active-class="selected" title="任务中心" aria-label="任务中心"
          :aria-description="ongoing ? ongoing + ' 个进行中的任务' : undefined" @click="navClick">
          <Activity :size="19" :stroke-width="1.75" />
          <span v-if="ongoing" class="rail-count" aria-hidden="true">{{ ongoing > 99 ? '99+' : ongoing }}</span>
        </RouterLink>
        <RouterLink to="/settings/profile" class="rail-link" :class="{ selected: settings }" title="设置" aria-label="设置" @click="navClick"><Settings2 :size="19" :stroke-width="1.75" /></RouterLink>
        <button class="phone-more" aria-label="更多" :class="{ selected: settings || section==='tasks' }" :aria-expanded="avatarOpen" @click="avatarOpen=!avatarOpen" @keydown.esc="avatarOpen=false">
          <Settings2 :size="19"/><span>更多</span>
          <span v-if="ongoing" class="rail-count">{{ ongoing }}</span>
        </button>
        <button class="avatar" :title="session.user?.nickname || session.user?.username" aria-label="账户菜单" :aria-expanded="avatarOpen" @click="avatarOpen = !avatarOpen" @keydown.esc="avatarOpen=false">
          <img v-if="session.user?.avatarUrl" :src="session.user.avatarUrl" alt="" /><span v-else>{{ (session.user?.nickname || session.user?.username)?.slice(0, 1).toUpperCase() }}</span>
        </button>
      </div>
      <div v-if="avatarOpen" class="avatar-pop">
        <div v-if="embedded" class="phone-entry" @click="avatarOpen=false"><DesktopNavigation /></div>
        <RouterLink class="phone-entry" :to="taskLink" @click="avatarOpen=false"><Activity :size="16"/>任务中心{{ ongoing ? ' · '+ongoing : '' }}</RouterLink>
        <RouterLink class="phone-entry" to="/settings/profile" @click="avatarOpen=false"><Settings2 :size="16"/>设置</RouterLink>
        <strong>{{ session.user?.nickname || session.user?.username }}</strong>
        <small v-if="!embedded">{{ session.user?.email }}</small>
        <RouterLink to="/settings/profile" @click="avatarOpen=false"><UserRound :size="15" /> 个人资料</RouterLink>
        <button v-if="canUpdate" @click="checkVersion"><Monitor :size="15"/>检查更新</button>
        <a v-if="!embedded && !desktopGuestAvailable" href="/downloads/"><Monitor :size="15"/> 下载桌面版</a>
        <button v-if="!embedded" @click="logout"><LogOut :size="15" /> {{ desktopGuestAvailable ? '切换登录方式' : '退出登录' }}</button>
      </div>
    </nav>

    <aside v-show="!focusedPage" id="resource-sidebar" class="resource-sidebar" :class="{ 'sidebar-collapsed':collapsed, 'sidebar-resizing':resizing }"
      aria-label="资源导航" :aria-hidden="collapsed || undefined" :inert="collapsed || undefined" @keydown.esc="dismissSidebar">
      <div class="workspace-brand">
        <strong>{{ sectionTitle[section] }}</strong>
        <DesktopNavigation v-if="embedded && !collapsed && !focusedPage && sidebarWidth >= 218" />
        <button v-if="!collapsed" ref="collapseToggle" class="rail-link" type="button" title="收起侧栏"
          aria-label="收起侧栏" :aria-expanded="true" aria-controls="resource-sidebar" @click="toggleSidebar">
          <PanelLeft :size="19" :stroke-width="1.75" />
        </button>
      </div>
      <div class="sidebar-content">
        <AgentSidebar v-if="agent" @navigate="navClick" />
        <template v-else-if="settings">
          <div class="side-links">
            <RouterLink v-for="item in settingsNav" :key="item.href" :to="item.href" class="side-link" active-class="active" @click="navClick"><component :is="item.icon" :size="16" />{{ item.name }}</RouterLink>
          </div>
        </template>
        <PlanSidebar v-else-if="section==='plans'" @navigate="navClick" />
        <PracticeSidebar v-else-if="section==='practice' && !practiceRound" @navigate="navClick" />
        <SidebarLinks v-else-if="section==='tasks'" label="任务中心菜单" :items="taskLinks" @navigate="navClick" />
        <template v-else-if="homeSection">
          <SidebarLinks label="资料库菜单" :items="libraryLinks" @navigate="navClick" />
          <section class="sidebar-quick-access" aria-label="快捷访问" :class="{ 'folder-drop-target':library.dropTarget==='quick-access' }"
            @dragover="library.hoverQuickAccess" @dragleave="library.leaveDrop($event,'quick-access')" @drop="library.dropQuickAccess">
            <div class="sidebar-label">快捷访问</div>
            <div v-if="library.quickAccessFolders.length" class="side-tree">
              <div v-for="folder in library.quickAccessFolders" :key="folder.id" class="side-tree-item sidebar-shortcut"
                :class="{ active:route.params.folderId===folder.id && !subtitleSearch }">
                <SidebarFolderLink :item="folder" shortcut @navigate="navClick" />
              </div>
            </div>
            <p v-else class="sidebar-quick-hint">拖入文件夹以固定</p>
          </section>
          <div class="sidebar-label">资料库</div>
          <div class="side-tree">
            <div class="side-tree-item" :class="{ active: route.path === '/library' && !route.params.folderId && route.query.search!=='subtitle', 'folder-drop-target': library.dropTarget==='sidebar-root' }" @dragover="library.hoverDrop($event,library.tree.rootId,'sidebar-root')" @dragleave="library.leaveDrop($event,'sidebar-root')" @drop="library.drop($event,library.tree.rootId)">
              <button :aria-label="homeOpen ? '折叠我的资料库' : '展开我的资料库'" :aria-expanded="homeOpen" @click="homeOpen=!homeOpen"><component :is="homeOpen ? ChevronDown : ChevronRight" :size="13" /></button>
              <RouterLink to="/library" @click="navClick"><FolderOpen :size="17" /> 我的资料库</RouterLink>
            </div>
            <template v-if="homeOpen">
              <div v-for="row in treeRows" :key="row.item.id" class="side-tree-item" :class="{ active: route.params.folderId === row.item.id && !subtitleSearch, 'folder-drop-target': library.dropTarget==='sidebar:'+row.item.id }" @dragover="library.hoverDrop($event,row.item.id,'sidebar:'+row.item.id)" @dragleave="library.leaveDrop($event,'sidebar:'+row.item.id)" @drop="library.drop($event,row.item.id)" :style="{ '--tree-indent': (row.depth + 1) * 12 + 'px' }">
                <button v-if="row.item.hasChildren" :aria-label="'展开或折叠 ' + row.item.name" :aria-expanded="expanded.has(row.item.id)" @click="toggleFolder(row.item.id)"><component :is="expanded.has(row.item.id) ? ChevronDown : ChevronRight" :size="13" /></button><span v-else class="tree-spacer" />
                <SidebarFolderLink :item="row.item" @navigate="navClick" />
              </div>
            </template>
          </div>
        </template>
      </div>
      <div v-if="homeSection" class="side-links side-bottom">
        <RouterLink to="/trash" class="side-link" active-class="active" @click="navClick"><Trash2 :size="16" /> 回收站</RouterLink>
      </div>
      <div class="sidebar-resizer" role="separator" aria-orientation="vertical" aria-label="侧栏宽度" tabindex="0" @pointerdown="resize"
        @keydown.left.prevent="sidebarWidth=Math.max(172,sidebarWidth-8); rememberSidebar()" @keydown.right.prevent="sidebarWidth=Math.min(340,sidebarWidth+8); rememberSidebar()" />
    </aside>
    <button v-if="!collapsed && !focusedPage" class="mobile-sidebar-backdrop" aria-label="关闭资源导航" @click="dismissSidebar" />

    <div class="workspace-main" :class="{ 'workspace-main-agent':agent, 'workspace-main-collapsed':collapsed && !focusedPage }">
      <DesktopTabs v-if="windowsDesktop" />
      <button v-if="collapsed && !focusedPage" ref="expandToggle" class="rail-link sidebar-expand" type="button" title="展开侧栏"
        aria-label="展开侧栏" :aria-expanded="false" aria-controls="resource-sidebar" @click="toggleSidebar">
        <PanelLeft :size="19" :stroke-width="1.75" />
      </button>
      <main ref="mainView" class="main-view"><slot /></main>
    </div>
  </div>
</template>

<style scoped>
.workspace-main { position:relative; }
.workspace-brand:has(.desktop-nav) { gap:3px; padding-right:0 }
.workspace-brand:has(.desktop-nav) .rail-link { width:30px; height:30px; margin-left:2px }
.workspace-brand:has(.desktop-nav) strong { white-space:nowrap; overflow:hidden; text-overflow:ellipsis }
.sidebar-expand { margin:10px 0 0 12px; }
.workspace-main-agent .sidebar-expand { position:absolute; inset:16px auto auto 12px; z-index:2; margin:0; }
.workspace-main-agent.workspace-main-collapsed { --agent-heading-start:60px; }
.workspace-main:has(.desktop-tabs) .sidebar-expand { position:absolute; left:5px; top:2px; margin:0; width:30px; height:30px; z-index:3 }
.workspace-main-collapsed :deep(.desktop-tabs) { padding-left:40px }
.workspace-main-agent:has(.desktop-tabs) { --agent-heading-start:clamp(16px, 2vw, 30px) }
</style>
