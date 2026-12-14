<script setup lang="ts">
import { lite } from '../../app/edition'
import { computed, onMounted, ref } from 'vue'
import { errorText } from '../../api/http'
import { useSession } from '../../stores/session'
import { defaultAgentStrength, strengthOptions } from './preferenceOptions'
import UiSelect from '../../components/UiSelect.vue'
import { useAgentChats } from '../agent/agentChat'

const session = useSession()
const agent = useAgentChats()
const settings = session.preferences.preferences
const strength = ref(defaultAgentStrength(settings))
const agentModel = ref(typeof settings.agentModelId==='string' ? settings.agentModelId : '')
const recognitionModel = ref(typeof settings.recognitionModelId==='string' ? settings.recognitionModelId : '')
const audioRecognitionModel = ref(typeof settings.audioRecognitionModelId==='string' ? settings.audioRecognitionModelId : '')
const visionModels = computed(() => agent.models.filter(model => model.vision))
const modelsLoaded = ref(false)
const modelError = ref('')
const unavailableModel = computed(() => modelsLoaded.value && (
  (audioRecognitionModel.value && !agent.models.some(model=>model.id===audioRecognitionModel.value)) ||
  (agentModel.value && !agent.models.some(model=>model.id===agentModel.value)) ||
  (recognitionModel.value && !visionModels.value.some(model=>model.id===recognitionModel.value))
))

onMounted(() => {
  void agent.loadModels().then(()=>{ modelsLoaded.value=true }).catch(error=>{ modelError.value=errorText(error) })
})

function values() {
  const preferences: Record<string,unknown> = { agentStrength:strength.value }
  const saved = session.preferences.preferences
  if (modelsLoaded.value && agentModel.value!==String(saved.agentModelId || '') &&
      (!agentModel.value || agent.models.some(model=>model.id===agentModel.value))) preferences.agentModelId=agentModel.value
  if (modelsLoaded.value && recognitionModel.value!==String(saved.recognitionModelId || '') &&
      (!recognitionModel.value || visionModels.value.some(model=>model.id===recognitionModel.value))) preferences.recognitionModelId=recognitionModel.value
  if (modelsLoaded.value && audioRecognitionModel.value!==String(saved.audioRecognitionModelId || '') &&
      (!audioRecognitionModel.value || agent.models.some(model=>model.id===audioRecognitionModel.value))) preferences.audioRecognitionModelId=audioRecognitionModel.value
  return preferences
}
defineExpose({ values })
</script>

<template>
  <div class="form-columns model-preferences">
    <label v-if="!lite">智能体对话模型<UiSelect v-model="agentModel" aria-label="智能体对话模型" :disabled="!modelsLoaded">
      <option value="">每次选择</option>
      <option v-for="model in agent.models" :key="model.id" :value="model.id">{{ model.label }}</option>
    </UiSelect></label>
    <label>视频字幕识别基座模型<UiSelect v-model="recognitionModel" aria-label="字幕识别基座模型" :disabled="!modelsLoaded">
      <option value="">每次选择</option>
      <option v-for="model in visionModels" :key="model.id" :value="model.id">{{ model.label }}</option>
    </UiSelect></label>
    <label>音频识别基座模型<UiSelect v-model="audioRecognitionModel" :disabled="!modelsLoaded">
      <option value="">每次选择</option>
      <option v-for="model in agent.models" :key="model.id" :value="model.id">{{ model.label }}</option>
    </UiSelect></label>
  </div>
  <label v-if="!lite">新聊天默认思考强度<UiSelect v-model="strength"><option v-for="item in strengthOptions" :key="item.value" :value="item.value">{{ item.name }}</option></UiSelect></label>
  <p v-if="modelError" class="error-text" role="alert">{{ modelError }}</p>
  <p v-else-if="unavailableModel" class="muted">之前选用的模型已不可用，可以重新选择。</p>
  <p v-else-if="modelsLoaded && (!agent.models.length || !visionModels.length)" class="muted">
    {{ agent.models.length ? '视频识别需要视觉模型，音频识别可以使用文本模型。' : '还没有可用的模型。' }}
    <RouterLink class="bare-link" to="/settings/ai">配置模型</RouterLink>
  </p>
</template>
<style scoped>
.model-preferences :deep(.select-trigger span) { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
</style>
