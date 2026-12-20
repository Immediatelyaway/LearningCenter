<script setup lang="ts">
import { computed } from 'vue'
import { isWord, tokenize, savedTokenIndices } from './timeline'

const props = defineProps<{ text: string; query?: string; saved?: ReadonlySet<string> }>()
const emit = defineEmits<{ lookup: [text: string, event: MouseEvent]; seek: [] }>()

const pieces = computed(() => tokenize(props.text))
const savedIndices = computed(() => savedTokenIndices(pieces.value, props.saved))
const tokens = computed(() => {
  const parts = pieces.value
  const query = props.query?.trim().toLowerCase()
  if (!query) return parts.map(text => ({ text, word:isWord(text), match:false }))

  const matching: { start: number; end: number }[] = []
  const lower = props.text.toLowerCase()
  for (let start = lower.indexOf(query); start >= 0; start = lower.indexOf(query, start + query.length)) {
    matching.push({ start, end:start + query.length })
  }
  let position = 0
  let hit = 0
  return parts.map(text => {
    const start = position
    position += text.length
    while (matching[hit] && matching[hit].end <= start) hit++
    return { text, word:isWord(text), match:!!matching[hit] && matching[hit].start < position }
  })
})

function lookupSelection(event: MouseEvent) {
  const selection = window.getSelection()
  const target = event.currentTarget as HTMLElement
  const value = selection?.toString().trim()
  if (selection && value && target.contains(selection.anchorNode) && target.contains(selection.focusNode)) emit('lookup', value, event)
}

function lookupToken(text: string, event: MouseEvent) {
  const selection = window.getSelection()
  const token = event.currentTarget as HTMLElement
  if (event.detail && selection?.type==='Range' && token.parentElement?.contains(selection.anchorNode)) return
  emit('lookup',text,event)
}
</script>

<template>
  <span class="study-word-line" @mouseup="lookupSelection" @click.self="emit('seek')">
    <template v-for="(token, index) in tokens" :key="index">
      <button v-if="token.word" class="word-token" type="button"
        :class="{ 'saved-token':savedIndices.has(index), 'search-token':token.match }"
        @click.stop="lookupToken(token.text,$event)">{{ token.text }}</button>
      <span v-else :class="{ 'search-token':token.match }" @click="emit('seek')">{{ token.text }}</span>
    </template>
  </span>
</template>

<style scoped>
.study-word-line { white-space:pre-wrap; overflow-wrap:anywhere; user-select:text; }
.word-token { display:inline; text-align:start; white-space:normal; }
.word-token.saved-token { background:var(--accent-wash); color:var(--accent-ink); font-weight:750; }
.study-word-line .search-token { background:var(--accent-wash); color:var(--accent-ink); text-decoration:underline; text-decoration-style:dotted; }
</style>
