<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText } from '../../api/http'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useNotices } from '../../stores/notices'
import type { Video } from '../../types/model'
import { onlineShare } from './onlineShare'

const props = defineProps<{ folderId?: string; existing?: Video }>()
const emit = defineEmits<{ saved: [video: Video, openAtMs?: number] }>()
const open = defineModel<boolean>({ required: true })
const notices = useNotices()
const link = ref('')
const title = ref('')
const expand = ref(true)
const lookup = ref(false)
const busy = ref(false)
const error = ref('')
const share = computed(() => onlineShare(link.value))
const needsTitle = computed(() => share.value?.readTitle && !title.value.trim())
watch(share,(value,old) => {
  if (!title.value || title.value===old?.title) title.value=value?.title || ''
  lookup.value=false
})
watch(open, () => {
  link.value = title.value = error.value = ''
  expand.value = true
})

async function submit() {
  if (busy.value || !link.value.trim()) return
  busy.value = true
  error.value = ''
  try {
    const result = props.existing
      ? { video: await api<Video>('/videos/' + props.existing.id + '/online-link', { method:'PUT', body:{ link:link.value } }), created:false }
      : await api<{ video:Video; created:boolean; openAtMs?:number }>('/library/online-videos', { method:'POST', body:{
          folderId:props.folderId, link:link.value, title:title.value.trim(),
          expandShortLink:!!share.value?.short && expand.value,
          readTitle:!!needsTitle.value && (share.value?.short ? expand.value : lookup.value),
        } })
    notices.show(props.existing ? '视频链接已更新' : result.created ? '已添加到资料库' : '此文件夹已有该视频，已打开原记录')
    open.value = false
    emit('saved', result.video, 'openAtMs' in result ? result.openAtMs : undefined)
  } catch (e) { error.value = errorText(e) }
  finally { busy.value = false }
}
</script>

<template>
  <UiDialog v-model="open" :title="existing ? '补充完整链接' : '添加视频链接'" :busy="busy">
    <form class="form-stack" @submit.prevent="submit">
      <p class="muted">{{ existing ? '粘贴同一视频的完整网址。已有字幕和笔记会保留。' : '支持哔哩哔哩、抖音、YouTube 和 Vimeo。只保存链接，不下载视频。' }}</p>
      <p v-if="link.includes('vimeo.com/')" class="muted">非公开分享链接中的访问码会随网址保存，请勿分享给无权查看的人。</p>
      <label>视频链接<textarea v-model="link" required maxlength="4096" rows="3" placeholder="粘贴 https:// 视频网址或分享文本" :readonly="busy" @input="error=''" @keydown.ctrl.enter.prevent="submit" @keydown.meta.enter.prevent="submit" /></label>
      <template v-if="!existing">
        <label>视频名称（选填）<input v-model="title" :readonly="busy" maxlength="200" placeholder="默认使用平台和视频编号" /></label>
        <label v-if="share?.short" class="expand-choice"><input type="checkbox" v-model="expand" :disabled="busy" />访问原平台展开短链接{{ needsTitle ? '并读取公开标题' : '' }}</label>
        <label v-else-if="needsTitle" class="expand-choice"><input type="checkbox" v-model="lookup" :disabled="busy" />从原平台读取公开标题</label>
      </template>
      <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      <div class="dialog-footer">
        <UiButton :disabled="busy" @click="open=false">取消</UiButton>
        <UiButton type="submit" variant="primary" :disabled="!link.trim() || busy">{{ busy ? '正在保存…' : existing ? '保存链接' : '添加并打开' }}</UiButton>
      </div>
    </form>
  </UiDialog>
</template>

<style scoped>
.form-stack .expand-choice { display:flex; align-items:center; gap:8px; font-weight:400 }
textarea { resize:vertical; overflow-wrap:anywhere }
</style>
