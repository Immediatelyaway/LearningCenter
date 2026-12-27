<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowRight, CheckCheck, SlidersHorizontal, Sparkles } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'
import { api, ApiError, errorText } from '../../api/http'
import { lite } from '../../app/edition'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import { preferredStudyLevels } from '../settings/preferenceOptions'
import { currentPlan, destination, taskNames, focusOptions, type Action, type Focus, type Plan } from './dailyPlan'
import { zone } from './review'

interface Model { id:string; name:string; label?:string }
const props=defineProps<{date:string; due:number}>()
const emit=defineEmits<{review:[]}>()
const session=useSession()
const router=useRouter()
const route=useRoute()
const notices=useNotices()
const settings=computed(()=>session.preferences.preferences)
const plan=computed(()=>currentPlan(settings.value.dailyPlan,props.date))
const show=ref(false)
const minutes=ref(15)
const focus=ref<Focus>('BALANCED')
const models=ref<Model[]>([])
const model=ref('')
const pending=ref(false)
const loading=ref(false)
const changing=ref(false)
const error=ref('')
const connectionError=ref('')
const checking=ref(false)
const missing=ref(false)
let material:AbortController|undefined
let request:AbortController|undefined
const isDone=(action:Action)=>!!plan.value?.completed?.includes(action)
const complete=computed(()=>plan.value?.steps.every(s=>isDone(s.action)))
const validTime=computed(()=>Number.isInteger(minutes.value) && minutes.value>=5 && minutes.value<=60)

function configure() {
  const preferred=settings.value.reviewFocus
  focus.value=plan.value?.focus || focusOptions.find(([k])=>k===preferred)?.[0] || 'BALANCED'
  const budget=Number(settings.value.reviewMinutes)
  minutes.value=plan.value?.minutes || (budget>=5 && budget<=60 ? budget : 15)
  error.value=''
  models.value=[]
  model.value=''
  show.value=true
  if (!lite) void loadModels()
}

async function loadModels() {
  connectionError.value=''
  loading.value=true
  const req=request=new AbortController()
  try {
    const result=await api<{items:Model[]}>('/agent/models',{signal:req.signal})
    if (req.signal.aborted) return
    models.value=result.items
    model.value=result.items.find(m=>m.id===settings.value.reviewModelId)?.id ||
      result.items.find(m=>m.id===settings.value.agentModelId)?.id || result.items[0]?.id || ''
  } catch(e) { if (!req.signal.aborted) connectionError.value=errorText(e) }
  finally { if (!req.signal.aborted) loading.value=false }
}

async function create(ai:boolean) {
  if (pending.value || !validTime.value || (ai&&!model.value)) return
  request?.abort()
  const req=request=new AbortController()
  pending.value=true
  error.value=''
  const timeout=window.setTimeout(()=>req.abort(),ai?60000:12000)
  try {
    const levels=preferredStudyLevels(settings.value).filter(code=>/^[A-Z0-9_]{1,32}$/.test(code)).slice(0,12)
    const result=await api<Plan>('/review/daily-plan',{method:'POST',signal:req.signal,body:{
      timeZone:zone(),minutes:minutes.value,focus:focus.value,lite,levels,modelId:ai?model.value:undefined,
    }})
    if (!currentPlan(result,props.date)) throw new Error('学习日期已变更，请刷新后重新安排。')
    if (req.signal.aborted) return
    await session.save({preferences:{dailyPlan:result,reviewMinutes:minutes.value,reviewFocus:focus.value,
      ...(ai?{reviewModelId:model.value}:{})}})
    show.value=false
  } catch(e) { error.value=req.signal.aborted?'生成已超时，请重试或使用本地安排。':errorText(e) }
  finally { clearTimeout(timeout); loading.value=false; pending.value=false }
}
async function toggle(action:Action) {
  if (!plan.value || changing.value) return
  const done=new Set(plan.value.completed || [])
  if (done.has(action)) done.delete(action)
  else done.add(action)
  changing.value=true
  try { await session.save({preferences:{dailyPlan:{...plan.value,completed:[...done]}}}) }
  catch(e) { notices.failed(e) }
  finally { changing.value=false }
}

async function openMedia(id:string) {
  if (checking.value) return
  checking.value=true
  const req=material=new AbortController()
  try {
    await api('/videos/'+id,{signal:req.signal})
    if (!req.signal.aborted) await router.push(destination('LISTEN',id))
  } catch(e) {
    if (req.signal.aborted) return
    if (e instanceof ApiError && e.status===404) {
      missing.value=true
      notices.show('原素材已不可用，请选择其他素材或重新安排。')
    } else notices.failed(e)
  } finally { checking.value=false }
}

watch(()=>route.query.plan,flag=>{
  if (flag==='today') {
    if (!plan.value) configure()
    else void nextTick(()=>document.getElementById('daily-plan')?.scrollIntoView({block:'nearest'}))
    void router.replace('/review')
  }
},{immediate:true,flush:'post'})
watch(show,open=>{ if (!open) request?.abort() })
watch(()=>plan.value?.videoId,()=>{ material?.abort(); missing.value=false })
onBeforeUnmount(()=>{ request?.abort(); material?.abort() })
</script>

<template>
  <section id="daily-plan" aria-label="今日安排">
    <header>
      <h2>今日安排</h2>
      <UiButton v-if="plan" size="small" variant="ghost" :disabled="changing" @click="configure"><SlidersHorizontal :size="14" /> 重新安排</UiButton>
    </header>
    <template v-if="plan">
      <p class="source"><CheckCheck v-if="complete" :size="15" /> {{ complete?'已完成 · ':'' }}{{ plan.ai?'AI 规划':'本地安排' }} · {{ plan.minutes }} 分钟</p>
      <p>{{ plan.reason }}</p>
      <div v-for="step in plan.steps" :key="step.action" class="step" :class="{done:isDone(step.action)}">
        <input type="checkbox" :aria-label="'完成'+taskNames[step.action]" :checked="isDone(step.action)" :disabled="changing" @click.prevent="toggle(step.action)" />
        <div>
          <button v-if="step.action==='REVIEW'" :disabled="!due" @click="emit('review')">{{ due?'到期复习':'已无到期卡片' }} · {{ step.minutes }} 分钟 <ArrowRight v-if="due" :size="13" /></button>
          <button v-else-if="step.action==='LISTEN' && plan.videoId && !missing" :disabled="checking" @click="openMedia(plan.videoId)">
            {{ checking?'正在打开…':taskNames.LISTEN }} · {{ step.minutes }} 分钟 <ArrowRight :size="13" />
          </button>
          <RouterLink v-else-if="step.action==='LISTEN'" to="/library">选择其他素材 · {{ step.minutes }} 分钟 <ArrowRight :size="13" /></RouterLink>
          <RouterLink v-else :to="destination(step.action,plan.videoId)">{{ taskNames[step.action] }} · {{ step.minutes }} 分钟 <ArrowRight :size="13" /></RouterLink>
          <p>{{ step.instruction }}</p>
        </div>
      </div>
    </template>
    <template v-else>
      <p>选个目标和可用时间，根据近 7 天的学习记录安排今天的练习。</p>
      <UiButton @click="configure"><Sparkles :size="15" /> {{ lite?'安排今天的练习':'制定今日计划' }}</UiButton>
    </template>
    <UiDialog v-model="show" title="制定今日计划" :busy="pending" description="计划按本地日期保存。重新安排会替换今天的任务和勾选状态，复习记录会保留。">
      <div class="form-stack">
        <label>学习方向<UiSelect v-model="focus" aria-label="学习方向" :disabled="pending">
          <option v-for="[key,name] in focusOptions" :key="key" :value="key">{{ name }}</option>
        </UiSelect></label>
        <label>可用时间（5 至 60 分钟）<input type="number" v-model.number="minutes" :disabled="pending" min="5" max="60" step="1" /></label>
        <template v-if="!lite">
          <span v-if="loading" class="muted">正在读取可用模型…</span>
          <template v-else-if="models.length">
            <label>AI 模型<UiSelect v-model="model" aria-label="AI 模型" :disabled="pending">
              <option v-for="m in models" :key="m.id" :value="m.id">{{ m.label || m.name }}</option>
            </UiSelect></label>
            <small class="muted">AI 只接收学习统计、方向、时长、目标等级和可选练习类型。素材和收藏原文留在映语内。</small>
          </template>
          <small v-else class="muted">{{ connectionError || '还没有可用模型，可先使用本地安排。' }} <RouterLink to="/settings/ai">设置 AI 供应商</RouterLink></small>
        </template>
        <p v-if="error" class="error-text" role="alert">{{ error }}</p>
        <p v-if="pending" role="status">正在制定练习安排…</p>
      </div>
      <template #footer>
        <UiButton :variant="model?'default':'primary'" :disabled="pending||!validTime" @click="create(false)">使用本地安排</UiButton>
        <UiButton v-if="model" variant="primary" :disabled="pending||loading||!validTime" @click="create(true)"><Sparkles :size="16" /> AI 生成并保存</UiButton>
      </template>
    </UiDialog>
  </section>
</template>

<style scoped>
header { display:flex; justify-content:space-between; flex-wrap:wrap; align-items:center; gap:6px }
h2 { font-size:1.02rem }
p { font-size:.9rem; color:var(--muted); line-height:1.65; margin:9px 0 14px; overflow-wrap:anywhere }
p.source { display:flex; align-items:center; font-size:.8rem; margin-bottom:6px; color:var(--accent-ink) }
.step { border-top:1px solid var(--border); padding-top:12px; display:flex; gap:12px }
.step input { width:17px; height:17px; flex:none; margin:3px 0; cursor:pointer }
.step a,.step button { padding:0; border:0; background:none; display:inline-flex; text-decoration:none; align-items:center; gap:6px; font-weight:600; color:var(--accent-ink); cursor:pointer }
.step p { margin-top:4px }
.step.done :is(a,button) { text-decoration:line-through; color:var(--muted) }
.step button:disabled { color:var(--muted); cursor:default }
</style>
