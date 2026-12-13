<script setup lang="ts">
import { computed } from 'vue'
import { ArrowDown, ArrowDownUp, ArrowUp } from 'lucide-vue-next'
import { nextTableSort } from './tableSorting'

const props=defineProps<{ label:string; column?:string; order?:string; width?:number; first?:'asc'|'desc' }>()
const emit=defineEmits<{ sort:[order:string]; resize:[width:number]; resized:[] }>()
const direction=computed(() => props.column && props.order?.split(',')[0]===props.column
  ? (props.order.endsWith(',desc') ? 'descending' : 'ascending') : undefined)
const minimum=72, maximum=820
let drag: { pointer:number; x:number; width:number } | undefined
function setWidth(value:number) { emit('resize',Math.round(Math.min(maximum,Math.max(minimum,value)))) }
function start(event:PointerEvent) {
  if (event.button!==0) return
  const handle=event.currentTarget as HTMLElement
  const width=handle.closest('th')?.getBoundingClientRect().width
  if (!width) return
  drag={pointer:event.pointerId,x:event.clientX,width}
  handle.setPointerCapture(event.pointerId)
}
function move(event:PointerEvent) {
  if (drag?.pointer===event.pointerId) setWidth(drag.width+event.clientX-drag.x)
}
function stop(event:PointerEvent) {
  if (drag?.pointer===event.pointerId) { drag=undefined; emit('resized') }
}
function keyResize(event:KeyboardEvent) {
  if (event.key!=='ArrowLeft' && event.key!=='ArrowRight') return
  event.preventDefault()
  event.stopPropagation()
  const width=(event.currentTarget as HTMLElement).closest('th')?.getBoundingClientRect().width ?? props.width ?? minimum
  setWidth(width+(event.key==='ArrowRight' ? 16 : -16))
  emit('resized')
}
</script>

<template>
  <th scope="col" class="shared-table-head" :class="{'resizable-heading':width!==undefined}" :aria-sort="direction">
    <button v-if="column" type="button" class="table-sort" @click="emit('sort',nextTableSort(order || '',column,first))">
      <span>{{ label }}</span>
      <component :is="direction==='ascending' ? ArrowUp : direction==='descending' ? ArrowDown : ArrowDownUp" :size="13" aria-hidden="true" />
    </button>
    <slot v-else>{{ label }}</slot>
    <span v-if="width!==undefined" class="table-resize-grip" role="separator" tabindex="0" aria-orientation="vertical"
      :aria-label="'调整'+label+'列宽'" :aria-valuemin="minimum" :aria-valuemax="maximum" :aria-valuenow="width"
      @click.stop @pointerdown.stop.prevent="start" @pointermove="move" @lostpointercapture="stop" @keydown="keyResize" />
  </th>
</template>
