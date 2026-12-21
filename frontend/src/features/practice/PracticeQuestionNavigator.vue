<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Star } from 'lucide-vue-next'
import type { PracticeQuestion } from './practiceQuestions'
import { answerLabels, type AnswerStatus } from './practiceRounds'

const props=defineProps<{questions:PracticeQuestion[];position:number;statuses:Partial<Record<string,AnswerStatus>>;favorites:Set<number>;multiple:boolean}>()
defineEmits<{navigate:[position:number]}>()
const filters=['全部','未作答','错题','收藏'] as const
const filter=ref<typeof filters[number]>('全部')
const scrollArea=ref<HTMLElement>()
const entries=computed(()=>props.questions.map(({id},index)=>({
  index,status:props.statuses[id],favorite:props.favorites.has(index+1),
})).filter(item=>{
  if(filter.value==='未作答') return !item.status
  if(filter.value==='错题') return item.status==='incorrect' || item.status==='unknown'
  if(filter.value==='收藏') return item.favorite
  return true
}))
watch([()=>props.position,filter,scrollArea],()=>{
  const list=scrollArea.value
  const active=list?.querySelector('[aria-current="step"]')
  if(!active || !list) return
  const box=list.getBoundingClientRect(),cell=active.getBoundingClientRect()
  if(cell.top<box.top) list.scrollTop+=cell.top-box.top-4
  if(cell.bottom>box.bottom) list.scrollTop+=cell.bottom-box.bottom+4
},{flush:'post'})
</script>

<template>
  <nav class="question-navigator" aria-label="答题导航">
    <div class="filters" role="group" aria-label="筛选题目">
      <button v-for="label in filters" :key="label" type="button" :aria-pressed="filter===label" @click="filter=label">{{ label }}</button>
    </div>
    <div ref="scrollArea" class="numbers" :class="{multiple,large:questions.length>=1000}">
      <button v-for="item in entries" :key="item.index" type="button" :data-status="item.status"
        :aria-current="position===item.index ? 'step' : undefined"
        :aria-label="'第 '+(item.index+1)+' 题，'+(item.status ? answerLabels[item.status] : '未作答')+(item.favorite ? '，已收藏' : '')"
        @click="$emit('navigate',item.index)">
        {{ item.index+1 }}<Star v-if="item.favorite" :size="10" fill="currentColor" aria-hidden="true" />
      </button>
      <small v-if="!entries.length" class="muted">{{ filter==='收藏' ? '暂无收藏的试题' : '暂无符合条件的题目' }}</small>
    </div>
  </nav>
</template>

<style scoped>
.question-navigator { display:flex; flex-direction:column; height:100%; min-height:0; padding:14px 12px; background:var(--surface); border-right:1px solid var(--border); }
.filters { display:flex; justify-content:space-between; gap:2px; margin-bottom:14px; }
.filters button { font-size:.76rem; color:var(--muted); padding:6px 3px; white-space:nowrap; border-radius:5px; }
.filters button:hover { background:var(--hover); }
.filters button[aria-pressed=true] { background:var(--accent-wash); color:var(--accent-ink); font-weight:650; }
.numbers { min-height:0; display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); align-content:start; gap:6px; overflow:auto; overscroll-behavior:contain; padding:3px; }
.numbers button { position:relative; font-size:.82rem; font-variant-numeric:tabular-nums; border-radius:7px; height:33px; background:var(--soft); }
.numbers button:is(:hover,:focus-visible) { outline:1px solid var(--strong-border); }
.numbers button:is([data-status=incorrect],[data-status=unknown]) { color:var(--danger); background:var(--danger-wash); }
.numbers button:is([data-status=correct],[data-status=known]) { color:var(--success); background:var(--success-wash); }
.numbers [data-status=revealed] { text-decoration:underline dotted; }
.numbers.large { grid-template-columns:repeat(3,minmax(0,1fr)); }
.numbers.large button { font-size:.74rem; }
.numbers.multiple button[aria-current] { font-weight:680; }
.numbers:not(.multiple) button[aria-current] { outline:2px solid var(--accent-fill); font-weight:670; }
.numbers svg { position:absolute; right:0; top:0; color:#b77a0e; }
.numbers small { grid-column:1/-1; text-align:center; margin-top:8px; }
</style>
