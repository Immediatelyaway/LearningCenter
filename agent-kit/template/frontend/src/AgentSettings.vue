<script setup lang="ts">
import { onMounted,ref } from 'vue'
import ProviderSettings from './features/settings/ProviderSettings.vue'
import { useSession } from './stores/session'
import { useNotices } from './stores/notices'
import { useAgentChats } from './features/agent/agentChat'
import { defaultAgentStrength,strengthOptions } from './features/settings/preferenceOptions'
import UiSelect from './components/UiSelect.vue'
import UiButton from './components/UiButton.vue'

const session=useSession(), agent=useAgentChats(), notices=useNotices()
const model=ref(String(session.preferences.preferences.agentModelId || ''))
const strength=ref(defaultAgentStrength(session.preferences.preferences))
const refresh=()=>agent.loadModels().catch(notices.failed)
onMounted(refresh)
async function save(){
  try {
    await session.save({preferences:{agentModelId:model.value,agentStrength:strength.value}})
    notices.show('新会话偏好已保存')
  } catch(e){notices.failed(e)}
}
</script>
<template>
  <section class="kit-settings">
    <h1>智能体设置</h1>
    <form class="settings-card defaults" @submit.prevent="save">
      <h2>新会话默认设置</h2>
      <label>默认模型<UiSelect v-model="model" aria-label="默认模型">
        <option value="">每次手动选择</option>
        <option v-for="item in agent.models" :key="item.id" :value="item.id">{{ item.label }}</option>
      </UiSelect></label>
      <label>思考强度<UiSelect v-model="strength" aria-label="思考强度">
        <option v-for="item in strengthOptions" :key="item.value" :value="item.value">{{item.name}}</option>
      </UiSelect></label>
      <div class="buttons"><UiButton type="button" @click="refresh">刷新模型</UiButton> <UiButton variant="primary" type="submit">保存偏好</UiButton></div>
    </form>
    <ProviderSettings :recognition="false" />
  </section>
</template>
<style scoped>
.kit-settings{max-width:1120px;margin:auto;padding:clamp(14px,4vw,44px);display:grid;gap:24px}
.kit-settings>*{min-width:0}
.defaults{display:grid;grid-template-columns:minmax(0,2fr) minmax(120px,1fr) auto;gap:16px;align-items:end}
.defaults h2{grid-column:1/-1}
.defaults label{display:grid;gap:6px;font-size:.9rem;min-width:0}
.buttons{display:flex;gap:8px;flex-wrap:wrap}
@media(max-width:1050px){.defaults{grid-template-columns:minmax(0,1fr)}}
</style>
