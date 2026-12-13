<script setup lang="ts">
import { ref } from 'vue'
import MediaGlyph from './MediaGlyph.vue'

defineProps<{ url?: string | null; audio?: boolean }>()
const failed = ref('')
</script>

<template>
  <span class="context-cover" aria-hidden="true">
    <img v-if="url && url!==failed" :src="url" alt="" loading="lazy" @error="failed=url" />
    <MediaGlyph v-else :audio="audio" :size="20" />
  </span>
</template>

<style scoped>
.context-cover { width:clamp(66px,15vw,112px); aspect-ratio:16/9; display:grid; place-items:center; flex:none; overflow:hidden; border-radius:6px; }
.context-cover img { display:block; width:100%; height:100%; object-fit:cover; }
</style>
