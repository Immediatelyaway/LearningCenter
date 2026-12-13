<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, Minus, Plus } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { adjustRange, clampTime, type TimeRange, type TimelineClip } from './ranges'
import { formatTimecode } from './timecode'

const props = withDefaults(defineProps<{
  durationMs: number; playheadMs: number; label: string; range?: TimeRange;
  clips?: TimelineClip[]; selectedId?: string; activeId?: string; rangeText?: string; focusRange?: boolean
}>(), { clips: () => [] })
const emit = defineEmits<{
  seek: [ms: number]; select: [id: string]; edit: [id: string]; range: [value: TimeRange]; trim: [ms: number, handle: 'start' | 'end']
}>()
const track = ref<HTMLElement>()
const offset = ref(0)
const length = ref(0)
const duration = computed(() => Math.max(1, props.durationMs))
const span = computed(() => length.value ? Math.min(duration.value, length.value) : duration.value)
const viewEnd = computed(() => offset.value + span.value)
const canZoomIn = computed(() => span.value > 4000)
const viewedClips = computed(() => props.clips.filter(clip =>
  clip.endMs > offset.value && clip.startMs < viewEnd.value && !(props.range && clip.id === props.selectedId)))
const ticks = computed(() => {
  const target = span.value / 5
  const scale = 10 ** Math.floor(Math.log10(target))
  const interval = (Math.ceil(target / scale) <= 2 ? 2 : Math.ceil(target / scale) <= 5 ? 5 : 10) * scale
  const out: number[] = []
  for (let tick = Math.ceil(offset.value / interval) * interval; tick <= viewEnd.value; tick += interval) out.push(tick)
  return out
})
function setWindow(nextSpan: number, anchor: number, anchorFraction = .5) {
  length.value = Math.min(duration.value, Math.max(4000, Math.round(nextSpan)))
  offset.value = clampTime(anchor - span.value * anchorFraction, duration.value - span.value)
}
function changeZoom(factor: number) {
  const anchor = props.range ? (props.range.startMs + props.range.endMs) / 2 : props.playheadMs
  const center = anchor >= offset.value && anchor <= viewEnd.value ? anchor : offset.value + span.value / 2
  setWindow(span.value * factor, center)
}
function fractionAt(x: number) {
  const rect = track.value?.getBoundingClientRect()
  return rect?.width && Number.isFinite(x) ? Math.max(0, Math.min(1, (x - rect.left) / rect.width)) : .5
}
function zoomFromWheel(event: WheelEvent) {
  if (dragging || !event.deltaY || (!event.ctrlKey && Math.abs(event.deltaX) > Math.abs(event.deltaY))) return
  const zoomIn = event.deltaY < 0
  if (event.ctrlKey) event.preventDefault()
  if (zoomIn ? !canZoomIn.value : span.value >= duration.value) return
  event.preventDefault()
  const units = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 16 : event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? 160 : 1
  const delta = Math.max(-140, Math.min(140, event.deltaY * units))
  const fraction = fractionAt(event.clientX)
  const anchor = offset.value + span.value * fraction
  const sensitivity = event.ctrlKey ? .009 : .0045
  setWindow(span.value * Math.exp(delta * sensitivity), anchor, fraction)
}

type PinchEvent = Event & { scale: number; clientX: number }
let pinch: { anchor: number; fraction: number; span: number } | undefined
function beginPinch(event: Event) {
  if (dragging) return
  event.preventDefault()
  const fraction = fractionAt((event as PinchEvent).clientX)
  pinch = { anchor: offset.value + span.value * fraction, fraction, span: span.value }
}
function zoomFromPinch(event: Event) {
  if (!pinch) return
  event.preventDefault()
  const scale = (event as PinchEvent).scale
  if (Number.isFinite(scale) && scale > 0) setWindow(pinch.span / scale, pinch.anchor, pinch.fraction)
}
function finishPinch() { pinch = undefined }
function showAll() { length.value = offset.value = 0 }
function shiftWindow(direction: number) {
  offset.value = clampTime(offset.value + direction * span.value * .75, duration.value - span.value)
}
let focused = false
watch([duration, () => props.range], () => {
  offset.value = clampTime(offset.value, duration.value - span.value)
  if (!focused && props.focusRange && props.range && props.durationMs > 0) {
    focused = true
    setWindow(Math.max(10_000, (props.range.endMs - props.range.startMs) * 3), (props.range.startMs + props.range.endMs) / 2)
  }
}, { immediate: true })
watch(() => props.selectedId, () => {
  if (!props.range || span.value === duration.value) return
  if (props.range.endMs <= offset.value || props.range.startMs >= viewEnd.value) {
    setWindow(span.value, (props.range.startMs + props.range.endMs) / 2)
  }
})
function percentage(ms: number) {
  return (ms - offset.value) * 100 / span.value
}
function inView(ms: number) { return ms >= offset.value && ms <= viewEnd.value }
function box(range: TimeRange) {
  const left = Math.max(0, percentage(range.startMs))
  return { left: left + '%', width: Math.max(0, Math.min(100, percentage(range.endMs)) - left) + '%' }
}
type Action = 'start' | 'end' | 'move' | 'seek'
let dragging: { action: Action; pointer: number; x: number; width: number; range?: TimeRange } | undefined
function atPointer(event: PointerEvent) {
  const rect = track.value?.getBoundingClientRect()
  return rect ? offset.value + clampTime((event.clientX - rect.left) * span.value / rect.width, span.value) : 0
}
function begin(event: PointerEvent, action: Action) {
  if (!props.durationMs || event.button !== 0 || dragging || !track.value) return
  const width = track.value.getBoundingClientRect().width
  if (!width || (action !== 'seek' && !props.range)) return
  dragging = { action, pointer: event.pointerId, x: event.clientX, width, range: props.range && { ...props.range } }
  const target = event.currentTarget as HTMLElement
  target.focus({ preventScroll: true })
  target.setPointerCapture(event.pointerId)
  if (action === 'seek') emit('seek', atPointer(event))
}
function move(event: PointerEvent) {
  const drag = dragging
  if (!drag || event.pointerId !== drag.pointer) return
  if (drag.action === 'seek') emit('seek', atPointer(event))
  else if (drag.range) {
    const range = adjustRange(drag.range, duration.value, drag.action, (event.clientX - drag.x) * span.value / drag.width)
    emit('range', range)
    if (drag.action !== 'move') emit('trim', drag.action === 'start' ? range.startMs : range.endMs, drag.action)
  }
}
function finish(event: PointerEvent) {
  if (dragging?.pointer !== event.pointerId) return
  if (event.type === 'pointercancel' && dragging.range) emit('range', dragging.range)
  dragging = undefined
}
function nudge(event: KeyboardEvent, action: Action) {
  const direction = ['ArrowLeft', 'ArrowDown'].includes(event.key) ? -1 : ['ArrowRight', 'ArrowUp'].includes(event.key) ? 1 : 0
  if (!direction && !['Home', 'End'].includes(event.key)) return
  event.preventDefault()
  const delta = direction ? direction * (event.shiftKey ? 1000 : 100) : event.key === 'Home' ? -duration.value : duration.value
  if (action === 'seek') emit('seek', clampTime(props.playheadMs + delta, duration.value))
  else if (props.range) {
    const range = adjustRange(props.range, duration.value, action, delta)
    emit('range', range)
    if (action !== 'move') emit('trim', action === 'start' ? range.startMs : range.endMs, action)
  }
}
</script>

<template>
  <div class="timeline" role="group" :aria-label="label">
    <div class="timeline-tools">
      <span class="timeline-position">{{ formatTimecode(playheadMs) }} <span class="muted">/ {{ formatTimecode(durationMs) }}</span></span>
      <div class="timeline-actions">
        <UiButton variant="icon" size="small" title="向前浏览时间轴" aria-label="向前浏览时间轴" :disabled="offset===0" @click="shiftWindow(-1)"><ChevronLeft :size="14" /></UiButton>
        <UiButton variant="icon" size="small" title="向后浏览时间轴" aria-label="向后浏览时间轴" :disabled="viewEnd>=duration" @click="shiftWindow(1)"><ChevronRight :size="14" /></UiButton>
        <UiButton variant="icon" size="small" title="缩小时间轴" aria-label="缩小时间轴" :disabled="span>=duration" @click="changeZoom(2)"><Minus :size="14" /></UiButton>
        <UiButton variant="icon" size="small" title="放大时间轴" aria-label="放大时间轴" :disabled="!canZoomIn" @click="changeZoom(.5)"><Plus :size="14" /></UiButton>
        <UiButton size="small" variant="ghost" :disabled="span>=duration" @click="showAll">全片</UiButton>
      </div>
    </div>
    <div ref="track" class="timeline-track" @wheel="zoomFromWheel" @gesturestart="beginPinch" @gesturechange="zoomFromPinch" @gestureend="finishPinch"
      @pointermove="move" @pointerup="finish" @pointercancel="finish" @lostpointercapture="finish">
      <div class="timeline-ruler" role="slider" aria-label="时间轴播放位置" :aria-valuemin="0" :aria-valuemax="duration" :aria-valuenow="Math.round(playheadMs)" :aria-valuetext="formatTimecode(playheadMs)" tabindex="0" @pointerdown="begin($event,'seek')" @keydown="nudge($event,'seek')">
        <span v-for="tick in ticks" :key="tick" class="timeline-tick" :class="{ 'tick-end':percentage(tick)>87 }" :style="{left:percentage(tick)+'%'}">{{ formatTimecode(tick) }}</span>
      </div>
      <div class="timeline-lane" @pointerdown.self="begin($event,'seek')">
        <button v-for="clip in viewedClips" :key="clip.id" type="button" class="timeline-clip" :class="{ current:activeId===clip.id || selectedId===clip.id }"
          :style="box(clip)" :aria-label="'定位字幕 '+formatTimecode(clip.startMs)+' '+clip.text" :title="clip.text" @click="emit('select',clip.id)" @dblclick="emit('edit',clip.id)">
          {{ clip.text }}
        </button>
        <div v-if="range && range.endMs>offset && range.startMs<viewEnd" class="timeline-selection" :style="box(range)">
          <button class="timeline-range-body" type="button" aria-label="移动选定区间" :title="rangeText || '拖动整个区间'" @pointerdown="begin($event,'move')" @keydown="nudge($event,'move')" @dblclick="selectedId && emit('edit',selectedId)">{{ rangeText || '选定区间' }}</button>
        </div>
        <button v-if="range && inView(range.startMs)" class="timeline-handle start" type="button" role="slider" aria-label="截取起点" :aria-valuemin="0" :aria-valuemax="range.endMs-1" :aria-valuenow="range.startMs" :aria-valuetext="formatTimecode(range.startMs)" :style="{left:percentage(range.startMs)+'%'}" @pointerdown="begin($event,'start')" @keydown="nudge($event,'start')" />
        <button v-if="range && inView(range.endMs)" class="timeline-handle end" type="button" role="slider" aria-label="截取终点" :aria-valuemin="range.startMs+1" :aria-valuemax="duration" :aria-valuenow="range.endMs" :aria-valuetext="formatTimecode(range.endMs)" :style="{left:percentage(range.endMs)+'%'}" @pointerdown="begin($event,'end')" @keydown="nudge($event,'end')" />
      </div>
      <i v-if="inView(playheadMs)" class="timeline-playhead" aria-hidden="true" :style="{ left:percentage(playheadMs)+'%' }" />
    </div>
  </div>
</template>

<style scoped>
.timeline { min-width:0; display:grid; gap:5px; }
.timeline-tools,.timeline-actions { display:flex; align-items:center; gap:3px; min-width:0; }
.timeline-tools { justify-content:space-between; flex-wrap:wrap; }
.timeline-position { font-size:.79rem; font-variant-numeric:tabular-nums; white-space:nowrap; }
.timeline-actions { margin-left:auto; }
.timeline-actions :deep(.icon) { width:26px; min-width:26px; height:25px; min-height:25px; padding:0; }
.timeline-track { position:relative; min-width:0; border:1px solid var(--border); border-radius:7px; background:var(--soft); user-select:none; touch-action:none; isolation:isolate; }
.timeline-ruler { height:24px; color:var(--muted); position:relative; cursor:crosshair; border-bottom:1px solid var(--border); outline-offset:-2px; border-radius:6px 6px 0 0; }
.timeline-tick { position:absolute; bottom:0; font-size:.7rem; font-variant-numeric:tabular-nums; border-left:1px solid var(--strong-border); padding-left:3px; pointer-events:none; white-space:nowrap; }
.timeline-tick.tick-end { transform:translateX(-100%); border-left:0; border-right:1px solid var(--strong-border); padding:0 3px 0 0; }
.timeline-lane { position:relative; height:39px; cursor:crosshair; }
.timeline-clip,.timeline-selection { position:absolute; top:5px; bottom:5px; min-width:0; border-radius:4px; white-space:nowrap; }
.timeline-clip { color:var(--accent-ink); background:var(--accent-wash); border:1px solid var(--border); padding:4px; text-align:left; overflow:hidden; text-overflow:ellipsis; font-size:.77rem; cursor:pointer; }
.timeline-clip:is(:hover,:focus-visible,.current) { z-index:1; border-color:var(--accent); }
.timeline-selection { z-index:2; background:var(--accent-wash); border:1px solid var(--accent); color:var(--accent-ink); overflow:hidden; }
.timeline-range-body { width:100%; height:100%; padding:0 7px; font-size:.77rem; text-align:left; cursor:grab; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.timeline-range-body:active { cursor:grabbing; }
.timeline-handle { position:absolute; z-index:4; top:1px; bottom:1px; width:11px; border-radius:4px; background:var(--accent-fill); color:var(--on-accent); cursor:ew-resize; }
.timeline-handle::after { content:""; position:absolute; inset:11px 4px; border-left:1px solid currentColor; border-right:1px solid currentColor; }
.timeline-handle.start { transform:translateX(-75%); }
.timeline-handle.end { transform:translateX(-25%); }
.timeline-playhead { z-index:3; pointer-events:none; position:absolute; top:0; bottom:0; width:1px; background:var(--accent-ink); }
.timeline-playhead::before { content:""; display:block; width:7px; height:7px; margin-left:-3px; background:var(--accent-ink); clip-path:polygon(0 0,100% 0,100% 40%,50% 100%,0 40%); }
</style>
