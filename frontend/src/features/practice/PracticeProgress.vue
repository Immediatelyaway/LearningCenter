<script setup lang="ts">
import { computed } from 'vue'
const props=defineProps<{ done:number; total:number }>()
const percent=computed(()=>{
  if (!props.total || !props.done) return '0%'
  if (props.done>=props.total) return '100%'
  const rate=props.done/props.total*100
  if (rate<1) return Number(rate.toFixed(2))+'%'
  return Math.min(99,Math.round(rate))+'%'
})
</script>
<template>
  <div class="progress-line muted" :title="'已完成 '+done+' / '+total+' 题'">
    <span aria-live="polite">已完成 {{ percent }}</span>
    <progress aria-label="答题进度" :aria-valuetext="percent" :value="done" :max="total || 1"/>
    <slot/>
  </div>
</template>
<style scoped>
.progress-line { grid-column:1/-1; display:flex; gap:clamp(7px,1.35vw,14px); align-items:center; font-variant-numeric:tabular-nums; font-size:.83rem; white-space:nowrap }
progress { flex:1; min-width:24px; height:5px }
</style>
