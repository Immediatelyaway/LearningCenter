<script setup lang="ts">
import { lite, embedded } from '../../app/edition'
import { computed, ref, watch } from 'vue'
import { FileText, Square, Upload, X } from 'lucide-vue-next'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import MediaGlyph from '../../components/MediaGlyph.vue'
import { fileSize } from '../../app/format'
import { desktopLocalMedia } from '../../app/localMedia'
import { isAudioFile } from '../../app/mediaFiles'
import { useUploads, type UploadLimits } from '../../stores/uploads'
import { useNotices } from '../../stores/notices'
import { useLibrary } from '../../stores/library'
import { useDocumentIntake } from '../reading/documentIntake'
import { isReadingFile } from '../reading/model'
import UploadBatchProgress from './UploadBatchProgress.vue'
import { resourceAccept, uploadIssue, splitResources, type UploadBatch } from './resourceFiles'

const batch = defineModel<UploadBatch>()
const saving = defineModel<boolean>('saving', {required: true})
const confirmUpload = computed({
  get: () => !!batch.value,
  set: open => { if (!open) batch.value = undefined },
})
const library = useLibrary()
const uploads = useUploads()
const notices = useNotices()
const openDocumentImport = useDocumentIntake()
const uploadFolderId = computed(() => batch.value?.folderId || library.tree.rootId)
const uploadFiles = ref<File[]>([])
const limits = ref<UploadLimits>()
const transfer = ref<InstanceType<typeof UploadBatchProgress>>()
const stoppingUpload = ref(false)
const uploadKeys = ref<string[]>([])

watch(batch, target => {
  uploadFiles.value = target ? [...target.files] : []
  uploadKeys.value = []
  if (target) void uploads.getLimits().then(result => { limits.value = result }).catch(notices.failed)
}, { immediate: true })

function validate(file: File) {
  return uploadIssue(file, limits.value?.maxFileBytes)
}

function appendUploads(event: Event) {
  const input = event.target as HTMLInputElement
  for (const file of input.files || []) uploadFiles.value.push(file)
  input.value = ''
}

async function startUpload() {
  if (saving.value || !uploadFolderId.value) return
  saving.value = true
  try {
    const target = batch.value
    if (!target) return
    const { documents, media } = splitResources(uploadFiles.value)
    const keys = media.length ? await uploads.enqueueBatch(media, uploadFolderId.value, target.title) : []
    if(documents.length){
      confirmUpload.value=false
      uploadFiles.value=[]
      if(keys.length)notices.show(keys.length+' 个音视频已加入上传队列')
      openDocumentImport(documents,{folderId:target.folderId})
      return
    }
    if (!keys.length) { notices.show('请选择可上传的视频或音频文件。',true); return }
    uploadKeys.value = keys
    uploadFiles.value = []
  } catch (error) { notices.failed(error) }
  finally { saving.value = false }
}
</script>

<template>
  <UiDialog v-model="confirmUpload" :title="embedded ? '导入副本' : desktopLocalMedia ? '上传副本' : '上传资源'" wide stable :busy="saving || stoppingUpload">
    <UploadBatchProgress v-if="uploadKeys.length" ref="transfer" :keys="uploadKeys" @stopping="stoppingUpload=$event" />
    <div v-else class="form-stack">
      <p class="muted">目标目录 · {{ batch?.title }}</p>
      <p v-if="embedded" class="muted">副本保存在这台电脑上。导入后可独立于原文件使用。</p>
      <p v-else-if="desktopLocalMedia" class="muted">此操作会上传副本。仅保存本地链接可使用「添加资源」。</p>
      <label class="upload-picker">
        <Upload :size="25" /><span>{{ uploadFiles.length ? '继续添加文件 · 已选 '+uploadFiles.length+' 个' : lite ? '选择视频或音频' : '选择视频、音频或文档' }}</span>
        <small><span v-if="!lite">文档 DOCX、PDF、Markdown、TXT · </span>视频 MP4、MOV、MKV、WebM、M4V · 音频 MP3、M4A、WAV、OGG、FLAC、AAC、Opus<span v-if="limits"> · 单文件上限 {{ fileSize(limits.maxFileBytes) }} · 配额 {{ fileSize(limits.quotaBytes) }}</span></small>
        <input type="file" class="sr-only" multiple :accept="resourceAccept" :disabled="saving" aria-label="添加文件" @change="appendUploads" />
      </label>
      <div v-for="(file,index) in uploadFiles" :key="index" class="pending-file">
        <FileText v-if="isReadingFile(file.name)" :size="18"/><MediaGlyph v-else :audio="isAudioFile(file.name)" :size="18" /> <strong>{{ file.name }}</strong><span>{{ fileSize(file.size) }}</span>
        <small v-if="validate(file)" class="error-text">{{ validate(file) }}</small>
        <UiButton size="small" variant="icon" :disabled="saving" :aria-label="'移除 '+file.name" title="移除" @click="uploadFiles.splice(index,1)"><X :size="15" /></UiButton>
      </div>
    </div>
    <template #footer>
      <template v-if="uploadKeys.length">
        <UiButton :disabled="stoppingUpload || !transfer?.canStop" variant="danger" @click="transfer?.stop()"><Square :size="14" /> 停止上传</UiButton>
        <UiButton :disabled="stoppingUpload" variant="primary" @click="confirmUpload=false">{{ transfer?.active ? '关闭（后台上传）' : '关闭进度' }}</UiButton>
      </template>
      <template v-else>
        <UiButton :disabled="saving" @click="confirmUpload=false">取消</UiButton>
        <UiButton variant="primary" :disabled="saving || !limits || !uploadFolderId || !uploadFiles.some(file=>!validate(file))" @click="startUpload">{{ saving ? '正在准备…' : '开始上传' }}</UiButton>
      </template>
    </template>
  </UiDialog>
</template>
