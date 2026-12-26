<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText } from '../../api/http'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useNotices } from '../../stores/notices'
import type { Video } from '../../types/model'

const props = defineProps<{ folderId?: string; existing?: Video }>()
const emit = defineEmits<{ saved: [video: Video, openAtMs?: number] }>()
const open = defineModel<boolean>({ required: true })
const notices = useNotices()
const link = ref('')
const title = ref('')
const expand = ref(true)
const busy = ref(false)
const error = ref('')
const short = computed(() => /https?:\/\/(?:b23\.tv|v\.douyin\.com)\//i.test(link.value))
const suggestion = computed(() => link.value.match(/【([^】]{1,180})】/)?.[1]?.replace(/[-_ ]*哔哩哔哩$/, '') || '')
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
          folderId:props.folderId, link:link.value, title:title.value.trim() || suggestion.value,
          expandShortLink:short.value && expand.value,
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
      <p class="muted">{{ existing ? '在原站打开后，复制同一视频的完整网址。保留已有字幕和笔记。' : '支持哔哩哔哩、抖音、YouTube 和 Vimeo。受限视频请在原站登录并确认观看权限。仅保存链接，不下载视频。' }}</p>
      <p v-if="link.includes('vimeo.com/')" class="muted">非公开分享链接中的访问码会随网址保存，请勿分享给无权查看的人。</p>
      <label>视频链接<textarea v-model="link" required maxlength="4096" rows="3" placeholder="粘贴 https:// 视频网址或分享文本" @input="error=''" /></label>
      <template v-if="!existing">
        <label v-if="short" class="expand-choice"><input type="checkbox" v-model="expand" />访问平台展开短链接，以便在映语内播放</label>
        <label>视频名称（选填）<input v-model="title" maxlength="200" :placeholder="suggestion || '默认使用平台和视频编号'" /></label>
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
