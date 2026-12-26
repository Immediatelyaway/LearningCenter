<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { api, apiPath, errorText } from '../../api/http'
import { embedded } from '../../app/edition'
import { formatTimecode, parseTimecode } from './timecode'
import { originalAt, recognitionWindow, type TabClip } from './onlineMedia'

const props = defineProps<{ id:string; url:string; busy:boolean }>()
const clip = defineModel<TabClip>()
const start = defineModel<string>('start',{required:true})
const frame = ref<HTMLIFrameElement>()
const session = ref<{id:string; href:string}>()
const error = ref('')
const retrying = ref(false)
const preview = ref<HTMLAudioElement>()
const previewUrl = ref('')
const discard = ref(false)
const startMs = computed(() => parseTimecode(start.value))
const range = computed(() => clip.value ? recognitionWindow(clip.value,start.value) : undefined)
const shareUrl = computed(() => {
  if (!session.value) return ''
  const href = new URL(session.value.href)
  if (startMs.value && startMs.value <= 604800000) href.searchParams.set('at',String(Math.floor(startMs.value / 1000)))
  return href.href
})
watch(() => clip.value?.audio, (audio,_,onCleanup) => {
  if (!audio) return
  const url = URL.createObjectURL(audio)
  previewUrl.value = url
  onCleanup(() => { preview.value?.pause(); URL.revokeObjectURL(url) })
}, { immediate:true })
function markStart() {
  if (clip.value && preview.value) clip.value.skipStart = formatTimecode(preview.value.currentTime * 1000)
}
let disposed = false
let timer: number | undefined
const endpoint = '/desktop/tab-audio/'
function accept(loaded:Pick<TabClip,'audio'|'ms'>) {
  if (disposed || clip.value) return
  const {audio,ms} = loaded
  if (!(audio instanceof Blob) || audio.type !== 'audio/webm' || !audio.size || audio.size>15*1024*1024 ||
      !Number.isInteger(ms) || ms<1000 || ms>3600000) {
    error.value = '未收到有效的声音片段，请重新分享。'
    return
  }
  clip.value = {audio,ms,skipStart:'0',skipEnd:'0'}
  error.value = ''
}
function receive(event:MessageEvent) {
  if (!embedded && frame.value && event.source === frame.value.contentWindow && event.origin === location.origin &&
      event.data?.type === 'lingua-tab-audio') accept(event.data)
}
function release() {
  clearTimeout(timer)
  if (session.value) {
    void api(endpoint+session.value.id,{method:'DELETE',keepalive:true}).catch(()=>{})
    session.value = undefined
  }
}
async function poll(failures=0) {
  if (disposed || !session.value) return
  try {
    const response = await fetch(apiPath(endpoint+session.value.id),{cache:'no-store',signal:AbortSignal.timeout(15000)})
    if (disposed) return
    retrying.value = false
    if (response.status===204) { timer=window.setTimeout(poll,1800); return }
    if (response.status===404 || response.status===403) { error.value='分享已过期，请重新连接。'; return }
    if (!response.ok) throw new Error('读取音频失败，请重新连接。')
    accept({audio:await response.blob(),ms:Number(response.headers.get('X-Duration-Ms'))})
  } catch (e) {
    if (disposed) return
    if (failures<3) {
      retrying.value = true
      timer = window.setTimeout(()=>void poll(failures+1),2000)
    } else error.value = errorText(e)
  }
  finally { if (clip.value || error.value) release() }
}
async function begin() {
  retrying.value = discard.value = false
  clip.value = undefined
  error.value = ''
  if (embedded) {
    try {
      session.value = await api<{id:string;href:string}>(endpoint+props.id,{method:'POST'})
      if (disposed) release()
      else void poll()
    } catch (e) { error.value = errorText(e) }
  }
}
onMounted(() => {
  window.addEventListener('message',receive)
  if (!clip.value) void begin()
})
onUnmounted(() => {
  disposed = true
  window.removeEventListener('message',receive)
  release()
})
</script>

<template>
  <section class="online-audio" aria-label="分享标签页声音">
    <div class="line"><strong>标签页声音</strong>
      <a :href="originalAt(url,startMs)" rel="noopener noreferrer" target="_blank">原站登录或播放 ↗</a>
    </div>
    <template v-if="clip">
      <div class="line"><span role="status">已收到 {{ formatTimecode(clip.ms) }} 音频</span>
        <button v-if="!discard" type="button" class="bare-link" :disabled="busy" @click="discard=true">重新采集</button>
        <template v-else>
          <button type="button" class="bare-link" @click="discard=false">保留</button>
          <button type="button" class="bare-link" :disabled="busy" @click="begin">丢弃并重采</button>
        </template>
      </div>
      <audio ref="preview" :src="previewUrl" controls controlslist="nodownload noplaybackrate" preload="metadata" aria-label="试听采集的音频" />
      <details>
        <summary>校准开头与结尾</summary>
        <p>如果切回视频花了 2 秒，可跳过开头 2 秒。下方视频起点对应保留片段的第一秒。</p>
        <div class="trim">
          <label>跳过开头<input v-model="clip.skipStart" :disabled="busy" inputmode="decimal" /></label>
          <button type="button" class="bare-link" :disabled="busy" @click="markStart">用试听位置</button>
          <label>跳过结尾<input v-model="clip.skipEnd" :disabled="busy" inputmode="decimal" /></label>
        </div>
      </details>
    </template>
    <template v-else-if="error">
      <span role="alert" class="error-text">{{ error }}</span>
      <button type="button" class="bare-link" @click="begin">重新连接</button>
    </template>
    <template v-else-if="embedded">
      <p>在 Edge 或 Chrome 中选择视频标签页并分享音频。采集完成后返回这里确认识别。仅处理你有权转写的内容。</p>
      <span v-if="retrying" role="status">正在恢复连接，请保留采集页…</span>
      <a v-else-if="session" class="ui-button default" :href="shareUrl" target="_blank" rel="noopener noreferrer">在浏览器中采集声音 ↗</a>
      <span v-else>正在准备分享…</span>
    </template>
    <template v-else>
      <p>在另一标签页打开视频，勾选分享音频，按原速连续播放。只采集你有权转写的内容，每次最多 60 分钟或 15 MiB。</p>
      <iframe ref="frame" title="采集视频标签页声音" src="/tab-audio.html#inline" allow="display-capture" />
    </template>
    <label class="line">对应视频起点<input v-model="start" class="timecode-input" placeholder="00:00" :disabled="busy" required /></label>
    <strong v-if="range" class="window">识别范围 {{ formatTimecode(range.start) }} – {{ formatTimecode(range.end) }}</strong>
    <span v-else-if="clip" role="alert" class="error-text">请填写有效的时间，并保留至少 1 秒音频。视频时间不得超过 7 天。</span>
    <p>支持秒数和分秒，例如 75 或 01:15。{{ embedded ? '不下载视频，识别时临时处理音频。' : '开始识别时会将整段音频发送至映语服务，在服务端截取所选范围。' }}</p>
  </section>
</template>

<style scoped>
.online-audio { display:grid; grid-template-columns:minmax(0,1fr); gap:10px; padding:14px; border-radius:12px; background:var(--soft); min-width:0 }
.line { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:6px }
.online-audio p { color:var(--muted); font-size:13px; margin:0; line-height:1.55 }
.online-audio a { color:var(--accent-ink); font-size:14px; font-weight:600 }
.online-audio input { max-width:120px }
audio { width:100%; min-width:0; height:36px }
summary { cursor:pointer; font-weight:600 }
details p { margin:6px 0 !important }
.trim { display:grid; grid-template-columns:minmax(0,1fr) auto minmax(0,1fr); align-items:end; gap:8px }
.trim input { width:100%; min-width:0; }
.trim label { display:grid; gap:4px; font-size:13px }
.trim button { margin-bottom:6px }
.window { font-variant-numeric:tabular-nums; font-size:14px }
iframe { border:0; width:100%; height:108px; color-scheme:light dark }
@media(max-width:460px) { iframe { height:128px } }
@media(max-width:380px) { .trim { grid-template-columns:1fr 1fr } .trim button { grid-row:2 } }
</style>
