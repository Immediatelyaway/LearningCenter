<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ArrowUpRight, FileInput, Link2, Play, Sparkles, Square } from 'lucide-vue-next'
import { api } from '../../api/http'
import { desktopLocalMedia, pickLocalMedia } from '../../app/localMedia'
import type { TabState } from '../../app/windowsDesktop'
import UiButton from '../../components/UiButton.vue'
import { useNotices } from '../../stores/notices'
import { useSession } from '../../stores/session'
import type { Video, OnlineVideo } from '../../types/model'
import OnlineVideoDialog from '../library/OnlineVideoDialog.vue'
import { formatTimecode, parseTimecode } from './timecode'
import { originalAt } from './onlineMedia'

const props = defineProps<{ video:Video; source:OnlineVideo; position:number }>()
const emit = defineEmits<{ updated: []; seek:[ms:number]; import:[]; recognize:[] }>()
const session = useSession()
const notices = useNotices()
const time = ref('')
const playing = ref(false)
const attaching = ref(false)
const edit = ref(false)
watch(() => props.position, value => { time.value = formatTimecode(value) }, { immediate:true })

const playerUrl = computed(() => {
  if (!props.source.embedUrl) return ''
  const url = new URL(props.source.embedUrl)
  const at = Math.floor(props.position / 1000)
  if (url.protocol !== 'https:') return ''
  switch (url.host) {
    case 'player.bilibili.com': if (at) url.searchParams.set('t', String(at)); break
    case 'www.youtube-nocookie.com': if (at) url.searchParams.set('start', String(at)); break
    case 'player.vimeo.com': if (at) url.hash = 't=' + at + 's'; break
    case 'open.douyin.com': break
    default: return ''
  }
  return url.href
})
function locate() {
  const ms = parseTimecode(time.value)
  if (ms === undefined || ms > 604800000) { notices.show('请输入有效时间，例如 02:15'); return }
  time.value = formatTimecode(ms)
  emit('seek', ms)
}

async function attach() {
  const account = session.user?.id
  if (!account || attaching.value) return
  attaching.value = true
  try {
    const files = await pickLocalMedia(account)
    if (!files?.length) return
    if (files.length !== 1) { notices.show('请只选择一个对应的本地视频'); return }
    const { key, filename, sizeBytes, durationMs } = files[0]
    await api('/videos/' + props.video.id + '/local-file', { method:'PUT', body:{ key, filename, sizeBytes, durationMs } })
    notices.show('已关联本地视频，可在简介中打开原站')
    emit('updated')
  } catch (e) { notices.failed(e) }
  finally { attaching.value = false }
}
function onTabs(event:Event) {
  const {current, active} = (event as CustomEvent<TabState>).detail
  if (current !== active) playing.value = false
}
onMounted(() => window.addEventListener('lingua-tabs', onTabs))
onUnmounted(() => window.removeEventListener('lingua-tabs', onTabs))
</script>

<template>
  <div class="study-panel player-panel">
    <div class="panel-head online-actions">
      <strong>{{ source.platform }}</strong>
      <a :href="originalAt(source.url,position)" target="_blank" rel="noopener noreferrer" title="在平台原站登录并播放">原站打开 / 登录 <ArrowUpRight :size="15" /></a>
      <UiButton variant="ghost" size="small" @click="playing=false;emit('recognize')"><Sparkles :size="15" />在线识别</UiButton>
      <UiButton v-if="playing" variant="ghost" size="small" @click="playing=false"><Square :size="14" />关闭播放器</UiButton>
      <UiButton variant="ghost" size="small" @click="emit('import')"><FileInput :size="15" />导入字幕</UiButton>
      <UiButton v-if="desktopLocalMedia" variant="ghost" size="small" :disabled="attaching" @click="attach"><Link2 :size="15" />关联本地视频</UiButton>
    </div>
    <div class="player-frame">
      <div class="video-viewport online-screen">
        <iframe v-if="playing && playerUrl" :src="playerUrl" :title="video.title + ' · ' + source.platform"
          sandbox="allow-scripts allow-same-origin allow-presentation" allow="fullscreen; picture-in-picture; encrypted-media"
          referrerpolicy="strict-origin-when-cross-origin" />
        <div v-else class="intro">
          <h3>{{ video.title }}</h3>
          <template v-if="playerUrl">
            <UiButton @click="playing=true"><Play :size="17" />在映语内播放</UiButton>
            <p>点击后加载{{ source.platform }}播放器。若需登录或无法播放，请在原站打开。</p>
          </template>
          <template v-else-if="source.url.startsWith('https://b23.tv/') || source.url.startsWith('https://v.douyin.com/')">
            <UiButton @click="edit=true">补充完整链接</UiButton>
            <p>短链接已保存。可在原站打开，或补充完整网址以加载播放器。</p>
          </template>
          <p v-else>请在原站登录并选择对应剧集播放。需要字幕时，可点击「在线识别」。</p>
        </div>
      </div>
    </div>
    <form class="position-bar" @submit.prevent="locate">
      <label>学习位置 <input v-model="time" aria-label="学习位置" placeholder="00:00" maxlength="14" /></label>
      <UiButton size="small" type="submit">定位</UiButton>
      <small class="muted">{{ playerUrl && source.platform !== '抖音' ? '手动记录位置，定位会重新加载播放器。' : '手动记录位置，请在平台播放器内调整进度。' }}</small>
    </form>
    <OnlineVideoDialog v-model="edit" :existing="video" @saved="emit('updated')" />
  </div>
</template>

<style scoped>
.online-actions, .position-bar { display:flex; flex-wrap:wrap; align-items:center; gap:6px 12px; padding:8px 10px; font-size:13px; height:auto }
.online-actions a { display:inline-flex; align-items:center; gap:3px; color:var(--muted); margin-right:auto }
.online-actions a:hover { text-decoration:underline }
.online-screen { background:#111622; color:#fff }
.online-screen iframe { position:absolute; inset:0; width:100%; height:100%; border:0 }
.intro { display:grid; gap:14px; padding:14px; text-align:center; justify-items:center; max-width:500px; overflow:auto; max-height:100%; min-width:0 }
.intro h3 { font-size:17px; margin:0; overflow-wrap:anywhere; max-height:3em; overflow:hidden }
.intro p { color:#c3cadb; font-size:13px; line-height:1.6; margin:0 }
.position-bar label { display:flex; align-items:center; gap:8px }
.position-bar input { width:94px; height:30px; font-variant-numeric:tabular-nums }
.position-bar small { font-size:12px; flex:1 1 180px }
@media (max-width:640px) {
  .intro { gap:7px; padding:10px }
  .intro h3 { font-size:14px; max-height:1.5em }
  .intro p { font-size:12px }
}
</style>
