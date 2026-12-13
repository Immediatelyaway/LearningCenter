<script setup lang="ts">
import MediaGlyph from '../../components/MediaGlyph.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { isAudioFile, isSupportedMediaFile } from '../../app/mediaFiles'
import { Download, File, FileText, Image, LoaderCircle } from 'lucide-vue-next'
import { fileSize } from '../../app/format'
import UiDialog from '../../components/UiDialog.vue'
import { isTextFile, messageFileUrl } from './agentFiles'

const props = defineProps<{
  file?: File
  chatId?: string
  messageId?: string
  index?: number
  attachment?: { name: string; size: number; kind?: string }
}>()
const name = computed(()=>props.file?.name || props.attachment?.name || '附件')
const size = computed(()=>props.file?.size || props.attachment?.size || 0)
const video = computed(()=>props.attachment?.kind==='VIDEO' || (!props.attachment && isSupportedMediaFile(name.value) && !isAudioFile(name.value)))
const kind = computed(()=>props.attachment?.kind || (props.file?.type.startsWith('image/') ? 'IMAGE'
  : props.file && isTextFile(props.file) ? 'TEXT' : 'FILE'))
const audio = computed(()=>kind.value==='AUDIO' || isAudioFile(name.value) || props.file?.type.startsWith('audio/'))
const icon = computed(()=>kind.value==='IMAGE' ? Image : kind.value==='TEXT' ? FileText : File)
const remote = computed(()=>!video.value && props.chatId && props.messageId && props.index != null
  ? messageFileUrl(props.chatId,props.messageId,'attachments/'+props.index) : '')
const viewable = computed(()=>!!props.file || !!remote.value)
const open = ref(false)
const loading = ref(false)
const error = ref('')
const text = ref('')
const type = ref('')
const objectUrl = ref('')
let request: AbortController | undefined

function clear() {
  request?.abort()
  loading.value=false
  if (objectUrl.value) URL.revokeObjectURL(objectUrl.value)
  objectUrl.value=''
  text.value=''
  type.value=''
  error.value=''
}
watch(open,async value=>{
  clear()
  if (!value || !viewable.value) return
  const load = request = new AbortController()
  loading.value=true
  try {
    let blob: Blob
    if (props.file) blob=props.file
    else {
      const response=await fetch(remote.value+'?preview=true',{signal:load.signal})
      if (!response.ok) throw new Error('附件暂时无法打开。')
      blob=await response.blob()
    }
    if (load.signal.aborted) return
    if (blob.type.startsWith('text/') || props.file && isTextFile(props.file)) {
      const sample=await blob.slice(0,192*1024).text()
      if (!load.signal.aborted) {
        text.value=sample
        type.value='text'
      }
    } else {
      const formats = ['image/png','image/jpeg','image/webp','image/gif','image/avif','audio/wav','audio/x-wav','audio/mpeg','audio/ogg','audio/mp4','application/pdf']
      if (formats.includes(blob.type) || props.file && video.value) type.value=props.file && video.value ? 'video' : blob.type
      objectUrl.value=URL.createObjectURL(blob)
    }
  } catch(failure) {
    if (!load.signal.aborted) error.value=failure instanceof Error ? failure.message : '附件暂时无法打开。'
  } finally {
    if (!load.signal.aborted) loading.value=false
  }
})
onBeforeUnmount(clear)
</script>

<template>
  <component :is="viewable ? 'button':'span'" class="attachment-trigger" :type="viewable ? 'button' : undefined"
    :aria-label="viewable ? '预览 '+name : undefined" :title="name" @click="viewable && (open=true)">
    <MediaGlyph v-if="video || audio" :audio="audio" :size="17" />
    <component v-else :is="icon" :size="17" aria-hidden="true" />
    <span>{{ name }}</span>
    <small>{{ fileSize(size) }}</small>
  </component>
  <UiDialog v-if="viewable" v-model="open" :title="name" wide>
    <div class="attachment-preview" aria-live="polite">
      <span v-if="loading" class="attachment-loading"><LoaderCircle :size="17" /> 正在读取</span>
      <p v-else-if="error" role="alert">{{ error }}</p>
      <pre v-else-if="type==='text'">{{ text }}</pre>
      <img v-else-if="type.startsWith('image/')" :src="objectUrl" :alt="name" />
      <video v-else-if="type==='video'" :src="objectUrl" controls playsinline preload="metadata" />
      <audio v-else-if="type.startsWith('audio/')" :src="objectUrl" controls preload="metadata" />
      <iframe v-else-if="type==='application/pdf'" :src="objectUrl" :title="name" sandbox="" />
      <p v-else class="muted">此附件可下载后打开。</p>
    </div>
    <div v-if="remote || objectUrl" class="dialog-footer">
      <a class="ui-button default" :href="remote || objectUrl" :download="name"><Download :size="16" /> 下载附件</a>
    </div>
  </UiDialog>
</template>

<style scoped>
.attachment-trigger { display:inline-flex; align-items:center; min-width:0; max-width:100%; gap:7px; padding:3px 5px; color:var(--text); font-size:.8rem; }
button.attachment-trigger:hover { color:var(--accent-ink); }
.attachment-trigger span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.attachment-trigger :is(svg,small) { flex:none; color:var(--muted); }
.attachment-preview { min-height:70px; display:grid; place-items:center; }
.attachment-preview img,.attachment-preview video { max-width:100%; max-height:60dvh; object-fit:contain; border-radius:8px; }
.attachment-preview audio { width:min(100%,470px); }
.attachment-preview iframe { width:100%; height:60dvh; border:0; }
.attachment-preview pre { width:100%; max-height:60dvh; overflow:auto; white-space:pre-wrap; overflow-wrap:anywhere; }
.attachment-loading { display:flex; align-items:center; gap:6px; color:var(--muted); }
</style>
