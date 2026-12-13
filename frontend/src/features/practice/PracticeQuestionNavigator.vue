<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Check, Dot, Eye, X } from 'lucide-vue-next'
import type { PracticeQuestion } from './practiceQuestions'
import { answerLabels, questionLabels, type AnswerStatus } from './practiceRounds'

const props = defineProps<{ questions: PracticeQuestion[]; position: number; statuses: Partial<Record<string, AnswerStatus>> }>()
defineEmits<{ navigate: [position: number] }>()

const views = [
  { value: 'numbers', label: '序号', accessibleLabel: '题号视图' },
  { value: 'list', label: '列表', accessibleLabel: '题型列表' },
] as const
const filters = [
  { value: 'all', label: '全部' },
  { value: 'unanswered', label: '未作答' },
  { value: 'incorrect', label: '错题' },
] as const
const view = ref<(typeof views)[number]['value']>('numbers')
const filter = ref<(typeof filters)[number]['value']>('all')
const scrollArea = ref<HTMLElement>()
const baseLegend = [
  { status: 'current', label: '当前题目' },
  { status: 'submitted', label: '已作答' },
  { status: 'unanswered', label: '未作答' },
  { status: 'correct', label: '答对' },
  { status: 'incorrect', label: '答错' },
]
const supplementalStatuses = ['known', 'unknown', 'revealed'] as const
const statusLabels = { ...answerLabels, unanswered: '未作答' }
const statusIcons = { correct: Check, incorrect: X, known: Check, unknown: X, revealed: Eye, submitted: Dot, unanswered: null }
const entries = computed(() => props.questions.map((question, index) => ({
  question,
  index,
  status: props.statuses[question.id] ?? 'unanswered',
} as const)))
const legend = computed(() => [
  ...baseLegend,
  ...supplementalStatuses
    .filter(status => entries.value.some(entry => entry.status === status))
    .map(status => ({ status, label: answerLabels[status] })),
])
const visibleEntries = computed(() => filter.value === 'all'
  ? entries.value
  : entries.value.filter(entry => entry.status === filter.value))

watch([() => props.position, view, filter, scrollArea], () => {
  const scroller = scrollArea.value
  const current = scroller?.querySelector('[aria-current="step"]')
  if (!scroller || !current) return

  const viewport = scroller.getBoundingClientRect()
  const item = current.getBoundingClientRect()
  if (item.top < viewport.top) scroller.scrollTop += item.top - viewport.top - 3
  if (item.bottom > viewport.bottom) scroller.scrollTop += item.bottom - viewport.bottom + 3
}, { flush: 'post' })
</script>

<template>
  <nav class="question-navigator" aria-label="答题导航">
    <div class="navigator-layout" role="group" aria-label="题目显示方式">
      <button v-for="mode in views" :key="mode.value" type="button" :aria-label="mode.accessibleLabel"
        :aria-pressed="view === mode.value" @click="view = mode.value">{{ mode.label }}</button>
    </div>

    <ul class="navigator-legend" aria-label="答题状态">
      <li v-for="item in legend" :key="item.status" :data-status="item.status">{{ item.label }}</li>
    </ul>

    <div class="navigator-toolbar">
      <div class="navigator-filters" role="group" aria-label="筛选题目">
        <button v-for="item in filters" :key="item.value" type="button" :aria-pressed="filter === item.value"
          @click="filter = item.value">{{ item.label }}</button>
      </div>
      <small role="status">共 {{ visibleEntries.length }} 题</small>
    </div>

    <div ref="scrollArea" class="navigator-scroll">
      <ul v-if="visibleEntries.length" class="navigator-items" :class="{ 'navigator-list': view === 'list' }">
        <li v-for="entry in visibleEntries" :key="entry.question.id">
          <button type="button" :aria-current="position === entry.index ? 'step' : undefined"
            :aria-label="`第 ${entry.index + 1} 题，${statusLabels[entry.status]}`"
            :aria-description="view === 'list' ? `${questionLabels[entry.question.mode]}，${entry.question.prompt}` : undefined"
            :data-status="entry.status" @click="$emit('navigate', entry.index)">
            <span>{{ entry.index + 1 }}<template v-if="view === 'list'">.</template></span>
            <span v-if="view === 'list'" class="navigator-prompt" :title="entry.question.prompt">
              [{{ questionLabels[entry.question.mode] }}] {{ entry.question.prompt }}
            </span>
            <component :is="statusIcons[entry.status]" v-if="statusIcons[entry.status]" class="status-icon" :size="11" aria-hidden="true" />
          </button>
        </li>
      </ul>
      <p v-else class="navigator-empty">暂无符合条件的题目</p>
    </div>
  </nav>
</template>

<style scoped>
.question-navigator { display:flex; flex-direction:column; gap:11px; min-width:0; min-height:0; height:100%; }
.navigator-layout, .navigator-filters { display:flex; align-items:center; gap:1px; padding:2px; border-radius:5px; background:var(--soft); }
.navigator-layout button { flex:1; min-height:28px; padding:2px 6px; }
.navigator-layout button, .navigator-filters button { border-radius:4px; color:var(--muted); white-space:nowrap; }
.navigator-layout button:hover, .navigator-filters button:hover { color:var(--text); background:var(--hover); }
.navigator-layout button[aria-pressed='true'], .navigator-filters button[aria-pressed='true'] {
  color:var(--accent-ink); background:var(--surface); box-shadow:0 1px 3px color-mix(in srgb, var(--text) 12%, transparent); font-weight:620;
}
.navigator-legend { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:5px; padding:0; list-style:none; }
.navigator-legend li {
  min-width:0; padding:2px 1px; border:1px var(--status-border-style, solid) var(--status-border); border-radius:3px;
  color:var(--status-ink); background:var(--status-wash); text-align:center; font-size:.78rem; overflow-wrap:anywhere;
}
.navigator-toolbar { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:3px 4px; }
.navigator-toolbar small { white-space:nowrap; font-variant-numeric:tabular-nums; font-size:.78rem; }
.navigator-filters button { min-height:25px; padding:2px 5px; font-size:.8rem; }
.navigator-scroll { flex:1; min-height:0; overflow:auto; padding:3px; margin:-3px; }
.navigator-items {
  display:grid; grid-template-columns:repeat(auto-fill,minmax(30px,1fr)); align-content:start; gap:6px;
  min-width:0; padding:0; list-style:none;
}
.navigator-items li { min-width:0; }
.navigator-items button {
  position:relative; display:flex; align-items:center; justify-content:center; width:100%; min-width:0; min-height:32px; padding:2px 3px;
  border:1px var(--status-border-style, solid) var(--status-border); border-radius:4px; color:var(--status-ink); background:var(--status-wash);
  text-align:center; font-size:.86rem; font-variant-numeric:tabular-nums;
}
.navigator-items button:hover { border-color:var(--accent-ink); }
[data-status='unanswered'] { --status-border:var(--border); --status-ink:var(--muted); --status-wash:var(--soft); }
[data-status='submitted'] { --status-border:var(--accent-wash); --status-ink:var(--accent-ink); --status-wash:var(--accent-wash); }
[data-status='correct'], [data-status='known'] {
  --status-border:color-mix(in srgb, var(--success) 25%, var(--border)); --status-ink:var(--success); --status-wash:var(--success-wash);
}
[data-status='incorrect'], [data-status='unknown'] {
  --status-border:color-mix(in srgb, var(--danger) 25%, var(--border)); --status-ink:var(--danger); --status-wash:var(--danger-wash);
}
[data-status='revealed'] { --status-border:var(--faint); --status-ink:var(--muted); --status-wash:var(--surface); }
[data-status='known'], [data-status='unknown'], [data-status='revealed'] { --status-border-style:dashed; }
.navigator-legend [data-status='current'], .navigator-items button[aria-current='step'] {
  border-color:var(--accent-fill); color:var(--on-accent); background:var(--accent-fill);
}
.navigator-items button[aria-current='step'] { border-style:solid; font-weight:650; }
.status-icon { position:absolute; inset:1px 1px auto auto; }
.navigator-list { grid-template-columns:minmax(0,1fr); gap:3px; }
.navigator-list button { justify-content:flex-start; gap:5px; padding-inline:7px; text-align:start; }
.navigator-list .navigator-prompt { flex:1; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.navigator-list .status-icon { position:static; flex:none; }
.navigator-empty { padding:12px 4px; color:var(--muted); text-align:center; font-size:.86rem; }
@media (max-width:740px) {
  .question-navigator { height:auto; }
  .navigator-scroll { max-height:min(34dvh,230px); }
}
</style>
