<script setup lang="ts">
import { computed } from 'vue'
import { Folder } from 'lucide-vue-next'
import { folderIcons } from './folderIcons'

const props = withDefaults(defineProps<{ icon?: string | null; color?: string | null; size?: number }>(),{size:24})
const fill = computed(() => props.color && /^#[0-9a-f]{6}$/i.test(props.color) ? props.color : undefined)
const mark = computed(() => props.icon && Object.hasOwn(folderIcons,props.icon)
  ? folderIcons[props.icon as keyof typeof folderIcons].glyph : undefined)
const symbol = computed(() => props.icon?.startsWith('symbol:') ? props.icon.slice(7) : '')
const markColor = computed(() => {
  if (!fill.value) return 'var(--surface)'
  const value = parseInt(fill.value.slice(1),16)
  const channels = [value>>16,(value>>8)&255,value&255].map(channel => {
    const normalized = channel/255
    return normalized<=.04045 ? normalized/12.92 : ((normalized+.055)/1.055)**2.4
  })
  return .2126*channels[0]+.7152*channels[1]+.0722*channels[2] > .179 ? '#141517' : '#fff'
})
</script>

<template>
  <span class="folder-glyph" aria-hidden="true" :data-icon="icon || 'folder'" :data-color="fill"
    :style="{ '--folder-size':size+'px','--folder-fill':fill,'--folder-mark':markColor }">
    <Folder :size="size" fill="currentColor" :stroke-width="1.45" />
    <component v-if="mark" :is="mark" class="folder-mark" :size="size*.43" :stroke-width="2.1" />
    <span v-else-if="symbol" class="folder-symbol">{{ symbol }}</span>
  </span>
</template>

<style scoped>
.folder-glyph { display:inline-grid; place-items:center; position:relative; flex:none; inline-size:var(--folder-size); block-size:var(--folder-size); color:var(--folder-fill,var(--accent-ink)); background:none; }
.folder-mark,.folder-symbol { position:absolute; color:var(--folder-mark); transform:translateY(10%); }
.folder-symbol { max-width:90%; overflow:hidden; white-space:nowrap; font-size:calc(var(--folder-size)*.48); font-weight:700; line-height:1; }
</style>
