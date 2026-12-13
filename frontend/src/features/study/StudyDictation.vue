<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Check, ChevronLeft, ChevronRight, Pause, Play } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import type { DictationPart } from './dictation'

const props = defineProps<{
  parts: readonly DictationPart[]
  answers: readonly string[]
  solutions: readonly string[]
  results?: readonly boolean[]
  activeBlank: number
  hasPrevious: boolean
  hasNext: boolean
  ready: boolean
  playing: boolean
}>()

const emit = defineEmits<{
  answer: [index: number, value: string]
  focus: [index: number]
  submit: []
  retry: []
  move: [direction: -1 | 1]
  play: []
}>()

const form = ref<HTMLFormElement>()
const feedback = ref<HTMLElement>()
const composing = new Set<number>()
const blankCount = computed(() => props.parts.filter(part => part.blank != null).length)
const correctCount = computed(() => props.results?.filter(Boolean).length ?? 0)
const allCorrect = computed(() => !!props.results && correctCount.value===blankCount.value)
const canSubmit = computed(() => !props.results && props.answers.some(value => value.trim()))

function focusBlank(index = props.activeBlank, select = false) {
  void nextTick(() => {
    const field = form.value?.querySelector<HTMLInputElement>(`input[data-blank="${index}"]`)
    field?.focus()
    if (select) field?.select()
  })
}
defineExpose({ focusBlank })

function changeAnswer(event: Event, index: number) {
  if (!composing.has(index)) emit('answer',index,(event.currentTarget as HTMLInputElement).value)
}
function commitComposition(event: CompositionEvent, index: number) {
  composing.delete(index)
  changeAnswer(event,index)
}
function moveBlank(index: number, offset: -1 | 1) {
  const next = index + offset
  if (next >= 0 && next < blankCount.value) focusBlank(next,true)
}
function onKey(event: KeyboardEvent, index: number) {
  if (event.isComposing || composing.has(index) || event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return
  if (event.key === ' ') {
    event.preventDefault()
    moveBlank(index,1)
  } else if (event.key === 'ArrowLeft' && index > 0) {
    event.preventDefault()
    moveBlank(index,-1)
  } else if (event.key === 'ArrowRight' && index < blankCount.value-1) {
    event.preventDefault()
    moveBlank(index,1)
  }
}
function onBeforeInput(event: InputEvent, index: number) {
  if (event.data === ' ' && event.inputType === 'insertText' && !event.isComposing && !composing.has(index)) {
    event.preventDefault()
    moveBlank(index,1)
  }
}
function submit() {
  if (canSubmit.value && !composing.size) emit('submit')
}

watch(() => props.parts, () => composing.clear())
watch(() => props.results, result => { if (result) feedback.value?.focus({ preventScroll:true }) }, { flush:'post' })
</script>

<template>
  <section class="dictation-editor" aria-label="单句听写">
    <form ref="form" class="dictation-form" @submit.prevent="submit">
      <div class="dictation-heading">
        <UiButton size="small" variant="ghost" :disabled="!ready" @click="emit('play')">
          <component :is="playing ? Pause : Play" :size="15" aria-hidden="true" />
          {{ playing ? '暂停本句' : '播放本句' }}
        </UiButton>
        <span v-if="results" ref="feedback" class="dictation-feedback" :class="{ correct:allCorrect }" role="status" tabindex="-1">
          <Check v-if="allCorrect" :size="17" aria-hidden="true" />
          {{ allCorrect ? '全部正确' : `${correctCount} / ${blankCount} 正确` }}
        </span>
        <small v-else-if="blankCount>1" class="muted dictation-keys">按空格或方向键切换填空</small>
      </div>

      <div class="dictation-sentence" role="group" aria-label="本句填空" dir="auto">
        <template v-for="(part, position) in parts" :key="position">
          <span v-if="part.blank == null">{{ part.text }}</span>
          <span v-else-if="results" class="dictation-result" :class="results[part.blank] ? 'correct' : 'incorrect'">
            <template v-if="results[part.blank]"><span class="sr-only">正确 </span>{{ solutions[part.blank] }}</template>
            <template v-else>
              <span class="sr-only">有误 </span><del v-if="answers[part.blank]">{{ answers[part.blank] }}</del><span v-else>未填</span>
              <span class="dictation-correction"><span class="sr-only">应为 </span>{{ solutions[part.blank] }}</span>
            </template>
          </span>
          <input v-else type="text" class="dictation-blank" :data-blank="part.blank"
            :aria-label="`填空 ${part.blank + 1}`" :value="answers[part.blank] ?? ''"
            :style="{ '--blank-size':Math.max(7, Math.min(20,(answers[part.blank]?.length ?? 0)+2)) + 'ch' }"
            autocomplete="off" autocorrect="off" autocapitalize="off" spellcheck="false"
            @input="changeAnswer($event, part.blank)" @focus="emit('focus', part.blank)"
            @compositionstart="composing.add(part.blank)" @compositionend="commitComposition($event, part.blank)"
            @keydown="onKey($event, part.blank)" @beforeinput="onBeforeInput($event, part.blank)" />
        </template>
      </div>

      <div class="dictation-actions">
        <div class="dictation-navigation" role="group" aria-label="切换练习句">
          <UiButton size="small" variant="ghost" aria-label="上一练习句" :disabled="!hasPrevious" @click="emit('move',-1)"><ChevronLeft :size="15" /> 上一句</UiButton>
          <UiButton size="small" variant="ghost" aria-label="下一练习句" :disabled="!hasNext" @click="emit('move',1)">下一句 <ChevronRight :size="15" /></UiButton>
        </div>
        <UiButton v-if="results" size="small" @click="emit('retry')">重新听写</UiButton>
        <UiButton v-else type="submit" size="small" variant="primary" :disabled="!canSubmit">确定</UiButton>
      </div>
    </form>
  </section>
</template>

<style scoped>
.dictation-editor {
  flex:none;
  min-width:0;
  margin-top:10px;
  border:1px solid var(--border);
  border-radius:9px;
  background:var(--surface);
}
.dictation-form { display:grid; gap:8px; padding:9px 12px; min-width:0; }
.dictation-heading,.dictation-actions,.dictation-navigation { display:flex; align-items:center; gap:5px; flex-wrap:wrap; }
.dictation-heading,.dictation-actions { justify-content:space-between; }
.dictation-keys,.dictation-feedback { font-size:.8rem; }
.dictation-feedback { display:flex; gap:4px; align-items:center; font-weight:650; }
.dictation-feedback.correct { color:var(--success); }
.dictation-sentence {
  min-width:0;
  padding:4px;
  font-size:var(--caption-size);
  line-height:2.45;
  white-space:pre-wrap;
  overflow-wrap:anywhere;
}
.dictation-blank {
  width:var(--blank-size);
  max-width:100%;
  min-height:29px;
  margin-inline:1px;
  padding:1px 6px;
  border:1px solid var(--strong-border);
  border-radius:5px;
  background:var(--soft);
  color:var(--text);
  font:inherit;
  line-height:1.35;
  text-align:center;
}
.dictation-blank:focus { border-color:var(--accent-fill); background:var(--surface); }
.dictation-result { margin-inline:1px; padding:2px 5px; border-radius:4px; font-weight:650; box-decoration-break:clone; }
.dictation-result.correct { color:var(--success); background:var(--success-wash); }
.dictation-result.incorrect { color:var(--danger); background:var(--danger-wash); }
.dictation-result.incorrect .dictation-correction { margin-inline-start:5px; color:var(--success); }
.dictation-navigation .ui-button { padding-inline:5px; }
@media (pointer:coarse) {
  .dictation-blank { font-size:max(16px,var(--caption-size)); min-height:33px; }
}
</style>
