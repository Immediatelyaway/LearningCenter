<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import type { LearningActivity } from './plans'
import { longDateLabel, shiftDays, studyDuration, yearWeeks } from './planDates'

const props=defineProps<{ year:number; selectedDate:string; currentYear:number; activity?:LearningActivity; loading:boolean; error:string }>()
const emit=defineEmits<{ year:[increment:number]; select:[date:string, inspect?:boolean]; retry:[] }>()
const scroll=ref<HTMLElement>()
let keyboardTarget=''
const weeks=computed(()=>yearWeeks(props.year))
const days=computed(()=>new Map(props.activity?.days.map(day=>[day.date,day]) ?? []))
const months=computed(()=>Array.from({length:12},(_,index)=>{
  const start=`${props.year}-${String(index+1).padStart(2,'0')}-01`
  return { label:`${index+1}月`, week:weeks.value.findIndex(week=>week.includes(start))+1 }
}))
const metrics=computed(()=>{
  const total=props.activity
  const rows=[
    { label:'学习时长', value:total ? studyDuration(total.watchedMs) : '—' },
    { label:'学习视频数', value:total ? `${total.videoCount} 个` : '—' },
    { label:'活跃天数', value:total ? `${total.activeDays} 天` : '—' },
    { label:'最长连续', value:total ? `${total.longestStreak} 天` : '—' },
  ]
  if (props.year===props.currentYear) rows.push({ label:'当前连续', value:total ? `${total.currentStreak} 天` : '—' })
  return rows
})
function shade(date:string) {
  const ms=days.value.get(date)?.watchedMs ?? 0
  return ms>=5_400_000 ? 4 : ms>=2_700_000 ? 3 : ms>=900_000 ? 2 : ms>0 ? 1 : 0
}
function label(date:string) {
  if (props.loading || props.error) return longDateLabel(date)
  const day=days.value.get(date)
  return longDateLabel(date)+(day ? `，学习 ${studyDuration(day.watchedMs)}，观看 ${day.videoCount} 个视频` : '，无学习记录')
}
function dayButton(date:string) {
  return scroll.value?.querySelector<HTMLButtonElement>(`[data-activity-date="${date}"]`)
}
function revealSelection() {
  const bounds=scroll.value?.getBoundingClientRect()
  const day=dayButton(props.selectedDate)?.getBoundingClientRect()
  if (!scroll.value || !bounds || !day) return
  if (day.left<bounds.left+4 || day.right>bounds.right-4) scroll.value.scrollLeft+=day.left-bounds.left-bounds.width/2
}
const sizeObserver=new ResizeObserver(revealSelection)
onMounted(()=>{ if (scroll.value) sizeObserver.observe(scroll.value) })
onUnmounted(()=>sizeObserver.disconnect())
watch(()=>props.selectedDate,date=>{
  revealSelection()
  if (date===keyboardTarget) dayButton(date)?.focus({preventScroll:true})
  keyboardTarget=''
},{ flush:'post' })

function keyboard(event:KeyboardEvent,date:string) {
  const offsets:Record<string,number>={ ArrowLeft:-7,ArrowRight:7,ArrowUp:-1,ArrowDown:1 }
  const offset=offsets[event.key]
  if (offset===undefined) return
  event.preventDefault()
  const next=shiftDays(date,offset)
  if (!next.startsWith(String(props.year)+'-')) return
  keyboardTarget=next
  emit('select',next)
}
</script>

<template>
  <section class="learning-activity" aria-labelledby="learning-activity-heading" :aria-busy="loading">
    <header class="activity-heading">
      <h2 id="learning-activity-heading">学习活动</h2>
      <div class="activity-controls">
        <UiButton variant="icon" size="small" aria-label="上一年" title="上一年" :disabled="year<=1000" @click="emit('year',-1)"><ChevronLeft :size="17" /></UiButton>
        <span class="activity-year" aria-live="polite">{{ year }}年</span>
        <UiButton variant="icon" size="small" aria-label="下一年" title="下一年" :disabled="year>=9999" @click="emit('year',1)"><ChevronRight :size="17" /></UiButton>
      </div>
    </header>

    <dl class="activity-metrics" :style="{ '--metric-count':metrics.length }">
      <div v-for="item in metrics" :key="item.label">
        <dt>{{ item.label }}</dt><dd>{{ item.value }}</dd>
      </div>
    </dl>

    <div ref="scroll" class="activity-scroller" role="region" aria-label="每日学习活动">
      <div class="activity-chart" :style="{ '--weeks':weeks.length }">
        <div class="activity-grid" aria-label="年度学习时长热图">
          <div v-for="(week,index) in weeks" :key="index" class="activity-week">
            <template v-for="(day,weekday) in week" :key="day || weekday">
              <button v-if="day" type="button" class="activity-day" :data-activity-date="day" :data-shade="shade(day)"
                :aria-pressed="day===selectedDate" :tabindex="day===selectedDate ? 0 : -1" :aria-label="label(day)" :title="label(day)"
                @click="emit('select',day,true)" @keydown="keyboard($event,day)" />
              <span v-else class="activity-spacer" aria-hidden="true" />
            </template>
          </div>
        </div>
        <div class="activity-months" aria-hidden="true">
          <span v-for="month in months" :key="month.label" :style="{ gridColumn:month.week }">{{ month.label }}</span>
        </div>
      </div>
    </div>
    <div class="activity-footer">
      <p v-if="error" class="error-text" role="alert">{{ error }} <UiButton variant="ghost" size="small" @click="emit('retry')">重试统计</UiButton></p>
      <p v-else-if="loading" class="muted" role="status">正在读取学习统计…</p>
      <div class="activity-legend" aria-hidden="true">
        <span>学习时长</span><span>少</span>
        <i v-for="tone in [0,1,2,3,4]" :key="tone" class="activity-day" :data-shade="tone" />
        <span>多</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.learning-activity {
  --activity-color:color-mix(in srgb,var(--accent-fill) 23%,#4488ed);
  --activity-spacing:clamp(2px,.43vh,4px);
  --activity-cell-height:clamp(7px,1.8vh,22px);
  min-width:0;
}
.activity-heading { display:flex; align-items:center; justify-content:space-between; gap:12px; margin-bottom:clamp(4px,.85vh,10px); }
.activity-heading h2 { font-size:1.04rem; }
.activity-controls { display:flex; align-items:center; gap:6px; }
.activity-year { min-width:5.2ch; text-align:center; font-weight:650; font-variant-numeric:tabular-nums; }
.activity-metrics { margin:0 0 clamp(4px,.95vh,12px); padding:clamp(3px,.8vh,10px) 0; border:1px solid var(--border); border-radius:11px; display:grid; grid-template-columns:repeat(var(--metric-count), minmax(0,1fr)); }
.activity-metrics > div { display:flex; flex-direction:column-reverse; align-items:center; gap:2px; min-width:0; padding:clamp(1px,.45vh,5px) 6px; text-align:center; }
.activity-metrics > div+div { border-inline-start:1px solid var(--border); }
.activity-metrics dt { color:var(--muted); font-size:.82rem; }
.activity-metrics dd { margin:0; font-size:clamp(.98rem,1.3vw,1.2rem); font-weight:620; font-variant-numeric:tabular-nums; }
.activity-scroller { overflow-x:auto; padding:3px 3px 6px; scrollbar-width:thin; }
.activity-chart { min-width:680px; max-width:1240px; }
.activity-grid,.activity-months { display:grid; grid-template-columns:repeat(var(--weeks),minmax(0,1fr)); gap:var(--activity-spacing); }
.activity-week { display:grid; grid-template-rows:repeat(7,minmax(0,1fr)); gap:var(--activity-spacing); }
.activity-day,.activity-spacer { display:block; aspect-ratio:1; width:100%; border-radius:4px; }
.activity-week > :is(.activity-day,.activity-spacer) { max-height:var(--activity-cell-height); }
.activity-day { background:var(--soft); }
.activity-day[data-shade='1'] { background:color-mix(in srgb,var(--activity-color) 22%,var(--surface)); }
.activity-day[data-shade='2'] { background:color-mix(in srgb,var(--activity-color) 45%,var(--surface)); }
.activity-day[data-shade='3'] { background:color-mix(in srgb,var(--activity-color) 70%,var(--surface)); }
.activity-day[data-shade='4'] { background:var(--activity-color); }
.activity-day:is(:hover,[aria-pressed='true']) { outline:1px solid var(--accent-ink); outline-offset:1px; }
.activity-day:focus-visible { outline:2px solid var(--accent-ink); outline-offset:1px; }
.activity-months { color:var(--muted); margin-top:6px; font-size:.76rem; white-space:nowrap; }
.activity-footer { display:flex; flex-wrap:wrap; min-height:22px; gap:3px 12px; align-items:center; font-size:.81rem; }
.activity-legend { margin-inline-start:auto; display:flex; align-items:center; gap:5px; color:var(--muted); }
.activity-legend span:first-child { margin-inline-end:4px; }
.activity-legend i { width:10px; }
@media(max-width:720px) {
  .activity-metrics { grid-template-columns:repeat(3,minmax(0,1fr)); row-gap:8px; }
  .activity-metrics > div:nth-child(4) { border-inline-start:0; }
}
@media(max-width:420px) {
  .activity-metrics { row-gap:4px; }
}
@media(max-height:460px) {
  .learning-activity { --activity-cell-height:6px; }
  .activity-footer { min-height:18px; }
}
@media(max-height:460px) and (min-width:500px) {
  .activity-metrics { grid-template-columns:repeat(var(--metric-count), minmax(0,1fr)); row-gap:0; }
  .activity-metrics > div:nth-child(4) { border-inline-start:1px solid var(--border); }
}
</style>
