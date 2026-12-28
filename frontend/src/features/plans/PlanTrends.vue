<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, query } from '../../api/http'
import { lite } from '../../app/edition'
import { readActivity, type LearningActivity } from './plans'
import { shiftDays, studyDuration } from './planDates'
import { materials, type Progress } from '../practice/videoPractice'

const props=defineProps<{date:string;today:string;activity?:LearningActivity}>()
defineEmits<{select:[day:string]}>()
type Bucket={day:string;material:keyof typeof materials;outcome:Progress['outcome'];count:number}
const answers=ref<Bucket[]>()
const previous=ref<LearningActivity>()
const failed=ref(false)
const days=ref(7)
const metric=ref<'time'|'count'>('time')
const start=computed(()=>shiftDays(props.date,1-days.value))
const zone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
watch([()=>props.date,()=>props.activity],([end],_,cleanup)=>{
  const controller=new AbortController()
  const signal=controller.signal
  cleanup(()=>controller.abort())
  answers.value=undefined
  previous.value=undefined
  failed.value=false
  if(!lite) void api<Bucket[]>('/practice/trend'+query({end,timeZone:zone}),{signal}).then(data=>{
    if(!signal.aborted && Array.isArray(data)) answers.value=data
  }).catch(()=>{if(!signal.aborted)failed.value=true})
  const first=shiftDays(end,-29)
  if (first.slice(0,4)!==end.slice(0,4) && first>='1000-01-01') {
    void readActivity(Number(end.slice(0,4))-1,zone,signal).then(data=>{
      if(!signal.aborted) previous.value=data
    }).catch(()=>{ /* Render missing days as unavailable. */ })
  }
},{immediate:true})
const results=computed(()=>answers.value?.filter(a=>a.day>=start.value) || [])
const daily=computed(()=>{
  const records=new Map([...(previous.value?.days || []),...(props.activity?.days || [])].map(a=>[a.date,a.watchedMs]))
  const totals=new Map<string,number>()
  for (const a of results.value) totals.set(a.day,(totals.get(a.day)||0)+a.count)
  return Array.from({length:days.value},(_,i)=>{
    const date=shiftDays(start.value,i)
    const data=date.slice(0,4)===props.date.slice(0,4)?props.activity:previous.value
    const ms=data ? (records.get(date)||0) : undefined
    const value=date>props.today ? undefined : metric.value==='time'? ms : answers.value ? (totals.get(date)||0) : undefined
    return {date,value,ms,label:date.slice(5).replace('-','/')}
  })
})
const describe=(n:number|undefined)=>n==null?'—':metric.value==='time'? studyDuration(n) : n+' 次'
const maximum=computed(()=>Math.max(1,...daily.value.map(d=>d.value||0)))
const total=computed(()=>daily.value.some(d=>d.value!=null)?daily.value.reduce((sum,d)=>sum+(d.value||0),0):undefined)
const hover=ref('')
const focus=computed(()=>daily.value.find(d=>d.date===hover.value))
</script>

<template>
  <section class="trends">
    <div class="split">
      <slot />
      <section class="box trend">
        <header>
          <h3 v-if="lite">学习时长</h3>
          <div v-else class="toggle">
            <button :aria-pressed="metric==='time'" @click="metric='time'">学习时长</button>
            <button :aria-pressed="metric==='count'" @click="metric='count'">自测次数</button>
          </div>
          <div class="toggle">
            <button v-for="n in [7,30]" :key="n" :aria-pressed="days===n" @click="days=n">{{ n }} 天</button>
          </div>
        </header>
        <div class="summary"><strong>{{ describe(focus?focus.value:total) }}</strong>
          <span class="muted">{{ focus?.date || (start+' 至 '+date) }}</span></div>
        <div class="bars" :class="{dense:days===30}" @mouseleave="hover=''">
          <button v-for="(d,i) in daily" :key="d.date" :aria-label="d.date+' '+describe(d.value)"
            @mouseenter="hover=d.date" @focus="hover=d.date" @blur="hover=''" @click="$emit('select',d.date);hover=''">
            <span><i :style="{height:((d.value||0)*100/maximum)+'%',minHeight:d.value?'4px':d.value===0?'2px':'0'}" :class="{empty:!d.value}"></i></span>
            <small>{{ days===7 ? d.label : (i%7===0 ? d.date.slice(8) : '') }}</small>
          </button>
        </div>
        <small class="muted">{{ metric==='time'?'按实际播放时间统计':'按答题记录统计，包含认识判断' }} · 点按柱形查看当天</small>
      </section>
    </div>
  </section>
</template>

<style scoped>
.trends { container-type:inline-size; min-width:0; }
.split { display:grid; gap:16px; grid-template-columns:minmax(325px,.95fr) minmax(0,1.25fr); }
.box { padding:clamp(14px,1.6cqi,24px); border:1px solid var(--border); border-radius:11px; background:var(--surface); min-width:0 }
.trend { display:flex; flex-direction:column; gap:16px; min-height:320px }
header,.summary { display:flex; align-items:center; gap:10px; flex-wrap:wrap }
header { justify-content:space-between }
.toggle { display:flex; background:var(--soft); padding:3px; border-radius:8px }
.toggle button { font-size:.86rem; padding:5px 9px; color:var(--muted); border-radius:6px }
.toggle button[aria-pressed=true] { background:var(--surface); color:var(--text); box-shadow:0 1px 4px #0001 }
.summary strong { font-size:1.55rem; letter-spacing:-.02em }
.summary span { font-size:.86rem }
.bars { display:flex; min-height:128px; flex:1 }
.bars button { flex:1; min-width:0; display:flex; flex-direction:column; align-items:center; gap:9px }
.bars span { position:relative; width:100%; flex:1; background:repeating-linear-gradient(to bottom,var(--border) 0 1px,transparent 1px 25%) }
.bars i { display:block; position:absolute; bottom:0; left:50%; transform:translateX(-50%); width:min(58%,42px); background:var(--accent-fill); border-radius:5px 5px 1px 1px }
.bars i.empty { background:var(--border) }
.bars button:is(:hover,:focus-visible) i { background:var(--accent-ink) }
.bars small { font-size:clamp(.64rem,1.25cqi,.8rem); color:var(--muted); min-height:1.2em }
.dense small { font-size:.72rem }
@container (max-width:810px) { .split { grid-template-columns:minmax(0,1fr) } }
</style>
