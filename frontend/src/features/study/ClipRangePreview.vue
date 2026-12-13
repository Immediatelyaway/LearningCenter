<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { Pause, Play } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import TimelineTrack from './TimelineTrack.vue'
import { clampTime, type TimeRange } from './ranges'
import { formatTimecode } from './timecode'

const props = defineProps<{ url?: string; durationMs: number; range?: TimeRange; learning?: string; native?: string; audioOnly?: boolean }>()
const emit = defineEmits<{ range: [value: TimeRange] }>()
const media = ref<HTMLMediaElement>()
const current = ref(props.range?.startMs ?? 0)
const playing = ref(false)
defineExpose({ positionMs: current })
const error = ref('')
let frame = 0
let scheduledSeek = 0
function seek(ms: number) {
  const video = media.value
  video?.pause()
  current.value = clampTime(ms, props.durationMs)
  cancelAnimationFrame(scheduledSeek)
  scheduledSeek = requestAnimationFrame(() => {
    if (media.value?.readyState) media.value.currentTime = current.value / 1000
  })
}
function trim(ms: number, handle: 'start' | 'end') { seek(handle === 'end' ? Math.max(props.range?.startMs ?? 0, ms - 35) : ms) }
function tick() {
  const video = media.value
  if (!video || video.paused) return
  current.value = Math.round(video.currentTime * 1000)
  if (props.range && current.value >= props.range.endMs) {
    seek(props.range.endMs)
    return
  }
  frame = requestAnimationFrame(tick)
}
function started() {
  playing.value = true
  cancelAnimationFrame(frame)
  tick()
}
async function playRange() {
  const video = media.value
  const range = props.range
  if (!video || !range) return
  if (!video.paused) { video.pause(); return }
  cancelAnimationFrame(scheduledSeek)
  error.value = ''
  video.currentTime = range.startMs / 1000
  current.value = range.startMs
  try { await video.play() }
  catch { error.value = '暂时无法播放片段。' }
}
watch(() => props.url, () => { current.value = props.range?.startMs ?? 0; error.value = '' })
onBeforeUnmount(() => {
  media.value?.pause()
  cancelAnimationFrame(frame)
  cancelAnimationFrame(scheduledSeek)
})
</script>

<template>
  <section class="clip-preview" :aria-label="audioOnly ? '音频片段预览' : '视频片段预览'">
    <audio v-if="url && audioOnly" ref="media" :src="url" preload="metadata"
      @loadedmetadata="seek(current)" @play="started" @pause="playing=false"
      @ended="playing=false" @error="error='无法加载预览音频。'" />
    <div v-else-if="url" class="clip-preview-frame">
      <video ref="media" :src="url" playsinline preload="metadata" aria-label="字幕片段视频"
        @loadedmetadata="seek(current)" @play="started" @pause="playing=false"
        @ended="playing=false" @error="error='无法加载预览视频。'" />
      <div v-if="range && current>=range.startMs && current<range.endMs && (learning || native)" class="clip-preview-caption">
        <span v-if="learning">{{ learning }}</span><small v-if="native">{{ native }}</small>
      </div>
    </div>
    <TimelineTrack v-if="durationMs>0" :duration-ms="durationMs" :playhead-ms="current" :range="range"
      label="字幕时间范围" focus-range @seek="seek" @trim="trim" @range="emit('range',$event)" />
    <div v-if="range" class="clip-preview-controls">
      <UiButton v-if="url" size="small" :disabled="!durationMs" @click="playRange"><component :is="playing?Pause:Play" :size="15" /> {{ playing ? '暂停片段' : '播放选中片段' }}</UiButton>
      <span class="muted">{{ formatTimecode(range.startMs) }} – {{ formatTimecode(range.endMs) }}</span>
    </div>
    <p v-if="error" class="error-text" role="status">{{ error }}</p>
  </section>
</template>

<style scoped>
.clip-preview { display:grid; gap:7px; min-width:0; }
.clip-preview-frame { position:relative; overflow:hidden; border-radius:8px; background:#101114; height:clamp(125px,25vh,260px); }
.clip-preview-frame video { display:block; width:100%; height:100%; object-fit:contain; }
.clip-preview-caption { position:absolute; bottom:9px; left:50%; transform:translateX(-50%); width:max-content; max-width:90%; text-align:center; padding:4px 8px; border-radius:5px; color:white; background:#121316d9; font-size:.86rem; display:grid; gap:2px; pointer-events:none; overflow-wrap:anywhere; }
.clip-preview-caption small { color:#ededed; }
.clip-preview-controls { display:flex; gap:9px; align-items:center; flex-wrap:wrap; font-variant-numeric:tabular-nums; }
</style>
