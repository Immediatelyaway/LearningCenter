<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useSession } from '../../stores/session'
import { agentOptions, optionsKey, type AgentOptions } from './agentOptions'

const props=defineProps<{model:string}>()
const session=useSession()
const key=computed(()=>optionsKey(session.user?.id,props.model))
const options=ref<AgentOptions>({})
const note=ref('')
watch(key,k=>{ options.value=agentOptions(k) ?? {}; note.value='' },{immediate:true})
function save(reset:boolean) {
  try {
    if (!key.value) return
    if(reset) {
      localStorage.removeItem(key.value)
      options.value={}
    } else {
      localStorage.setItem(key.value,JSON.stringify(options.value))
    }
    note.value=reset?'已恢复默认设置':'已保存，下次提问生效'
  } catch { note.value='无法保存到本机' }
}
</script>

<template>
  <details class="agent-options">
    <summary>模型参数</summary>
    <form @submit.prevent="save(false)" @input="note=''">
      <label>温度<input v-model.number="options.temperature" type="number" min="0" max="2" step="0.1" placeholder="模型默认" /></label>
      <label>上下文容量<input v-model.number="options.capacity" type="number" min="4096" max="256000" placeholder="32768" /></label>
      <label>每轮 Token 预算<input v-model.number="options.budget" type="number" min="1024" max="512000" placeholder="65536" /></label>
      <label>最多决策次数<input v-model.number="options.steps" type="number" min="1" max="24" placeholder="跟随强度" /></label>
      <label>原生工具调用<input type="checkbox" v-model="options.nativeTools" /></label>
      <small>仅在模型支持时开启。开启后整段显示回复。设置保存在本机，仅对当前模型的独立智能体生效。</small>
      <div>
        <button type="button" @click="save(true)">恢复默认</button>
        <button type="submit">保存参数</button>
      </div>
      <small v-if="note" role="status">{{ note }}</small>
    </form>
  </details>
</template>

<style scoped>
.agent-options { border-top:1px solid var(--border); padding-top:8px; margin-top:6px; font-size:.86rem; }
summary { cursor:pointer; padding:4px; }
form { display:grid; gap:9px; padding:10px 4px 0; }
label,form>div { display:flex; align-items:center; justify-content:space-between; gap:8px; }
input[type=number] { width:104px; font-size:inherit; padding:5px; }
input[type=checkbox] { width:16px; height:16px; }
small { color:var(--muted); line-height:1.55; }
button { padding:6px 10px; border-radius:8px; background:var(--soft); }
button[type=submit] { background:var(--accent-fill); color:var(--accent-text,white); }
</style>
