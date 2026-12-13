<script setup lang="ts">
import MediaGlyph from '../../components/MediaGlyph.vue'
import { isAudioFile } from '../../app/mediaFiles'
import { Pause, Play, X } from 'lucide-vue-next'
import { useUploads } from '../../stores/uploads'
import { useNotices } from '../../stores/notices'
import { fileSize } from '../../app/format'
import UiButton from '../../components/UiButton.vue'

const uploads = useUploads()
const notices = useNotices()
type UploadItem = typeof uploads.items[number]
defineProps<{ items: UploadItem[]; compact?: boolean }>()
const emit = defineEmits<{ inspect: [taskId: string] }>()
const labels = { waiting: '等待上传', uploading: '上传中', paused: '已暂停', missing: '请选择原文件以续传', failed: '上传失败', processing: '已提交媒体处理', cancelled: '已取消' }

async function reconnect(item: UploadItem, event: Event) {
  const input = event.currentTarget as HTMLInputElement
  const file = input.files?.[0]
  if (file) try { await uploads.reconnect(item, file) } catch (error) { notices.failed(error) }
  input.value = ''
}
</script>

<template>
  <section :class="{'task-transfers':!compact}" aria-label="文件上传">
    <h2 v-if="!compact">文件上传</h2>
    <div v-for="item in items" :key="item.key" class="upload-item">
      <div class="item-glyph"><MediaGlyph :audio="isAudioFile(item.name)" /></div>
      <div class="upload-details">
        <strong>{{ item.name }}</strong>
        <small>{{ item.target }} · {{ labels[item.status] }} · {{ fileSize(item.confirmed) }} / {{ fileSize(item.size) }}</small>
        <progress v-if="item.status === 'uploading' || compact" :value="item.confirmed" :max="item.size" :aria-label="item.name + ' 上传进度'" />
        <small v-if="item.speed">{{ fileSize(item.speed) }}/秒 · 预计剩余 {{ Math.ceil((item.size - item.confirmed) / item.speed) }} 秒</small>
        <small v-if="item.error" class="error-text">{{ item.error }}</small>
      </div>
      <div v-if="!compact" class="upload-actions">
        <UiButton v-if="item.status === 'uploading'" variant="icon" title="暂停" aria-label="暂停" @click="uploads.pause(item)"><Pause :size="16" /></UiButton>
        <UiButton v-if="['paused', 'failed'].includes(item.status)" variant="icon" title="继续或重试" aria-label="继续或重试" @click="uploads.resume(item)"><Play :size="16" /></UiButton>
        <label v-if="item.status === 'missing'" class="ui-button default small">重新选文件<input type="file" class="sr-only" @change="reconnect(item, $event)" /></label>
        <UiButton v-if="item.status === 'processing' && item.taskId" variant="ghost" size="small" @click="emit('inspect', item.taskId)">查看任务</UiButton>
        <UiButton variant="icon" :title="['processing', 'cancelled'].includes(item.status) ? '移除记录' : '取消上传'" :aria-label="['processing', 'cancelled'].includes(item.status) ? '移除记录' : '取消上传'" @click="['processing', 'cancelled'].includes(item.status) ? uploads.remove(item) : uploads.cancel(item).catch(notices.failed)"><X :size="16" /></UiButton>
      </div>
    </div>
  </section>
</template>
