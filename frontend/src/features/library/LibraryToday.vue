<script setup lang="ts">
import { computed, defineAsyncComponent, onUnmounted, ref } from 'vue'
import { ChevronRight, CirclePlay, Layers, SlidersHorizontal, X } from 'lucide-vue-next'
import { useDaily } from '../review/useDaily'
import { dailyGoal, localTime } from '../review/review'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import { embedded } from '../../app/edition'
import { api } from '../../api/http'
import { timestamp } from '../../app/format'
import { useForeground } from '../../app/useForeground'
import type { Page, StudyProgress } from '../../types/model'

const QuickSetupDialog = defineAsyncComponent(()=>import('../settings/QuickSetupDialog.vue'))
const session = useSession()
const notices = useNotices()
const { overview, error } = useDaily(false)
const goal = computed(()=>dailyGoal(session.preferences.preferences.reviewGoal))
const setup = ref(false)
const showSetup = computed(()=>!embedded && session.preferencesReady && session.preferences.preferences.quickSetupPending===true)
const recent = ref<StudyProgress>()
const resume = computed(()=>recent.value && !recent.value.completed ? recent.value : undefined)
const due = computed(()=>overview.value?.due ?? 0)
const subtitle = computed(()=>{
  const data=overview.value
  if (error.value) return '进度更新失败，点击查看'
  if (!data) return '正在读取复习进度…'
  if (!data.active && !data.paused) return '从收藏开始'
  if (due.value) return '已复习 '+data.distinctCards+' / '+goal.value+' 张'
  if (data.nextDueAt) return '下次 '+localTime(data.nextDueAt)
  return '已暂停 '+data.paused+' 张'
})

let request:AbortController|undefined
async function loadRecent() {
  request?.abort()
  const current=request=new AbortController()
  try {
    const response=await api<Page<StudyProgress>>('/study/recent?page=1&size=1&inProgress=true',{signal:current.signal})
    if (!current.signal.aborted) recent.value=response.items[0]
  } catch { /* Continue to show library and review shortcuts without a preview. */ }
}
useForeground(loadRecent)
void loadRecent()
onUnmounted(()=>request?.abort())
function dismiss() {
  void session.save({preferences:{quickSetupPending:false}}).catch(notices.failed)
}
</script>

<template>
  <div class="library-today">
    <div v-if="showSetup" class="setup">
      <button class="ui-button ghost" @click="setup=true"><SlidersHorizontal :size="15" /> 快速设置</button>
      <button class="icon-button" aria-label="跳过快速设置" title="跳过快速设置" @click="dismiss"><X :size="15" /></button>
      <QuickSetupDialog v-if="setup" @close="setup=false" />
    </div>
    <RouterLink v-if="resume" class="shortcut resume" :to="{path:'/study/'+resume.videoId,query:{back:'/library'}}" :title="resume.title">
      <CirclePlay :size="19" />
      <span><b>继续学习<template v-if="session.preferences.preferences.resumePlayback!==false"> · {{ timestamp(resume.positionMs) }}</template></b><small>{{ resume.title }}</small></span>
    </RouterLink>
    <RouterLink class="shortcut daily" to="/review">
      <Layers :size="18" />
      <span><b>今日复习<span v-if="due"> · {{ due }} 张到期</span></b><small>{{ subtitle }}</small></span>
      <ChevronRight :size="15" />
    </RouterLink>
  </div>
</template>

<style scoped>
.library-today,.setup,.shortcut { display:flex; gap:8px; align-items:center; min-width:0 }
.library-today { flex-wrap:wrap; justify-content:flex-end; max-width:100% }
.setup { gap:0 }
.setup .ui-button { padding-inline:6px; color:var(--muted); font-size:.86rem }
.shortcut { gap:12px; padding:9px 14px; border-radius:12px; background:var(--soft); color:var(--text); text-decoration:none }
.shortcut:hover { background:var(--accent-wash) }
.shortcut svg { flex:none; color:var(--accent-ink) }
.shortcut>span { min-width:0; line-height:1.5; text-align:left }
.shortcut b,.shortcut small { display:block; overflow:hidden; text-overflow:ellipsis; white-space:nowrap }
.shortcut b { font-size:.88rem }
.shortcut small { font-size:.78rem; color:var(--muted) }
.resume { max-width:clamp(160px,22vw,320px) }
@media (max-width:880px) {
  .library-today { width:100%; justify-content:flex-start }
  .shortcut { flex:1 1 105px; max-width:100%; gap:8px; padding-inline:11px }
  .shortcut>span { flex:1 }
}
@media(max-width:420px){ .shortcut svg:last-child { display:none } .shortcut { gap:6px; padding-inline:9px } }
@media(max-height:500px) { .shortcut small { display:none } }
@media(prefers-reduced-motion:no-preference){ .shortcut { transition:background-color 140ms ease } }
</style>
