<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Check, Headphones } from 'lucide-vue-next'
import EmptyState from '../../components/EmptyState.vue'
import { timestamp } from '../../app/format'
import { scrollCueToTop } from './timeline'
import type { DictationAttempt, DictationLine } from './useStudyDictation'

const props = defineProps<{
  lines: readonly DictationLine[]
  selectedId: string
  activeBlank: number
  loading: boolean
  attemptFor: (line: DictationLine) => DictationAttempt | undefined
}>()
const emit = defineEmits<{ select: [id: string] }>()
const list = ref<HTMLElement>()
const entries = computed(() => props.lines.map(line => ({
  line,
  id: line.cue.resourceId,
  masked: line.parts.map(part => part.blank===undefined ? part.text : '____').join(''),
})))

watch([list, () => props.selectedId], ([container, id]) => {
  const row = id && container?.querySelector<HTMLElement>('[data-dictation-cue="' + CSS.escape(id) + '"]')
  if (container && row) scrollCueToTop(container, row)
}, { flush:'post' })

function rowLabel(index: number, line: DictationLine) {
  const results = props.attemptFor(line)?.results
  const status = results ? (results.every(Boolean) ? '，全部正确' : '，有填空需要核对') : ''
  return '第 ' + (index + 1) + ' 句 · ' + timestamp(line.cue.startMs) + status
}
</script>

<template>
  <div v-if="loading && !entries.length" class="loading-label muted" role="status">正在读取字幕…</div>
  <EmptyState v-else-if="!entries.length" :icon="Headphones" title="暂无可听写的句子" message="导入或识别带外语原文的字幕后即可练习。"><slot name="empty" /></EmptyState>
  <section v-else ref="list" class="caption-list" aria-label="听写句子">
    <button v-for="(entry,index) in entries" :key="entry.id"
      v-memo="[entry, entry.id===selectedId, entry.id===selectedId ? activeBlank : -1, attemptFor(entry.line)]"
      class="caption-row dictation-cue" :class="{active:entry.id===selectedId}" :data-dictation-cue="entry.id"
      :aria-current="entry.id===selectedId ? 'true' : undefined" :aria-label="rowLabel(index,entry.line)"
      @click="emit('select',entry.id)">
      <span class="time-button">{{ timestamp(entry.line.cue.startMs) }}</span>
      <span class="caption-text dictation-cue-text">
        <template v-if="entry.id===selectedId || attemptFor(entry.line)">
          <template v-for="(part,offset) in entry.line.parts" :key="offset">
            <template v-if="part.blank===undefined">{{ part.text }}</template>
            <span v-else class="dictation-cue-blank"
              :class="{current:entry.id===selectedId && part.blank===activeBlank && !attemptFor(entry.line)?.results}"
              :data-correct="attemptFor(entry.line)?.results?.[part.blank]">{{ attemptFor(entry.line)?.answers[part.blank]?.trim() || '____' }}</span>
          </template>
        </template>
        <template v-else>{{ entry.masked }}</template>
      </span>
      <Check v-if="attemptFor(entry.line)?.results?.every(Boolean)" class="dictation-done" :size="15" aria-hidden="true" />
    </button>
  </section>
</template>

<style scoped>
.dictation-cue { width:100%; text-align:start; align-items:baseline; }
.dictation-cue:not(.active):hover { background:var(--hover); }
.dictation-cue:focus-visible { outline-offset:-2px; }
.dictation-cue-text { line-height:1.65; white-space:pre-wrap; }
.dictation-cue-blank { border-bottom:1px solid var(--border); font-weight:620; }
.dictation-cue-blank.current { color:var(--accent-ink); border-color:var(--accent-ink); }
.dictation-cue-blank[data-correct="true"],.dictation-done { color:var(--success); border-color:currentColor; }
.dictation-cue-blank[data-correct="false"] { color:var(--danger); border-color:currentColor; }
.dictation-done { align-self:center; flex:none; }
</style>
