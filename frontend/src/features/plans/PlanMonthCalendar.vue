<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { planWeek, type CalendarGroup } from './planCalendar'
import { isPlanDate, longDateLabel, monthWeeks, shiftDays, shiftMonths } from './planDates'
import { planStatus } from './plans'

const props=defineProps<{ date:string; today:string; groups:CalendarGroup[]; loading:boolean; error:string }>()
const emit=defineEmits<{ select:[date:string]; inspect:[planId:string,date:string]; dayPlans:[date:string]; month:[increment:number]; today:[]; retry:[] }>()
const table=ref<HTMLTableElement>()
const calendarBody=ref<HTMLElement>()
const bodyHeight=ref(0)
const weekdayHeight=ref(0)
let keyboardTarget=''
const weekdays=['一','二','三','四','五','六','日']
const month=computed(()=>props.date.slice(0,7))
const monthTitle=computed(()=>`${Number(props.date.slice(0,4))}年${Number(props.date.slice(5,7))}月`)
const monthRows=computed(()=>monthWeeks(props.date))
const rowHeight=computed(()=>Math.max(24,(bodyHeight.value-weekdayHeight.value)/monthRows.value.length))
const compact=computed(()=>rowHeight.value<85)
const visibleLanes=computed(()=>rowHeight.value>=66 ? 2 : rowHeight.value>=43 ? 1 : 0)
const highlighted=ref('')
const weeks=computed(()=>monthRows.value.map(week=>planWeek(week,props.groups,visibleLanes.value)))

const observer=new ResizeObserver(()=>{
  bodyHeight.value=calendarBody.value?.clientHeight ?? 0
  weekdayHeight.value=table.value?.tHead?.getBoundingClientRect().height ?? 0
})
onMounted(()=>{
  if (calendarBody.value) observer.observe(calendarBody.value)
  if (table.value?.tHead) observer.observe(table.value.tHead)
})
onUnmounted(()=>observer.disconnect())

function dayLabel(date:string,items:ReturnType<typeof planWeek>[number]['plans']) {
  const counts=Object.entries(planStatus).flatMap(([status,label])=>{
    const count=items.filter(item=>item.status===status).length
    return count ? [`${count} 项${label}`] : []
  })
  return longDateLabel(date)+(counts.length ? '，'+counts.join('，') : '')
}
watch(()=>props.date,date=>{
  if (date===keyboardTarget) table.value?.querySelector<HTMLButtonElement>(`[data-plan-date="${date}"]`)?.focus()
  keyboardTarget=''
},{ flush:'post' })

function selectFromKeyboard(event:KeyboardEvent,date:string) {
  const days:Record<string,number>={ ArrowLeft:-1,ArrowRight:1,ArrowUp:-7,ArrowDown:7 }
  const offset=days[event.key]
  const next=offset!==undefined ? shiftDays(date,offset) : event.key==='PageUp' ? shiftMonths(date,-1) : event.key==='PageDown' ? shiftMonths(date,1) : ''
  if (!isPlanDate(next)) return
  event.preventDefault()
  keyboardTarget=next
  emit('select',next)
}
</script>

<template>
  <section class="month-calendar" :class="{ 'compact-calendar':compact, 'summary-calendar':!visibleLanes }" aria-label="计划日历" :aria-busy="loading">
    <header class="calendar-header">
      <h2 aria-live="polite">{{ monthTitle }}</h2>
      <div class="calendar-controls">
        <UiButton variant="icon" size="small" aria-label="上一月" title="上一月" :disabled="month<='1000-01'" @click="emit('month',-1)"><ChevronLeft :size="17" /></UiButton>
        <UiButton variant="ghost" size="small" @click="emit('today')">今天</UiButton>
        <UiButton variant="icon" size="small" aria-label="下一月" title="下一月" :disabled="month>='9999-12'" @click="emit('month',1)"><ChevronRight :size="17" /></UiButton>
      </div>
    </header>

    <div ref="calendarBody" class="calendar-body">
      <table ref="table" class="calendar-grid" :style="{ '--calendar-row-height':rowHeight+'px' }" :aria-label="monthTitle+'计划日历'">
        <thead><tr><th v-for="day in weekdays" :key="day" scope="col"><span class="sr-only">星期</span>{{ day }}</th></tr></thead>
        <tbody>
          <tr v-for="(week,index) in weeks" :key="index">
            <td v-for="(day,column) in week" :key="day.date || column" :class="{ 'calendar-pad':!day.date }">
              <div v-if="day.date" class="calendar-slot">
                <button type="button" class="calendar-day" :data-plan-date="day.date" :aria-pressed="day.date===date"
                  :aria-current="day.date===today ? 'date' : undefined" :tabindex="day.date===date ? 0 : -1" :aria-label="dayLabel(day.date,day.plans)"
                  @click="emit('select',day.date)" @keydown="selectFromKeyboard($event,day.date)">
                  <time :datetime="day.date" class="day-number">{{ Number(day.date.slice(8)) }}</time>
                </button>
                <div v-if="day.plans.length" class="day-plans">
                  <template v-for="(segment,lane) in day.lanes" :key="lane">
                    <button v-if="segment" :key="segment.plan.id" type="button" class="day-plan"
                      :class="{ 'segment-start':segment.startsWeek, 'segment-end':segment.endsWeek, highlighted:highlighted===segment.plan.id }"
                      @pointerenter="highlighted=segment.plan.id" @pointerleave="highlighted=''"
                      :data-status="segment.plan.status" :data-plan-id="segment.plan.id"
                      :aria-label="segment.plan.title+' · '+day.date"
                      :title="segment.plan.title+' · '+segment.plan.startDate+' 至 '+segment.plan.dueDate"
                      :tabindex="day.date===date ? 0 : -1" aria-haspopup="dialog"
                      @click="emit('inspect',segment.plan.id,day.date)" @keydown="selectFromKeyboard($event,day.date)">
                      <span v-if="segment.startsWeek" class="day-plan-title" :style="{ '--span':segment.span }">{{ segment.plan.title }}</span>
                    </button>
                    <span v-else class="day-plan" aria-hidden="true"></span>
                  </template>
                </div>
                <button v-if="day.overflow" type="button" class="more-plans" :tabindex="day.date===date ? 0 : -1"
                  :aria-label="'查看 '+day.date+' 的全部 '+day.plans.length+' 项计划'" aria-haspopup="dialog"
                  @click="emit('dayPlans',day.date)" @keydown="selectFromKeyboard($event,day.date)">+{{ day.overflow }}</button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="error" class="calendar-feedback error-text" role="alert">{{ error }} <UiButton variant="ghost" size="small" @click="emit('retry')">重试计划</UiButton></div>
  </section>
</template>

<style scoped>
.month-calendar { display:flex; flex-direction:column; min-width:0; border:1px solid var(--border); border-radius:11px; background:var(--surface); }
.calendar-header { display:flex; flex:none; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:8px; padding:clamp(3px,.9vh,10px) 12px; }
.calendar-header h2 { font-size:1.04rem; }
.calendar-controls { display:flex; align-items:center; gap:4px; }
.calendar-body { flex:1; min-height:0; overflow:clip; border-radius:0 0 10px 10px; }
.calendar-grid { width:100%; border-collapse:separate; border-spacing:0; table-layout:fixed; }
.calendar-grid th { border-block:1px solid var(--border); color:var(--muted); background:var(--soft); text-align:center; font-size:.8rem; font-weight:600; padding:clamp(3px,.65vh,7px) 2px; }
.calendar-grid td { height:var(--calendar-row-height); padding:0; vertical-align:top; border-block-end:1px solid var(--border); }
.calendar-grid td+td { border-inline-start:1px solid var(--border); }
.calendar-grid tr:last-child td { border-block-end:0; }
.calendar-grid tr:last-child td:first-child { border-end-start-radius:10px; }
.calendar-grid tr:last-child td:last-child { border-end-end-radius:10px; }
.calendar-pad { background:var(--soft); }
.calendar-slot { position:relative; height:calc(var(--calendar-row-height) - 1px); }
.calendar-day { position:absolute; inset:0; width:100%; display:flex; flex-direction:column; align-items:flex-start; padding:4px 0; text-align:left; border-radius:inherit; }
.calendar-day:focus-visible { outline:none; }
.day-number { margin-inline-start:6px; width:22px; height:22px; display:grid; place-items:center; border-radius:50%; font-weight:570; font-variant-numeric:tabular-nums; font-size:.84rem; }
.calendar-day:hover .day-number { background:var(--hover); }
.calendar-day[aria-pressed='true'] .day-number { background:var(--accent-wash); color:var(--accent-ink); box-shadow:inset 0 0 0 1px var(--accent-fill); }
.calendar-day[aria-current='date'] .day-number { background:var(--accent-fill); color:var(--on-accent); }
.calendar-day:focus-visible .day-number { outline:2px solid var(--accent-ink); outline-offset:1px; }
.day-plans { position:absolute; inset:30px 0 auto; display:grid; min-width:0; gap:3px; pointer-events:none; }
.day-plan { position:relative; display:flex; align-items:center; min-width:0; height:22px; text-align:start; font-size:.8rem; line-height:1.15; }
.day-plan[data-status] {
  --stripe:color-mix(in srgb,var(--accent-ink) 55%,#7776f0);
  --tint:13%;
  pointer-events:auto;
  color:var(--text);
  background:color-mix(in srgb,var(--stripe) var(--tint),var(--surface));
}
.day-plan[data-status='COMPLETED'] { --stripe:var(--success); color:var(--success); }
.day-plan[data-status]:not(.segment-start) { margin-inline-start:-1px; }
.day-plan.segment-start { margin-inline-start:4px; border-start-start-radius:5px; border-end-start-radius:5px; }
.day-plan.segment-start::before { content:""; position:absolute; inset:2px auto 2px 2px; width:3px; background:var(--stripe); border-radius:3px; }
.day-plan.segment-end { margin-inline-end:4px; border-start-end-radius:5px; border-end-end-radius:5px; }
.day-plan-title {
  position:absolute; z-index:1; pointer-events:none; inset-inline-start:9px;
  width:calc((100% + 4px) * var(--span) - 18px);
  overflow:hidden; text-overflow:ellipsis; white-space:nowrap; font-weight:560;
}
.day-plan[data-status].highlighted,.day-plan[data-status]:focus-visible { --tint:23%; }
.day-plan:focus-visible { outline-offset:-2px; }
.more-plans { position:absolute; inset:5px 5px auto auto; padding:0 5px; color:var(--muted); background:var(--soft); border-radius:5px; font-size:.76rem; line-height:19px; font-weight:600; }
.more-plans:hover { background:var(--accent-wash); color:var(--text); }
.calendar-feedback { flex:none; border-top:1px solid var(--border); padding:6px 10px; font-size:.84rem; }
.compact-calendar .calendar-day { padding-block:2px; }
.compact-calendar .day-number { width:18px; height:18px; font-size:.78rem; }
.compact-calendar .day-plans { inset-block-start:22px; gap:2px; }
.compact-calendar .day-plan { height:17px; font-size:.74rem; }
.compact-calendar .more-plans { top:2px; line-height:17px; }
.summary-calendar .calendar-day { justify-content:center; }
.summary-calendar .more-plans { top:50%; transform:translateY(-50%); }
@media(max-width:720px) {
  .day-number { margin-inline-start:2px; }
  .day-plan-title { font-size:.68rem; left:6px; width:calc((100% + 4px) * var(--span) - 11px); }
  .day-plan.segment-start::before { width:2px; }
  .more-plans { right:1px; padding-inline:2px; font-size:.66rem; }
}
</style>
