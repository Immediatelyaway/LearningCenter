<script lang="ts">
export type { ChatStrength as AgentStrength } from '../agent/agentChat'
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { SlidersHorizontal } from 'lucide-vue-next'
import AgentChatStrength from '../agent/AgentChatStrength.vue'
import type { ChatStrength } from '../agent/agentChat'

const props = defineProps<{ models: { id: string; name: string; provider: string }[]; disabled?: boolean; audioOnly?: boolean }>()
const modelId = defineModel<string>('modelId', { required:true })
const strength = defineModel<ChatStrength>('strength', { required:true })
const options = computed(()=>props.models.map(model=>({id:model.id,label:model.name+' · '+model.provider})))
</script>

<template>
  <section class="agent-controls" aria-label="智能体设置">
    <div v-if="models.length" class="agent-settings">
      <span>基座模型与思考强度</span>
      <AgentChatStrength v-model="strength" v-model:model-id="modelId" :models="options" :disabled="disabled" modal />
    </div>
    <div v-else class="agent-settings">
      <p class="muted">{{ audioOnly ? '请先添加支持文本生成的基座模型。' : '请先添加支持图像输入的基座模型。' }}</p>
      <RouterLink v-if="!disabled" to="/settings/ai?view=provider" class="ui-button default"
        aria-label="配置基座模型"><SlidersHorizontal :size="16" /> 去设置</RouterLink>
    </div>
  </section>
</template>

<style scoped>
.agent-controls { min-width:0; }
.agent-settings { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px; }
.agent-settings > span,.agent-settings > p { font-size:.87rem; }
</style>
