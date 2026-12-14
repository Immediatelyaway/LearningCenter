<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useSession } from '../../stores/session'
import { desktopLocalFiles } from '../../app/localMedia'
import { fileSize } from '../../app/format'
import { isAudioFile } from '../../app/mediaFiles'
import { isReadingFile, workspaceMedia } from './workspace'
import { isSubtitleFile, type AgentFile } from './agentFiles'
import MediaGlyph from '../../components/MediaGlyph.vue'
import { Plus, ShieldCheck, X } from 'lucide-vue-next'
import UiSelect from '../../components/UiSelect.vue'
import AgentComposerBox from './AgentComposerBox.vue'
import AgentAttachmentPreview from './AgentAttachmentPreview.vue'
import AgentChatStrength from './AgentChatStrength.vue'
import { approvalModes, type AgentModel, type Approval, type ChatStrength } from './agentChat'

const session=useSession()
const props = defineProps<{
  files: AgentFile[]
  models: AgentModel[]
  working?: boolean
  blocked?: boolean
  canSend?: boolean
  landing?: boolean
}>()
const draft = defineModel<string>('draft',{required:true})
const modelId = defineModel<string>('modelId',{required:true})
const approval = defineModel<Approval>('approval',{required:true})
const strength = defineModel<ChatStrength>('strength',{required:true})
const emit = defineEmits<{ attach: [files: File[]]; remove: [index: number]; send: []; pick: []; clear: []; importDocuments: [] }>()
const onlySubtitles=computed(()=>props.files.length>0 && props.files.every(isSubtitleFile))
function pick() {
  if (desktopLocalFiles) emit('pick')
  else picker.value?.click()
}
function paste(event:ClipboardEvent) {
  if (event.defaultPrevented || props.blocked || props.working || !event.clipboardData?.files.length) return
  if (document.querySelector('[role="dialog"]') || (event.target instanceof Element && !box.value?.isInput(event.target) &&
      event.target.closest('input,textarea,select,[contenteditable]'))) return
  event.preventDefault()
  emit('attach',Array.from(event.clipboardData.files))
  box.value?.focus()
}
onMounted(()=>window.addEventListener('paste',paste))
onUnmounted(()=>window.removeEventListener('paste',paste))
const box = ref<InstanceType<typeof AgentComposerBox>>()
const picker = ref<HTMLInputElement>()
const settings = computed(()=>approvalModes.find(item=>item.value===approval.value))
function focus(example?:string) { box.value?.focus(example) }
defineExpose({ focus, pick })
function handleFiles(event: Event) {
  const input = event.target as HTMLInputElement
  emit('attach',Array.from(input.files || []))
  input.value=''
}
function drop(event: DragEvent) {
  if (!props.blocked && !props.working && event.dataTransfer?.files.length) emit('attach',Array.from(event.dataTransfer.files))
}
</script>

<template>
  <AgentComposerBox ref="box" :data-agent-account="session.user?.id" v-model="draft" :landing="landing" aria-label="智能体消息" :can-send="canSend"
    :disabled="blocked || working" @send="emit('send')" @dragover.prevent @drop.prevent="drop"
    :placeholder="blocked ? '请先处理上方的待确认事项' : !workspaceMedia ? '输入消息或添加附件' : onlySubtitles ? '告诉我如何处理字幕，或发送以检查同名资源' : '询问资料库、字幕或学习内容'">
    <template #context>
      <div v-if="files.length" class="attachment-info">
        <span>已选 {{ files.length }} 个文件</span>
        <span v-if="files.some(file=>/\.pdf$/i.test(file.name))">发送 PDF 时仅附上提取的文字</span>
        <button v-if="files.every(file=>isReadingFile(file.name))" type="button" :disabled="working || blocked" @click="emit('importDocuments')">整理并导入文档</button>
        <button v-if="workspaceMedia && onlySubtitles && !draft.trim()" type="button" :disabled="working || blocked" @click="draft='按同名资源导入字幕'; focus()">按同名资源导入字幕</button>
        <button type="button" :disabled="working || blocked" @click="emit('clear')">清空</button>
      </div>
      <ul v-if="files.length" class="agent-composer-files" aria-label="已选附件">
        <li v-for="(file,index) in files" :key="file.name+index" :title="file.name">
          <span v-if="'local' in file" class="local-file"><MediaGlyph :audio="isAudioFile(file.name)" :size="17" /><span>{{ file.name }}</span><small>本地链接 · {{ fileSize(file.size) }}</small></span>
          <AgentAttachmentPreview v-else :file="file" />
          <button type="button" :aria-label="'移除 '+file.name" :disabled="blocked || working" @click="emit('remove',index)"><X :size="13" /></button>
        </li>
      </ul>
    </template>
    <template #tools>
      <button type="button" class="composer-attach" aria-label="添加聊天附件" title="添加附件" :disabled="blocked || working" @click="pick"><Plus :size="20" /></button>
      <input ref="picker" type="file" hidden multiple @change="handleFiles" />
      <div class="composer-approval">
        <ShieldCheck :size="15" aria-hidden="true" />
        <UiSelect v-model="approval" aria-label="工具批准设置" :disabled="working || blocked" :title="settings?.description">
          <option v-for="mode in approvalModes" :key="mode.value" :value="mode.value">{{ mode.name }}</option>
        </UiSelect>
      </div>
      <div class="composer-model">
        <AgentChatStrength v-model="strength" v-model:model-id="modelId" :models="models" :disabled="working || blocked" clearable />
      </div>
    </template>
  </AgentComposerBox>
</template>

<style scoped>
.composer-attach { display:grid; flex:none; width:34px; height:34px; place-items:center; border-radius:50%; color:var(--muted); }
.composer-attach:hover { color:var(--text); background:var(--soft); }
.composer-approval { display:flex; gap:3px; align-items:center; color:var(--muted); }
.composer-model { margin-inline-start:auto; min-width:0; }
.composer-approval :deep(.select-trigger) { max-width:100%; min-height:32px; font-size:.84rem; padding-inline:5px; background:transparent; border-color:transparent; box-shadow:none; }
.composer-approval :deep(.select-trigger:hover) { background:var(--soft); }
.attachment-info,.local-file { display:flex; align-items:center; gap:7px; min-width:0; font-size:.81rem; color:var(--muted); }
.attachment-info { flex-wrap:wrap; padding-inline:5px; }
.attachment-info button { color:var(--accent-ink); }
.attachment-info button:hover { text-decoration:underline; }
.attachment-info button:last-child { margin-left:auto; color:var(--muted); }
.local-file { padding:3px 5px; color:var(--text); }
.local-file span { white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.local-file :is(svg,small) { flex:none; color:var(--muted); }
.agent-composer-files { max-height:min(18dvh,144px); overflow:auto; overscroll-behavior:contain; display:flex; flex-wrap:wrap; gap:6px; margin:0; padding:0; list-style:none; }
.agent-composer-files li { display:flex; align-items:center; gap:2px; min-width:0; max-width:min(100%,295px); background:var(--soft); border-radius:8px; }
.agent-composer-files li > button:last-child { display:grid; flex:none; color:var(--muted); place-items:center; width:24px; height:24px; margin-inline-end:3px; border-radius:6px; }
.agent-composer-files li > button:last-child:hover { background:var(--hover); color:var(--text); }
@media(max-width:560px) { .composer-approval > svg { display:none; } }
</style>
