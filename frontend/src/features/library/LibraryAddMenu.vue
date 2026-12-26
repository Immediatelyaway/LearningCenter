<script setup lang="ts">
import { lite, embedded } from '../../app/edition'
import { onMounted, onUnmounted, ref } from 'vue'
import { Plus, Link2, FilePlus2, FolderPlus, Upload, Globe2 } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { windowsDesktop } from '../../app/windowsDesktop'
import { desktopLocalMedia } from '../../app/localMedia'
import { resourceAccept } from './resourceFiles'

defineProps<{ creatingDocument: boolean; saving: boolean; linking: number }>()
const emit = defineEmits<{ document: []; folder: []; link: []; online: []; upload: [files: File[]] }>()

const addGroup=ref<HTMLElement>()
const uploadPicker=ref<HTMLInputElement>()
const addOpen=ref(false)
const onlineAvailable = import.meta.env.MODE !== 'apple'
const alignStart=ref(false)
function toggleAdd() {
  alignStart.value=(addGroup.value?.getBoundingClientRect().left ?? 0) < 154
  addOpen.value=!addOpen.value
}
function closeAdd() {
  addOpen.value=false
  addGroup.value?.querySelector('button')?.focus()
}
function leaveAdd(event:FocusEvent) {
  if (event.relatedTarget instanceof Node && !addGroup.value?.contains(event.relatedTarget)) addOpen.value=false
}
function outsideAdd(event:PointerEvent) {
  if (!addGroup.value?.contains(event.target as Node)) addOpen.value=false
}

function picked(event: Event) {
  const input = event.target as HTMLInputElement
  emit('upload', Array.from(input.files || []))
  input.value = ''
}
onMounted(() => document.addEventListener('pointerdown', outsideAdd, true))
onUnmounted(() => document.removeEventListener('pointerdown', outsideAdd, true))
</script>

<template>
  <div ref="addGroup" class="library-add" @keydown.esc.stop="closeAdd" @focusout="leaveAdd">
    <UiButton variant="primary" class="add-trigger" aria-label="新建或添加" title="新建或添加" :aria-expanded="addOpen" @click="toggleAdd"><Plus :size="19" /></UiButton>
    <div v-if="addOpen" class="add-options" :class="{start:alignStart}" role="group" aria-label="新建和添加操作">
      <UiButton v-if="!lite" variant="ghost" :disabled="creatingDocument" @click="closeAdd(); emit('document')"><FilePlus2 :size="17"/>新建文稿</UiButton>
      <UiButton variant="ghost" @click="closeAdd(); emit('folder')"><FolderPlus :size="17"/>新建文件夹</UiButton>
      <hr />
      <UiButton v-if="onlineAvailable" variant="ghost" @click="closeAdd(); emit('online')"><Globe2 :size="17"/>添加视频链接</UiButton>
      <UiButton v-if="desktopLocalMedia" variant="ghost" :disabled="saving || linking>0" @click="closeAdd(); emit('link')"><Link2 :size="17"/>{{ linking ? '正在链接…' : windowsDesktop ? '添加本地链接' : '添加资源' }}</UiButton>
      <UiButton variant="ghost" @click="closeAdd(); uploadPicker?.click()"><Upload :size="17"/>{{ embedded ? '导入副本' : desktopLocalMedia ? '上传副本' : '上传资源' }}</UiButton>
    </div>
    <input type="file" hidden ref="uploadPicker" :accept="resourceAccept" multiple :aria-label="embedded ? '导入副本' : desktopLocalMedia ? '上传副本' : '上传资源'" @change="picked" />
  </div>
</template>

<style scoped>
.library-add { position:relative }
.library-add .add-trigger { width:36px; padding:0 }
.add-options { position:absolute; right:0; top:calc(100% + 6px); z-index:24; width:158px; display:grid; gap:2px; padding:5px; border:1px solid var(--border); background:var(--surface); box-shadow:var(--shadow); border-radius:11px }
.add-options.start { left:0; right:auto }
.add-options .ui-button { justify-content:flex-start; gap:10px; color:var(--text) }
.add-options hr { margin:3px 6px; border:0; border-top:1px solid var(--border) }
</style>
