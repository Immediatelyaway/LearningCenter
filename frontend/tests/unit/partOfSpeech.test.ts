import { expect, it } from 'vitest'
import { formatPartOfSpeech } from '../../src/features/vocabulary/partOfSpeech'

it('abbreviates imported Chinese labels and keeps the verb distinction', () => {
  expect(formatPartOfSpeech('形容词 / 及物动词 / 不及物动词 / 名词')).toBe('adj. / vt. / vi. / n.')
  expect(formatPartOfSpeech('副詞／介词短语')).toBe('adv. / prep. phr.')
})

it('normalizes legacy labels and omits unknown placeholders without dropping custom labels', () => {
  expect(formatPartOfSpeech('n. / noun & v.t.')).toBe('n. / vt.')
  expect(formatPartOfSpeech('— / 词性未标明')).toBe('')
  expect(formatPartOfSpeech('自定义标签 / v.')).toBe('自定义标签 / v.')
  expect(formatPartOfSpeech(undefined)).toBe('')
})
