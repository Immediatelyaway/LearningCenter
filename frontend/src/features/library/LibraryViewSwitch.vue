<script setup lang="ts">
import { Grid2X2, List, ListTree } from 'lucide-vue-next'
import type { LibraryView } from './libraryViews'
const view = defineModel<LibraryView>({required:true})
const modes = [{ key:'grid', label:'图标视图', icon:Grid2X2 }, { key:'list', label:'列表视图', icon:List }, { key:'details', label:'详细视图', icon:ListTree }] as const
</script>

<template>
  <div class="segmented" aria-label="文件视图">
    <button v-for="mode in modes" :key="mode.key" type="button" :aria-label="mode.label" :title="mode.label" :aria-pressed="view===mode.key"
      :class="{selected:view===mode.key}" @click="view=mode.key"><component :is="mode.icon" :size="16" /></button>
  </div>
</template>
