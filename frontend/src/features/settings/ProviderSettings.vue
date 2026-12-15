<script setup lang="ts">
import { lite, embedded } from '../../app/edition'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { BarChart3, Bot, Captions, Languages, Laptop, Link2, Mic, Plus, Eye, EyeOff, Trash2 } from 'lucide-vue-next'
import { api } from '../../api/http'
import { desktopLocalMedia } from '../../app/localMedia'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiDialog from '../../components/UiDialog.vue'
import EmptyState from '../../components/EmptyState.vue'
import ModelDefaults from './ModelDefaults.vue'
import ModelUsagePanel from './ModelUsagePanel.vue'
import { localModelRecommendations, ollamaDownloads, ollamaImportGuide, type LocalModelRecommendation } from './localModels'
import { ocrRates, ocrRegions, recognitionPreferences, type RecognitionCapabilities } from '../study/recognitionSettings'
import { subtitleLanguages } from '../study/languages'

interface Provider {
  id: string; name: string; providerType: string; apiProtocol: string; baseUrl: string; keyMask: string
  hasApiKey: boolean; enabled: boolean; timeoutMs: number; maxRetries: number; extraConfig: Record<string,unknown>; revision: number
}
interface Model { id: string; modelIdentifier: string; displayName: string; capabilities: string[]; enabled: boolean }
const route = useRoute()
const router = useRouter()
const session = useSession()
const notices = useNotices()
const props = withDefaults(defineProps<{ recognition?:boolean }>(), {recognition:true})
const settingsViews = ['provider', 'local', 'local-models', 'bindings', 'usage'] as const
type SettingsView = typeof settingsViews[number]
const section = computed<SettingsView>({
  get: () => settingsViews.find(view=>view===route.query.view && (view!=='local' || props.recognition))
    ?? (props.recognition ? 'local' : 'provider'),
  set: view => {
    if (view!==section.value) void router.push({ query:{ ...route.query, view:view==='local' ? undefined : view } })
  },
})
const layout = ref<HTMLElement>()
watch(section, () => {
  const page = layout.value?.closest('.settings-page')
  if (page && page.getBoundingClientRect().top < 0) page.scrollIntoView({ block:'start' })
}, { flush:'post' })
const caps = ref<RecognitionCapabilities>()
const capsFailed = ref(false)
const preferences = ref(recognitionPreferences(session.preferences.preferences.recognition))
const useCloudByDefault = computed(() => preferences.value.speechEngine === 'OPENAI_ASR')
async function loadCaps() {
  capsFailed.value = false
  try { caps.value = await api<RecognitionCapabilities>('/ai/recognition-capabilities') }
  catch (error) { capsFailed.value = true; notices.failed(error) }
}
async function savePreferences() {
  try {
    await session.save({ preferences: { recognition: { ...preferences.value } } })
    notices.show('识别偏好已保存',false,'model-settings')
  } catch (error) { notices.failed(error) }
}
const providers = ref<Provider[]>([])
const providersLoading = ref(true)
const current = ref('')
const editing = ref(false)
const busy = ref(false)
const visible = ref(false)
const clearKey = ref(false)
const apiKey = ref('')
const checkMessage = ref('')
const localSelection = ref<string>()
const pendingLocalModel = ref<Model>()
const testModelId = ref('')
const models = ref<Model[]>([])
const allModels = ref<(Model&{ providerId:string; providerName: string; apiProtocol: string; providerEnabled:boolean })[]>([])
const bindings = ref<Record<string,string>>({})
const bindingsLoaded = ref(false)
const bindingSaving = ref(false)
const modelOpen = ref(false)
const modelSaving = ref(false)
const modelForm = ref<Model>({id:'',modelIdentifier:'',displayName:'',enabled:true,capabilities:['TEXT']})
const confirm = ref('')
const capabilityLabels: Record<string,string>={TEXT:'文本',TRANSLATION:'翻译',ASR:'语音识别',OCR:'画面文字',VISION:'视觉',TTS:'语音合成'}
const uses = [
  { key:'ASR', label:'供应商语音模型', capabilities:['ASR'], description:'需要支持带分段时间戳的转录接口。' },
  { key:'TRANSLATION', label:'字幕翻译', capabilities:['TRANSLATION','TEXT'], description:'开启字幕翻译后，可在识别窗口中使用默认翻译源或改选其他服务。' },
]
const testChoices = computed(() => models.value.filter(model => model.enabled).flatMap(model => {
  const label = model.displayName || model.modelIdentifier
  const choices = []
  if (model.capabilities.includes('TEXT') || model.capabilities.includes('TRANSLATION')) choices.push({ id:model.id+':TEXT', label:label+' · 文本调用' })
  if (model.capabilities.includes('TEXT') && model.capabilities.includes('VISION')) choices.push({ id:model.id+':AGENT', label:label+' · 基座模型短测' })
  if (model.capabilities.includes('ASR')) choices.push({ id:model.id+':ASR', label:label+' · 带时间戳音频' })
  return choices
}))
const presets: Record<string,{name:string,url:string,protocol:string}> = {
  OPENAI:{name:'OpenAI',url:'https://api.openai.com/v1',protocol:'OPENAI_COMPATIBLE'},
  DEEPSEEK:{name:'DeepSeek',url:'https://api.deepseek.com/v1',protocol:'OPENAI_COMPATIBLE'},
  LIBRETRANSLATE:{name:'LibreTranslate',url:'',protocol:'LIBRETRANSLATE'},
  ANTHROPIC:{name:'Anthropic（待接入）',url:'https://api.anthropic.com/v1',protocol:'ANTHROPIC_MESSAGES'},
  CUSTOM:{name:'',url:'',protocol:'OPENAI_COMPATIBLE'},
}
const defaults = ():Provider=>({id:'',name:'',providerType:'CUSTOM',apiProtocol:'OPENAI_COMPATIBLE',baseUrl:'',keyMask:'',hasApiKey:false,enabled:true,timeoutMs:10000,maxRetries:2,extraConfig:{},revision:0})
const form = ref(defaults())
const locationHost = location.host
const onDevice = ['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname)
const defaultsEditor = ref<InstanceType<typeof ModelDefaults>>()
const defaultsSaving = ref(false)
async function saveDefaults() {
  if (!defaultsEditor.value || defaultsSaving.value) return
  defaultsSaving.value = true
  try {
    await session.save({ preferences:defaultsEditor.value.values() })
    notices.show(lite ? '字幕默认模型已保存' : '智能体默认模型已保存',false,'model-settings')
  } catch (error) { notices.failed(error) }
  finally { defaultsSaving.value = false }
}
const roles = [
  { name:lite ? '文本校对' : '对话与文档', caps:['TEXT'] },
  { name:'图片与视频理解', caps:['TEXT','VISION'] },
  { name:'音频转字幕', caps:['ASR'] },
  { name:'仅翻译', caps:['TRANSLATION'] },
]
const saved = computed(() => !!current.value)
function isLocalProvider(provider: Provider) {
  const localUrl = caps.value?.localOllamaUrl
  return provider.apiProtocol==='OPENAI_COMPATIBLE'
    && (provider.providerType==='OLLAMA' || !!localUrl && provider.baseUrl===localUrl)
}
const localProvider = computed(() => isLocalProvider(form.value))
const localProviders = computed(() => providers.value.filter(isLocalProvider))
const selectedLocal = computed(() => localProviders.value.find(provider=>provider.id===localSelection.value)
  ?? localProviders.value.find(provider=>provider.enabled) ?? localProviders.value[0])
const selectedLocalModels = computed(() => allModels.value.filter(model=>model.providerId===selectedLocal.value?.id))
const visualModels = computed(() => allModels.value.filter(model => model.enabled && model.providerEnabled && model.apiProtocol==='OPENAI_COMPATIBLE'
  && model.capabilities.includes('TEXT') && model.capabilities.includes('VISION')))
const enabledProviders = computed(() => providers.value.filter(p=>p.enabled && p.apiProtocol!=='ANTHROPIC_MESSAGES'))
const enabledModels = computed(() => allModels.value.filter(m=>m.enabled && m.providerEnabled && m.apiProtocol!=='ANTHROPIC_MESSAGES'))
const nextProvider = computed(() => enabledProviders.value.find(p=>p.apiProtocol==='OPENAI_COMPATIBLE') ?? enabledProviders.value[0])
const defaultsCount = computed(() => {
  const prefs = session.preferences.preferences
  return [prefs.agentModelId, prefs.recognitionModelId, prefs.audioRecognitionModelId, bindings.value.ASR, bindings.value.TRANSLATION]
    .filter(id=>id && enabledModels.value.some(model=>model.id===id)).length
})
const libreTranslate = computed(() => form.value.apiProtocol === 'LIBRETRANSLATE')
function bindingModels(use: typeof uses[number]) {
  return allModels.value.filter(model => model.enabled && model.providerEnabled
    && (model.apiProtocol === 'OPENAI_COMPATIBLE' || use.key === 'TRANSLATION' && model.apiProtocol === 'LIBRETRANSLATE')
    && model.capabilities.some(value => use.capabilities.includes(value)))
}
function unavailableBinding(use: typeof uses[number]) {
  const id = bindings.value[use.key]
  return !!id && !bindingModels(use).some(model=>model.id===id)
}
const modified = computed(() => {
  const original = providers.value.find(p=>p.id===current.value)
  return !!original && (!!apiKey.value || clearKey.value ||
    (['name','providerType','apiProtocol','baseUrl','timeoutMs','maxRetries','enabled'] as const).some(key=>form.value[key]!==original[key]))
})
watch([form, apiKey, testModelId], () => { checkMessage.value='' }, { deep:true })
const canSaveBindings = computed(() => bindingsLoaded.value && !bindingSaving.value && !uses.some(unavailableBinding))
function select(provider?:Provider, navigate = true) {
  if (navigate) section.value = 'provider'
  pendingLocalModel.value = undefined
  discovered.value = []
  current.value=provider?.id || '';form.value=provider?{...provider}:defaults();editing.value=true;apiKey.value='';clearKey.value=false;visible.value=false;checkMessage.value='';testModelId.value=''
  models.value = []
  if (provider) void api<Model[]>('/ai/providers/'+provider.id+'/models').then(items=>{if(current.value===provider.id)models.value=items}).catch(notices.failed)
}
const modelSection = ref<HTMLElement>()
async function openModelList() {
  if (!nextProvider.value) { select(); return }
  select(nextProvider.value, false)
  await router.push({ query:{...route.query, view:'provider'} })
  await nextTick()
  modelSection.value?.scrollIntoView({ block:'center' })
}
function addLocalProvider() {
  select()
  Object.assign(form.value,{
    name:'本机 Ollama',providerType:'OLLAMA',apiProtocol:'OPENAI_COMPATIBLE',
    baseUrl:caps.value?.localOllamaUrl || '',timeoutMs:60000,
  })
}
function preset() {
  const value = presets[form.value.providerType]
  if (!saved.value) {
    apiKey.value=''
    visible.value=false
  }
  if (!saved.value && value) Object.assign(form.value,{name:value.name,baseUrl:value.url,apiProtocol:value.protocol})
  if (!saved.value && localProvider.value) Object.assign(form.value,{
    name:'本机 Ollama',baseUrl:caps.value?.localOllamaUrl || '',apiProtocol:'OPENAI_COMPATIBLE',timeoutMs:60000,
  })
}
function newModel(preset?:LocalModelRecommendation):Model {
  return {
    id:'', modelIdentifier:preset?.id ?? '', displayName:'', enabled:true,
    capabilities:preset ? [...preset.capabilities] : ['TEXT'],
  }
}
function openLocalModel(preset?:LocalModelRecommendation) {
  if (providersLoading.value || busy.value) return
  const provider = selectedLocal.value
  const existing = selectedLocalModels.value.find(model=>model.modelIdentifier===preset?.id)
  if (provider) {
    select(provider, false)
    editModel(existing ?? newModel(preset))
  } else {
    addLocalProvider()
    pendingLocalModel.value = newModel(preset)
  }
}
async function discoverLocalModels() {
  const provider = selectedLocal.value
  if (!provider || busy.value) return
  select(provider, false)
  await discover()
}
async function refresh(preferred?:string) {
  const [result,purpose] = await Promise.all([api<Provider[]>('/ai/providers'),api<Record<string,string>>('/ai/model-bindings')])
  providers.value=result
  bindings.value=purpose
  const list = await Promise.all(result.map(async provider=>(await api<Model[]>('/ai/providers/'+provider.id+'/models')).map(model=>({...model,providerId:provider.id,providerName:provider.name,apiProtocol:provider.apiProtocol,providerEnabled:provider.enabled}))))
  allModels.value=list.flat()
  bindingsLoaded.value=true
  if (preferred || !editing.value) {
    const selected=result.find(provider=>provider.id===preferred) || result[0]
    if (selected) select(selected, false)
  } else if (saved.value) models.value = await api('/ai/providers/'+current.value+'/models')
}
async function saveProvider() {
  if (busy.value) return
  const submitted = form.value
  const original = providers.value.find(p=>p.id===current.value)
  if (original?.hasApiKey && original.baseUrl!==submitted.baseUrl && !apiKey.value && !clearKey.value) {
    notices.show('地址已更改。请重新填写密钥或先清除原密钥，以免误发到其他服务。',true)
    return
  }
  if (submitted.apiProtocol==='OPENAI_COMPATIBLE' && /\/(chat\/completions|completions|models|responses|audio\/transcriptions)\/?$/i.test(submitted.baseUrl)) {
    notices.show('请填写接口根地址，去掉末尾的具体请求路径，例如 /chat/completions。',true)
    return
  }
  const nextModel = localProvider.value ? pendingLocalModel.value : undefined
  busy.value=true
  try {
    const result=await api<Provider>(saved.value?'/ai/providers/'+current.value:'/ai/providers',{method:saved.value?'PATCH':'POST',body:{...submitted,id:undefined,apiKey:apiKey.value,clearApiKey:clearKey.value}})
    const sameEditor = form.value === submitted
    if (sameEditor) { apiKey.value=''; visible.value=false }
    await Promise.all([refresh(sameEditor ? result.id : undefined),loadCaps()])
    notices.show('供应商配置已保存',false,'model-settings')
    if (nextModel && sameEditor && section.value === 'provider' && current.value === result.id) {
      localSelection.value = result.id
      section.value = 'local-models'
      editModel(nextModel)
    }
  } catch(error) { notices.failed(error) }
  finally { busy.value=false }
}
async function testConnection() {
  const selected = current.value
  if (busy.value || modified.value) return
  busy.value=true;checkMessage.value=''
  try {
    const [modelId, purpose] = testModelId.value.split(':')
    const result = await api<{status:string;message:string}>('/ai/providers/'+current.value+'/test',{method:'POST',body:{modelId:modelId || undefined,purpose}})
    if (current.value===selected && !modified.value) checkMessage.value=result.message || result.status
  }
  catch(error) { notices.failed(error) }
  finally { busy.value=false }
}
const discovered = ref<{modelIdentifier:string;displayName:string}[]>([])
async function discover() {
  const provider = current.value
  busy.value=true
  try {
    const data = await api<{items:typeof discovered.value}>('/ai/providers/'+provider+'/discover-models',{method:'POST'})
    if (provider!==current.value) return
    if (!data.items.length) {
      notices.show('此供应商暂无可用模型。')
      return
    }
    discovered.value = data.items
    editModel()
  } catch(error) { notices.failed(error) }
  finally { busy.value=false }
}
function editModel(model?:Model) {
  modelForm.value=model?{
    id:model.id, modelIdentifier:model.modelIdentifier, displayName:model.displayName,
    capabilities:[...model.capabilities], enabled:model.enabled,
  }:newModel()
  modelOpen.value=true
}
async function saveModel() {
  if (modelSaving.value) return
  const model=modelForm.value
  if (!model.capabilities.length) {
    notices.show('请至少选择一项模型能力。',true)
    return
  }
  modelSaving.value = true
  try {
    await api(model.id?'/ai/models/'+model.id:'/ai/providers/'+current.value+'/models',{
      method:model.id?'PATCH':'POST',
      body:{...model,displayName:model.displayName || model.modelIdentifier,id:undefined},
    })
    modelOpen.value=false
    await Promise.all([refresh(),loadCaps()])
    notices.show('模型已保存',false,'model-settings')
  } catch(error) { notices.failed(error) }
  finally { modelSaving.value=false }
}
async function removeModel() {
  if (modelSaving.value) return
  modelSaving.value=true
  try {
    await api('/ai/models/'+modelForm.value.id,{method:'DELETE'})
    modelOpen.value=false
    await refresh()
  } catch(error) { notices.failed(error) }
  finally { modelSaving.value=false }
}
async function saveBindings() {
  if (!canSaveBindings.value) return
  bindingSaving.value=true
  try {
    const purposes = Object.entries(bindings.value).filter(([purpose,value]) => value && purpose!=='AGENT' && purpose!=='ASSISTANT')
    bindings.value=await api('/ai/model-bindings',{method:'PUT',body:Object.fromEntries(purposes)})
    notices.show('用途绑定已保存',false,'model-settings')
    await loadCaps()
  }
  catch(error) { notices.failed(error) }
  finally { bindingSaving.value=false }
}
async function applyConfirm() {
  try {
    if (confirm.value==='key') { clearKey.value=true;apiKey.value='';confirm.value='';await saveProvider();return }
    await api('/ai/providers/'+current.value,{method:'DELETE'})
    confirm.value='';editing.value=false;current.value='';await Promise.all([refresh(),loadCaps()]);notices.show('供应商已删除',false,'model-settings')
  } catch(error) { notices.failed(error) }
}
onMounted(()=>{
  void Promise.all([refresh().catch(notices.failed), loadCaps()]).finally(()=>{providersLoading.value=false})
})
</script>
<template>
  <div ref="layout" class="providers-layout">
    <div class="provider-selector" aria-label="模型配置导航">
      <button v-if="recognition" class="provider-link" :class="{active:section==='local'}" :aria-pressed="section==='local'" @click="section='local'"><Captions :size="17" /> 识别设置</button>
      <button class="provider-link" :class="{active:section==='local-models'}" :aria-pressed="section==='local-models'" @click="section='local-models'"><Laptop :size="17" /> 本地模型</button>
      <button class="provider-link" :class="{active:section==='bindings'}" :aria-pressed="section==='bindings'" @click="section='bindings'"><Link2 :size="17" /> 用途绑定</button>
      <button class="provider-link" :class="{active:section==='usage'}" :aria-pressed="section==='usage'" @click="section='usage'"><BarChart3 :size="17" /> 模型用量</button>
      <small class="provider-section-label">模型供应商</small>
      <UiButton @click="select()"><Plus :size="16" /> 添加供应商</UiButton>
      <button v-for="provider in providers" :key="provider.id" :class="['provider-link',{active:section==='provider'&&current===provider.id}]" :aria-pressed="section==='provider'&&current===provider.id" @click="select(provider)"><Bot :size="17" /><span>{{ provider.name }}</span><small v-if="!provider.enabled">已禁用</small></button>
    </div>
    <div v-if="section==='local'" class="settings-card-wrap recognition-settings">
      <p v-if="capsFailed" class="error-text" role="alert">暂时无法读取识别服务。</p>
      <section class="settings-card setup-guide">
        <div class="section-heading"><h2>模型配置</h2><small class="muted">{{ embedded ? '保存在此电脑' : (onDevice ? '本机服务' : '远程服务') + ' · ' + locationHost }}</small></div>
        <div class="setup-steps">
          <button :disabled="providersLoading" @click="select(nextProvider)">
            <span>01</span><strong>连接服务</strong>
            <small>{{ providersLoading ? '读取中…' : enabledProviders.length ? enabledProviders.length+' 个供应商已启用' : '添加地址与密钥' }}</small>
          </button>
          <button :disabled="providersLoading" @click="openModelList">
            <span>02</span><strong>添加与测试模型</strong>
            <small>{{ enabledModels.length ? enabledModels.length+' 个模型已启用' : '获取列表或填写模型 ID' }}</small>
          </button>
          <button @click="section='bindings'">
            <span>03</span><strong>设置默认用途</strong>
            <small>{{ defaultsCount ? '已选择 '+defaultsCount+' 项默认模型' : '按任务选择，也可稍后设置' }}</small>
          </button>
        </div>
        <p class="muted">{{ embedded ? '配置和密钥保存在这台电脑上。' : '配置和密钥保存在当前映语服务。' }}调用模型时，所选内容会发给对应供应商。{{ onDevice ? '使用本机 Ollama 可免填密钥。' : '远程服务无法直接连接你电脑上的 Ollama。' }}</p>
      </section>
      <section class="settings-card">
        <div class="recognition-heading"><span class="recognition-icon"><Bot :size="19" /></span><div><h2>智能体识别</h2><p class="muted">视频结合语音与画面识别，音频按时间戳转写、校对与断句。</p></div></div>
        <div class="setting-row"><div><strong>{{ visualModels.length ? visualModels.length+' 个可用视觉模型' : '尚未配置视觉模型' }}</strong><small>视频需要支持图像输入的模型。音频可使用文本模型，配合本地 Whisper 或带时间戳的语音模型。</small></div></div>
        <div class="heading-actions"><UiButton size="small" @click="section='provider'">管理供应商</UiButton><UiButton size="small" @click="section='local-models'"><Laptop :size="15" /> 本地模型</UiButton></div>
      </section>
      <form class="form-stack" @submit.prevent="savePreferences">
        <section class="settings-card">
          <div class="recognition-heading"><span class="recognition-icon"><Mic :size="19" /></span><div><h2>语音识别</h2><p class="muted">从视频音轨生成带时间码的字幕。</p></div></div>
          <div class="setting-row"><div><strong>本地 Whisper</strong><small>{{ caps?.whisperEnabled ? caps.whisperModel : '部署尚未启用 Whisper' }}</small></div><span class="status-pill" :class="{succeeded:caps?.whisperEnabled}">{{ caps?.whisperEnabled ? '可用' : '未启用' }}</span></div>
          <label>首选语音引擎<UiSelect v-model="preferences.speechEngine">
            <option value="WHISPER">本地 Whisper</option>
            <option value="OPENAI_ASR">供应商语音模型</option>
          </UiSelect></label>
          <div v-if="useCloudByDefault" class="setting-row"><div><strong>{{ allModels.find(model=>model.id===bindings.ASR)?.displayName || '尚未绑定默认语音模型' }}</strong><small>选择供应商识别时，音频片段会发送给所选服务。</small></div><UiButton size="small" @click="section='bindings'">选择模型</UiButton></div>
        </section>
        <section class="settings-card">
          <div class="recognition-heading"><span class="recognition-icon"><Captions :size="19" /></span><div><h2>画面字幕 OCR</h2><p class="muted">由当前映语服务读取视频画面中烧录的字幕。</p></div><span class="status-pill" :class="{succeeded:caps?.ocrEnabled}">{{ caps?.ocrEnabled ? '可用' : '未启用' }}</span></div>
          <label>默认 OCR 模型<UiSelect v-model="preferences.ocrLanguage">
            <option v-for="[tag, label] in subtitleLanguages.filter(([tag])=>['en','zh-CN'].includes(tag))" :key="tag" :value="tag">Tesseract · {{ label }}</option>
          </UiSelect></label>
          <div class="form-columns">
            <label>字幕区域<UiSelect v-model="preferences.ocrRegion"><option v-for="[value,label] in ocrRegions" :key="value" :value="value">{{ label }}</option></UiSelect></label>
            <label>抽帧频率<UiSelect v-model="preferences.ocrFps"><option v-for="rate in ocrRates" :key="rate" :value="rate">每秒 {{ rate }} 帧</option></UiSelect></label>
          </div>
          <small>更高的抽帧频率适合短字幕，处理用时也会增加。</small>
        </section>
        <div class="dialog-footer"><UiButton type="submit" variant="primary">保存识别偏好</UiButton></div>
      </form>
      <section class="settings-card">
        <div class="recognition-heading"><span class="recognition-icon"><Languages :size="19" /></span><div><h2>字幕翻译</h2><p class="muted">识别时可选择翻译源和目标语言。</p></div></div>
        <div class="setting-row"><div><strong>MyMemory 免费翻译</strong><small>无需密钥。字幕文本会发送给 MyMemory，同一部署共享免费额度。</small></div><span class="status-pill" :class="{succeeded:caps?.freeTranslationEnabled}">{{ caps ? (caps.freeTranslationEnabled ? '可用' : '未启用') : '状态未知' }}</span></div>
        <div class="setting-row"><div><strong>自定义翻译源</strong><small>支持 LibreTranslate 实例及 OpenAI 兼容的文本模型。</small></div><UiButton size="small" @click="section='bindings'">配置默认翻译源</UiButton></div>
      </section>
    </div>
    <div v-else-if="section==='local-models'" class="settings-card-wrap">
      <section class="settings-card local-model-section">
        <div class="section-heading">
          <h2>本地模型</h2>
          <UiButton v-if="selectedLocal" size="small" @click="select(selectedLocal)">配置连接</UiButton>
          <UiButton v-else size="small" :disabled="providersLoading || busy" @click="addLocalProvider">配置 Ollama</UiButton>
        </div>
        <label v-if="localProviders.length > 1">本地供应商<UiSelect :model-value="selectedLocal?.id" @update:model-value="localSelection=$event">
          <option v-for="provider in localProviders" :key="provider.id" :value="provider.id">{{ provider.name }}</option>
        </UiSelect></label>
        <div v-if="selectedLocal" class="setting-row">
          <div><strong>{{ selectedLocal.name }}</strong><small class="local-address">{{ selectedLocal.baseUrl }}</small></div>
          <span v-if="!selectedLocal.enabled" class="status-pill">已禁用</span>
        </div>
        <p v-else class="muted">{{ providersLoading ? '正在读取本地模型配置…' : '连接运行中的 Ollama，再添加要使用的模型。' }}</p>
        <div v-for="model in selectedLocalModels" :key="model.id" class="setting-row">
          <div><strong>{{ model.displayName }}</strong><small>{{ model.modelIdentifier }} · {{ model.capabilities.map(key=>capabilityLabels[key]||key).join(' · ') }}{{ model.enabled ? '' : ' · 已禁用' }}</small></div>
          <UiButton size="small" @click="select(selectedLocal, false); editModel(model)">编辑</UiButton>
        </div>
        <div class="heading-actions">
          <UiButton variant="primary" :disabled="providersLoading || busy" @click="openLocalModel()"><Plus :size="16" /> 添加自定义模型</UiButton>
          <UiButton v-if="selectedLocal" :disabled="!selectedLocal.enabled || busy" @click="discoverLocalModels">读取已安装模型</UiButton>
        </div>
        <div class="heading-actions local-links">
          <a :href="ollamaDownloads" :target="desktopLocalMedia ? undefined : '_blank'" rel="noopener noreferrer" class="bare-link">下载 Ollama</a>
          <a :href="ollamaImportGuide" :target="desktopLocalMedia ? undefined : '_blank'" rel="noopener noreferrer" class="bare-link">导入 GGUF 或 Safetensors</a>
        </div>
      </section>
      <section class="settings-card local-model-section">
        <h2>推荐模型</h2>
        <p class="muted">在 Ollama 所在设备执行下载命令。标注的是下载大小，运行时还需额外内存。</p>
        <ul class="local-catalog">
          <li v-for="model in localModelRecommendations" :key="model.id" class="local-catalog-item">
            <div>
              <strong>{{ model.id }}</strong>
              <p class="muted">{{ model.description }} · {{ model.size }}</p>
              <code>ollama pull {{ model.id }}</code>
            </div>
            <div class="heading-actions">
              <a :href="model.url" :target="desktopLocalMedia ? undefined : '_blank'" rel="noopener noreferrer" class="bare-link" :aria-label="'查看 '+model.id+' 官方下载页'">官方下载页</a>
              <UiButton size="small" :disabled="providersLoading || busy" :aria-label="'配置 '+model.id" @click="openLocalModel(model)">配置模型</UiButton>
            </div>
          </li>
        </ul>
      </section>
    </div>
    <div v-else-if="section==='bindings'" class="settings-card-wrap">
      <section v-if="recognition" class="settings-card recognition-settings">
        <h2>{{ lite ? '字幕默认模型' : '智能体默认模型' }}</h2>
        <p class="muted">{{ lite ? '音频校对使用文本模型。' : '对话和音频校对使用文本模型。' }}视频识别还需要视觉能力。实际听写引擎在「识别设置」中选择。</p>
        <form class="form-stack" @submit.prevent="saveDefaults">
          <ModelDefaults ref="defaultsEditor" />
          <small v-if="!lite">极速适合短问答，均衡适合日常学习，精细适合复杂整理，通常需要更多时间。</small>
          <div class="dialog-footer"><UiButton type="submit" variant="primary" :disabled="defaultsSaving">保存默认模型</UiButton></div>
        </form>
      </section>
      <section class="settings-card recognition-settings">
        <h2>语音与翻译模型</h2>
        <form class="form-stack" @submit.prevent="saveBindings">
          <div v-for="use in uses" :key="use.key" class="form-stack">
            <label>{{ use.label }}<UiSelect v-model="bindings[use.key]" :disabled="!bindingsLoaded || bindingSaving">
              <option value="">未配置</option>
              <option v-if="unavailableBinding(use)" :value="bindings[use.key]" disabled>原绑定已不可用</option>
              <option v-for="model in bindingModels(use)" :key="model.id" :value="model.id">{{ model.providerName }} · {{ model.displayName || model.modelIdentifier }}</option>
            </UiSelect></label>
            <small>{{ use.description }}</small>
          </div>
          <p v-if="providersLoading" class="muted" role="status">正在读取用途绑定…</p>
          <p v-else-if="!bindingsLoaded" class="error-text" role="alert">暂时无法读取用途绑定。</p>
          <p v-else-if="uses.some(unavailableBinding)" class="muted">请重新选择不可用的模型，或将该用途设为未配置。</p>
          <div class="dialog-footer"><UiButton v-if="bindingsLoaded && !allModels.length" @click="select()"><Plus :size="16" /> 添加供应商</UiButton><UiButton variant="primary" type="submit" :disabled="!canSaveBindings">保存绑定</UiButton></div>
        </form>
      </section>
    </div>
    <div v-else-if="section==='usage'" class="settings-card-wrap"><ModelUsagePanel /></div>
    <div v-else class="settings-card-wrap">
      <EmptyState v-if="!editing" :icon="Bot" title="还没有供应商" message="添加模型服务以配置 AI 能力。"><UiButton variant="primary" @click="select()"><Plus :size="16" /> 添加供应商</UiButton></EmptyState>
      <section v-else class="settings-card">
        <h2>{{ saved ? '供应商配置' : '添加供应商' }}</h2>
        <form class="form-stack" @submit.prevent="saveProvider">
          <p class="muted">{{ saved ? '先保存更改，再测试连接。测试使用已保存的配置。' : '选择服务可自动填写地址。使用第三方中转或自建接口时，请选择自定义供应商。' }}</p>
          <label>供应商预设<UiSelect v-model="form.providerType" :disabled="saved" @change="preset"><option v-for="(value,key) in presets" :key="key" :value="key" :disabled="key==='ANTHROPIC'">{{ value.name || '自定义供应商' }}</option><option value="OLLAMA">本机 Ollama</option></UiSelect></label>
          <label>供应商名称<input v-model.trim="form.name" required maxlength="100" /></label>
          <label>API 格式<UiSelect v-model="form.apiProtocol"><option value="OPENAI_COMPATIBLE">OpenAI 兼容</option><option value="LIBRETRANSLATE">LibreTranslate</option><option value="ANTHROPIC_MESSAGES" disabled>Anthropic Messages（待接入）</option></UiSelect></label>
          <label>Base URL<input v-model.trim="form.baseUrl" required type="url" :placeholder="libreTranslate ? 'https://translate.example.com' : 'https://api.example.com/v1'" /></label>
          <small v-if="!localProvider && !libreTranslate">填写供应商的接口根地址，通常以 /v1 结尾。无需添加 /chat/completions。</small>
          <small v-if="localProvider && embedded">映语直接连接这台电脑上的 Ollama。请确认已启动 Ollama 并已安装所选模型。</small>
          <small v-else-if="localProvider">地址须由后端服务访问。Docker 部署可将 <code>AI_LOCAL_OLLAMA_URL</code> 配置为 <code>http://host.docker.internal:11434/v1</code>。<button type="button" class="bare-link" @click="section='local-models'">查看本地模型</button></small>
          <small v-if="libreTranslate">填写服务根地址。保存后可在字幕识别中选择该翻译源。</small>
          <label>API Key<span class="input-with-button"><input v-model="apiKey" aria-label="API Key" :type="visible?'text':'password'" :placeholder="form.hasApiKey ? form.keyMask || '••••••••' : (localProvider ? '本机服务可留空' : libreTranslate ? '按实例要求填写' : '输入 API Key')" autocomplete="off" /><button class="icon-button" type="button" :aria-label="visible?'隐藏输入的密钥':'显示输入的密钥'" @click="visible=!visible"><component :is="visible?EyeOff:Eye" :size="16" /></button></span></label>
          <small>{{ form.hasApiKey ? '密钥已保存，留空会继续使用原密钥。' : embedded ? '密钥仅保存在此电脑。' : '密钥将保存到当前映语服务（'+locationHost+'）。' }}</small>
          <button v-if="form.hasApiKey" type="button" class="bare-link justify-self-start" @click="confirm='key'">清除已保存密钥</button>
          <details><summary>高级设置 · 超时、重试与启停</summary><small>10000 毫秒等于 10 秒。启用重试后，后台字幕识别遇到临时故障最多重试 10 次。PDF 每页独立等待 90 秒，超时重试时延长至 150 秒。</small><div class="form-columns"><label>超时（毫秒）<input v-model.number="form.timeoutMs" type="number" min="1000" max="60000" /></label><label>临时故障重试次数<input v-model.number="form.maxRetries" type="number" min="0" max="2" /></label></div><label class="inline-field"><input v-model="form.enabled" type="checkbox" /> 启用供应商</label></details>
          <label v-if="saved&&form.apiProtocol==='OPENAI_COMPATIBLE'&&testChoices.length">连接测试目标<UiSelect v-model="testModelId"><option value="">读取模型列表</option><option v-for="test in testChoices" :key="test.id" :value="test.id">{{ test.label }}</option></UiSelect></label>
          <small v-if="saved && !libreTranslate">{{ modified ? '有未保存的更改，请保存后再测试。' : testModelId ? '将实际调用所选模型，可能产生少量费用。' : '读取列表仅检查连接。添加模型后可选择具体模型试用。' }}</small>
          <p v-if="checkMessage" class="connection-message" role="status">{{ checkMessage }}</p>
          <div class="dialog-footer"><UiButton v-if="saved" variant="icon" aria-label="删除供应商" title="删除供应商" @click="confirm='provider'"><Trash2 :size="16" /></UiButton><UiButton v-if="saved && form.apiProtocol!=='ANTHROPIC_MESSAGES'" :disabled="busy||!form.enabled||modified" @click="testConnection">测试连接</UiButton><UiButton type="submit" variant="primary" :disabled="busy">{{ pendingLocalModel && localProvider ? '保存并添加模型' : '保存配置' }}</UiButton></div>
        </form>
      </section>
      <section v-if="saved" ref="modelSection" class="settings-card">
        <div class="section-heading"><h2>{{ libreTranslate ? '翻译能力' : '模型' }}</h2><div v-if="!libreTranslate" class="heading-actions"><UiButton size="small" :disabled="busy||modified||!form.enabled||form.apiProtocol!=='OPENAI_COMPATIBLE'" @click="discover">获取模型</UiButton><UiButton size="small" @click="editModel()"><Plus :size="15" /> 手动添加</UiButton></div></div>
        <p v-if="!models.length" class="muted">暂无模型。可从供应商获取列表，或手动填写控制台中的模型 ID。</p>
        <div v-else class="setting-row"><small>在用途绑定中选择各项任务的默认模型。</small><UiButton size="small" @click="section='bindings'">设置默认用途</UiButton></div>
        <div v-for="model in models" :key="model.id" class="setting-row"><div><strong>{{ model.displayName || model.modelIdentifier }}</strong><small>{{ model.capabilities.map(key=>capabilityLabels[key]||key).join(' · ') }}{{ model.enabled?'':' · 已禁用' }}</small></div><UiButton v-if="!libreTranslate" size="small" @click="editModel(model)">编辑</UiButton></div>
      </section>
    </div>
  </div>
  <UiDialog v-model="modelOpen" :busy="modelSaving" :title="modelForm.id ? '编辑模型' : localProvider ? '添加本地模型' : '添加模型'">
    <form class="form-stack" @submit.prevent="saveModel">
      <label v-if="discovered.length && !modelForm.id">已读取的模型<UiSelect :model-value="modelForm.modelIdentifier" @update:model-value="modelForm.modelIdentifier=$event || ''">
        <option value="">手动填写</option>
        <option v-for="model in discovered" :key="model.modelIdentifier" :value="model.modelIdentifier">{{ model.displayName }}</option>
      </UiSelect></label>
      <label>模型 ID<input v-model.trim="modelForm.modelIdentifier" required maxlength="200" :placeholder="localProvider ? '例如 my-model:latest' : undefined" /></label>
      <small v-if="localProvider">填写 <code>ollama list</code> 中的完整模型名，包含标签。选中视觉能力前请确认模型支持图片输入。</small>
      <label>显示名称<input v-model.trim="modelForm.displayName" maxlength="200" /></label>
      <div class="form-stack">
        <strong>按用途选择能力</strong>
        <div class="role-picks"><button v-for="role in roles" :key="role.name" type="button"
          :aria-pressed="role.caps.length===modelForm.capabilities.length && role.caps.every(cap=>modelForm.capabilities.includes(cap))"
          @click="modelForm.capabilities=[...role.caps]">{{ role.name }}</button></div>
        <small>快捷选项会替换下方勾选。请按模型实际支持的能力调整，勾选不会改变模型本身。</small>
      </div>
      <div class="tag-list"><label v-for="(label,key) in capabilityLabels" :key="key" class="inline-field"><input v-model="modelForm.capabilities" type="checkbox" :value="key" />{{ label }}</label></div>
      <small v-if="modelForm.capabilities.includes('ASR')">语音模型需要支持带分段时间戳的接口。OpenAI 可使用 whisper-1。</small>
      <label class="inline-field"><input v-model="modelForm.enabled" type="checkbox" /> 启用模型</label>
      <div class="dialog-footer">
        <UiButton v-if="modelForm.id" variant="danger" :disabled="modelSaving" @click="removeModel">删除模型</UiButton>
        <UiButton variant="primary" :disabled="modelSaving" type="submit">保存模型</UiButton>
      </div>
    </form>
  </UiDialog>
  <UiDialog :model-value="!!confirm" :title="confirm==='key'?'清除 API Key':'删除供应商'" @update:model-value="!$event && (confirm='')"><p>{{ confirm==='key'?'继续后需要重新输入密钥才能调用此供应商。':'该供应商的模型及用途绑定会同时移除。' }}</p><div class="dialog-footer"><UiButton @click="confirm=''">取消</UiButton><UiButton variant="danger" @click="applyConfirm">确认</UiButton></div></UiDialog>
</template>

<style scoped>
@media (min-width:1000px) {
  .provider-selector { position:sticky; top:14px; max-height:calc(100vh - 60px); align-self:start; overflow:auto; }
}
.setup-guide .section-heading { flex-wrap:wrap; margin:0; }
.setup-guide h2 { margin:0; }
.setup-guide p, .recognition-settings p { font-size:.85rem; line-height:1.6; margin:0; }
.setup-steps { display:grid; gap:8px; grid-template-columns:repeat(auto-fit,minmax(min(100%,175px),1fr)); }
.setup-steps button { display:grid; grid-template-columns:auto 1fr; gap:5px 8px; align-content:start; padding:14px 12px; border:1px solid var(--border); border-radius:10px; text-align:left; }
.setup-steps span { color:var(--accent-ink); background:var(--accent-wash); border-radius:5px; font-size:.75rem; padding:2px 5px; align-self:center; font-weight:650; }
.setup-steps strong { font-size:.9rem; }
.setup-steps small { grid-column:2; font-size:.8rem; color:var(--muted); }
.role-picks { display:flex; flex-wrap:wrap; gap:6px; }
.role-picks button { border:1px solid var(--border); border-radius:7px; padding:7px 10px; font-size:.84rem; }
.setup-steps button:hover,.role-picks button:hover { background:var(--hover); }
.role-picks [aria-pressed=true] { background:var(--accent-wash); color:var(--accent-ink); border-color:var(--accent-ink); }

.recognition-heading { display:flex; align-items:center; gap:11px; margin-bottom:5px; }
.recognition-heading h2 { margin:0; }
.recognition-heading .status-pill { margin-left:auto; flex:none; }
.recognition-icon { flex:none; display:grid; place-items:center; width:38px; height:38px; border-radius:9px; color:var(--accent-ink); background:var(--accent-wash); }
.recognition-settings .settings-card { display:grid; gap:12px; }
.recognition-settings label { display:grid; gap:6px; min-width:0; }
.recognition-settings .setting-row { padding:8px 0; }
.provider-section-label { margin:12px 0 3px 7px; font-size:.78rem; font-weight:650; }
.local-model-section { display:grid; gap:12px; }
.local-model-section h2 { margin:0; }
.local-model-section label { display:grid; gap:6px; }
.local-model-section .setting-row { padding-block:7px; }
.local-address { overflow-wrap:anywhere; }
.local-links { font-size:.85rem; }
.local-catalog { list-style:none; padding:0; margin:0; }
.local-catalog-item { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px 14px; padding:12px 0; border-top:1px solid var(--border); }
.local-catalog-item p { margin:3px 0 5px; font-size:.85rem; }
.local-catalog-item code { display:inline-block; padding:4px 8px; background:var(--soft); border-radius:6px; user-select:all; overflow-wrap:anywhere; }
.local-catalog-item .bare-link { font-size:.85rem; }
</style>
