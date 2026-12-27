<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronRight } from 'lucide-vue-next'
import { answers, studyTime, summarize } from './progress'
import type { Report } from './review'

const props = defineProps<{ report:Report }>()
const emit=defineEmits<{history:[day:string]}>()
const span = ref(7)
const days = computed(()=>props.report.days.slice(-span.value))
const summary = computed(()=>summarize(days.value))
const all = computed(()=>summarize(props.report.days))
const field = ref<'reviews'|'listening'>(summary.value.watched && !summary.value.count?'listening':'reviews')
const ratings = [
  {key:'again',label:'忘记了'}, {key:'hard',label:'有点难'},
  {key:'good',label:'记得'}, {key:'easy',label:'很熟悉'},
] as const
const max = computed(()=>Math.max(1,...values.value))
const values = computed(()=>days.value.map(d=>field.value==='reviews'?answers(d):d.watchedMs))
const selected = ref(6)
const hovered=ref<number>()
watch(span,n=>{
  selected.value=n-1
  hovered.value=undefined
  if (summary.value.watched && !summary.value.count) field.value='listening'
  else if (summary.value.count && !summary.value.watched) field.value='reviews'
})
const day = computed(()=>days.value[selected.value])
const tooltip = computed(()=>{
  const d=days.value[hovered.value??selected.value]
  return d.date.slice(5)+' · 复习 '+answers(d)+' 次 · 音视频 '+studyTime(d.watchedMs)
})
const forecast = computed(()=>props.report.upcoming.reduce((n,d)=>n+d.count,0))
const label = (d:string) => d.slice(5).replace('-','/')
function move(event:KeyboardEvent,i:number) {
  const start=event.key==='Home'
  const end=event.key==='End'
  if (!start && !end && !['ArrowLeft','ArrowRight'].includes(event.key)) return
  const next=start?0:end?days.value.length-1:i+(event.key==='ArrowRight'?1:-1)
  event.preventDefault()
  const group=(event.currentTarget as HTMLButtonElement).parentElement
  group?.querySelectorAll('button')[next]?.focus({preventScroll:true})
}
</script>
<template>
  <section aria-label="学习趋势" class="insights">
    <header>
      <h2>学习趋势</h2>
      <div class="segmented">
        <button v-for="n in [7,30]" :key="n" :class="{selected:span===n}" :aria-pressed="span===n" @click="span=n">近 {{ n }} 天</button>
      </div>
    </header>
    <div class="metrics">
      <div><span>复习次数</span><strong>{{ summary.count }}</strong></div>
      <div><span>连续复习</span><strong>{{ all.streak }}{{ all.streak===report.days.length?'＋':'' }} 天</strong></div>
      <div><span>音视频学习</span><strong>{{ studyTime(summary.watched) }}</strong></div>
    </div>
    <p v-if="!summary.count && !summary.watched" class="chart-empty">完成复习或播放素材后，这里会显示每天的学习变化。</p>
    <template v-else>
    <div class="chart-toolbar">
      <div class="segmented">
        <button :class="{selected:field==='reviews'}" :aria-pressed="field==='reviews'" @click="field='reviews'">复习</button>
        <button :class="{selected:field==='listening'}" :aria-pressed="field==='listening'" @click="field='listening'">音视频</button>
      </div>
      <small aria-live="polite">{{ tooltip }}</small>
    </div>
    <div class="bars" role="group" :aria-label="field==='reviews'?'每天复习次数':'每天音视频学习时长'" @pointerleave="hovered=undefined">
      <button v-for="(d,i) in days" :key="d.date" :aria-pressed="i===selected" :aria-label="d.date+'，复习 '+answers(d)+' 次，音视频 '+studyTime(d.watchedMs)"
        :tabindex="i===selected?0:-1" @keydown="move($event,i)" @pointerenter="$event.pointerType==='mouse' && (hovered=i)"
        @focus="hovered=undefined; selected=i" @click="selected=i">
        <span :style="{height:values[i]/max*100+'%'}" class="bar" :class="{empty:!values[i]}">
          <template v-if="field==='reviews' && values[i]">
            <i v-for="r in ratings" :key="r.key" :class="r.key" :style="{flex:d[r.key]}" />
          </template>
        </span>
      </button>
    </div>
    <div class="dates"><span>{{ label(days[0].date) }}</span><span>{{ label(days[Math.floor(span/2)].date) }}</span><span>今天</span></div>
    <div v-if="field==='reviews'" class="breakdown">
      <span v-for="r in ratings" :key="r.key"><i :class="r.key" />{{ r.label }} {{ summary[r.key] }}</span>
    </div>
    <button v-if="summary.count" class="history" :disabled="!answers(day)" @click="emit('history',day.date)">
      <template v-if="answers(day)">查看 {{ label(day.date) }} 的 {{ answers(day) }} 次评分 <ChevronRight :size="14" /></template>
      <template v-else>{{ label(day.date) }} 没有评分，选一天查看记录。</template>
    </button>
    </template>
    <details v-if="forecast">
      <summary>未来 7 天还有 {{ forecast }} 张卡片将到期</summary>
      <div class="forecast">
        <span v-for="(d,i) in report.upcoming" :key="d.date">{{ i===0?'今天':label(d.date) }}<b>{{ d.count }}</b></span>
      </div>
    </details>
  </section>
</template>
<style scoped>
.insights { min-width:0 }
.chart-empty { font-size:.88rem; color:var(--muted); line-height:1.65 }
header,.dates,.chart-toolbar,.breakdown { display:flex; align-items:center; gap:9px; flex-wrap:wrap; justify-content:space-between }
h2 { font-size:1.02rem }
.segmented button { padding:5px 9px; height:auto; min-height:28px; font-size:.84rem }
.metrics { display:flex; gap:12px 8%; flex-wrap:wrap; margin:20px 0 }
.metrics span,.chart-toolbar small,.dates,.breakdown,details { color:var(--muted); font-size:.8rem }
.metrics strong { display:block; margin-top:4px; font-size:clamp(1rem,2vw,1.25rem); font-variant-numeric:tabular-nums }
.bars { display:flex; height:108px; margin:14px 0 5px; background:repeating-linear-gradient(to top,var(--border) 0px 1px,transparent 1px 35px) }
.bars button { min-width:0; flex:1; height:100%; display:flex; justify-content:center; align-items:end; border:0; background:none; padding:0; cursor:pointer }
.bar { display:flex; flex-direction:column; overflow:hidden; min-height:4px; width:66%; max-width:38px; border-radius:4px 4px 0 0; background:var(--accent-fill); opacity:.72 }
.bars .empty { background:var(--border); min-height:2px }
.bars button[aria-pressed=true] { background:color-mix(in srgb,var(--accent-ink) 5%,transparent); border-radius:5px }
.bars button:is(:hover,[aria-pressed=true]) .bar { opacity:1 }
.breakdown { justify-content:flex-start; column-gap:15px; margin-top:17px }
.breakdown span,.history { display:inline-flex; align-items:center; gap:5px }
.breakdown i { flex:none; width:8px; height:8px; border-radius:2px }
.again { background:var(--review-again) }
.hard { background:var(--review-hard) }
.good { background:var(--review-good) }
.easy { background:var(--review-easy) }
.history { font-size:.84rem; border:0; background:none; padding:8px 0; margin-top:8px; color:var(--accent-ink); cursor:pointer }
.history:disabled { color:var(--muted); cursor:default }
.history:hover:enabled { text-decoration:underline }
details { border-top:1px solid var(--border); padding-top:12px; margin-top:16px }
summary { cursor:pointer }
.forecast { display:grid; grid-template-columns:repeat(7,minmax(0,1fr)); letter-spacing:-.02em; gap:2px; font-variant-numeric:tabular-nums; text-align:center; margin-top:12px; font-size:clamp(.66rem,2.4vw,.8rem) }
.forecast b { display:block; color:var(--text); margin-top:6px; font-size:.96rem }
@media(prefers-reduced-motion:no-preference){ .bar { transition:height .2s ease,opacity .12s ease } }
</style>
