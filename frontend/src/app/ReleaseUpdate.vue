<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { RefreshCw, X } from 'lucide-vue-next'
import { useUploads } from '../stores/uploads'

const props = defineProps<{ importing: boolean }>()
const route = useRoute()
const uploads = useUploads()
const current = document.querySelector<HTMLMetaElement>('meta[name="workspace-release"]')?.content
const available = ref(false)
let dismissed = false
function dismiss() { dismissed = true; available.value = false }
let checking = false
let timer: number
let interacted = Date.now()
function activity() { interacted = Date.now() }
function busy() {
  return props.importing || uploads.items.some(item => ['uploading','waiting','paused'].includes(item.status))
}
function refresh() { if (!busy()) window.location.reload() }
async function check() {
  if (!current || checking || document.hidden || dismissed) return
  checking = true
  try {
    const response = await fetch('/release.json', { cache:'no-store', signal:AbortSignal.timeout(10000) })
    if (!response.ok) return
    const { release } = await response.json()
    if (typeof release !== 'string' || !release || release === current || document.hidden) return
    // Only an idle library without edits can be reloaded without interrupting a task.
    const idle = route.fullPath === '/library' && Date.now()-interacted > 60000 &&
      !busy() && !document.querySelector('[role="dialog"], .choosing-items, .context-menu, :focus:is(input,textarea,[contenteditable])') &&
      !document.querySelector<HTMLInputElement>('.library-toolbar input')?.value
    if (idle) refresh()
    else available.value = true
  } catch { /* The Mac may be sleeping. Retry after reconnecting. */ }
  finally { checking = false }
}
const events = ['pageshow','online','focus','vite:preloadError']
const input = ['pointerdown','input','keydown','scroll']
onMounted(() => {
  if (!current) return
  events.forEach(event => window.addEventListener(event,check))
  input.forEach(event => window.addEventListener(event,activity,true))
  document.addEventListener('visibilitychange',check)
  timer = window.setInterval(check,120000)
})
onUnmounted(() => {
  events.forEach(event => window.removeEventListener(event,check))
  input.forEach(event => window.removeEventListener(event,activity,true))
  document.removeEventListener('visibilitychange',check)
  window.clearInterval(timer)
})
</script>

<template>
  <div v-if="available" class="release" role="status">
    <RefreshCw :size="16"/>
    <span>{{ busy() ? '新版已就绪，传输完成后可更新' : '新版已就绪，请先保存当前工作' }}</span>
    <button v-if="!busy()" type="button" @click="refresh">刷新</button>
    <button class="icon-button" aria-label="稍后更新" @click="dismiss"><X :size="16"/></button>
  </div>
</template>

<style scoped>
.release { position:fixed; top:calc(var(--safe-top) + 10px); left:50%; transform:translateX(-50%); z-index:35; display:flex; align-items:center; gap:10px; width:max-content; max-width:94vw; padding:6px 8px 6px 14px; background:var(--surface); color:var(--text); border:1px solid var(--border); box-shadow:var(--shadow); border-radius:14px; font-size:.9rem }
.release button { flex:none; min-height:34px; font-weight:600; color:var(--accent-ink) }
</style>
