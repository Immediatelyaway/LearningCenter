<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ArrowUpRight, Pencil, Plus, StickyNote, Trash2 } from 'lucide-vue-next'
import UiButton from '../../../components/UiButton.vue'
import AgentMarkdown from '../../agent/AgentMarkdown.vue'
import { newNote } from './documentTools'
import type { Passage, ReadingNote } from './types'

const props=defineProps<{notes:ReadingNote[]; selection:Passage|null}>()
const emit=defineEmits<{ 'update:notes':[ReadingNote[]]; jump:[number,string?,number?] }>()
const draft=ref<ReadingNote>()
const editing=ref(false)
const removal=ref('')
const query=ref('')
const field=ref<HTMLTextAreaElement>()
const notes=computed(()=>{
  const term=query.value.trim().toLowerCase()
  return term ? props.notes.filter(n=>(n.quote+'\n'+n.body).toLowerCase().includes(term)) : props.notes
})
const clock = new Intl.DateTimeFormat('zh-CN',{month:'short',day:'numeric',hour:'2-digit',minute:'2-digit'})
function edit(note?:ReadingNote) {
  if (!draft.value) {
    draft.value=note ? {...note} : newNote('',props.selection)
    editing.value=!!note
    removal.value=''
  }
  void nextTick(()=>field.value?.focus())
}
function submit() {
  if (!draft.value?.body.trim()) return
  const item={...draft.value,body:draft.value.body.trim()}
  // Keep the remapped anchor supplied by the editor if the original changed while editing.
  emit('update:notes',editing.value ? props.notes.map(n=>n.id===item.id ? {...n,body:item.body} : n) : [item,...props.notes])
  draft.value=undefined
  query.value=''
}
function remove(id:string) {
  emit('update:notes',props.notes.filter(n=>n.id!==id))
  removal.value=''
}
const panel=ref<HTMLElement>()
async function showNote(id:string) {
  query.value=''
  await nextTick()
  const item=Array.from(panel.value?.querySelectorAll<HTMLElement>('article') ?? []).find(row=>row.dataset.note===id)
  if (item && panel.value) {
    panel.value.scrollTop+=item.getBoundingClientRect().top-panel.value.getBoundingClientRect().top-10
    item.focus({preventScroll:true})
  }
}
defineExpose({addNote:()=>edit(),showNote})
</script>

<template>
  <section ref="panel" class="tools-scroll">
    <header class="tools-heading"><h3>我的笔记 <small>{{ props.notes.length }}</small></h3>
      <UiButton v-if="!draft" size="small" @click="edit()"><Plus :size="14" />{{ selection ? '批注选段' : '写笔记' }}</UiButton>
    </header>
    <form v-if="draft" class="note-form" @submit.prevent="submit">
      <blockquote v-if="draft.quote" dir="auto" class="tools-quote">{{ draft.quote }}</blockquote>
      <textarea ref="field" v-model="draft.body" placeholder="记录想法，支持 Markdown…" aria-label="笔记内容"
        rows="5" @keydown.ctrl.enter.prevent="submit" @keydown.meta.enter.prevent="submit" />
      <footer><UiButton size="small" variant="ghost" @click="draft=undefined">取消</UiButton>
        <UiButton size="small" type="submit" variant="primary" :disabled="!draft.body.trim()">保存笔记</UiButton></footer>
    </form>
    <input v-if="props.notes.length>=5 || query" v-model="query" type="search" aria-label="搜索笔记" placeholder="搜索笔记或原文…" />
    <div v-if="!props.notes.length && !draft" class="tools-empty">
      <StickyNote :size="25" aria-hidden="true" /><strong>还没有笔记</strong>
      <p>在正文选中文字后点「批注」，就能把想法留在原文旁。</p>
    </div>
    <p v-else-if="query && !notes.length" class="tools-help">没有匹配的笔记。</p>
    <article v-for="note in notes" :key="note.id" tabindex="-1" :data-note="note.id">
      <button v-if="note.quote" class="tools-quote reference" type="button" title="定位到原文" @click="emit('jump',note.pos,note.quote,note.from)">
        <span dir="auto">{{ note.quote }}</span><ArrowUpRight :size="14" />
      </button>
      <AgentMarkdown :text="note.body" />
      <footer>
        <template v-if="removal===note.id">
          <small>删除这条笔记？</small>
          <UiButton variant="ghost" size="small" @click="removal=''">取消</UiButton>
          <UiButton variant="danger" size="small" @click="remove(note.id)">确认删除</UiButton>
        </template>
        <template v-else>
          <time :datetime="note.createdAt">{{ Number.isFinite(Date.parse(note.createdAt)) ? clock.format(new Date(note.createdAt)) : '' }}</time>
          <UiButton variant="icon" size="small" aria-label="编辑笔记" title="编辑笔记" :disabled="!!draft" @click="edit(note)"><Pencil :size="14" /></UiButton>
          <UiButton variant="icon" size="small" aria-label="删除笔记" title="删除笔记" :disabled="!!draft" @click="removal=note.id"><Trash2 :size="14" /></UiButton>
        </template>
      </footer>
    </article>
  </section>
</template>

<style scoped>
.note-form { display:grid; gap:8px; margin-bottom:12px; }
footer { display:flex; gap:3px; align-items:center; justify-content:flex-end; }
time,footer small { margin-right:auto; color:var(--muted); font-size:.8rem; }
article { overflow-wrap:anywhere; padding:12px 0 8px; content-visibility:auto; contain-intrinsic-size:auto 130px; }
article:focus { outline:none; background:var(--soft); box-shadow:0 0 0 6px var(--soft); }
article + article { border-top:1px solid var(--border); }
article footer { margin-top:6px; }
.reference { display:flex; text-align:start; gap:6px; align-items:center; width:100%; margin:0 0 9px; }
.reference:hover { color:var(--text); }
.reference svg { flex:none; }
.reference span { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:3; overflow:hidden; }
input { width:100%; }
</style>
