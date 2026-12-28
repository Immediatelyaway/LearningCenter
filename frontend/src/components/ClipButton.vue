<script setup lang="ts">
import { ref } from 'vue'
import { Clapperboard } from 'lucide-vue-next'
import { hasClip, type ClipSource } from './useMediaExcerpt'
import UiDialog from './UiDialog.vue'
import UiButton from './UiButton.vue'
import MediaExcerpt from './MediaExcerpt.vue'

defineProps<{source:ClipSource; text?:string|null; translation?:string|null}>()
const open=ref(false)
</script>
<template>
  <template v-if="hasClip(source)">
    <UiButton variant="icon" title="查看片段" aria-label="查看片段" aria-haspopup="dialog" @click="open=true"><Clapperboard :size="16"/></UiButton>
    <UiDialog v-if="open" v-model="open" title="台词片段" size="lg">
      <div class="clip-text">
        <strong v-if="text">{{ text }}</strong>
        <span v-if="translation" class="muted">{{ translation }}</span>
        <MediaExcerpt :source="source"/>
      </div>
    </UiDialog>
  </template>
</template>
<style scoped>
.clip-text { display:grid; gap:9px; min-width:0; line-height:1.6; overflow-wrap:anywhere }
</style>
