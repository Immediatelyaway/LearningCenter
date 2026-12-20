<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { Sparkles } from 'lucide-vue-next'
import { api } from '../../api/http'
import { embedded } from '../../app/edition'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Entry } from '../../types/model'

const props=defineProps<{word:string;language:string;sentence?:string}>()
const emit=defineEmits<{saved:[entry:Entry]}>()
const notices=useNotices()
const session=useSession()
const busy=ref(false)
type Model={id:string;name:string;label?:string}
const choices=ref<Model[]>([])
const selected=ref('')
let version=0
function reset() {
  version++
  busy.value=false
  choices.value=[]
  selected.value=''
}
watch(()=>[props.word,props.language],reset)
onBeforeUnmount(reset)
async function generate() {
  if(busy.value) return
  const request=++version
  busy.value=true
  try {
    const {word,language,sentence}=props
    const {items}=await api<{items:Model[]}>('/agent/models')
    if(request!==version) return
    if(!items.length) throw new Error('请先在「设置 → AI 供应商」中启用文本模型。')
    const id=selected.value || session.preferences.preferences.agentModelId
    const model=items.find(m=>m.id===id) || (items.length===1 ? items[0] : undefined)
    if(!model) {
      choices.value=items
      selected.value=items[0].id
      return
    }
    const entry=await api<Entry>('/dictionary/generate',{method:'POST',body:{word,language,modelId:model.id,
      sentence:/\s/u.test(word.trim()) ? sentence?.slice(0,2000) : undefined}})
    notices.show('「'+entry.lemma+'」已收录到本机词库')
    if(request===version) emit('saved',entry)
  } catch(error) { notices.failed(error) }
  finally { if(request===version) busy.value=false }
}
</script>
<template>
  <div v-if="embedded && word.trim()" class="generate-word">
    <select v-if="choices.length" v-model="selected" aria-label="补词模型" :disabled="busy">
      <option v-for="m in choices" :key="m.id" :value="m.id">{{ m.label || m.name }}</option>
    </select>
    <button type="button" :disabled="busy" title="将所选词语及短语所在原句发送给文本模型，生成常用释义并保存到本机词库" @click="generate">
      <Sparkles :size="14"/>{{ busy?'正在生成…':'AI 补义并保存' }}
    </button>
  </div>
</template>
<style scoped>
.generate-word { display:flex; flex-wrap:wrap; gap:6px; align-items:center }
.generate-word select { width:100%; min-width:0 }
.generate-word button { display:inline-flex; align-items:center; gap:6px; font-size:.86rem; font-weight:550; color:var(--accent-ink); background:var(--accent-wash); border-radius:7px; padding:7px 10px }
.generate-word button:hover { color:var(--surface); background:var(--text) }
.generate-word button:disabled { opacity:.65; cursor:wait }
</style>
