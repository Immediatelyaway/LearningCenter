import { describe, expect, it } from 'vitest'
import { wordTagName, wordTags } from '../../src/features/vocabulary/wordTags'

const tag = (code: string, name = code) => ({ code, name })
const codes = (tags: { code: string }[]) => tags.map(item => item.code)

describe('word tags', () => {
  it('keeps a single level, one field and the most specific topic in the main tags', () => {
    const result = wordTags([
      tag('JUNIOR'), tag('IELTS'), tag('NGSL'), tag('CEFR_A2'), tag('DOMAIN_COMPUTING'), tag('DOMAIN_ENGINEERING'),
      tag('TOPIC_DAILY'), tag('TOPIC_TECHNOLOGY'), tag('CEFR_A2'),
    ])
    expect(codes(result.highlights)).toEqual(['CEFR_A2','DOMAIN_COMPUTING','TOPIC_TECHNOLOGY'])
    expect(codes(result.other)).toEqual(['JUNIOR','IELTS','NGSL','DOMAIN_ENGINEERING','TOPIC_DAILY'])
  })

  it('keeps a chosen filter visible even in a two-tag row', () => {
    const result = wordTags([tag('CEFR_C1'), tag('IELTS'), tag('TOPIC_SCIENCE')], ['CET4','IELTS'],2)
    expect(codes(result.highlights)).toEqual(['IELTS','CEFR_C1'])
    expect(codes(result.other)).toEqual(['TOPIC_SCIENCE'])
    expect(wordTagName(tag('CEFR_C1', 'CEFR C1（参考）'))).toBe('CEFR C1')
    expect(wordTags([tag('NGSL'),tag('NGSL_S')]).highlights).toEqual([])
  })
})
