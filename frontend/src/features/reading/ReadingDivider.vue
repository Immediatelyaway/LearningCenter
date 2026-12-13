<script setup lang="ts">
import { ref } from 'vue'

const props=defineProps<{width:number; min:number; max:number; left:boolean; defaultWidth:number}>()
const emit=defineEmits<{resize:[width:number];commit:[]}>()
const drag=ref<{x:number; width:number; id:number}>()

function start(event:PointerEvent){
  if(!event.isPrimary || event.button!==0 || drag.value)return
  const handle=event.currentTarget as HTMLElement
  handle.setPointerCapture(event.pointerId)
  drag.value={x:event.clientX,width:props.width,id:event.pointerId}
}
function move(event:PointerEvent){
  const start=drag.value
  if(start?.id!==event.pointerId)return
  emit('resize',start.width+(event.clientX-start.x)*(props.left?1:-1))
}
function end(event:PointerEvent){
  if(drag.value?.id!==event.pointerId)return
  drag.value=undefined
  emit('commit')
}
function setWidth(width:number){
  emit('resize',width)
  emit('commit')
}
function key(event:KeyboardEvent){
  const step=(event.shiftKey?48:16)*(props.left?1:-1)
  switch(event.key){
    case 'ArrowLeft':setWidth(props.width-step);break
    case 'ArrowRight':setWidth(props.width+step);break
    case 'Home':setWidth(props.min);break
    case 'End':setWidth(props.max);break
    case 'Enter':setWidth(props.defaultWidth);break
    default:return
  }
  event.preventDefault()
  event.stopPropagation()
}
</script>

<template>
  <div class="reading-divider" :class="{dragging:drag}" role="separator" tabindex="0" aria-orientation="vertical"
    aria-label="调整阅读侧栏宽度" :aria-valuemin="min" :aria-valuemax="max" :aria-valuenow="width"
    :aria-valuetext="width+' 像素'" title="拖动调整宽度，双击恢复默认"
    @pointerdown.prevent="start" @pointermove="move" @lostpointercapture="end" @pointercancel="end"
    @dblclick="setWidth(defaultWidth)" @keydown="key"/>
</template>

<style scoped>
.reading-divider{position:relative;z-index:2;flex:0 0 11px;margin-inline:-5px;cursor:col-resize;touch-action:none;user-select:none;outline:none}
.reading-divider::before,.reading-divider::after{content:'';position:absolute;left:50%;top:0;transform:translateX(-50%);height:100%;width:1px;background:var(--border)}
.reading-divider::after{top:calc(50% - 16px);height:32px;width:3px;border-radius:4px;background:var(--strong-border)}
.reading-divider:is(:hover,:focus-visible,.dragging)::before{background:var(--accent-ink);width:2px}
.reading-divider:is(:hover,:focus-visible,.dragging)::after{background:var(--accent-ink)}
</style>
