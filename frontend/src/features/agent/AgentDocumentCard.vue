<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowUpRight, Download, FileText } from 'lucide-vue-next'
import UiDialog from '../../components/UiDialog.vue'
import AgentMarkdown from './AgentMarkdown.vue'
import { messageFileUrl } from './agentFiles'

const props = defineProps<{ title: string; markdown: string; chatId: string; messageId: string }>()
const open = ref(false)
const content = computed(()=>props.markdown.trimStart().startsWith('# '+props.title+'\n')
  ? props.markdown : '# '+props.title+'\n\n'+props.markdown)
const url = (format: 'md' | 'docx')=>messageFileUrl(props.chatId,props.messageId,'document?format='+format)
</script>

<template>
  <div class="agent-document">
    <button class="document-preview-button" type="button" :aria-label="'预览文档 '+title" @click="open=true">
      <FileText :size="21" aria-hidden="true" />
      <span>{{ title }}</span>
      <ArrowUpRight :size="16" aria-hidden="true" />
    </button>
    <a class="document-export-button" :href="url('docx')" download aria-label="下载 Word" title="下载 Word"><Download :size="17" /></a>
  </div>
  <UiDialog v-model="open" :title="title" wide>
    <article class="agent-document-preview" aria-label="文档内容"><AgentMarkdown :text="content" /></article>
    <div class="dialog-footer">
      <a class="ui-button default" :href="url('md')" download><Download :size="16" /> Markdown</a>
      <a class="ui-button primary" :href="url('docx')" download><Download :size="16" /> Word</a>
    </div>
  </UiDialog>
</template>

<style scoped>
.agent-document { display:flex; align-items:center; gap:8px; max-width:540px; background:var(--soft); border-radius:12px; padding:5px 8px; margin-top:12px; }
.document-preview-button { display:flex; gap:10px; align-items:center; justify-content:flex-start; flex:1; padding:8px 5px; min-width:0; text-align:left; }
.document-preview-button span { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; font-size:.92rem; font-weight:650; }
.document-preview-button svg:first-child { color:var(--accent-ink); }
.document-preview-button svg:last-child { margin-inline-start:auto; opacity:.65; }
.document-preview-button svg,.document-export-button { flex:none; }
.document-export-button { display:grid; place-items:center; width:35px; height:35px; color:var(--muted); border-radius:8px; }
.document-export-button:hover { background:var(--hover); }
.agent-document-preview { max-height:59dvh; overflow:auto; padding:6px 8px; }
</style>
