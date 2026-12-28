<script setup lang="ts">
import { ref, watch } from 'vue'

const props=defineProps<{page:number; size:number; total:number; busy:boolean}>()
const emit=defineEmits<{next:[]}>()
const target=ref<HTMLElement>()
// Re-observe after each batch so tall screens fill without requiring a scroll.
// The button also works with a keyboard and without IntersectionObserver.
watch([target,()=>props.busy,()=>props.page],([el,busy],_,cleanup)=>{
  if (!el || busy || typeof IntersectionObserver==='undefined') return
  let current=true
  const observer=new IntersectionObserver(entries=>{
    if (current && entries.some(row=>row.isIntersecting) && !props.busy) {
      observer.disconnect()
      emit('next')
    }
  },{rootMargin:'0px 0px 120px'})
  observer.observe(el)
  cleanup(()=>{current=false;observer.disconnect()})
},{flush:'post'})
</script>
<template>
  <button v-if="page*size<total || (busy && page>1)" ref="target" class="more-rows" type="button" :disabled="busy"
    @click="emit('next')">{{ busy?'正在加载…':'加载更多' }}</button>
</template>
<style scoped>
.more-rows { display:block; grid-column:1/-1; flex:none; width:100%; color:var(--muted); font-size:.84rem; padding:10px; border-radius:6px }
.more-rows:hover { color:var(--accent-ink); background:var(--hover) }
</style>
