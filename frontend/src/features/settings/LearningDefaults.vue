<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import { api, errorText } from '../../api/http'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Category } from '../../types/model'
import { useAgentChats } from '../agent/agentChat'
import WordCategoryPicker from '../vocabulary/WordCategoryPicker.vue'
import SubtitleLanguageFields from './SubtitleLanguageFields.vue'
import { defaultAgentStrength, preferredStudyLevels, strengthOptions, subtitlePreferenceLanguages } from './preferenceOptions'

const session = useSession()
const notices = useNotices()
const agent = useAgentChats()
const settings = session.preferences.preferences
const strength = ref(defaultAgentStrength(settings))
const languages = subtitlePreferenceLanguages(settings)
const source = ref(languages.source)
const target = ref(languages.target)
const levels = ref(preferredStudyLevels(settings))
const agentModel = ref(typeof settings.agentModelId==='string' ? settings.agentModelId : '')
const recognitionModel = ref(typeof settings.recognitionModelId==='string' ? settings.recognitionModelId : '')
const audioRecognitionModel = ref(typeof settings.audioRecognitionModelId==='string' ? settings.audioRecognitionModelId : '')
const visionModels = computed(() => agent.models.filter(model => model.vision))
const levelsInCatalog = ref<Category[]>([])
const levelsLoaded = ref(false)
const modelsLoaded = ref(false)
const modelError = ref('')
const levelError = ref('')
const saving = ref(false)
const selectedLevels = computed(() => levelsInCatalog.value.filter(level => levels.value.includes(level.code)).map(level=>level.name))
const unavailableModel = computed(() => modelsLoaded.value && (
  (audioRecognitionModel.value && !agent.models.some(model=>model.id===audioRecognitionModel.value)) ||
  (agentModel.value && !agent.models.some(model=>model.id===agentModel.value)) ||
  (recognitionModel.value && !visionModels.value.some(model=>model.id===recognitionModel.value))
))

onMounted(() => {
  void agent.loadModels().then(()=>{ modelsLoaded.value=true }).catch(error=>{ modelError.value=errorText(error) })
  void api<Category[]>('/dictionary/categories').then(categories=>{
    levelsInCatalog.value=categories.filter(item=>!item.code.startsWith('TOPIC_') && !item.code.startsWith('DOMAIN_'))
    levelsLoaded.value=true
  }).catch(error=>{ levelError.value=errorText(error) })
})

async function save() {
  saving.value=true
  const preferences: Record<string,unknown> = { recognitionSourceLanguage:source.value, translationTargetLanguage:target.value, agentStrength:strength.value }
  if (levelsLoaded.value) preferences.studyLevelCodes=[...levels.value]
  const saved = session.preferences.preferences
  if (modelsLoaded.value && agentModel.value!==String(saved.agentModelId || '') &&
      (!agentModel.value || agent.models.some(model=>model.id===agentModel.value))) preferences.agentModelId=agentModel.value
  if (modelsLoaded.value && recognitionModel.value!==String(saved.recognitionModelId || '') &&
      (!recognitionModel.value || visionModels.value.some(model=>model.id===recognitionModel.value))) preferences.recognitionModelId=recognitionModel.value
  if (modelsLoaded.value && audioRecognitionModel.value!==String(saved.audioRecognitionModelId || '') &&
      (!audioRecognitionModel.value || agent.models.some(model=>model.id===audioRecognitionModel.value))) preferences.audioRecognitionModelId=audioRecognitionModel.value
  try {
    await session.save({ preferences })
    notices.show('偏好已保存')
  } catch (error) { notices.failed(error) }
  finally { saving.value=false }
}
</script>

<template>
  <section class="settings-card">
    <h2>字幕识别、模型与学习等级</h2>
    <form class="form-stack" @submit.prevent="save">
      <SubtitleLanguageFields v-model:source="source" v-model:target="target" />
      <div class="form-columns model-preferences">
        <label>智能体对话模型<UiSelect v-model="agentModel" aria-label="智能体对话模型" :disabled="!modelsLoaded">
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
      <label>新聊天默认思考强度<UiSelect v-model="strength"><option v-for="item in strengthOptions" :key="item.value" :value="item.value">{{ item.name }}</option></UiSelect></label>
      <p v-if="modelError" class="error-text" role="alert">{{ modelError }}</p>
      <p v-else-if="unavailableModel" class="muted">之前选用的模型已不可用，可以重新选择。</p>
      <p v-else-if="modelsLoaded && (!agent.models.length || !visionModels.length)" class="muted">
        {{ agent.models.length ? '视频识别需要视觉模型，音频识别可以使用文本模型。' : '还没有可用的模型。' }}
        <RouterLink class="bare-link" to="/settings/ai">配置模型</RouterLink>
      </p>
      <div class="level-preferences">
        <WordCategoryPicker v-model="levels" :categories="levelsInCatalog" label="选择学习等级" search-label="搜索级别或词表" :disabled="!levelsLoaded" />
        <small class="muted" v-if="selectedLevels.length">{{ selectedLevels.join('、') }}</small>
        <small class="muted" v-else>应用于新建自测的默认抽题范围。</small>
      </div>
      <p v-if="levelError" class="error-text" role="alert">{{ levelError }}</p>
      <div class="dialog-footer"><UiButton type="submit" variant="primary" :disabled="saving">保存识别与学习默认项</UiButton></div>
    </form>
  </section>
</template>

<style scoped>
.model-preferences :deep(.select-trigger span) { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.level-preferences { display:flex; gap:8px 12px; align-items:center; flex-wrap:wrap; }
</style>
