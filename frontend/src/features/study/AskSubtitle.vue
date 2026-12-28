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
const partial=ref('')
const elapsed=ref(0)
let active:AbortController|undefined
let timer:number|undefined
function stop() { active?.abort() }
const controller=new AbortController()
const signal=controller.signal
onBeforeUnmount(()=>{
  controller.abort()
  stop()
  window.clearInterval(timer)
})
onMounted(async()=>{
  const timeout=window.setTimeout(()=>controller.abort(),15000)
  try {
    models.value=(await api<{items:typeof models.value}>('/agent/models',{signal})).items
    window.clearTimeout(timeout)
    const preferred=models.value.find(m=>m.id===session.preferences.preferences.agentModelId)
    model.value=preferred?.id || (models.value.length===1?models.value[0].id:'')
    loading.value=false
    if(model.value) await ask()
  } catch(e) { error.value=signal.aborted?'读取模型超时，请重新打开讲解。':errorText(e) }
  finally { window.clearTimeout(timeout); loading.value=false }
})
async function ask(){
  if(!model.value || pending.value || saving.value) return
  error.value=''
  pending.value=true
  partial.value=''
  elapsed.value=0
  const request=new AbortController()
  active=request
  let expired=false
  timer=window.setInterval(()=>elapsed.value++,1000)
  const timeout=window.setTimeout(()=>{expired=true;request.abort()},75000)
  try {
    const result=await api<Lesson>(lessonsPath+'/explain?stream=true',{
      method:'POST',signal:request.signal,onDelta:text=>{partial.value+=text},
      body:{line:props.line,modelId:model.value,question:question.value.trim()},
    })
    if (!result?.answer) throw new Error('未取得讲解内容，请重试。')
    lesson.value=result
    partial.value=''
    saved.value=false
    question.value=''
  } catch(e) {
    error.value=expired?'讲解超时，请重试或切换模型。':request.signal.aborted?'已停止讲解。':errorText(e)
  } finally {
    window.clearTimeout(timeout)
    window.clearInterval(timer)
    active=undefined
    pending.value=false
  }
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
      <p v-if="loading" role="status" class="muted">正在读取模型…</p>
      <p v-if="pending" role="status" class="muted">{{ partial?'正在讲解':elapsed>=10?'模型仍在响应，可停止后更换模型':'正在分析字幕' }} · {{ elapsed }} 秒</p>
      <AgentMarkdown collectible v-if="partial" :text="partial"/>
      <template v-else-if="lesson && !pending">
        <strong v-if="lesson.question">{{ lesson.question }}</strong>
        <AgentMarkdown collectible :text="lesson.answer"/>
      </template>
      <p v-if="error" role="alert" class="error-text">{{ error }}</p>
      <RouterLink target="_blank" rel="noopener" v-if="!loading && !models.length" to="/settings/ai" class="bare-link">前往设置启用文本模型</RouterLink>
    </div>
    <template #footer>
      <div v-if="models.length" class="lesson-controls">
        <form @submit.prevent="ask">
          <input v-model="question" maxlength="500" aria-label="关于这句字幕的问题" placeholder="例如，换成 avoid 有什么区别？" :disabled="pending"/>
          <UiButton v-if="pending" @click="stop">停止讲解</UiButton>
          <UiButton v-else type="submit" :disabled="!model || saving"><Sparkles :size="15"/>{{ error?'重试讲解':question.trim()?'提问':lesson?'重新讲解':'开始讲解' }}</UiButton>
        </form>
        <div class="actions">
          <select v-model="model" aria-label="讲解模型" :disabled="pending">
            <option disabled value="">选择讲解模型</option>
            <option v-for="m in models" :key="m.id" :value="m.id">{{ m.label || m.name }}</option>
          </select>
          <RouterLink target="_blank" rel="noopener" v-if="saved && !partial && !pending" class="bare-link" to="/agent/lessons">查看记录</RouterLink>
          <UiButton v-if="lesson && !partial" variant="primary" :disabled="pending || saved || saving" @click="save">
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
