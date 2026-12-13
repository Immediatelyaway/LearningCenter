<script lang="ts">
export type StudyLayout = {
  position: 'left' | 'right' | 'top' | 'bottom'
  playerRatio: number
  sidebarHeight: number
}
</script>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowDown, ArrowLeft, ArrowRight, ArrowUp, GripVertical, Play, RotateCcw } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'

type Position = StudyLayout['position']
const props = defineProps<{ layout: StudyLayout }>()
const emit = defineEmits<{ apply: [layout: StudyLayout] }>()
const open = defineModel<boolean>({ required: true })

const defaultLayout: StudyLayout = { position:'right', playerRatio:64, sidebarHeight:300 }
const positions = [
  { key:'top', label:'上方', icon:ArrowUp },
  { key:'left', label:'左侧', icon:ArrowLeft },
  { key:'right', label:'右侧', icon:ArrowRight },
  { key:'bottom', label:'下方', icon:ArrowDown },
] as const

const ratioLimits = { min:46, max:77 }
const heightLimits = { min:175, max:620 }
const previewHeight = { min:.23, max:.60 }

function clamp(value: number, fallback: number, limits: { min: number; max: number }) {
  return Number.isFinite(value) ? Math.min(limits.max, Math.max(limits.min, Math.round(value))) : fallback
}

const draft = ref<StudyLayout>({ ...defaultLayout })
const dragging = ref(false)
const hoverPosition = ref<Position>()
const preview = ref<HTMLElement>()

watch(open, active => {
  if (active) {
    draft.value = {
      position:props.layout.position,
      playerRatio:clamp(props.layout.playerRatio, defaultLayout.playerRatio, ratioLimits),
      sidebarHeight:clamp(props.layout.sidebarHeight, defaultLayout.sidebarHeight, heightLimits),
    }
  }
  finishDragging()
}, { immediate:true })

const vertical = computed(() => draft.value.position === 'top' || draft.value.position === 'bottom')
const size = computed({
  get: () => vertical.value ? draft.value.sidebarHeight : draft.value.playerRatio,
  set: value => {
    if (vertical.value) draft.value.sidebarHeight = clamp(value, defaultLayout.sidebarHeight, heightLimits)
    else draft.value.playerRatio = clamp(value, defaultLayout.playerRatio, ratioLimits)
  },
})
const limits = computed(() => vertical.value ? heightLimits : ratioLimits)
const sizeLabel = computed(() => vertical.value ? '侧栏高度' : '播放器占比')
const sizeText = computed(() => size.value + (vertical.value ? ' px' : '%'))
const sidebarFraction = computed(() => {
  const relativeHeight = (draft.value.sidebarHeight - heightLimits.min) / (heightLimits.max - heightLimits.min)
  return previewHeight.min + relativeHeight * (previewHeight.max - previewHeight.min)
})
const previewStyle = computed(() => ({
  '--preview-player-width':draft.value.playerRatio + '%',
  '--preview-sidebar-height':sidebarFraction.value * 100 + '%',
}))

function choose(position: Position) {
  draft.value.position = position
  finishDragging()
}
function startDragging(event: DragEvent) {
  if (!event.dataTransfer) return
  event.dataTransfer.setData('application/x-study-layout-panel','sidebar')
  event.dataTransfer.effectAllowed = 'move'
  dragging.value = true
}
function hover(event: DragEvent, position: Position) {
  if (!dragging.value) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
  hoverPosition.value = position
}
function leave(event: DragEvent, position: Position) {
  if (event.relatedTarget instanceof Node && (event.currentTarget as HTMLElement).contains(event.relatedTarget)) return
  if (hoverPosition.value === position) hoverPosition.value = undefined
}
function drop(event: DragEvent, position: Position) {
  if (!dragging.value) return
  event.preventDefault()
  if (event.dataTransfer?.getData('application/x-study-layout-panel') === 'sidebar') choose(position)
  finishDragging()
}
function finishDragging() {
  dragging.value = false
  hoverPosition.value = undefined
}

let resize: { pointer: number; origin: number; previewSize: number; value: number } | undefined
function beginResize(event: PointerEvent) {
  if (event.button !== 0 || !preview.value) return
  const bounds = preview.value.getBoundingClientRect()
  const previewSize = vertical.value ? bounds.height : bounds.width
  if (!previewSize) return
  resize = {
    pointer:event.pointerId, origin:vertical.value ? event.clientY : event.clientX, previewSize, value:size.value,
  }
  const divider = event.currentTarget as HTMLElement
  divider.setPointerCapture(event.pointerId)
}
function moveResize(event: PointerEvent) {
  if (!resize || resize.pointer !== event.pointerId) return
  const direction = draft.value.position === 'left' || draft.value.position === 'bottom' ? -1 : 1
  const travel = ((vertical.value ? event.clientY : event.clientX) - resize.origin) / resize.previewSize
  const multiplier = vertical.value ? (heightLimits.max - heightLimits.min) / (previewHeight.max - previewHeight.min) : 100
  size.value = resize.value + travel * direction * multiplier
}
function finishResize() { resize = undefined }
function resizeKeys(event: KeyboardEvent) {
  if (event.key === 'Home' || event.key === 'End') {
    event.preventDefault()
    size.value = event.key === 'Home' ? limits.value.min : limits.value.max
    return
  }
  const previous = vertical.value ? 'ArrowUp' : 'ArrowLeft'
  const next = vertical.value ? 'ArrowDown' : 'ArrowRight'
  if (event.key !== previous && event.key !== next) return
  event.preventDefault()
  const direction = draft.value.position === 'left' || draft.value.position === 'bottom' ? -1 : 1
  size.value += (event.key === next ? 1 : -1) * direction * (vertical.value ? 20 : 2)
}
function reset() {
  draft.value = { ...defaultLayout }
}
function apply() {
  emit('apply', { ...draft.value })
  open.value = false
}
</script>

<template>
  <UiDialog v-model="open" title="更改布局" description="拖动侧栏到播放器四周，也可以直接点选方向。" wide>
    <form class="layout-form" @submit.prevent="apply">
      <div class="layout-map" role="group" aria-label="侧栏位置" :class="{ 'is-dragging':dragging }">
        <button
          v-for="position in positions" :key="position.key" type="button" class="position-button"
          :class="[position.key, { 'is-hovered':hoverPosition===position.key }]" :style="{ gridArea:position.key }"
          :aria-label="'侧栏放在'+position.label" :aria-pressed="draft.position===position.key"
          @click="choose(position.key)" @dragover="hover($event,position.key)" @dragleave="leave($event,position.key)" @drop="drop($event,position.key)"
        >
          <component :is="position.icon" :size="15" aria-hidden="true" />
          {{ position.label }}
        </button>
        <div ref="preview" class="layout-preview" :class="'preview-'+draft.position" :style="previewStyle" role="group" aria-label="布局预览">
          <div class="preview-player">
            <Play :size="25" aria-hidden="true" />
            <span>播放器</span>
            <i aria-hidden="true" />
          </div>
          <div
            class="preview-divider" role="separator" tabindex="0" :aria-label="'调整'+sizeLabel"
            :aria-orientation="vertical ? 'horizontal' : 'vertical'"
            :aria-valuemin="limits.min" :aria-valuemax="limits.max" :aria-valuenow="size" :aria-valuetext="sizeText"
            @pointerdown="beginResize" @pointermove="moveResize" @lostpointercapture="finishResize"
            @pointerup="finishResize" @pointercancel="finishResize" @keydown="resizeKeys"
          ><i /></div>
          <div class="preview-sidebar" draggable="true" title="拖动侧栏" @dragstart="startDragging" @dragend="finishDragging">
            <div><GripVertical :size="15" aria-hidden="true" /><span>侧栏</span></div>
            <small>简介 · 字幕</small>
          </div>
        </div>
      </div>
      <label class="layout-dimensions">
        <span>{{ sizeLabel }}</span>
        <output>{{ sizeText }}</output>
        <input v-model.number="size" type="range" :min="limits.min" :max="limits.max" :aria-label="sizeLabel" />
      </label>
      <div class="dialog-footer layout-footer">
        <UiButton class="layout-reset" variant="ghost" @click="reset"><RotateCcw :size="15" /> 恢复默认</UiButton>
        <UiButton @click="open=false">取消</UiButton>
        <UiButton type="submit" variant="primary">应用布局</UiButton>
      </div>
    </form>
  </UiDialog>
</template>

<style scoped>
.layout-form { display:grid; gap:16px; }
.layout-map {
  display:grid;
  grid-template-columns:clamp(38px,12%,60px) minmax(0,1fr) clamp(38px,12%,60px);
  grid-template-areas:". top ." "left preview right" ". bottom .";
  gap:5px;
}
.position-button {
  display:flex; justify-content:center; align-items:center; gap:4px; min-height:36px;
  border:1px solid transparent; border-radius:8px; color:var(--muted); padding:3px;
  font-size:.85rem; font-weight:530; white-space:nowrap;
}
.position-button.left,.position-button.right { flex-direction:column; }
.position-button:is([aria-pressed="true"],.is-hovered) { color:var(--accent-ink); background:var(--accent-wash); border-color:var(--strong-border); }
.position-button:hover:not([aria-pressed="true"]) { background:var(--hover); color:var(--text); }
.layout-map.is-dragging .position-button { border-style:dashed; border-color:var(--accent-fill); }
.layout-map.is-dragging .position-button.is-hovered { background:var(--accent-fill); color:var(--on-accent); }
.layout-preview {
  grid-area:preview; display:grid; grid-template-areas:"player divider sidebar";
  grid-template-columns:minmax(0,var(--preview-player-width)) 11px minmax(0,1fr);
  min-width:0; height:clamp(142px,33vw,220px); padding:5px;
  border:1px solid var(--border); border-radius:10px; background:var(--soft); overflow:hidden;
}
.layout-preview.preview-left {
  grid-template-areas:"sidebar divider player";
  grid-template-columns:minmax(0,1fr) 11px minmax(0,var(--preview-player-width));
}
.layout-preview.preview-top,.layout-preview.preview-bottom { grid-template-columns:minmax(0,1fr); }
.layout-preview.preview-top {
  grid-template-areas:"sidebar" "divider" "player";
  grid-template-rows:minmax(0,var(--preview-sidebar-height)) 11px minmax(0,1fr);
}
.layout-preview.preview-bottom {
  grid-template-areas:"player" "divider" "sidebar";
  grid-template-rows:minmax(0,1fr) 11px minmax(0,var(--preview-sidebar-height));
}
.preview-player,.preview-sidebar { display:flex; flex-direction:column; justify-content:center; align-items:center; gap:4px; min-width:0; min-height:0; border-radius:6px; overflow:hidden; font-size:.8rem; white-space:nowrap; }
.preview-player { position:relative; grid-area:player; background:#15151a; color:#eee; }
.preview-player svg { fill:currentColor; }
.preview-player i { position:absolute; bottom:6px; inset-inline:8px; height:2px; background:#3f3f48; border-radius:2px; }
.preview-player i::after { content:""; display:block; width:38%; height:100%; border-radius:2px; background:color-mix(in srgb,var(--accent-fill) 65%,white); }
.preview-sidebar { grid-area:sidebar; color:var(--accent-ink); border:1px solid var(--border); background:var(--accent-wash); cursor:grab; user-select:none; }
.preview-sidebar:active { cursor:grabbing; }
.preview-sidebar > div { display:flex; align-items:center; gap:3px; }
.preview-sidebar small { font-size:.71rem; color:inherit; }
.preview-top .preview-sidebar,.preview-bottom .preview-sidebar { flex-direction:row; flex-wrap:wrap; column-gap:8px; row-gap:0; }
.preview-divider { grid-area:divider; display:grid; place-items:center; cursor:col-resize; touch-action:none; border-radius:3px; }
.preview-divider i { width:2px; height:22px; border-radius:2px; background:var(--strong-border); pointer-events:none; }
.preview-divider:is(:hover,:focus-visible) i { background:var(--accent-fill); }
.preview-top .preview-divider,.preview-bottom .preview-divider { cursor:row-resize; }
.preview-top .preview-divider i,.preview-bottom .preview-divider i { width:22px; height:2px; }
.layout-dimensions { display:grid; grid-template-columns:1fr auto; align-items:center; gap:8px; font-size:.86rem; }
.layout-dimensions output { color:var(--muted); font-variant-numeric:tabular-nums; }
.layout-dimensions input { width:100%; grid-column:1 / -1; accent-color:var(--accent-fill); }
.layout-footer { flex-wrap:wrap; }
.layout-reset { margin-right:auto; }
@media (max-width:400px) {
  .layout-map { gap:3px; }
  .position-button { min-height:34px; font-size:.75rem; }
  .preview-sidebar small { display:none; }
}
</style>
