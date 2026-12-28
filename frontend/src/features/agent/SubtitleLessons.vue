<script setup lang="ts">
import ClipButton from '../../components/ClipButton.vue'
import { computed,onMounted,ref } from 'vue'
import { ArrowUpRight,Search,Trash2 } from 'lucide-vue-next'
import { api,errorText } from '../../api/http'
import { dateTime,timestamp } from '../../app/format'
import { useForeground } from '../../app/useForeground'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import ContextCover from '../../components/ContextCover.vue'
import AgentMarkdown from './AgentMarkdown.vue'
import { lessonsPath,type Lesson,type SavedLesson } from './subtitleLessons'
import { useNotices } from '../../stores/notices'

const rows=ref<SavedLesson[]>([])
const term=ref('')
const active=ref<SavedLesson>()
const removing=ref<Lesson>()
const busy=ref(false)
const error=ref('')
const notices=useNotices()
const results=computed(()=>rows.value.filter(({lesson:l})=>
  [l.line.focus,l.line.learningText,l.line.nativeText,l.title,l.question,l.answer].join(' ').toLowerCase().includes(term.value.trim().toLowerCase())))
function locationOf({line}:Lesson) {
  return {path:'/study/'+line.videoId,query:{at:line.startMs,track:line.trackId,back:'/agent/lessons'}}
}
async function load(){
  if(busy.value)return
  busy.value=true
  error.value=''
  try { rows.value=await api<SavedLesson[]>(lessonsPath) }
  catch(e){error.value=errorText(e)}
  finally{busy.value=false}
}
onMounted(load)
useForeground(load)
async function remove(){
  if(!removing.value || busy.value)return
  busy.value=true
  const id=removing.value.id
  try{
    await api(lessonsPath+'/'+id,{method:'DELETE'})
    rows.value=rows.value.filter(row=>row.lesson.id!==id)
    removing.value=undefined
  }catch(e){notices.failed(e)}
  finally{busy.value=false}
}
</script>
<template>
  <section class="page saved-lessons">
    <div class="page-heading"><div><h1>字幕讲解</h1><p>从「问问 AI」保存的台词和讲解</p></div></div>
    <div class="search-bar"><Search :size="17"/><input v-model="term" type="search" aria-label="搜索字幕讲解" placeholder="搜索选段、台词、视频或讲解"/></div>
    <p v-if="error" class="error-text">{{ error }} <button @click="load">重试</button></p>
    <p v-else-if="!results.length" class="muted">{{ busy?'正在读取…':term?'没有匹配的讲解':'选中字幕，点击「问问 AI」，再将讲解保存到智能体。' }}</p>
    <ul v-else aria-label="已保存的字幕讲解">
      <li v-for="row in results" :key="row.lesson.id">
        <ContextCover :audio="row.lesson.line.mediaKind==='AUDIO'" :url="row.lesson.line.coverUrl"/>
        <button class="line" @click="active=row">
          <strong>{{ row.lesson.line.focus }}</strong>
          <span v-if="row.lesson.line.learningText!==row.lesson.line.focus">{{ row.lesson.line.learningText }}</span>
          <span class="muted" v-if="row.lesson.line.nativeText">{{ row.lesson.line.nativeText }}</span>
          <span v-if="row.lesson.question">{{ row.lesson.question }}</span>
          <small class="muted">{{ row.lesson.title }} · {{ timestamp(row.lesson.line.startMs) }} · {{ dateTime(row.createdAt) }}{{ row.available?'':' · 原视频不可用' }}</small>
        </button>
        <RouterLink target="_blank" rel="noopener" v-if="row.available" class="icon-button" :to="locationOf(row.lesson)" title="回到原句" aria-label="回到原句"><ArrowUpRight :size="17"/></RouterLink>
        <UiButton variant="icon" title="删除讲解" aria-label="删除讲解" @click="removing=row.lesson"><Trash2 :size="15"/></UiButton>
      </li>
    </ul>
    <UiDialog :model-value="!!active" @update:model-value="active=undefined" wide title="字幕讲解">
      <article v-if="active">
        <strong>{{ active.lesson.line.focus }}</strong>
        <p>{{ active.lesson.line.learningText }}</p>
        <p class="muted">{{ active.lesson.line.nativeText }}</p>
        <ClipButton v-if="active.available" :source="active.lesson.line" :text="active.lesson.line.learningText" :translation="active.lesson.line.nativeText"/>
        <RouterLink target="_blank" rel="noopener" v-if="active.available" class="bare-link" :to="locationOf(active.lesson)">{{ active.lesson.title }} · {{ timestamp(active.lesson.line.startMs) }} ↗</RouterLink>
        <p v-if="active.lesson.question">{{ active.lesson.question }}</p>
        <AgentMarkdown collectible :text="active.lesson.answer"/>
      </article>
    </UiDialog>
    <UiDialog :model-value="!!removing" @update:model-value="removing=undefined" title="删除讲解" :busy="busy">
      确认删除「{{ removing?.line.focus }}」的讲解？原字幕和词库不受影响。
      <template #footer><UiButton :disabled="busy" @click="removing=undefined">取消</UiButton><UiButton variant="danger" :disabled="busy" @click="remove">确认删除</UiButton></template>
    </UiDialog>
  </section>
</template>
<style scoped>
.saved-lessons { max-width:1280px; margin:auto }
.search-bar { margin:18px 0 }
li { display:flex; align-items:center; gap:10px; border-bottom:1px solid var(--border); padding:15px 4px }
li:hover { background:var(--hover) }
.line,article { display:grid; min-width:0; flex:1; text-align:left; gap:6px; overflow-wrap:anywhere; line-height:1.5 }
article { gap:12px }
.line span { overflow:hidden; display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2 }
@media(max-width:620px){.context-cover{display:none}}
</style>
