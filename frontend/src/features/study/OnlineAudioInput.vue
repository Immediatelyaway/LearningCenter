<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { api, apiPath, errorText } from '../../api/http'
import { embedded } from '../../app/edition'
import { formatTimecode } from './timecode'

export interface TabClip { audio:Blob; ms:number }
const props = defineProps<{ id:string; url:string }>()
const clip = defineModel<TabClip>()
const start = defineModel<string>('start',{required:true})
const frame = ref<HTMLIFrameElement>()
const session = ref<{id:string; href:string}>()
const error = ref('')
let disposed = false
let timer: number | undefined
const endpoint = '/desktop/tab-audio/'
function accept(loaded:TabClip) {
  if (disposed || clip.value) return
  const {audio,ms} = loaded
  if (!(audio instanceof Blob) || audio.type !== 'audio/webm' || !audio.size || audio.size>15*1024*1024 ||
      !Number.isInteger(ms) || ms<1000 || ms>3600000) {
    error.value = '未收到有效的声音片段，请重新分享。'
    return
  }
  clip.value = {audio,ms}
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
async function poll() {
  if (disposed || !session.value) return
  try {
    const response = await fetch(apiPath(endpoint+session.value.id),{cache:'no-store',signal:AbortSignal.timeout(15000)})
    if (disposed) return
    if (response.status===204) { timer=window.setTimeout(poll,1800); return }
    if (!response.ok) throw new Error('分享已过期，请重新连接。')
    accept({audio:await response.blob(),ms:Number(response.headers.get('X-Duration-Ms'))})
  } catch (e) { error.value = errorText(e) }
  finally { if (clip.value || error.value) release() }
}
async function begin() {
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
      <a :href="url" rel="noopener noreferrer" target="_blank">原站登录或播放 ↗</a>
    </div>
    <template v-if="clip">
      <div class="line"><span role="status">已收到 {{ formatTimecode(clip.ms) }} 音频</span>
        <button type="button" class="bare-link" @click="begin">丢弃并重新采集</button>
      </div>
    </template>
    <template v-else-if="error">
      <span role="alert" class="error-text">{{ error }}</span>
      <button type="button" class="bare-link" @click="begin">重新连接</button>
    </template>
    <template v-else-if="embedded">
      <p>在 Edge 或 Chrome 中选择视频标签页并分享音频。采集完成后返回这里确认识别。仅处理你有权转写的内容。</p>
      <a v-if="session" class="ui-button default" :href="session.href" target="_blank" rel="noopener noreferrer">在浏览器中采集声音 ↗</a>
      <span v-else>正在准备分享…</span>
    </template>
    <template v-else>
      <p>在另一标签页打开视频，勾选分享音频，按原速连续播放。只采集你有权转写的内容，每次最多 60 分钟或 15 MiB。</p>
      <iframe ref="frame" title="采集视频标签页声音" src="/tab-audio.html#inline" allow="display-capture" />
    </template>
    <label class="line">对应视频起点<input v-model="start" class="timecode-input" placeholder="00:00" required /></label>
    <p>可输入秒数或分秒。识别时临时处理音频，不下载视频。{{ embedded ? '' : '点击开始识别后会将音频发送至映语服务。' }}</p>
  </section>
</template>

<style scoped>
.online-audio { display:grid; gap:9px; padding:14px; border-radius:12px; background:var(--soft); min-width:0 }
.line { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:6px }
.online-audio p { color:var(--muted); font-size:13px; margin:0; line-height:1.55 }
.online-audio a { color:var(--accent-ink); font-size:14px; font-weight:600 }
.online-audio input { max-width:120px }
iframe { border:0; width:100%; height:98px; color-scheme:light dark }
@media(max-width:460px) { iframe { height:128px } }
</style>
