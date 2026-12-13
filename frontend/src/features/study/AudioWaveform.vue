<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, Crosshair, Maximize2, Minus, Plus } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { clampTime } from './ranges'
import { formatTimecode } from './timecode'

const props = defineProps<{
  durationMs: number
  currentMs: number
  playing: boolean
  peaks: readonly number[]
  loading?: boolean
  error?: string
}>()
const emit = defineEmits<{ seek: [ms: number]; retry: [] }>()

const viewport = ref<HTMLElement>()
const canvas = ref<HTMLCanvasElement>()
const width = ref(0)
const offset = ref(0)
const zoom = ref(1)
const follow = ref(true)
type Scrub = { pointer: number; position: number; lastSent?: number; touchStart?: number }
const drag = ref<Scrub>()

const duration = computed(() => Number.isFinite(props.durationMs) ? Math.max(0, Math.round(props.durationMs)) : 0)
const maximumZoom = computed(() => Math.max(1, Math.min(64, duration.value / 4_000)))
const waveformWidth = computed(() => Math.ceil(width.value * zoom.value))
const maximumOffset = computed(() => Math.max(0, waveformWidth.value - width.value))
const position = computed(() => clampTime(drag.value?.position ?? props.currentMs, duration.value))
const playhead = computed(() => duration.value ? position.value / duration.value * waveformWidth.value - offset.value : 0)
const playedPercent = computed(() => width.value ? Math.max(0, Math.min(100, playhead.value / width.value * 100)) : 0)
const showPlayhead = computed(() => duration.value > 0 && playhead.value >= 0 && playhead.value <= width.value)
const clock = (ms: number) => formatTimecode(Math.floor(ms / 1000) * 1000)

const tickSeconds = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 21600, 43200, 86400]

const ticks = computed(() => {
  if (!duration.value || !waveformWidth.value || !width.value) return []
  const span = duration.value * width.value / waveformWidth.value
  const start = duration.value * offset.value / waveformWidth.value
  const stop = Math.min(duration.value, start + span)
  const target = span / Math.max(2, Math.floor(width.value / 90))
  const interval = 1000 * (tickSeconds.find(seconds => seconds * 1000 >= target) ?? Math.ceil(target / 86_400_000) * 86_400)
  const entries: { timestamp: number; label: string; left: number }[] = []
  for (let timestamp = Math.ceil(start / interval) * interval; timestamp <= stop; timestamp += interval) {
    const left = ((timestamp - start) / span) * width.value
    entries.push({ timestamp, label:clock(timestamp), left })
  }
  return entries
})

function setOffset(value: number) {
  const element = viewport.value
  if (!element) return
  element.scrollLeft = clampTime(value, maximumOffset.value)
  offset.value = element.scrollLeft
}

function onScroll() {
  const next = viewport.value?.scrollLeft ?? 0
  if (Math.abs(next - offset.value) > 1 && next <= maximumOffset.value) follow.value = false
  offset.value = next
}

function revealPosition(ms: number, maintainMargin = false) {
  if (!duration.value || !width.value) return
  const at = clampTime(ms, duration.value) / duration.value * waveformWidth.value
  const margin = width.value * .76
  if (at < offset.value || at >= offset.value + width.value) {
    setOffset(at - width.value / 2)
  } else if (maintainMargin && at > offset.value + margin) {
    setOffset(at - margin)
  }
}

function setZoom(value: number) {
  if (!width.value) return
  const next = Math.max(1, Math.min(maximumZoom.value, value))
  if (next === zoom.value) return
  const anchor = playhead.value >= 0 && playhead.value <= width.value
    ? { pixel:playhead.value, time:position.value }
    : { pixel:width.value / 2, time:(offset.value + width.value / 2) * duration.value / waveformWidth.value }
  zoom.value = next
  void nextTick(() => setOffset(duration.value ? anchor.time / duration.value * waveformWidth.value - anchor.pixel : 0))
}

function browse(direction: number) {
  follow.value = false
  setOffset(offset.value + direction * width.value * .8)
}

function toggleFollow() {
  follow.value = !follow.value
  if (follow.value) revealPosition(position.value, true)
}

watch(duration, (next, previous) => {
  if (!previous) zoom.value = Math.max(1, Math.min(16, next / 30_000))
  else zoom.value = Math.min(maximumZoom.value, zoom.value)
  void nextTick(() => {
    setOffset(offset.value)
    if (follow.value) revealPosition(position.value, props.playing)
  })
}, { immediate:true })

watch([() => props.currentMs, () => props.playing, width], () => {
  if (!drag.value && follow.value) revealPosition(position.value, props.playing)
}, { flush:'post' })

let seekFrame = 0
function seekFromPointer(event: PointerEvent) {
  const element = viewport.value
  if (!element || !waveformWidth.value) return 0
  const bounds = element.getBoundingClientRect()
  const x = Math.min(element.clientWidth, Math.max(0, event.clientX - bounds.left - element.clientLeft))
  return clampTime((element.scrollLeft + x) / waveformWidth.value * duration.value, duration.value)
}

function publishSeek(state: Scrub) {
  if (state.position===state.lastSent) return
  state.lastSent = state.position
  emit('seek', state.position)
}

function beginScrub(event: PointerEvent) {
  if (!duration.value || !width.value || event.button!==0 || drag.value) return
  const slider = event.currentTarget as HTMLElement
  drag.value = {
    pointer:event.pointerId,
    position:seekFromPointer(event),
    touchStart:event.pointerType==='touch' ? event.clientX : undefined,
  }
  slider.focus({ preventScroll:true })
  slider.setPointerCapture(event.pointerId)
  if (drag.value.touchStart===undefined) publishSeek(drag.value)
}

function moveScrub(event: PointerEvent) {
  const state = drag.value
  if (state?.pointer!==event.pointerId) return
  if (state.touchStart!==undefined && Math.abs(event.clientX - state.touchStart) < 5) return
  state.touchStart = undefined
  state.position = seekFromPointer(event)
  if (!seekFrame) {
    seekFrame = requestAnimationFrame(() => {
      seekFrame = 0
      if (drag.value) publishSeek(drag.value)
    })
  }
}

function endScrub(event: PointerEvent) {
  const state = drag.value
  if (state?.pointer!==event.pointerId) return
  cancelAnimationFrame(seekFrame)
  seekFrame = 0
  if (event.type==='pointerup') {
    state.position = seekFromPointer(event)
    publishSeek(state)
  }
  drag.value = undefined
}

function seekFromKeyboard(event: KeyboardEvent) {
  if (!duration.value) return
  const seconds = event.shiftKey ? 5000 : 1000
  let next = position.value
  switch (event.key) {
    case 'ArrowRight':
    case 'ArrowUp': next += seconds; break
    case 'ArrowLeft':
    case 'ArrowDown': next -= seconds; break
    case 'PageUp': next += 10_000; break
    case 'PageDown': next -= 10_000; break
    case 'Home': next = 0; break
    case 'End': next = duration.value; break
    default: return
  }
  event.preventDefault()
  const target = clampTime(next, duration.value)
  emit('seek', target)
  revealPosition(target)
}

let paintFrame = 0
function queuePaint() {
  if (!paintFrame) paintFrame = requestAnimationFrame(draw)
}

function draw() {
  paintFrame = 0
  const element = canvas.value
  if (!element || !width.value) return
  const height = element.clientHeight
  const density = Math.min(2, window.devicePixelRatio || 1)
  const pixelsWide = Math.round(width.value * density)
  const pixelsHigh = Math.round(height * density)
  if (element.width!==pixelsWide) element.width = pixelsWide
  if (element.height!==pixelsHigh) element.height = pixelsHigh
  const ctx = element.getContext('2d')
  if (!ctx) return
  ctx.setTransform(density, 0, 0, density, 0, 0)
  ctx.clearRect(0, 0, width.value, height)
  if (!props.peaks.length || !waveformWidth.value || !height) return
  const step = 4
  const first = Math.floor(offset.value / step) * step
  const last = Math.min(waveformWidth.value, offset.value + width.value)
  const center = height / 2
  ctx.fillStyle = getComputedStyle(element).color
  for (let x = first; x < last; x += step) {
    const start = Math.floor(x / waveformWidth.value * props.peaks.length)
    const end = Math.min(props.peaks.length, Math.ceil((x + step) / waveformWidth.value * props.peaks.length))
    let peak = 0
    for (let index = start; index < end; index++) {
      const sample = props.peaks[index]
      if (Number.isFinite(sample)) peak = Math.max(peak, Math.min(1, sample))
    }
    const amplitude = Math.max(1, Math.sqrt(peak) * (center - 4))
    const left = x - offset.value
    ctx.globalAlpha = left <= playhead.value ? .94 : .45
    ctx.fillRect(left, center - amplitude, 2, amplitude * 2)
  }
}

let sizeObserver: ResizeObserver | undefined
let paletteObserver: MutationObserver | undefined
onMounted(() => {
  const element = viewport.value
  if (!element) return
  sizeObserver = new ResizeObserver(() => {
    width.value = element.clientWidth
    offset.value = element.scrollLeft
    queuePaint()
  })
  sizeObserver.observe(element)
  if (canvas.value) sizeObserver.observe(canvas.value)
  paletteObserver = new MutationObserver(queuePaint)
  paletteObserver.observe(document.documentElement, { attributes:true, attributeFilter:['data-theme','style'] })
})
watch([() => props.peaks, playhead, width, offset, waveformWidth], queuePaint, { flush:'post' })
onUnmounted(() => {
  sizeObserver?.disconnect()
  paletteObserver?.disconnect()
  cancelAnimationFrame(paintFrame)
  cancelAnimationFrame(seekFrame)
})
</script>

<template>
  <section class="audio-waveform" aria-label="音频波形">
    <header class="waveform-toolbar">
      <div class="waveform-actions" role="group" aria-label="波形控制">
        <UiButton variant="icon" size="small" title="上一段波形" aria-label="上一段波形" :disabled="offset<1"
          @click="browse(-1)"><ChevronLeft :size="16" aria-hidden="true" /></UiButton>
        <UiButton variant="icon" size="small" title="下一段波形" aria-label="下一段波形" :disabled="offset>=maximumOffset-1"
          @click="browse(1)"><ChevronRight :size="16" aria-hidden="true" /></UiButton>
        <UiButton variant="icon" size="small" title="缩小波形" aria-label="缩小波形" :disabled="zoom<=1"
          @click="setZoom(zoom/2)"><Minus :size="16" aria-hidden="true" /></UiButton>
        <UiButton variant="icon" size="small" title="放大波形" aria-label="放大波形" :disabled="zoom>=maximumZoom"
          @click="setZoom(zoom*2)"><Plus :size="16" aria-hidden="true" /></UiButton>
        <UiButton variant="icon" size="small" title="查看整段波形" aria-label="查看整段波形" :disabled="zoom<=1"
          @click="setZoom(1)"><Maximize2 :size="14" aria-hidden="true" /></UiButton>
        <UiButton variant="icon" size="small" title="播放时跟随" aria-label="播放时跟随" :aria-pressed="follow"
          @click="toggleFollow"><Crosshair :size="16" aria-hidden="true" /></UiButton>
      </div>
      <slot />
    </header>

    <div ref="viewport" class="waveform-viewport" @scroll.passive="onScroll">
      <div class="waveform-track" :style="{ width:waveformWidth ? waveformWidth+'px' : '100%' }">
        <div class="waveform-scrub" role="slider" aria-label="音频播放位置" :tabindex="duration ? 0 : -1"
          :style="{ width:width ? width+'px' : '100%' }"
          :aria-disabled="!duration || undefined" :aria-valuemin="0" :aria-valuemax="duration" :aria-valuenow="position"
          :aria-valuetext="formatTimecode(position)+' / '+formatTimecode(duration)" @keydown="seekFromKeyboard"
          @pointerdown="beginScrub" @pointermove="moveScrub" @pointerup="endScrub" @pointercancel="endScrub" @lostpointercapture="endScrub">
          <div class="waveform-ruler" aria-hidden="true">
            <span v-for="tick in ticks" :key="tick.timestamp" class="waveform-tick"
              :class="{ 'tick-at-end':tick.left > width-50 }" :style="{ left:tick.left+'px' }">{{ tick.label }}</span>
          </div>
          <div class="waveform-lane" aria-hidden="true">
            <span class="waveform-played" :style="{ width:playedPercent+'%' }"></span>
            <span class="waveform-baseline"></span>
            <canvas ref="canvas" class="waveform-peaks"></canvas>
            <span v-if="showPlayhead" class="waveform-playhead" :style="{ left:playedPercent+'%' }"></span>
          </div>
        </div>
      </div>
    </div>
    <p v-if="loading && !peaks.length" class="waveform-status" role="status">正在读取波形…</p>
    <div v-else-if="error && !peaks.length" class="waveform-status">
      <span role="status">{{ error }}</span>
      <UiButton size="small" variant="ghost" @click="emit('retry')">重试</UiButton>
    </div>
  </section>
</template>

<style scoped>
.audio-waveform { min-width:0; display:grid; grid-template-columns:minmax(0,1fr); background:var(--page); color:var(--text); }
.waveform-toolbar,.waveform-actions { display:flex; align-items:center; flex-wrap:wrap; gap:6px; min-width:0; }
.waveform-toolbar { min-height:42px; justify-content:space-between; padding:3px 9px 3px 0; }
.waveform-actions :deep(button[aria-pressed=true]) { background:var(--accent-wash); color:var(--accent-ink); }
.waveform-actions { gap:2px; }
.waveform-viewport { overflow-x:auto; overflow-y:hidden; overscroll-behavior-inline:contain; border:1px solid var(--border); border-radius:0; background:var(--soft); }
.waveform-track { min-width:100%; }
.waveform-scrub { position:sticky; inset-inline-start:0; overflow:hidden; cursor:crosshair; touch-action:pan-y; user-select:none; }
.waveform-scrub[aria-disabled="true"] { cursor:default; }
.waveform-scrub:focus { outline:none; }
.waveform-scrub:focus-visible { outline:2px solid var(--accent-ink); outline-offset:-2px; }
.waveform-ruler { position:relative; height:27px; border-bottom:1px solid var(--border); }
.waveform-tick { position:absolute; inset-block-end:0; padding:0 4px 3px; border-inline-start:1px solid var(--strong-border); color:var(--muted); white-space:nowrap; font-size:.73rem; font-variant-numeric:tabular-nums; }
.waveform-tick.tick-at-end { transform:translateX(-100%); border-inline-start:0; border-inline-end:1px solid var(--strong-border); }
.waveform-lane { position:relative; height:clamp(76px,15vh,136px); color:var(--accent-ink); }
.waveform-played,.waveform-baseline,.waveform-peaks,.waveform-playhead { position:absolute; }
.waveform-played { inset-block:0; inset-inline-start:0; background:var(--accent-wash); opacity:.65; }
.waveform-baseline { inset-inline:0; inset-block-start:50%; border-top:1px solid var(--strong-border); }
.waveform-peaks { inset:0; width:100%; height:100%; }
.waveform-playhead { top:0; bottom:0; width:1px; background:var(--accent-ink); transform:translateX(-50%); }
.waveform-playhead::before { display:block; content:''; width:7px; height:7px; margin-inline-start:-3px; border-radius:0 0 4px 4px; background:var(--accent-ink); }
.waveform-status { padding:6px 0; display:flex; align-items:center; gap:5px; font-size:.85rem; }
</style>
