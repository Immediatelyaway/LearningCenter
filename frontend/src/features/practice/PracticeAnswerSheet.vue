<script setup lang="ts">
import { useId } from 'vue'
import { Check, X } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import type { PracticeQuestion } from './practiceQuestions'
import type { AnswerStatus } from './practiceRounds'

const props = defineProps<{ question: PracticeQuestion; status?: AnswerStatus; showAnswer: boolean; disabled?: boolean }>()
const response = defineModel<string>({ required: true })
const emit = defineEmits<{ submit: [value: string] }>()
const hintId = useId()

function submitResponse() {
  if (!props.disabled && props.question.mode !== 'self' && response.value.trim()) {
    emit('submit', response.value)
  }
}
</script>

<template>
  <form class="answer-sheet" @submit.prevent="submitResponse">
    <div v-if="!showAnswer" class="answer-sheet-heading">
      <h4>答题卡</h4>
      <div class="answer-sheet-actions">
        <slot />
        <UiButton v-if="question.mode !== 'self'" size="small" type="submit" variant="primary"
          :disabled="disabled || !response.trim()">确认答案</UiButton>
      </div>
    </div>

    <fieldset v-if="question.options.length" :key="question.id" class="answer-options" :disabled="disabled">
      <legend class="sr-only">备选答案</legend>
      <label v-for="(option, index) in question.options" :key="option"
        :class="{ 'right-option': showAnswer && option === question.answer,
          'wrong-option': showAnswer && status === 'incorrect' && option === response }">
        <input v-model="response" type="radio" :name="question.id" :value="option" :aria-label="option" />
        <span class="option-letter" aria-hidden="true">{{ String.fromCharCode(65 + index) }}.</span>
        <span class="option-copy">{{ option }}</span>
        <Check v-if="showAnswer && option === question.answer" :size="16" role="img" aria-label="正确选项" />
        <X v-else-if="showAnswer && status === 'incorrect' && option === response" :size="16" role="img" aria-label="错误选项" />
      </label>
    </fieldset>
    <label v-else-if="question.mode==='listen-line'" class="answer-dictation">
      <span>听写台词</span>
      <textarea :key="question.id" v-model="response" lang="en" placeholder="输入听到的英文台词" rows="3" maxlength="4000"
        autocomplete="off" autocapitalize="off" :spellcheck="false" :disabled="disabled"
        @keydown.ctrl.enter.prevent="submitResponse" @keydown.meta.enter.prevent="submitResponse" />
    </label>
    <label v-else-if="question.mode==='listen-word'" class="answer-dictation">
      <span>{{ question.item.english.includes(' ') ? '听写短语' : '听写单词' }}</span>
      <input :key="question.id" v-model="response" lang="en" placeholder="输入听到的英文" maxlength="200"
        autocomplete="off" autocapitalize="off" :spellcheck="false" :disabled="disabled" />
    </label>
    <label v-else-if="question.mode === 'fill'" class="answer-fill">
      <span class="fill-label">第 1 空</span>
      <input :key="question.id" v-model="response" lang="en" aria-label="填写英文答案" placeholder="填写完整英文" maxlength="4000"
        :aria-describedby="question.hint ? hintId : undefined" autocomplete="off" autocapitalize="off"
        :spellcheck="false" :disabled="disabled" />
      <span v-if="question.hint" :id="hintId" class="answer-hint" lang="en">{{ question.hint }}</span>
    </label>

    <div v-else-if="question.mode === 'self' && !showAnswer" class="answer-judgment">
      <UiButton :aria-pressed="status === 'known'" :disabled="disabled" @click="emit('submit', 'known')">
        <Check :size="16" aria-hidden="true" />认识
      </UiButton>
      <UiButton :aria-pressed="status === 'unknown'" :disabled="disabled" @click="emit('submit', 'unknown')">
        <X :size="16" aria-hidden="true" />不认识
      </UiButton>
    </div>
  </form>
</template>

<style scoped>
.answer-sheet { min-width:0; }
.answer-sheet-heading {
  display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px;
  min-height:36px; margin-bottom:12px;
}
.answer-sheet-heading h4 { margin:0; font-size:1rem; font-weight:650; }
.answer-sheet-actions { display:flex; align-items:center; flex-wrap:wrap; gap:6px; margin-inline-start:auto; }
.answer-options { display:grid; gap:6px; min-width:0; }
.answer-options label {
  position:relative; display:flex; align-items:flex-start; gap:8px; min-height:40px; padding:9px 10px;
  border:1px solid var(--strong-border); border-radius:4px; cursor:pointer;
}
.answer-options:not(:disabled) label:hover { border-color:var(--accent-ink); }
.answer-options input { position:absolute; width:1px; height:1px; opacity:0; }
.answer-options label:has(:focus-visible) { outline:2px solid var(--accent-fill); outline-offset:2px; }
.answer-options label:has(:checked) { color:var(--accent-ink); border-color:var(--accent-fill); background:var(--accent-wash); font-weight:620; }
.answer-options label.right-option { color:var(--success); border-color:var(--success); background:var(--success-wash); }
.answer-options label.wrong-option { color:var(--danger); border-color:var(--danger); background:var(--danger-wash); }
.answer-options:disabled label { cursor:default; }
.option-letter { width:18px; flex:none; font-weight:650; }
.option-copy { flex:1; min-width:0; white-space:pre-line; overflow-wrap:anywhere; }
.answer-options svg { flex:none; margin-top:2px; }
.answer-fill { display:grid; grid-template-columns:4em minmax(0,1fr); gap:5px 8px; align-items:center; }
.fill-label { color:var(--muted); }
.answer-fill input { width:100%; border-radius:4px; }
.answer-dictation { display:grid; gap:6px; }
.answer-dictation :is(input,textarea) { width:100%; }
.answer-hint { grid-column:2; font-family:ui-monospace,monospace; color:var(--muted); overflow-wrap:anywhere; }
.answer-judgment { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px; }
.answer-judgment .ui-button { border-radius:4px; }
.answer-judgment .ui-button[aria-pressed='true'] { opacity:1; color:var(--success); border-color:var(--success); background:var(--success-wash); }
.answer-judgment .ui-button:last-child[aria-pressed='true'] { color:var(--danger); border-color:var(--danger); background:var(--danger-wash); }
</style>
