import { computed, ref } from 'vue'
import type { Segment } from '../../types/model'
import { maskDictation, matchesDictationWord, type DictationDeck, type DictationPart } from './dictation'

export interface DictationLine {
  cue: Segment
  parts: DictationPart[]
  solutions: string[]
}

export interface DictationAttempt {
  answers: string[]
  results?: boolean[]
}

export function useStudyDictation(rows: () => readonly Segment[], deck: () => DictationDeck | undefined) {
  const lines = computed(() => {
    const saved=deck()
    if (!saved) return []
    const cues=new Map(rows().map(cue=>[cue.resourceId,cue]))
    return saved.lines.flatMap<DictationLine>(line=>{
      const cue=cues.get(line.resourceId)
      if (!cue || cue.revision!==line.revision || cue.status!=='final') return []
      const masked=maskDictation(cue.learningText,line.blanks)
      return masked?.answers.length ? [{ cue,parts:masked.parts,solutions:masked.answers }] : []
    })
  })
  const selectedId = ref('')
  const activeBlank = ref(0)
  const attempts = ref(new Map<string,DictationAttempt>())
  const index = computed(() => lines.value.findIndex(line => line.cue.resourceId===selectedId.value))
  const line = computed(() => lines.value[index.value])
  const attemptKey = (item: DictationLine) => [deck()?.choice.mode,deck()?.choice.level,item.cue.resourceId,item.cue.revision].join(':')
  const attemptFor = (item: DictationLine) => attempts.value.get(attemptKey(item))
  const attempt = computed(() => line.value && attemptFor(line.value))

  function select(id: string) {
    const next = lines.value.find(item => item.cue.resourceId===id)
    if (!next || id===selectedId.value) return
    selectedId.value = id
    activeBlank.value = Math.max(0, attemptFor(next)?.answers.findIndex(value => !value.trim()) ?? 0)
  }

  function ensureSelection(preferred?: string) {
    if (line.value) return
    const next = lines.value.find(item => item.cue.resourceId===preferred) ?? lines.value[0]
    if (next) select(next.cue.resourceId)
  }

  function move(direction: -1 | 1) {
    const next = lines.value[index.value + direction]
    if (next) select(next.cue.resourceId)
  }

  function answer(slot: number, value: string) {
    const current = line.value
    if (!current || attempt.value?.results || slot<0 || slot>=current.solutions.length) return
    const answers = attempt.value?.answers.slice() ?? current.solutions.map(() => '')
    answers[slot] = value
    attempts.value.set(attemptKey(current), { answers })
  }

  function submit() {
    if (!line.value || !attempt.value?.answers.some(value => value.trim())) return
    const { answers } = attempt.value
    const results = line.value.solutions.map((solution, slot) => matchesDictationWord(solution, answers[slot]))
    attempts.value.set(attemptKey(line.value), { answers,results })
  }

  function retry() {
    if (line.value) attempts.value.delete(attemptKey(line.value))
    activeBlank.value = 0
  }

  function reset() {
    attempts.value.clear()
    selectedId.value = ''
    activeBlank.value = 0
  }

  return { lines, index, line, attempt, attemptFor, selectedId, activeBlank, select, ensureSelection, move, answer, submit, retry, reset }
}
