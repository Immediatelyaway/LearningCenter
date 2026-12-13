<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { NotebookPen, Plus } from 'lucide-vue-next'
import SidebarLinks from '../../components/SidebarLinks.vue'
import { listRounds, type RoundSummary } from './practiceRounds'

defineEmits<{ navigate: [] }>()
const route=useRoute()
const recent=shallowRef<RoundSummary[]>([])
const shortcuts=computed(()=>[
  { label:'新建自测', icon:Plus, to:'/practice', active:route.query.view!=='records' && !route.query.round },
])
const records=computed(()=>recent.value.map(item=>({
  id:item.id,label:item.title,icon:NotebookPen,
  detail:`${item.questionCount} 题 · ${item.submitted ? '已完成' : '进行中'}`,
  to:{ path:'/practice',query:{ round:item.id } }, active:route.query.round===item.id,
})))

watch(()=>route.query.view,(_value,_previous,cleanup)=>{
  const controller=new AbortController()
  cleanup(()=>controller.abort())
  void listRounds(1,controller.signal).then(result=>{
    if (!controller.signal.aborted) recent.value=result.items.slice(0,5)
  }).catch(()=>{})
},{immediate:true})
</script>

<template>
  <SidebarLinks label="自我检测菜单" :items="shortcuts" @navigate="$emit('navigate')" />
  <template v-if="records.length">
    <RouterLink :to="{ path:'/practice', query:{ view:'records' } }" class="sidebar-label practice-recent-link"
      :aria-current="route.query.view==='records' && !route.query.round ? 'page' : undefined"
      aria-label="查看全部自测" title="查看全部自测" @click="$emit('navigate')">最近自测</RouterLink>
    <SidebarLinks label="最近自测" :items="records" @navigate="$emit('navigate')" />
  </template>
</template>

<style scoped>
.practice-recent-link { width:fit-content; border-radius:5px; }
.practice-recent-link:hover,.practice-recent-link[aria-current='page'] { color:var(--accent-ink); text-decoration:underline; }
</style>
