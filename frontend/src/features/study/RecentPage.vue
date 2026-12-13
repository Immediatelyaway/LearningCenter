<script setup lang="ts">
import { useForeground } from '../../app/useForeground'
import { onUnmounted, ref, watch } from 'vue'
import { Clock3 } from 'lucide-vue-next'
import { api, query } from '../../api/http'
import { dateTime, timestamp } from '../../app/format'
import { useNotices } from '../../stores/notices'
import type { Page, StudyProgress } from '../../types/model'
import EmptyState from '../../components/EmptyState.vue'
import MediaThumbnail from '../../components/MediaThumbnail.vue'
import Pager from '../../components/Pager.vue'

const notices = useNotices()
const page = ref(1)
const size = 24
const result = ref<Page<StudyProgress>>({ items: [], total: 0 })
const loaded = ref(false)
let pending: AbortController | undefined
async function load() {
  pending?.abort()
  const request = pending = new AbortController()
  try {
    const next = await api<Page<StudyProgress>>('/study/recent'+query({page:page.value,size}), { signal:request.signal })
    if (!request.signal.aborted) result.value = next
  } catch (error) {
    if (!request.signal.aborted) notices.failed(error)
  } finally {
    if (!request.signal.aborted) loaded.value=true
  }
}
useForeground(load)
watch(page,load,{immediate:true})
onUnmounted(() => pending?.abort())
</script>
<template>
  <div class="page">
    <div class="page-heading"><div><h1>最近学习</h1><p>从上次的位置继续播放。</p></div></div>
    <div v-if="!loaded" class="loading-label muted">正在读取学习记录…</div>
    <EmptyState v-else-if="!result.items.length" :icon="Clock3" title="还没有学习记录"><RouterLink to="/library" class="ui-button primary">打开资料库</RouterLink></EmptyState>
    <div v-else class="file-grid recent-grid">
      <RouterLink v-for="item in result.items" :key="item.videoId" :to="{path:'/study/'+item.videoId,query:{back:'/recent'}}" class="file-card">
        <MediaThumbnail :item="item" :duration="timestamp(item.positionMs)+' / '+timestamp(item.durationMs)" />
        <div class="file-card-label"><div><strong>{{ item.title }}</strong><small>{{ dateTime(item.lastStudiedAt) }}</small></div></div>
        <progress :value="item.positionMs" :max="item.durationMs || 1" :aria-label="item.title+' 学习进度'" />
      </RouterLink>
    </div>
    <Pager v-model="page" :total="result.total" :size="size" />
  </div>
</template>
