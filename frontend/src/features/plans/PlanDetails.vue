<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, CalendarDays, ChevronDown, ChevronRight, Pencil, Plus, Trash2 } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import RouteCanvas from './RouteCanvas.vue'
import PlanBranches from './PlanBranches.vue'
import { planStatus, type LearningPlan, type VideoDrag } from './plans'

const props=defineProps<{
  draft?:LearningPlan
  plan:LearningPlan
  children:LearningPlan[]
  branches:Record<string, LearningPlan[]>
  parent?:LearningPlan | null
  today:string
  back:string
  busy:boolean
  cancelledAncestor?:boolean
  canAddChild?:boolean
}>()
const emit=defineEmits<{
  edges:[edges:NonNullable<LearningPlan["dependencies"]>]
  add:[plan:LearningPlan]
  edit:[plan:LearningPlan]
  delete:[plan:LearningPlan]
  completion:[videoId:string,completed:boolean]
  group:[target:LearningPlan, ids:string[]]
  refresh:[]
  inspect:[plan:LearningPlan]
}>()

const dropTarget=ref<string>()
const treeOpen=ref(true)
const isCancelled=computed(()=>props.plan.status==='CANCELLED' || props.cancelledAncestor)
const mayAddChild=computed(()=>!isCancelled.value && props.canAddChild!==false)
const overdue=computed(()=>props.plan.status==='PLANNED' && props.plan.dueDate<props.today)
const canvas=ref<InstanceType<typeof RouteCanvas>>()
const tree=computed(()=>({...props.branches,[props.plan.id]:props.children}))
function drag(source:VideoDrag) {
  canvas.value?.startVideo(source)
}
</script>

<template>
  <div class="plan-split"><div class="plan-details">
    <slot v-if="draft" />
    <div v-else class="plan-overview">
      <button v-if="parent" type="button" class="plan-parent-link bare-link" :disabled="busy"
        :aria-label="'查看父计划：'+parent.title" @click="emit('inspect',parent)">
        <ArrowLeft :size="15" aria-hidden="true" /> <span>父计划 · {{ parent.title }}</span>
      </button>
      <div class="plan-overview-row">
        <div class="plan-overview-meta">
          <p class="plan-dates">
            <CalendarDays :size="16" aria-hidden="true" />
            <span>
              <time :datetime="plan.startDate">{{ plan.startDate }}</time>
              <template v-if="plan.startDate!==plan.dueDate"> 至 <time :datetime="plan.dueDate">{{ plan.dueDate }}</time></template>
            </span>
          </p>
          <span class="status-pill" :class="{ succeeded:plan.status==='COMPLETED', failed:overdue }">
            {{ overdue ? '已逾期' : planStatus[plan.status] }}
          </span>
        </div>
        <div class="plan-overview-actions">
          <UiButton size="small" variant="icon" aria-label="编辑计划" title="编辑计划" :disabled="busy"
            @click="emit('edit',plan)"><Pencil :size="15" aria-hidden="true" /></UiButton>
          <UiButton size="small" variant="icon" class="delete-plan" aria-label="删除计划" title="删除计划" :disabled="busy"
            @click="emit('delete',plan)"><Trash2 :size="16" aria-hidden="true" /></UiButton>
        </div>
      </div>
      <p v-if="plan.notes" class="plan-details-notes">{{ plan.notes }}</p>
      <div v-if="plan.videos.length" class="overall-progress" :class="{done:plan.status==='COMPLETED'}">
        <span title="按视频平均计算，已勾选的视频计为完成">学习进度</span>
        <progress aria-label="计划学习进度" :value="plan.progressPercent" max="100" />
        <strong aria-live="polite">{{ plan.progressPercent }}%</strong>
      </div>
    </div>


    <section v-if="!draft" class="plan-details-section" aria-label="子计划">
      <header class="section-heading">
        <h3>
          <button type="button" class="tree-heading" :aria-expanded="treeOpen" @click="treeOpen=!treeOpen">
            <ChevronDown v-if="treeOpen" :size="15" aria-hidden="true" /><ChevronRight v-else :size="15" aria-hidden="true" />子计划
          </button>
        </h3>
        <UiButton v-if="mayAddChild" size="small" variant="icon" aria-label="新增子计划" title="新增子计划"
          :disabled="busy" @click="emit('add',plan)"><Plus :size="18" aria-hidden="true" /></UiButton>
      </header>
      <div v-show="treeOpen">
        <PlanBranches :drop-target="dropTarget" :plan="plan" :branches="tree" :today="today" :back="back"
        :busy="busy" :cancelled="!!isCancelled" @inspect="emit('inspect',$event)"
        @completion="(id,done)=>emit('completion',id,done)" @drag-video="drag" />
        <p v-if="!plan.videos.length" class="muted empty-videos">暂无视频，可在编辑计划中添加。</p>
      </div>
    </section>
  </div>
  <RouteCanvas ref="canvas" @hover="dropTarget=$event" @group="(target,ids)=>emit('group',target,ids)" :plan="draft || plan" :editing="!!draft" @edges="emit('edges',$event)" :branches="draft ? {} : tree" :back="back" :busy="busy||!!isCancelled" @refresh="emit('refresh')"/></div>
</template>

<style scoped>
.plan-split{height:100%;display:grid;grid-template-columns:minmax(290px,30%) minmax(0,1fr);min-height:0}.plan-split>.plan-details{overflow:auto;align-content:start;padding-right:12px}
:global(.dialog-card.wide:has(.plan-split)){width:min(1500px,96vw);max-width:96vw;height:90dvh;max-height:94dvh;display:flex;flex-direction:column}
:global(.dialog-card:has(.plan-split) > .dialog-body){flex:1;min-height:0;overflow:hidden}
:global(.plan-dialog-view:has(.plan-split)){height:100%}
@media(max-width:750px){.plan-split{grid-template-columns:1fr;grid-template-rows:minmax(105px,40%) minmax(0,1fr)}}

.plan-details { display:grid; gap:14px; grid-template-columns:minmax(0,1fr); }
.plan-overview { display:grid; gap:10px; min-width:0; }
.plan-parent-link { width:fit-content; max-width:100%; display:flex; align-items:center; gap:5px; text-align:start; color:var(--muted); font-size:.86rem; }
.plan-parent-link span { min-width:0; overflow-wrap:anywhere; }
.plan-parent-link svg,.plan-dates svg { flex:none; }
.plan-overview-row,.plan-overview-meta,.section-heading { display:flex; align-items:center; gap:6px 11px; flex-wrap:wrap; }
.plan-overview-row { flex-wrap:nowrap; }
.plan-overview-actions { display:flex; align-items:center; gap:5px; margin-inline-start:auto; }
.plan-overview-actions .delete-plan { color:var(--danger); }
.plan-dates { display:flex; align-items:center; gap:7px; color:var(--muted); font-size:.86rem; font-variant-numeric:tabular-nums; }
.plan-details-section { min-width:0; padding-top:10px; border-top:1px solid var(--border); }
.section-heading { justify-content:space-between; min-height:30px; }
.section-heading h3 { font-size:.96rem; }
.tree-heading { display:flex; align-items:center; gap:5px; min-height:30px; padding-inline:2px 6px; border-radius:5px; }
.tree-heading:hover { background:var(--hover); }
.section-heading small { padding-inline-start:3px; }
.plan-details-notes { white-space:pre-wrap; overflow-wrap:anywhere; line-height:1.55; font-size:.9rem; }
.overall-progress { display:flex; align-items:center; gap:10px; color:var(--muted); white-space:nowrap; font-size:.83rem; font-variant-numeric:tabular-nums; }
.overall-progress strong { min-width:4ch; text-align:end; color:var(--text); }
.overall-progress.done strong { color:var(--success); }
.done { --accent-fill:var(--success); }
progress { min-width:0; }
.empty-videos { font-size:.86rem; padding-top:5px; }
@media(max-width:600px) {
  .plan-dates time { white-space:nowrap; }
}
</style>
