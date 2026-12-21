<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ChartNoAxesCombined, NotebookPen, Plus, Star } from 'lucide-vue-next'
import SidebarLinks from '../../components/SidebarLinks.vue'
import PracticeRecordMenu from './PracticeRecordMenu.vue'
import { listRounds, recordsChanged, type RoundSummary } from './practiceRounds'

defineEmits<{ navigate: [] }>()
const route=useRoute()
const recent=shallowRef<RoundSummary[]>([])
const shortcuts=computed(()=>[
  { label:'新建自测', icon:Plus, to:'/practice', active:!route.query.view && !route.query.round },
  { label:'自测情况', icon:ChartNoAxesCombined, to:'/practice?view=results', active:route.query.view==='results' },
  { label:'收藏自测', icon:Star, to:'/practice?view=favorites', active:route.query.view==='favorites' },
])
watch([()=>route.query.view,recordsChanged],(_value,_previous,cleanup)=>{
  const controller=new AbortController()
  cleanup(()=>controller.abort())
  void listRounds(1,controller.signal).then(result=>{
    if (!controller.signal.aborted) recent.value=result.items.slice(0,5)
  }).catch(()=>{})
},{immediate:true})
</script>

<template>
  <SidebarLinks label="自我检测菜单" :items="shortcuts" @navigate="$emit('navigate')" />
  <template v-if="recent.length">
    <RouterLink to="/practice?view=records" class="sidebar-label practice-recent-link"
      :aria-current="route.query.view==='records' ? 'page' : undefined"
      aria-label="查看全部自测" title="查看全部自测" @click="$emit('navigate')">最近自测</RouterLink>
    <nav class="side-links" aria-label="最近自测">
      <PracticeRecordMenu v-for="item in recent" :key="item.id" :record="item">
        <RouterLink :to="'/practice?round='+item.id" class="side-link" :title="item.title" @click="$emit('navigate')">
          <Star v-if="item.favorite" :size="16" fill="currentColor" class="marked" aria-label="已收藏" />
          <NotebookPen v-else :size="16" aria-hidden="true"/>
          <span class="record"><span>{{ item.title }}</span><small>{{ item.questionCount }} 题 · {{ item.submitted ? '已完成' : '进行中' }}</small></span>
        </RouterLink>
      </PracticeRecordMenu>
    </nav>
  </template>
</template>

<style scoped>
.practice-recent-link { width:fit-content; border-radius:5px; }
.practice-recent-link:hover,.practice-recent-link[aria-current='page'] { color:var(--accent-ink); text-decoration:underline; }
.record { display:grid; gap:2px; min-width:0; user-select:none; }
.record span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.record small { font-size:.74rem; color:var(--muted); }
.marked { color:#af7614; }
</style>
