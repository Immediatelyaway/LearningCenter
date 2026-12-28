<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Headphones } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
import { lite } from '../../app/edition'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useSession } from '../../stores/session'
import type { DictationChoice, DictationDeck } from './dictation'

interface State {
  revision: number
  levels: { code:string; name:string }[]
  saved: DictationChoice[]
  current?: DictationDeck
}
type Model = { id:string; name:string; label?:string }

const props = defineProps<{ trackId:string; revision:number }>()
const deck = defineModel<DictationDeck>()
const session = useSession()
const state = ref<State>()
const level = ref('')
const mode = ref('RULE')
const models = ref<Model[]>()
const model = ref('')
const modelError = ref('')
const error = ref('')
const busy = ref(false)
const controller = new AbortController()
const signal = controller.signal
const path = '/subtitle-tracks/'+props.trackId+'/dictations'
const selected = (choice?: DictationChoice) => choice?.level===level.value && choice.mode===mode.value
const current = computed(()=>selected(deck.value?.choice))
const cached = computed(()=>state.value?.saved.some(selected))
const needsModel = computed(()=>mode.value==='AI' && !cached.value)
const title = (code:string) => state.value?.levels.find(item=>item.code===code)?.name ?? code
const count = computed(()=>deck.value?.lines.reduce((sum,line)=>sum+line.blanks.length,0))

onBeforeUnmount(()=>controller.abort())
onMounted(load)
async function load() {
  error.value=''
  try {
    const result = await api<State>(path,{signal})
    if (signal.aborted) return
    if (result.revision!==props.revision) throw new Error('字幕已更新，请重新打开视频。')
    state.value=result
    deck.value=result.current ?? undefined
    level.value=result.current?.choice.level || (result.levels.find(item=>item.code==='CET4') ?? result.levels[0])?.code || ''
    mode.value=result.current?.choice.mode || 'RULE'
  } catch (e) { if (!signal.aborted) error.value=errorText(e) }
}

watch([level,mode],()=>{ error.value='' })
const modelRetry = ref(0)
watch([needsModel,modelRetry], async ([needed],_,cleanup)=>{
  if (!needed || models.value) return
  modelError.value=''
  const request = new AbortController()
  cleanup(()=>request.abort())
  try {
    const result = await api<{items:Model[]}>('/agent/models',{signal:request.signal})
    models.value=result.items
    const preferred=result.items.find(item=>item.id===session.preferences.preferences.agentModelId)
    model.value=preferred?.id || (result.items.length===1 ? result.items[0].id : '')
  } catch(e) { if (!request.signal.aborted) modelError.value=errorText(e) }
})

async function open() {
  if (busy.value || !state.value || current.value || (needsModel.value && !model.value)) return
  busy.value=true
  error.value=''
  try {
    const result=await api<DictationDeck>(path,{method:'POST',signal,body:{
      revision:state.value.revision, level:level.value, mode:mode.value,
      modelId:needsModel.value ? model.value : undefined,
    }})
    if (signal.aborted) return
    if (!cached.value) state.value.saved.push(result.choice)
    deck.value=result
  } catch(e) { if (!signal.aborted) error.value=errorText(e) }
  finally { busy.value=false }
}
</script>

<template>
  <section class="dictation-setup" aria-label="听写设置" :aria-busy="busy">
    <p v-if="!state && !error" class="muted" role="status">正在读取听写…</p>
    <p v-else-if="state && !state.levels.length" class="muted">按词库难度生成听写需要英语字幕和英语词表。</p>
    <template v-else-if="state">
      <div class="dictation-summary" role="status">
        <Headphones :size="16"/>
        <template v-if="deck">
          <strong>{{ title(deck.choice.level) }} · {{ deck.choice.mode==='AI'?'智能挖空':'词库挖空' }}</strong>
          <span class="muted">{{ deck.lines.length }} 句 · {{ count }} 空 · 已保存</span>
        </template>
        <strong v-else>尚未生成听写</strong>
      </div>
      <div class="dictation-options">
        <UiSelect v-model="level" aria-label="听写难度" :disabled="busy" :display-label="title(level)">
          <option v-for="item in state.levels" :key="item.code" :value="item.code">{{ item.name }}{{ state.saved.some(s=>s.mode===mode && s.level===item.code)?' · 已保存':'' }}</option>
        </UiSelect>
        <UiSelect v-if="!lite" v-model="mode" aria-label="挖空方式" :disabled="busy">
          <option value="RULE">词库挖空</option><option value="AI">智能挖空</option>
        </UiSelect>
        <UiButton v-if="!current" size="small" variant="primary" :disabled="busy || (needsModel && !model)" @click="open">
          {{ busy ? (cached?'切换中…':'生成中…') : cached?'切换听写':'生成听写' }}
        </UiButton>
      </div>
      <template v-if="needsModel">
        <UiSelect v-if="models?.length" v-model="model" aria-label="听写模型" :disabled="busy">
          <option value="" disabled>选择模型</option>
          <option v-for="item in models" :key="item.id" :value="item.id">{{ item.label || item.name }}</option>
        </UiSelect>
        <p v-else-if="modelError" role="alert" class="error-text">{{ modelError }} <UiButton size="small" @click="modelRetry++">重试</UiButton></p>
        <RouterLink target="_blank" rel="noopener" v-else-if="models" to="/settings/ai" class="bare-link">前往设置启用文本模型</RouterLink>
        <p v-else class="muted" role="status">正在读取模型…</p>
        <p class="muted">将候选词、附近字幕、词库标签和收藏状态发给所选模型，按难度挑选练习。</p>
      </template>
      <p v-else-if="!current" class="muted">{{ cached?'直接打开已保存的版本，无需重新生成。':'按所选词表匹配字幕中的单词，生成后自动保存。' }}</p>
    </template>
    <p v-if="error" role="alert" class="error-text">{{ error }} <UiButton v-if="!state" size="small" @click="load">重试</UiButton></p>
  </section>
</template>

<style scoped>
.dictation-setup { display:grid; flex:none; gap:10px; grid-template-columns:minmax(0,1fr); padding:14px; font-size:.86rem; }
.dictation-summary,.dictation-options { display:flex; align-items:center; flex-wrap:wrap; gap:7px; }
.dictation-summary span { margin-left:auto; font-size:.82rem; }
.dictation-options :deep(.select-trigger) { padding-inline:8px; min-height:34px; max-width:100%; }
.dictation-setup p { line-height:1.6; margin:0; }
</style>
