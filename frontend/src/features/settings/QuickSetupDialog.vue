<script setup lang="ts">
import { ref } from 'vue'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import { errorText } from '../../api/http'
import SubtitleLanguageFields from './SubtitleLanguageFields.vue'
import { accentOptions, preferredStudyLevels, subtitlePreferenceLanguages } from './preferenceOptions'

const emit = defineEmits<{ close:[] }>()
const session = useSession()
const notices = useNotices()
const { source:initialSource, target:initialTarget } = subtitlePreferenceLanguages(session.preferences.preferences)
const source = ref(initialSource)
const target = ref(initialTarget)
const theme = ref(session.preferences.theme)
const accent = ref(session.preferences.accentColor)
const levels = ref(preferredStudyLevels(session.preferences.preferences))
const open = ref(true)
const saving = ref(false)
const error = ref('')
const commonLevels = [
  { code:'CET4', label:'四级' }, { code:'CET6', label:'六级' }, { code:'IELTS', label:'雅思' },
  { code:'TOEFL', label:'托福' }, { code:'POSTGRAD', label:'考研英语' },
]

async function save() {
  saving.value = true
  error.value = ''
  try {
    await session.save({ theme:theme.value, accentColor:accent.value, preferences:{
      quickSetupPending:false,
      recognitionSourceLanguage:source.value, translationTargetLanguage:target.value,
      learningLanguage:source.value, nativeLanguage:target.value, studyLevelCodes:[...levels.value],
    } })
  } catch (reason) { error.value = errorText(reason) }
  finally { saving.value = false }
}

function changeOpen(value: boolean) {
  if (value || !open.value || saving.value) return
  open.value = false
  emit('close')
  void session.save({ preferences:{ quickSetupPending:false } }).catch(notices.failed)
}
</script>

<template>
  <UiDialog :model-value="open" title="快速设置" description="设定常用偏好，之后可在设置中修改。" :busy="saving" @update:model-value="changeOpen">
    <form class="form-stack" @submit.prevent="save">
      <div class="form-columns">
        <label>外观<UiSelect v-model="theme" aria-label="外观">
          <option value="system">跟随系统</option><option value="light">浅色</option><option value="dark">深色</option>
        </UiSelect></label>
        <label>强调色<UiSelect v-model="accent" aria-label="强调色">
          <option v-for="color in accentOptions" :key="color.hex" :value="color.hex">{{ color.name }}</option>
        </UiSelect></label>
      </div>
      <SubtitleLanguageFields v-model:source="source" v-model:target="target" />
      <fieldset class="quick-levels">
        <legend>学习等级</legend>
        <div class="level-options">
          <label v-for="level in commonLevels" :key="level.code" class="inline-field">
            <input v-model="levels" type="checkbox" :value="level.code" />{{ level.label }}
          </label>
        </div>
        <small class="muted">所选词表将用于新建自测的默认抽题范围。</small>
      </fieldset>
      <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      <div class="dialog-footer">
        <UiButton :disabled="saving" @click="changeOpen(false)">跳过</UiButton>
        <UiButton type="submit" variant="primary" :disabled="saving">{{ saving ? '正在保存…' : '保存并继续' }}</UiButton>
      </div>
    </form>
  </UiDialog>
</template>

<style scoped>
.quick-levels { min-width:0; }
.quick-levels legend { font-weight:600; margin-bottom:7px; }
.level-options { display:flex; flex-wrap:wrap; gap:7px; margin-bottom:7px; }
.level-options label { display:flex; flex-direction:row; align-items:center; gap:6px; padding:5px 8px; border:1px solid var(--border); border-radius:6px; cursor:pointer; }
.level-options label:has(:checked) { color:var(--accent-ink); border-color:var(--accent-fill); background:var(--accent-wash); }
</style>
