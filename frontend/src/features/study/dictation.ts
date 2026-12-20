export type DictationPart = { text: string; blank?: number }

export interface DictationChoice { level:string; mode:string }
export interface DictationDeck {
  choice:DictationChoice
  lines:{resourceId:string; revision:number; blanks:{start:number;end:number}[]}[]
}

// Java and JavaScript use UTF-16 offsets. Keep every character outside the blanks.
export function maskDictation(text:string, blanks:DictationDeck['lines'][number]['blanks']) {
  const parts:DictationPart[]=[]
  const answers:string[]=[]
  let cursor=0
  for (const {start,end} of blanks) {
    if (!Number.isInteger(start) || !Number.isInteger(end) || start<cursor || end<=start || end>text.length) return
    if (start>cursor) parts.push({text:text.slice(cursor,start)})
    parts.push({text:'',blank:answers.length})
    answers.push(text.slice(start,end))
    cursor=end
  }
  if (cursor<text.length) parts.push({text:text.slice(cursor)})
  return {parts,answers}
}

const basicEnglishWords = new Set((
  'a am an and are as at be been being but by can could did do does done dont for from had has have ' +
  'he her here him his how i if ill im in is it its me my no not of on or our she so some than ' +
  'that the their them then there these they this those to too up us was we were what when where ' +
  'which who will with would you your'
).split(' '))
const segmenters = new Map<string, Intl.Segmenter>()
const defaultSegmenter = new Intl.Segmenter('en', { granularity:'word' })

function segmenterFor(language = 'en') {
  const cached = segmenters.get(language)
  if (cached) return cached
  let segmenter = defaultSegmenter
  try {
    if (language!=='en') segmenter = new Intl.Segmenter(language, { granularity:'word' })
  } catch (error) {
    if (!(error instanceof RangeError)) throw error
  }
  segmenters.set(language,segmenter)
  return segmenter
}

function normalizedWord(text: string) {
  return text.normalize('NFKC').toLowerCase().replace(/[^\p{L}\p{M}\p{N}]|ʼ/gu,'')
}

export function matchesDictationWord(expected: string, input: string) {
  const key = normalizedWord(expected)
  return key.length>0 && key===normalizedWord(input)
}

export function createDictation(text: string, language?: string): { parts: DictationPart[]; answers: string[] } {
  const words = [...segmenterFor(language).segment(text)]
    .filter(({ isWordLike, segment })=> isWordLike && /[\p{L}\p{N}]/u.test(segment))
  if (!words.length) return { parts:[{ text }], answers:[] }

  const contentWords = words.filter(({ segment })=> /\p{L}/u.test(segment) && !basicEnglishWords.has(normalizedWord(segment)))
  const candidates = contentWords.length ? contentWords : words
  // Leave context around the blanks and keep at least one content word visible when there are several.
  const count = Math.min(6, Math.ceil(words.length/3), Math.max(1,candidates.length-1))
  const parts: DictationPart[] = []
  const answers: string[] = []
  let cursor = 0
  for (let blank=0; blank<count; blank++) {
    const word = candidates[Math.floor((blank+.5)*candidates.length/count)]
    if (word.index>cursor) parts.push({ text:text.slice(cursor,word.index) })
    parts.push({ text:'', blank })
    answers.push(word.segment)
    cursor = word.index+word.segment.length
  }
  if (cursor<text.length) parts.push({ text:text.slice(cursor) })
  return { parts, answers }
}
