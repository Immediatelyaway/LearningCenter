<script setup lang="ts">
import { lite } from '../../app/edition'
import { computed, onMounted, ref } from 'vue'
import UiButton from '../../components/UiButton.vue'
import { api, errorText } from '../../api/http'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Category } from '../../types/model'
import WordCategoryPicker from '../vocabulary/WordCategoryPicker.vue'
import SubtitleLanguageFields from './SubtitleLanguageFields.vue'
import ModelDefaults from './ModelDefaults.vue'
import { preferredStudyLevels, subtitlePreferenceLanguages } from './preferenceOptions'

const session = useSession()
const notices = useNotices()
const settings = session.preferences.preferences
const modelDefaults = ref<InstanceType<typeof ModelDefaults>>()
const languages = subtitlePreferenceLanguages(settings)
const source = ref(languages.source)
const target = ref(languages.target)
const levels = ref(preferredStudyLevels(settings))
const levelsInCatalog = ref<Category[]>([])
const levelsLoaded = ref(false)
const levelError = ref('')
const saving = ref(false)
const selectedLevels = computed(() => levelsInCatalog.value.filter(level => levels.value.includes(level.code)).map(level=>level.name))
onMounted(() => {
  void api<Category[]>('/dictionary/categories').then(categories=>{
    levelsInCatalog.value=categories.filter(item=>!item.code.startsWith('TOPIC_') && !item.code.startsWith('DOMAIN_') && !item.code.startsWith('PHRASE_'))
    levelsLoaded.value=true
  }).catch(error=>{ levelError.value=errorText(error) })
})

async function save() {
  saving.value=true
  const preferences: Record<string,unknown> = { recognitionSourceLanguage:source.value, translationTargetLanguage:target.value, ...modelDefaults.value?.values() }
  if (!lite && levelsLoaded.value) preferences.studyLevelCodes=[...levels.value]
  try {
    await session.save({ preferences })
    notices.show('偏好已保存')
  } catch (error) { notices.failed(error) }
  finally { saving.value=false }
}
</script>

<template>
  <section class="settings-card">
    <h2>{{ lite ? '字幕识别与模型' : '字幕识别、模型与学习等级' }}</h2>
    <form class="form-stack" @submit.prevent="save">
      <SubtitleLanguageFields v-model:source="source" v-model:target="target" />
      <ModelDefaults ref="modelDefaults" />
      <div v-if="!lite" class="level-preferences">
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
.level-preferences { display:flex; gap:8px 12px; align-items:center; flex-wrap:wrap; }
</style>
