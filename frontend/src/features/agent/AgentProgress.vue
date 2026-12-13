<script setup lang="ts">
import { LoaderCircle } from 'lucide-vue-next'
</script>

<template>
  <p class="agent-inline-status agent-running" role="status">
    <LoaderCircle :size="15" class="agent-spinner" aria-hidden="true" /><span><slot>正在处理任务</slot></span>
  </p>
</template>

<style scoped>
.agent-running { display:flex; align-items:center; gap:7px; margin:13px 0 8px; color:var(--muted); font-size:.84rem; }
.agent-running span { background:linear-gradient(105deg,var(--muted) 36%,var(--text) 48%,var(--accent-ink) 52%,var(--muted) 64%); background-size:275% 100%; background-clip:text; color:transparent; animation:agent-progress-glint 3s ease-in-out infinite; }
@keyframes agent-progress-glint { 0%,16% { background-position:100% 0; } 66%,100% { background-position:0 0; } }
.agent-spinner { flex:none; animation:agent-spin .95s linear infinite; }
@keyframes agent-spin { to { transform:rotate(360deg); } }
@media (prefers-reduced-motion:reduce) { .agent-spinner { animation:none; } .agent-running span { animation:none; background:none; color:var(--muted); } }
</style>
