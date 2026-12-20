import { describe, expect, it } from 'vitest'
import { createDictation, maskDictation, matchesDictationWord } from '../../src/features/study/dictation'

describe('subtitle dictation', () => {
  it('leaves basic words and some content words visible, with punctuation preserved', () => {
    const text = '“A significant challenge.”\n'
    const { parts, answers } = createDictation(text,'en')
    expect(answers).toEqual(['challenge'])
    expect(parts).toEqual([{ text:'“A significant ' },{ text:'',blank:0 },{ text:'.”\n' }])
    expect(parts.map(part=>part.blank===undefined ? part.text : answers[part.blank]).join('')).toBe(text)
  })

  it('chooses a small, stable subset of words and can make a blank from a short cue', () => {
    const text = 'I carefully recorded an unexpected conversation beside the old marketplace.'
    const { parts, answers } = createDictation(text,'en')
    expect(answers).toHaveLength(4)
    expect(answers).not.toContain('the')
    expect(parts.filter(part=>part.blank!==undefined).map(part=>part.blank)).toEqual([0,1,2,3])
    expect(createDictation(text,'en')).toEqual({ parts, answers })
    expect(createDictation('Hi!','en')).toEqual({ parts:[{ text:'', blank:0 },{ text:'!' }], answers:['Hi'] })
    expect(createDictation('…','en')).toEqual({ parts:[{ text:'…' }], answers:[] })
  })

  it('segments text without spaces and handles unsupported language tags', () => {
    const text = '你好，世界！'
    const { parts, answers } = createDictation(text,'zh-CN')
    expect(answers).toEqual(['世界'])
    expect(parts.map(part=>part.blank===undefined ? part.text : answers[part.blank]).join('')).toBe(text)
    expect(createDictation('Hello!', 'invalid_locale')).toEqual(createDictation('Hello!'))
  })

  it('uses stored UTF-16 offsets and keeps original punctuation and inflections', () => {
    const text='🎧 “Challenges” and challenges!'
    const result=maskDictation(text,[{start:4,end:14},{start:20,end:30}])
    expect(result?.answers).toEqual(['Challenges','challenges'])
    expect(result?.parts.map(part=>part.text || '___').join('')).toBe('🎧 “___” and ___!')
    expect(maskDictation(text,[{start:4,end:14},{start:12,end:16}])).toBeUndefined()
    expect(maskDictation(text,[{start:0,end:99}])).toBeUndefined()
  })

  it('accepts casing, width and punctuation while checking letters and accents', () => {
    expect(matchesDictationWord('Don’t','ＤＯＮＴ!')).toBe(true)
    expect(matchesDictationWord('Café',' CAFE\u0301 ')).toBe(true)
    expect(matchesDictationWord('ʼok','ok')).toBe(true)
    expect(matchesDictationWord('café','cafe')).toBe(false)
    expect(matchesDictationWord('challenge','challange')).toBe(false)
    expect(matchesDictationWord('hello','…')).toBe(false)
  })
})
