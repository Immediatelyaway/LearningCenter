<script setup lang="ts">
import { useForeground, useTabReturn } from '../../app/useForeground'
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ChevronRight, Plus } from 'lucide-vue-next'
import { errorText } from '../../api/http'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useNotices } from '../../stores/notices'
import PlanTrends from './PlanTrends.vue'
import PlanActivity from './PlanActivity.vue'
import PlanEditor from './PlanEditor.vue'
import PlanDetails from './PlanDetails.vue'
import PlanMonthCalendar from './PlanMonthCalendar.vue'
import { isPlanDate, longDateLabel, monthRange, shiftMonths, todayKey } from './planDates'
import { appendToChild, coversPlanDate, createPlan, deletePlan, editPlan, groupPlansByParent, planStatus, readActivity, readPlanDetail, readPlans, setVideoCompletion, withoutPlanBranch, type LearningActivity, type LearningPlan, type PlanDetail, type PlanInput } from './plans'

const notices=useNotices()
const route=useRoute()
const router=useRouter()
const timeZone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
const today=ref(todayKey())
const date=computed(()=>isPlanDate(route.query.date) ? route.query.date : today.value)
const selectedPlanId=computed(()=>typeof route.query.plan==='string' && /^\d+$/.test(route.query.plan) ? route.query.plan : '')
const chartSettings=ref(false)
const calendarRegion=ref<HTMLElement>()
const dialogView=ref<HTMLElement>()
const month=computed(()=>date.value.slice(0,7))
const year=computed(()=>Number(date.value.slice(0,4)))
const currentYear=computed(()=>Number(today.value.slice(0,4)))
const plans=ref<LearningPlan[]>([])
const plansLoading=ref(false)
const planError=ref('')
const activity=ref<LearningActivity>()
const activityLoading=ref(false)
const activityError=ref('')
const open=ref(false)
const saving=ref(false)
const editError=ref('')
const deleteError=ref('')
const editing=ref<LearningPlan>()
const parent=ref<LearningPlan>()
const deleteItem=ref<LearningPlan>()
const draft=ref<PlanInput>(blankDraft(date.value))
const names=ref<Record<string,string>>({})
const mapVideos=computed(()=>{
  const known=new Map([...(parent.value?.videos||[]),...(editing.value?.videos||[])].map(v=>[v.id,v.title]))
  return draft.value.videoIds.map(id=>({id,title:known.get(id)||names.value[id]||id}))
})
watch(()=>draft.value.videoIds,ids=>{
  const keep=new Set(ids)
  draft.value.dependencies=(draft.value.dependencies||[]).filter(e=>keep.has(e.from)&&keep.has(e.to))
})
const draftPlan=computed(()=>{
  if(!open.value || !editing.value) return
  const plan=editing.value
  const known=new Map([...(parent.value?.videos||[]),...plan.videos].map(v=>[v.id,v]))
  return {...plan,...draft.value,videos:mapVideos.value.map(v=>known.get(v.id)??{
    ...v,available:true,durationMs:null,positionMs:0,completed:false,playbackCompleted:false
  })}
})
const datesOutOfOrder=computed(()=>!!draft.value.startDate && !!draft.value.dueDate && draft.value.startDate>draft.value.dueDate)
const editorTitle=computed(()=>editing.value ? '编辑计划' : parent.value ? '新增子计划' : '新增计划')
const detail=ref<PlanDetail>()
const detailLoading=ref(false)
const detailError=ref('')
const dayListOpen=ref(false)
const groups=computed(()=>groupPlansByParent(plans.value))
const dayPlans=computed(()=>groups.value.filter(({schedule})=>schedule.some(item=>coversPlanDate(item,date.value))).map(group=>group.plan))
const detailBack=computed(()=>router.resolve({path:'/plans',query:{date:date.value,plan:selectedPlanId.value}}).fullPath)
const dialogScreen=computed(()=>{
  if (open.value && !editing.value) return 'editor'
  if (deleteItem.value) return 'delete'
  if (selectedPlanId.value) return 'plan:'+selectedPlanId.value
  return dayListOpen.value ? 'day' : ''
})
watch(dialogScreen,(screen,previous)=>{
  if (!screen || !previous) return
  dialogView.value?.closest('.dialog-body')?.scrollTo(0,0)
  dialogView.value?.focus({preventScroll:true})
},{flush:'post'})
const dialogTitle=computed(()=>{
  if (open.value && !editing.value) return editorTitle.value
  if (deleteItem.value) return '删除计划'
  if (selectedPlanId.value) return detail.value?.plan.title || '计划详情'
  return longDateLabel(date.value)+'的计划'
})
const dialogOpen=computed({
  get:()=>open.value || !!deleteItem.value || !!selectedPlanId.value || dayListOpen.value,
  set:visible=>{
    if (visible || saving.value) return
    if (open.value) open.value=false
    else if (deleteItem.value) deleteItem.value=undefined
    else {
      dayListOpen.value=false
      if (selectedPlanId.value) void router.replace({path:'/plans',query:{...route.query,plan:undefined}})
    }
  },
})
let planRequest:AbortController | undefined
let activityRequest:AbortController | undefined
let detailRequest:AbortController | undefined
let pageActive=true

function blankDraft(dateKey:string):PlanInput {
  return { title:'',notes:'',startDate:dateKey,dueDate:dateKey,videoIds:[] }
}
async function selectDate(dateKey:string) {
  if (!isPlanDate(dateKey)) return
  dayListOpen.value=false
  await setCalendarLocation(dateKey)
}
function setCalendarLocation(dateKey:string, plan?:string) {
  return router.replace({path:'/plans',query:{ ...route.query, date:dateKey===today.value ? undefined : dateKey, plan }})
}

function inspectCalendarPlan(planId:string, dateKey:string) {
  void setCalendarLocation(dateKey,planId)
}

function showDayPlans(dateKey:string) {
  dayListOpen.value=true
  void setCalendarLocation(dateKey)
}

async function loadDetail(id=selectedPlanId.value) {
  detailRequest?.abort()
  detailError.value=''
  if (detail.value?.plan.id!==id) detail.value=undefined
  detailLoading.value=!!id
  if (!id) return
  const controller=detailRequest=new AbortController()
  try {
    const result=await readPlanDetail(id,controller.signal)
    if (!controller.signal.aborted) detail.value=result
  } catch (error) {
    if (!controller.signal.aborted) detailError.value=errorText(error)
  } finally {
    if (!controller.signal.aborted) detailLoading.value=false
  }
}

function goToday() {
  today.value=todayKey()
  selectDate(today.value)
}

async function loadPlans() {
  planRequest?.abort()
  const controller=planRequest=new AbortController()
  const {from,to}=monthRange(date.value)
  planError.value=''
  plansLoading.value=true
  try {
    const result=await readPlans(from,to,controller.signal)
    if (!controller.signal.aborted) plans.value=result.filter(plan=>plan.status!=='CANCELLED')
  } catch (error) {
    if (!controller.signal.aborted) planError.value=errorText(error)
  } finally {
    if (!controller.signal.aborted) plansLoading.value=false
  }
}
async function loadActivity() {
  activityRequest?.abort()
  const controller=activityRequest=new AbortController()
  activityError.value=''
  activityLoading.value=true
  try {
    const result=await readActivity(year.value,timeZone,controller.signal)
    if (!controller.signal.aborted) activity.value=result
  } catch (error) {
    if (!controller.signal.aborted) activityError.value=errorText(error)
  } finally {
    if (!controller.signal.aborted) activityLoading.value=false
  }
}
useForeground(() => { void loadPlans(); void loadActivity() })
useTabReturn(()=>{
  if (selectedPlanId.value && detail.value && !detailLoading.value) reloadPlayback()
})
function reloadPlayback() {
  if (open.value || saving.value || deleteItem.value) return
  void loadPlans()
  void loadActivity()
  if (selectedPlanId.value) void loadDetail()
}
if(import.meta.env.MODE==='apple') window.addEventListener('offline-activity',reloadPlayback)
watch(month,()=>{
  plans.value=[]
  void loadPlans()
},{ immediate:true })
watch(year,()=>{
  activity.value=undefined
  void loadActivity()
},{ immediate:true })
watch(selectedPlanId,id=>{ if(editing.value) open.value=false; void loadDetail(id) },{ immediate:true })
onUnmounted(()=>{
  window.removeEventListener('offline-activity',reloadPlayback)
  pageActive=false
  planRequest?.abort()
  activityRequest?.abort()
  detailRequest?.abort()
})

function add(parentPlan?:LearningPlan) {
  editing.value=undefined
  parent.value=parentPlan
  const initialDate=parentPlan && !coversPlanDate(parentPlan,date.value) ? parentPlan.startDate : date.value
  draft.value=blankDraft(initialDate)
  editError.value=''
  open.value=true
}
function edit(item:LearningPlan) {
  editing.value=item
  parent.value=detail.value?.parent ?? undefined
  draft.value={ title:item.title,notes:item.notes,dependencies:item.dependencies||[],startDate:item.startDate,dueDate:item.dueDate,videoIds:item.videos.map(video=>video.id) }
  editError.value=''
  open.value=true
}
watch(()=>route.query.action,action=>{
  if (route.path!=='/plans' || action!=='create') return
  add()
  void router.replace({path:'/plans',query:{ ...route.query, action:undefined }})
},{ immediate:true })

async function refreshPlans(saved:LearningPlan, moveToPlan=false) {
  if (!pageActive) return
  if (moveToPlan && !coversPlanDate(saved,date.value)) await selectDate(saved.startDate)
  if (pageActive) await Promise.all([loadPlans(),loadDetail()])
}
async function save() {
  const input={...draft.value,title:draft.value.title.trim(),notes:draft.value.notes.trim()}
  if (saving.value || !input.title || !isPlanDate(input.startDate) || !isPlanDate(input.dueDate) || datesOutOfOrder.value || input.videoIds.length>300) return
  saving.value=true
  editError.value=''
  try {
    const result=editing.value ? await editPlan(editing.value.id,input) : await createPlan({...input,parentId:parent.value?.id ?? null})
    await refreshPlans(result,!editing.value && !parent.value)
    open.value=false
  } catch (error) { editError.value=errorText(error) }
  finally { saving.value=false }
}
function askDelete(item:LearningPlan) {
  deleteItem.value=item
  deleteError.value=''
}

async function removePlan(item:LearningPlan) {
  if (saving.value) return
  saving.value=true
  deleteError.value=''
  const parentPlan=detail.value?.parent
  try {
    await deletePlan(item.id)
    if (!pageActive) return
    planRequest?.abort()
    plans.value=withoutPlanBranch(plans.value,item.id)
    if (selectedPlanId.value===item.id) {
      if (parentPlan) {
        const destination=coversPlanDate(parentPlan,date.value) ? date.value : parentPlan.startDate
        await setCalendarLocation(destination,parentPlan.id)
      } else {
        dayListOpen.value=false
        await setCalendarLocation(date.value)
      }
    }
    await loadPlans()
    deleteItem.value=undefined
    notices.show('计划已删除')
  } catch (error) {
    deleteError.value=errorText(error)
  } finally { saving.value=false }
}

async function groupVideos(child:LearningPlan,ids:string[]) {
  if (!ids.length || saving.value || detailLoading.value) return
  saving.value=true
  try {
    await appendToChild(child,ids)
    if (!pageActive) return
    notices.show('已将 '+ids.length+' 个视频加入「'+child.title+'」')
    await Promise.all([loadPlans(),loadDetail()])
  } catch(error) { notices.failed(error) }
  finally { saving.value=false }
}

async function updateVideo(videoId:string, completed:boolean) {
  const planId=selectedPlanId.value
  if (!planId || saving.value || detailLoading.value) return
  saving.value=true
  try {
    const saved=await setVideoCompletion(planId,videoId,completed)
    if (!pageActive) return
    if (selectedPlanId.value===planId) detail.value=saved
    void loadPlans()
  } catch (error) {
    notices.failed(error)
  } finally { saving.value=false }
}
</script>

<template>
  <div class="page learning-plans-page">
    <header class="page-heading plans-heading">
      <h1>学习计划</h1>
      <div class="plan-actions">
        <UiButton variant="ghost" @click="chartSettings=true">图表设置</UiButton>
        <UiButton variant="primary" @click="add()"><Plus :size="17" /> 新增计划</UiButton>
      </div>
    </header>

    <PlanActivity :year="year" :selected-date="date" :current-year="currentYear" :activity="activity" :loading="activityLoading"
      :error="activityError" @year="selectDate(shiftMonths(date,$event*12))" @select="selectDate" @retry="loadActivity" />

    <PlanTrends v-model:settings="chartSettings" :date="date" :today="today" :activity="activity"
      :plans="groups.map(group=>group.plan)" @select="selectDate" @inspect="inspectCalendarPlan">
    <div ref="calendarRegion" class="plan-calendar-region" tabindex="-1">
      <PlanMonthCalendar :date="date" :today="today" :groups="groups" :loading="plansLoading" :error="planError"
        @select="selectDate" @refresh="loadDetail()" @inspect="inspectCalendarPlan" @day-plans="showDayPlans"
        @month="selectDate(shiftMonths(date,$event))" @today="goToday" @retry="loadPlans" />
    </div>
    </PlanTrends>

    <UiDialog v-model="dialogOpen" :title="dialogTitle" :busy="saving" :fallback-focus="calendarRegion" :stable="open && !editing" wide>
      <div ref="dialogView" class="plan-dialog-view" tabindex="-1">
        <PlanEditor v-if="open && !editing" v-model="draft" :parent="parent" :saving="saving" :dates-out-of-order="datesOutOfOrder"
            :edit-error="editError" :map-videos="mapVideos" @named="(id,title)=>names[id]=title" @cancel="open=false" @save="save" />
        <div v-else-if="deleteItem" class="plan-delete-dialog">
          <p>永久删除「{{ deleteItem.title }}」{{ detail?.children.length ? '及其所有子计划' : '' }}？</p>
          <p v-if="deleteError" class="error-text" role="alert">{{ deleteError }}</p>
          <div class="dialog-footer">
            <UiButton :disabled="saving" @click="deleteItem=undefined">保留计划</UiButton>
            <UiButton variant="danger" :disabled="saving" @click="removePlan(deleteItem)">确认删除</UiButton>
          </div>
        </div>
        <template v-else-if="selectedPlanId">
          <UiButton v-if="dayListOpen && !draftPlan" variant="ghost" size="small" @click="setCalendarLocation(date)"><ArrowLeft :size="15" /> 返回当天计划</UiButton>
          <p v-if="detailError" class="error-text plan-dialog-feedback" role="alert">
            {{ detailError }}
            <UiButton variant="ghost" size="small" @click="loadDetail()">重试</UiButton>
          </p>
          <PlanDetails v-else-if="detail" :key="selectedPlanId" :plan="detail.plan" :draft="draftPlan" @edges="draft.dependencies=$event" :children="detail.children" :branches="detail.branches"
            :parent="detail.parent ?? undefined" :cancelled-ancestor="detail.cancelledAncestor" :can-add-child="detail.canAddChild" :back="detailBack"
            :busy="saving || detailLoading" :today="today"
            @group="groupVideos" @refresh="loadDetail()" @inspect="inspectCalendarPlan($event.id,date)" @add="add" @edit="edit" @delete="askDelete" @completion="updateVideo">
            <PlanEditor v-if="draftPlan" inline v-model="draft" :parent="parent" :saving="saving" :dates-out-of-order="datesOutOfOrder"
            :edit-error="editError" :map-videos="mapVideos" @named="(id,title)=>names[id]=title" @cancel="open=false" @save="save" />
          </PlanDetails>
          <p v-else class="muted plan-dialog-feedback" role="status">正在读取计划详情…</p>
        </template>
        <template v-else-if="dayListOpen">
          <p v-if="plansLoading && !dayPlans.length" class="muted plan-dialog-feedback" role="status">正在读取当天的计划…</p>
          <p v-else-if="!dayPlans.length" class="muted plan-dialog-feedback">这一天还没有计划。</p>
          <ul v-else class="plan-overflow-list">
            <li v-for="item in dayPlans" :key="item.id">
              <button type="button" @click="inspectCalendarPlan(item.id,date)">
                <span>{{ item.title }}</span><small class="muted">{{ planStatus[item.status] }}</small><ChevronRight :size="16" aria-hidden="true" />
              </button>
            </li>
          </ul>
        </template>
      </div>
    </UiDialog>
  </div>
</template>

<style scoped>
.learning-plans-page {
  display:grid;
  grid-template-columns:minmax(0,1fr);
  gap:clamp(8px,1.65vh,18px);
  height:auto;
  width:100%;
  max-width:none;
  padding-block:clamp(10px,2.4vh,27px);
}
.plans-heading { display:flex; flex-direction:row; align-items:center; justify-content:space-between; margin:0; }
.plans-heading h1 { min-width:0; }
.plan-actions { display:flex; gap:6px; align-items:center }
@media(max-width:440px) { .plan-actions { gap:0 } .plans-heading { gap:4px; flex-wrap:wrap } .plan-actions .ui-button { padding-inline:7px } }
.plans-heading :deep(.ui-button) { flex:none; }
.plan-calendar-region { display:flex; min-width:0; min-height:clamp(358px,43vh,460px); }
.plan-calendar-region > :deep(.month-calendar) { flex:1; }
@media(max-height:340px) {
  /* At extreme zoom, keep the page controls reachable even if the calendar cannot share the viewport. */
  .learning-plans-page { height:auto; min-height:100%; grid-template-rows:auto auto auto; }
  .plan-calendar-region { min-height:300px; }
}
.plan-dialog-view:focus { outline:none; }
:global(.dialog-card:has(.plan-dialog-view) .dialog-heading h2) { overflow-wrap:anywhere; }
.plan-dialog-feedback { padding:12px 0; }
.plan-overflow-list { display:grid; gap:4px; }
.plan-overflow-list button { display:flex; align-items:center; gap:8px; width:100%; padding:10px; border-radius:7px; text-align:start; }
.plan-overflow-list button:hover { background:var(--hover); }
.plan-overflow-list span { flex:1; overflow-wrap:anywhere; }
.plan-overflow-list :is(small,svg) { flex:none; }
.plan-context,.plan-delete-dialog { overflow-wrap:anywhere; }
.plan-delete-dialog .dialog-footer { margin-top:14px; }
</style>
