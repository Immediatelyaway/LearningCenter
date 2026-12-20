<script setup lang="ts">
import { onMounted,onBeforeUnmount,ref } from 'vue'
import { Sparkles,Bookmark,Check } from 'lucide-vue-next'
import { api,errorText } from '../../api/http'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import AgentMarkdown from '../agent/AgentMarkdown.vue'
import { lessonsPath,type Lesson,type Line } from '../agent/subtitleLessons'
import { useSession } from '../../stores/session'
import { timestamp } from '../../app/format'

const props=defineProps<{line:Line}>()
const emit=defineEmits<{close:[]}>()
const session=useSession()
const models=ref<{id:string;name:string;label?:string}[]>([])
const model=ref('')
const question=ref('')
const lesson=ref<Lesson>()
const loading=ref(true),pending=ref(false),saving=ref(false),saved=ref(false)
const error=ref('')
const controller=new AbortController()
const signal=controller.signal
onBeforeUnmount(()=>controller.abort())
onMounted(async()=>{
  try {
    models.value=(await api<{items:typeof models.value}>('/agent/models',{signal})).items
    const preferred=models.value.find(m=>m.id===session.preferences.preferences.agentModelId)
    model.value=preferred?.id || (models.value.length===1?models.value[0].id:'')
    if(model.value) await ask()
  } catch(e) { error.value=errorText(e) }
  finally { loading.value=false }
})
async function ask(){
  if(!model.value || pending.value || saving.value) return
  error.value=''
  pending.value=true
  try {
    lesson.value=await api<Lesson>(lessonsPath+'/explain',{method:'POST',signal,body:{
      line:props.line,modelId:model.value,question:question.value.trim()
    }})
    saved.value=false
    question.value=''
  } catch(e) {error.value=errorText(e)}
  finally {pending.value=false}
}
async function save(){
  if(!lesson.value || saving.value || saved.value) return
  saving.value=true
  error.value=''
  try {
    await api(lessonsPath,{method:'POST',body:lesson.value})
    saved.value=true
  } catch(e){error.value=errorText(e)}
  finally {saving.value=false}
}
</script>
<template>
  <UiDialog :model-value="true" @update:model-value="!$event && emit('close')" title="问问 AI" wide :busy="saving">
    <div class="lesson">
      <div class="quote">
        <small class="muted">{{ timestamp(line.startMs) }} · 所选字幕</small>
        <strong>{{ line.focus }}</strong>
        <p v-if="line.focus!==line.learningText">{{ line.learningText }}</p>
        <p v-if="line.nativeText" class="muted">{{ line.nativeText }}</p>
      </div>
      <p v-if="pending || loading" role="status" class="muted">{{ pending?'正在分析语境、重点表达和例句…':'正在读取模型…' }}</p>
      <template v-else-if="lesson">
        <strong v-if="lesson.question">{{ lesson.question }}</strong>
        <AgentMarkdown :text="lesson.answer"/>
      </template>
      <p v-if="error" role="alert" class="error-text">{{ error }}</p>
      <RouterLink v-if="!loading && !models.length" to="/settings/ai" class="bare-link">前往设置启用文本模型</RouterLink>
    </div>
    <template #footer>
      <div v-if="models.length" class="lesson-controls">
        <form @submit.prevent="ask">
          <input v-model="question" maxlength="500" aria-label="关于这句字幕的问题" placeholder="例如，换成 avoid 有什么区别？" :disabled="pending"/>
          <UiButton type="submit" :disabled="!model || pending || saving"><Sparkles :size="15"/>{{ question.trim()?'提问':lesson?'重新讲解':'开始讲解' }}</UiButton>
        </form>
        <div class="actions">
          <select v-model="model" aria-label="讲解模型" :disabled="pending">
            <option disabled value="">选择讲解模型</option>
            <option v-for="m in models" :key="m.id" :value="m.id">{{ m.label || m.name }}</option>
          </select>
          <RouterLink v-if="saved" class="bare-link" to="/agent/lessons">查看记录</RouterLink>
          <UiButton v-if="lesson" variant="primary" :disabled="pending || saved || saving" @click="save">
            <component :is="saved?Check:Bookmark" :size="15"/>{{ saved?'已保存':saving?'保存中…':'保存到智能体' }}
          </UiButton>
        </div>
      </div>
    </template>
  </UiDialog>
</template>
<style scoped>
.lesson,.lesson-controls,.quote { display:grid; gap:14px; min-width:0; overflow-wrap:anywhere }
.quote { border-left:3px solid var(--accent); background:var(--sidebar); border-radius:5px; padding:12px; gap:6px; line-height:1.5 }
.lesson-controls { width:100%;gap:9px }
form,.actions { display:flex;gap:8px;align-items:center;flex-wrap:wrap }
input,select { min-width:0;flex:1;max-width:100% }
.actions select { max-width:230px;margin-right:auto;font-size:.83rem }
</style>
