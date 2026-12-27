<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ChevronLeft, ChevronRight, RotateCw } from 'lucide-vue-next'

const router = useRouter()
const state = ref(history.state)
onUnmounted(router.afterEach(() => { state.value = history.state }))
function reload() { window.location.reload() }
</script>

<template>
  <div class="desktop-nav" role="group" aria-label="页面导航">
    <button type="button" title="后退" aria-label="后退" :disabled="!state?.back" @click="router.back()"><ChevronLeft :size="17"/></button>
    <button type="button" title="前进" aria-label="前进" :disabled="!state?.forward" @click="router.forward()"><ChevronRight :size="17"/></button>
    <button type="button" title="刷新" aria-label="刷新" @click="reload"><RotateCw :size="14"/></button>
  </div>
</template>

<style scoped>
.desktop-nav { display:flex; align-items:center; gap:1px; margin-inline-start:auto; color:var(--muted) }
button { display:grid; place-items:center; width:28px; height:30px; border-radius:7px; transition:background .12s,color .12s }
button:enabled:hover,button:focus-visible { background:var(--hover); color:var(--text) }
button:disabled { opacity:.34; cursor:default }
.rail-primary .desktop-nav { flex-direction:column; margin:6px auto; border-top:1px solid var(--border); padding-top:9px }
.rail-primary button { width:34px; height:32px }
@media(max-width:720px) { .rail-primary .desktop-nav { display:none } }
@media(prefers-reduced-motion:reduce) { button { transition:none } }
</style>
