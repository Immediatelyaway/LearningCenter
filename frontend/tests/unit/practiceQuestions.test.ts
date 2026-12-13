import { describe, expect, it } from 'vitest'
import { generateQuestions, isPracticeAnswer, type PracticeItem } from '../../src/features/practice/practiceQuestions'

function word(english: string, chinese: string): PracticeItem {
  return {id:english+chinese,english,chinese,kind:'word'}
}

const noShuffle = () => 0.999

describe('self-test questions', () => {
  it('rotates through selected modes and deduplicates prompts in the requested count', () => {
    const items = [word('apple','苹果'),word('APPLE.','苹果'),word('banana','香蕉'),word('grape','葡萄'),word('lemon','柠檬'),word('','缺少英文')]
    const questions = generateQuestions(items,['en-zh','zh-en','fill','self'],20,noShuffle)

    expect(questions.map(question => question.mode)).toEqual(['en-zh','zh-en','fill','self'])
    expect(new Set(questions.map(question => question.prompt)).size).toBe(4)
    expect(generateQuestions(items,['self'],2,()=>0)).toHaveLength(2)
    expect(generateQuestions(items,[],4)).toEqual([])
  })

  it('uses one correct choice and disallows alternative valid translations, duplicates and mixed sources', () => {
    const items = [word('light','光'),word('light','轻'),word('weightless','轻'),word('stone','石头'),
      word('rock','石头。'),word('apple','苹果'),{...word('We saw the sun.','我们看见了太阳。'),kind:'sentence'}] satisfies PracticeItem[]
    const [question] = generateQuestions(items,['en-zh'],1,noShuffle)

    expect(question.prompt).toBe('light')
    expect(question.options).toEqual(['光','苹果','石头'])
    expect(question.options.filter(answer => isPracticeAnswer(question,answer))).toEqual(['光'])

    const [reverse] = generateQuestions([word('speak','说'),word('say','说'),word('go','走')],['zh-en'],1,noShuffle)
    expect(reverse.options).toEqual(['speak','go'])
    expect(isPracticeAnswer(reverse,'SPEAK!')).toBe(true)
  })

  it('skips choice questions whose same-kind pool offers no distinct incorrect choice', () => {
    const items = [word('I','我'),{...word('I have a question.','我有一个问题。'),kind:'sentence'}] satisfies PracticeItem[]
    expect(generateQuestions(items,['en-zh','zh-en'],5,noShuffle)).toEqual([])
    expect(generateQuestions(items,['en-zh','fill'],5,noShuffle).map(question => question.mode)).toEqual(['fill'])
  })

  it('builds initials for a complete sentence and accepts differences in punctuation, case and spacing', () => {
    const item = {...word('I’ll ask, “Why not?”','我会问：“为什么不呢？”'),kind:'sentence'} satisfies PracticeItem
    const [question] = generateQuestions([item],['fill'],1,noShuffle)

    expect(question.prompt).toBe(item.chinese)
    expect(question.hint).toBe('I’__ a__, “W__ n__?”')
    expect(question.answer).toBe(item.english)
    expect(isPracticeAnswer(question," i'll ASK   why not ")).toBe(true)
    expect(isPracticeAnswer(question,'I ask why not')).toBe(false)
    expect(isPracticeAnswer(question,'')).toBe(false)
  })

  it('retains source metadata and lets learners grade recognition themselves', () => {
    const item = {...word('lemon','柠檬'),tags:['饮食'],origin:{videoId:'32',videoTitle:'Food vocabulary',startMs:2000}}
    const [question] = generateQuestions([item],['self'],1,noShuffle)

    expect(question.item).toBe(item)
    expect(question.item.tags).toEqual(['饮食'])
    expect(question.answer).toBe('柠檬')
    expect(isPracticeAnswer(question,'known')).toBe(true)
    expect(isPracticeAnswer(question,'unknown')).toBe(false)
  })

  it('keeps requested per-type counts and does not substitute a different type', () => {
    const cards=[word('orbit','轨道'),word('space','太空'),word('science','科学'),word('surface','表面')]
    const questions=generateQuestions(cards,['en-zh','fill'],4,noShuffle,{'en-zh':1,fill:3})
    expect(questions.filter(question=>question.mode==='en-zh')).toHaveLength(1)
    expect(questions.filter(question=>question.mode==='fill')).toHaveLength(3)
  })
})
