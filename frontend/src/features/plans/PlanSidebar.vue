<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { CalendarDays, ListTodo, Plus } from 'lucide-vue-next'
import SidebarLinks from '../../components/SidebarLinks.vue'
import { isPlanDate, shiftDays, todayKey } from './planDates'
import { groupPlansByParent, planChanges, readPlans, withoutPlanBranch, type LearningPlan } from './plans'

defineEmits<{ navigate: [] }>()
const route=useRoute()
const plans=shallowRef<LearningPlan[]>([])
const date=computed(()=>isPlanDate(route.query.date) ? route.query.date : undefined)
const shortcuts=computed(()=>[
  { label:'计划日历', icon:CalendarDays, to:'/plans', active:!route.query.plan && !route.query.action },
  { label:'新增计划', icon:Plus, to:{path:'/plans',query:{ action:'create',date:date.value }}, active:route.query.action==='create' },
])
const upcoming=computed(()=>{
  const today=todayKey()
  const end=shiftDays(today,30)
  const visible=groupPlansByParent(plans.value).flatMap(({plan,schedule})=>{
    if (plan.status!=='PLANNED') return []
    const dates=schedule.filter(item=>item.status==='PLANNED' && item.startDate<=end && item.dueDate>=today)
      .map(item=>item.startDate>today ? item.startDate : today).sort()
    return dates.length ? [{item:plan,nextDate:dates[0]}] : []
  }).sort((left,right)=>left.item.dueDate.localeCompare(right.item.dueDate)).slice(0,8)
  return visible.map(({item,nextDate})=>({
    id:item.id,label:item.title,icon:ListTodo,progress:item.progressPercent,
    detail:item.startDate===item.dueDate ? item.dueDate : `${item.startDate} 至 ${item.dueDate}`,
    to:{path:'/plans',query:{ date:nextDate,plan:item.id }},
    active:route.query.plan===item.id,
  }))
})

watch(planChanges,({deletedId},_previous,cleanup)=>{
  if (deletedId) plans.value=withoutPlanBranch(plans.value,deletedId)
  const controller=new AbortController()
  cleanup(()=>controller.abort())
  const today=todayKey()
  const end=shiftDays(today,30)
  void readPlans(today,end,controller.signal).then(result=>{
    if (!controller.signal.aborted) plans.value=result
  }).catch(()=>{})
},{immediate:true})
</script>

<template>
  <SidebarLinks label="学习计划菜单" :items="shortcuts" @navigate="$emit('navigate')" />
  <div class="sidebar-label">近期计划</div>
  <SidebarLinks v-if="upcoming.length" label="近期计划" :items="upcoming" @navigate="$emit('navigate')" />
  <p v-else class="sidebar-quick-hint">暂无近期计划</p>
</template>
