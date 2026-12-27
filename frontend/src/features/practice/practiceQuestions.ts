export type ListeningMode = 'listen-word' | 'listen-line'
export type PracticeMode = 'en-zh' | 'zh-en' | 'fill' | 'self' | ListeningMode

export function isListeningMode(mode: PracticeMode): mode is ListeningMode {
  return mode === 'listen-word' || mode === 'listen-line'
}

export interface PracticeItem {
  id: string
  english: string
  chinese: string
  kind: 'word' | 'sentence'
  alternateEnglish?: readonly string[]
  origin?: { videoId: string; videoTitle: string; startMs?: number | null; endMs?: number | null; learningText?: string | null; nativeText?: string | null }
}

export interface PracticeQuestion<Item extends PracticeItem = PracticeItem> {
  id: string
  mode: PracticeMode
  item: Item
  prompt: string
  hint?: string
  options: string[]
  answer: string
}

interface QuestionEntry<Item extends PracticeItem> {
  item: Item
  english: string
  chinese: string
  englishForms: string[]
}

function normalize(text: string) {
  return text.normalize('NFKC').toLowerCase().replace(/[‘’]/gu,"'").replace(/[‐‑–—]/gu,'-')
    .trim().replace(/[.!?。！？]+$/gu,'').trimEnd().replace(/\s+/gu,' ')
}

function englishWords(text: string) {
  return normalize(text).match(/[\p{L}\p{N}]+(?:['-][\p{L}\p{N}]+)*/gu)?.join(' ') || ''
}

function initialHint(english: string) {
  return english.normalize('NFKC').replace(/\p{L}+(?:['’]\p{L}+)*/gu, word => {
    const [initial, ...rest] = Array.from(word)
    return initial + rest.map(letter => /\p{L}/u.test(letter) ? '_' : letter).join('')
  })
}

function shuffled<T>(values: readonly T[], random: () => number) {
  const result = [...values]
  for (let index = result.length - 1; index > 0; index--) {
    const other = Math.floor(random() * (index + 1))
    const value = result[index]
    result[index] = result[other]
    result[other] = value
  }
  return result
}

function addValues(index: Map<string, Set<string>>, key: string, values: string[]) {
  const entries = index.get(key) ?? new Set<string>()
  for (const value of values) entries.add(value)
  index.set(key, entries)
}

function selectOptions<Item extends PracticeItem>(entry: QuestionEntry<Item>, deck: QuestionEntry<Item>[],
  fromEnglish: boolean, forbidden: Set<string>, random: () => number) {
  const options = [fromEnglish ? entry.item.chinese.trim() : entry.item.english.trim()]
  const seen = new Set(forbidden)
  const start = Math.floor(random() * deck.length)
  for (let offset = 0; offset < deck.length && options.length < 4; offset++) {
    const candidate = deck[(start + offset) % deck.length]
    const keys = fromEnglish ? [candidate.chinese] : candidate.englishForms
    if (keys.some(key => seen.has(key))) continue
    options.push(fromEnglish ? candidate.item.chinese.trim() : candidate.item.english.trim())
    for (const key of keys) seen.add(key)
  }
  return options.length >= 2 ? shuffled(options, random) : []
}

export function generateQuestions<Item extends PracticeItem>(items: readonly Item[], modes: readonly PracticeMode[],
  count: number, random = Math.random, quotas?: Partial<Record<PracticeMode, number>>): PracticeQuestion<Item>[] {
  const selectedModes = [...new Set(modes)].filter(mode=>!isListeningMode(mode))
  if (!Number.isFinite(count) || count < 1 || !selectedModes.length) return []

  const meanings = new Map<string, Set<string>>()
  const forms = new Map<string, Set<string>>()
  const deck: Record<PracticeItem['kind'],QuestionEntry<Item>[]> = { word: [], sentence: [] }
  const pairs = new Set<string>()
  const entries = shuffled(items,random).flatMap(item => {
    const english = englishWords(item.english)
    const chinese = normalize(item.chinese)
    if (!english || !chinese) return []
    const englishForms = [english,...(item.alternateEnglish ?? []).map(englishWords).filter(Boolean)]
    for (const form of englishForms) addValues(meanings,form,[chinese])
    addValues(forms,chinese,englishForms)
    const pair = JSON.stringify([item.kind,english,chinese])
    if (pairs.has(pair)) return []
    pairs.add(pair)
    const entry = {item,english,chinese,englishForms}
    deck[item.kind].push(entry)
    return [entry]
  })

  const questions: PracticeQuestion<Item>[] = []
  const usedItems = new Set<string>()
  const usedPrompts = new Set<string>()
  const drawn = new Map<PracticeMode, number>()
  let nextMode = 0
  for (const entry of entries) {
    if (questions.length >= Math.floor(count)) break
    if (usedItems.has(entry.english)) continue

    for (let attempt = 0; attempt < selectedModes.length; attempt++) {
      const modeIndex = (nextMode + attempt) % selectedModes.length
      const mode = selectedModes[modeIndex]
      if (quotas && (drawn.get(mode) ?? 0) >= (quotas[mode] ?? 0)) continue
      const fromEnglish = mode === 'en-zh' || mode === 'self'
      const promptKey = fromEnglish ? entry.english : entry.chinese
      if (usedPrompts.has(promptKey)) continue

      const prompt = (fromEnglish ? entry.item.english : entry.item.chinese).trim()
      const answer = (fromEnglish ? entry.item.chinese : entry.item.english).trim()
      const hint = mode === 'fill' ? initialHint(answer) : undefined
      if (hint !== undefined && hint === answer.normalize('NFKC')) continue
      const options = mode === 'en-zh' || mode === 'zh-en'
        ? selectOptions(entry,deck[entry.item.kind],fromEnglish,fromEnglish
          ? new Set(entry.englishForms.flatMap(form=>[...(meanings.get(form) ?? [])]))
          : forms.get(entry.chinese)!,random)
        : []
      if ((mode === 'en-zh' || mode === 'zh-en') && !options.length) continue

      questions.push({id:`${mode}:${entry.item.id}`,mode,item:entry.item,prompt,hint,options,answer})
      usedItems.add(entry.english)
      usedPrompts.add(promptKey)
      drawn.set(mode, (drawn.get(mode) ?? 0) + 1)
      nextMode = (modeIndex + 1) % selectedModes.length
      break
    }
  }
  return questions
}

export function isPracticeAnswer(question: PracticeQuestion, answer: string) {
  if (question.mode === 'self') return answer === 'known'
  if (question.mode === 'en-zh') return normalize(answer) === normalize(question.answer)
  const words = englishWords(answer)
  if (!words) return false
  if (words === englishWords(question.answer)) return true
  return question.mode === 'fill' && !!question.item.alternateEnglish?.some(form =>
    initialHint(form.trim()).toLowerCase() === question.hint?.toLowerCase() && englishWords(form) === words)
}
