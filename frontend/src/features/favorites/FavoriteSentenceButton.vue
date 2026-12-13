<script setup lang="ts">
import { computed, watch } from 'vue'
import { Star } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { useNotices } from '../../stores/notices'
import { useSentenceFavorites } from './sentenceFavorites'

const props = defineProps<{
  segmentId?: string
  revision?: number
  videoId?: string
  contextId?: string
  iconOnly?: boolean
}>()
const favorites = useSentenceFavorites()
const notices = useNotices()
const target = computed(() => props.contextId ? { contextId:props.contextId } :
  props.segmentId && props.revision ? { segmentId:props.segmentId, revision:props.revision, videoId:props.videoId } : undefined)
const saved = computed(() => props.contextId ? favorites.hasContext(props.contextId) : !!props.segmentId && favorites.has(props.segmentId))
const label = computed(() => saved.value ? '取消收藏台词' : '收藏台词')

watch([() => props.videoId, () => props.contextId], ([videoId, contextId]) => {
  if (contextId) void favorites.ensureContext(contextId).catch(() => {})
  else if (videoId) void favorites.ensureVideo(videoId).catch(() => {})
}, { immediate:true })

async function toggle() {
  if (!target.value) return
  try {
    const active = await favorites.toggle(target.value)
    if (active !== undefined) notices.show(active ? '已收藏台词' : '已取消收藏台词')
  } catch (error) { notices.failed(error) }
}
</script>

<template>
  <UiButton v-if="target" :variant="iconOnly ? 'icon' : 'ghost'" size="small"
    :class="{ 'sentence-saved': saved }" :aria-label="label" :title="label" :aria-pressed="saved"
    :disabled="favorites.isPending(target)" @click.stop="toggle">
    <Star :size="15" :fill="saved ? 'currentColor' : 'none'" />
    <template v-if="!iconOnly">{{ saved ? '已收藏台词' : '收藏台词' }}</template>
  </UiButton>
</template>

<style scoped>
.sentence-saved { color:#916312; }
[data-theme="dark"] .sentence-saved { color:#f3c85f; }
</style>
