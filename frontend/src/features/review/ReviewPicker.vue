<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Check, Search } from 'lucide-vue-next'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import Pager from '../../components/Pager.vue'
import { useNotices } from '../../stores/notices'
import { reviewApi, sources, type Source } from './review'
import { usePage } from './useDaily'

const props = defineProps<{ initial:Source }>()
const emit = defineEmits<{ close:[]; saved:[count:number] }>()
const notices = useNotices()
const kind = ref(props.initial)
const page = ref(1)
const input = ref('')
const term = ref('')
const saving = ref(false)
const groups = ref<Record<Source,Set<string>>>({WORD:new Set(), PHRASE:new Set(), LINE:new Set()})
const selected = computed(()=>groups.value[kind.value])
const count = computed(()=>sources.reduce((n,s)=>n+groups.value[s.value].size,0))
const counts = ref<Partial<Record<Source,number>>>({})
let initial = true
let timer:number|undefined
watch(input,value=>{
  clearTimeout(timer)
  timer=window.setTimeout(()=>{ page.value=1; term.value=value.trim() },220)
})
onBeforeUnmount(()=>clearTimeout(timer))
watch(kind,()=>{ input.value=term.value=''; page.value=1 })
const {items,total,busy,error,refresh} = usePage(async signal=>{
  const data=await reviewApi.choices(kind.value,term.value,page.value,signal)
  if (signal.aborted) return data
  if (data.counts && !term.value && page.value===1) {
    counts.value=data.counts
    if (initial && !data.total && !input.value) {
      const alternative=sources.find(s=>data.counts[s.value])
      if (alternative) kind.value=alternative.value
    }
  }
  initial=false
  return data
},()=>[kind.value,term.value,page.value])
const allChecked = computed(()=>items.value.length && items.value.every(i=>selected.value.has(i.id)))
function toggle(id:string) {
  if (selected.value.has(id)) selected.value.delete(id)
  else if (count.value<50) selected.value.add(id)
}
function selectKind(value:Source) {
  initial=false
  kind.value=value
}
function togglePage() {
  const remove = allChecked.value
  for (const row of items.value) {
    if (remove) selected.value.delete(row.id)
    else if (count.value<50) selected.value.add(row.id)
  }
}
async function save() {
  if (saving.value || !count.value) return
  saving.value=true
  try {
    const batch=sources.map(s=>({kind:s.value,ids:[...groups.value[s.value]]})).filter(s=>s.ids.length)
    const result = await reviewApi.enrollBatch(batch)
    notices.show(result.added ? '已加入 '+result.added+' 张复习卡' : '没有新增卡片，收藏可能已变更')
    emit('saved',result.added)
  } catch (failure) { notices.failed(failure) }
  finally { saving.value=false }
}
</script>

<template>
  <UiDialog :model-value="true" title="从收藏加入复习" size="lg" :busy="saving"
    description="只列出还没加入的收藏。可以跨分类勾选，每次最多 50 条。"
    @update:model-value="!$event && emit('close')">
    <template #header>
      <div class="pick-controls">
        <div class="segmented">
          <button v-for="option in sources" :key="option.value" :class="{selected:kind===option.value}"
            :aria-label="option.label" :aria-pressed="kind===option.value" :disabled="saving" @click="selectKind(option.value)">
            {{ option.label }}<small v-if="counts[option.value]!=null">{{ groups[option.value].size ? '已选 '+groups[option.value].size : counts[option.value] }}</small>
          </button>
        </div>
        <div class="search-bar"><Search :size="16" /><input v-model="input" aria-label="搜索可加入的收藏" :disabled="saving" maxlength="200" placeholder="搜索收藏…" /></div>
      </div>
    </template>
    <div class="pick-content">
      <p v-if="busy" role="status">正在读取收藏…</p>
      <p v-else-if="error" class="error-text" role="alert">{{ error }} <UiButton size="small" @click="refresh">重试</UiButton></p>
      <div v-else-if="!items.length" class="pick-empty">
        <strong>{{ term ? '没有匹配的收藏' : '这一类暂无可加入的收藏' }}</strong>
        <template v-if="!term">
          <span>{{ kind==='LINE'?'在字幕旁点星标，收藏值得反复听的原句。':'在词库或字幕中点星标，收藏想记住的表达。' }}</span>
          <RouterLink class="ui-button" :to="kind==='LINE'?'/library':'/dictionary'">{{ kind==='LINE'?'去资料库选素材':'去公共词库' }}</RouterLink>
        </template>
        <UiButton v-else @click="input=''">清除搜索</UiButton>
      </div>
      <template v-else>
        <div class="pick-meta">
          <span>可加入 {{ total }} 条</span>
          <UiButton size="small" variant="ghost" :disabled="saving" @click="togglePage">{{ allChecked ? '取消本页' : '全选本页' }}</UiButton>
        </div>
        <label v-for="row in items" :key="row.id" class="pick-row">
          <input type="checkbox" :checked="selected.has(row.id)" :disabled="saving || (count>=50&&!selected.has(row.id))" @change="toggle(row.id)" />
          <span><strong>{{ row.text || row.detail }}</strong><small v-if="row.text && row.detail">{{ row.detail }}</small></span>
        </label>
      </template>
    </div>
    <template #footer>
      <Pager v-if="!busy && !error" v-model="page" :total="total" :size="20" />
      <span class="pick-count" role="status">已选 {{ count }} / 50</span>
      <UiButton variant="primary" :disabled="!count||saving" @click="save"><Check :size="16" />{{ saving?'加入中…':'加入复习' }}</UiButton>
    </template>
  </UiDialog>
</template>

<style scoped>
.pick-controls,.pick-meta { display:flex; align-items:center; flex-wrap:wrap; gap:10px; justify-content:space-between }
.pick-controls { margin-bottom:14px }
.pick-controls .search-bar { min-width:0; flex:1 1 175px }
.pick-controls .segmented { max-width:100% }
.pick-controls .segmented button { display:flex; align-items:center; justify-content:center; height:auto; min-height:32px; padding:5px 11px; white-space:nowrap }
.pick-controls .segmented small { font-size:.76rem; margin-left:5px; color:var(--muted) }
@media(max-width:580px) {
  .pick-controls .segmented { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); width:100% }
  .pick-controls .segmented button { flex-direction:column; min-width:0; padding:4px; line-height:1.35 }
  .pick-controls .segmented small { display:block; margin:2px 0 0; overflow:hidden; text-overflow:ellipsis }
}
.pick-meta,.pick-count { color:var(--muted); font-size:.86rem }
.pick-count { margin-left:auto }
.pick-row { cursor:pointer; display:flex; align-items:center; padding:13px 6px; gap:14px; border-bottom:1px solid var(--border); overflow-wrap:anywhere }
.pick-row:hover { background:var(--soft) }
.pick-row:has(:checked) { background:var(--accent-wash) }
.pick-row input { flex:none; width:17px; height:17px }
.pick-row small { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; color:var(--muted); margin-top:4px }
.pick-empty,.pick-content>p { padding:36px 0; text-align:center; display:grid; justify-items:center; gap:14px; color:var(--muted) }
.pager { margin:0; padding:0 }
@media(max-width:580px){ .pager { width:100%; justify-content:center } }
</style>
