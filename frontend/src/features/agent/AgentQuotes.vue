<script setup lang="ts">
import ClipButton from '../../components/ClipButton.vue'
import { Quote } from 'lucide-vue-next'
import { timestamp } from '../../app/format'

defineProps<{
  cues: { startMs: number; endMs?:number; text: string; translation: string; videoTitle: string; videoId: string; trackId: string }[]
  notes: { title: string; excerpt: string; videoId: string; startMs?: number; trackId: string }[]
}>()
</script>

<template>
  <ul v-if="cues.length" class="agent-quotes" aria-label="字幕引用">
    <li v-for="(cue,index) in cues" :key="cue.startMs+'-'+index">
      <RouterLink target="_blank" rel="noopener" v-if="cue.videoId" :to="{path:'/study/'+cue.videoId,query:{at:cue.startMs,track:cue.trackId || undefined}}"
        class="agent-cue-time" :aria-label="'定位到 '+timestamp(cue.startMs)">{{ timestamp(cue.startMs) }}</RouterLink>
      <span v-else class="agent-cue-time">{{ timestamp(cue.startMs) }}</span>
      <div><ClipButton :source="cue" :text="cue.text" :translation="cue.translation"/><small v-if="cue.videoTitle">{{ cue.videoTitle }}</small><p>{{ cue.text }}</p>
        <p v-if="cue.translation" class="muted">{{ cue.translation }}</p></div>
    </li>
  </ul>
  <ul v-if="notes.length" class="agent-quotes" aria-label="笔记引用">
    <li v-for="(note,index) in notes" :key="index">
      <Quote :size="16" aria-hidden="true" />
      <div>
        <RouterLink target="_blank" rel="noopener" v-if="note.videoId" :to="{path:'/study/'+note.videoId,query:{at:note.startMs,track:note.trackId || undefined}}" class="agent-cue-time">{{ note.title }}</RouterLink>
        <small v-else>{{ note.title }}</small>
        <p>{{ note.excerpt }}</p>
      </div>
    </li>
  </ul>
</template>

<style scoped>
.agent-quotes { margin:8px 0 0; padding:0; display:grid; gap:5px; list-style:none; color:var(--text); font-size:.89rem; }
.agent-quotes li { display:grid; grid-template-columns:auto minmax(0,1fr); align-items:baseline; gap:9px; padding:7px 9px; border-radius:7px; background:var(--soft); }
.agent-quotes small { color:var(--muted); }
.agent-quotes p { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; }
.agent-cue-time { color:var(--accent-ink); font-variant-numeric:tabular-nums; }
</style>
