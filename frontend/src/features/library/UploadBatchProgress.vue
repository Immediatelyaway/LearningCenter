<script setup lang="ts">
import { computed, ref } from 'vue'
import { Square } from 'lucide-vue-next'
import { useUploads } from '../../stores/uploads'
import { errorText } from '../../api/http'
import { fileSize } from '../../app/format'
import UiButton from '../../components/UiButton.vue'
import UploadPanel from './UploadPanel.vue'

const props = defineProps<{ keys: string[] }>()
const emit = defineEmits<{ close: []; stopping: [value: boolean] }>()
const uploads = useUploads()
const stopping = ref(false)
const error = ref('')
const items = computed(() => {
  const keys = new Set(props.keys)
  return uploads.items.filter(item => keys.has(item.key))
})
const totals = computed(() => items.value.reduce((sum,item) => ({
  total: sum.total+item.size, received: sum.received+item.confirmed,
}), {total:0,received:0}))
const percent = computed(() => Math.min(100, Math.floor(totals.value.received * 100 / Math.max(1, totals.value.total))))
const active = computed(() => items.value.some(item => item.status === 'uploading' || item.status === 'waiting'))
const canStop = computed(() => items.value.some(item => item.status !== 'cancelled' && item.status !== 'processing'))
const status = computed(() => {
  if (stopping.value) return '正在停止上传…'
  if (active.value) return '正在上传'
  if (items.value.every(item => item.status === 'processing')) return '上传完成'
  if (items.value.every(item => item.status === 'processing' || item.status === 'cancelled')) return '上传已停止'
  return '上传已暂停或遇到问题'
})
async function stop() {
  if (stopping.value || !canStop.value) return
  stopping.value = true
  emit('stopping',true)
  error.value = ''
  try { await uploads.cancelBatch(props.keys) }
  catch (failure) { error.value = errorText(failure) }
  finally {
    stopping.value = false
    emit('stopping',false)
  }
}
</script>

<template>
  <div class="form-stack batch-transfer">
    <div class="batch-heading">
      <strong role="status">{{ status }}</strong>
      <span class="muted">{{ fileSize(totals.received) }} / {{ fileSize(totals.total) }} · {{ percent }}%</span>
    </div>
    <progress :value="percent" max="100" aria-label="本次上传进度" />
    <UploadPanel :items="items" compact />
    <p v-if="error" class="error-text" role="alert">{{ error }}</p>
    <div class="dialog-footer">
      <UiButton :disabled="stopping || !canStop" variant="danger" @click="stop"><Square :size="14" /> 停止上传</UiButton>
      <UiButton :disabled="stopping" variant="primary" @click="emit('close')">{{ active ? '关闭（后台上传）' : '关闭进度' }}</UiButton>
    </div>
  </div>
</template>

<style scoped>
.batch-transfer { min-width:0; gap:10px; }
.batch-heading { display:flex; justify-content:space-between; align-items:baseline; gap:8px; flex-wrap:wrap; }
.batch-heading span { font-size:.88rem; font-variant-numeric:tabular-nums; }
.batch-transfer progress { width:100%; }
</style>
