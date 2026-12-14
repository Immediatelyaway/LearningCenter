<script setup lang="ts">
import { computed, ref, watchEffect } from 'vue'
import { desktopCover, readLocalCover } from '../app/localMedia'
import { useSession } from '../stores/session'
import type { Video } from '../types/model'
import MediaGlyph from './MediaGlyph.vue'

const props = defineProps<{
  item: Partial<Pick<Video, 'id' | 'coverUrl' | 'mediaKind' | 'localFileKey' | 'sizeBytes'>>
  preview?: string
  alt?: string
  size?: number
  duration?: string
  progress?: number
}>()
const session = useSession()
const holder = ref<HTMLElement>()
const local = ref<string>()
const failed = ref<string>()
const src = computed(() => props.preview || props.item.coverUrl || local.value)
const hasCover = computed(() => !!src.value && src.value !== failed.value)

watchEffect(onCleanup => {
  local.value = undefined
  failed.value = undefined
  const { localFileKey: key, mediaKind, sizeBytes, coverUrl } = props.item
  const account = session.user?.id
  const offline=import.meta.env.MODE==='apple' && props.item.id
  if ((!offline && (!desktopCover || !account || !key || !sizeBytes)) || !holder.value || mediaKind === 'AUDIO' || coverUrl || props.preview) return

  // Decode only visible local links. A late reply must not replace a new selection.
  let stale = false
  const observer = new IntersectionObserver(entries => {
    if (!entries.some(entry => entry.isIntersecting)) return
    observer.disconnect()
    const cover=offline
      ? import('../local/runtime').then(({invoke})=>invoke<string>('preview',{id:offline}))
      : readLocalCover(account!, key!, sizeBytes!)
    void cover.then(value => {
      if (!stale) local.value = value
    }).catch(() => { /* Keep the file glyph when the source is unavailable. */ })
  }, { rootMargin: '160px' })
  observer.observe(holder.value)
  onCleanup(() => { stale = true; observer.disconnect() })
})
</script>

<template>
  <div ref="holder" class="file-thumbnail" :class="{ 'no-cover': !hasCover }">
    <img v-if="hasCover" :src="src" :alt="alt || ''" loading="lazy" draggable="false" @error="failed=src" />
    <MediaGlyph v-else :audio="item.mediaKind==='AUDIO'" :size="size ?? 34" />
    <progress v-if="progress !== undefined" class="thumbnail-progress" :value="progress" max="100" aria-hidden="true" />
    <span v-if="duration" class="thumb-duration">{{ duration }}</span>
  </div>
</template>
