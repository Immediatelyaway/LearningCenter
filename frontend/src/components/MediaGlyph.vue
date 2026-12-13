<script setup lang="ts">
withDefaults(defineProps<{ audio?: boolean; size?: number }>(), { size: 22 })

// The symbol is cut out of the file, so striped and selected rows show through.
const sheet = 'M6.5 2H13v5a2 2 0 0 0 2 2h5v10.5a2.5 2.5 0 0 1-2.5 2.5h-11A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2Z'
const play = 'M10 11.3a.7.7 0 0 1 1.05-.6l5.1 3.05a.7.7 0 0 1 0 1.2L11.05 18a.7.7 0 0 1-1.05-.6Z'
const audioBars = [3, 6, 9, 5, 3].map((height, i) =>
  `M${7.2 + i*2.4} ${14.5 - height/2}a.7.7 0 0 1 .7.7v${height-1.4}a.7.7 0 0 1-1.4 0v-${height-1.4}a.7.7 0 0 1 .7-.7Z`
).join('')
</script>

<template>
  <svg class="media-glyph" :data-kind="audio ? 'audio' : 'video'" :width="size" :height="size"
       viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" focusable="false">
    <path fill-rule="evenodd" :d="sheet + (audio ? audioBars : play)" />
    <path d="M14.5 2.35V7a.5.5 0 0 0 .5.5h4.65Z" />
  </svg>
</template>

<style scoped>
.media-glyph { display: block; flex: none; color: var(--text); }
</style>
