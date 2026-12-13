import { describe, expect, it } from 'vitest'
import { formatTimecode, parseTimecode } from '../../src/features/study/timecode'

describe('subtitle time codes', () => {
  it('accepts seconds, minutes and long video positions', () => {
    expect(parseTimecode('83.5')).toBe(83_500)
    expect(parseTimecode('01：23.5')).toBe(83_500)
    expect(parseTimecode('01:03:04.125')).toBe(3_784_125)
  })

  it('preserves the stored millisecond resolution', () => {
    for (const time of [0, 200, 1_031, 60_125, 3_784_125]) {
      expect(parseTimecode(formatTimecode(time))).toBe(time)
    }
  })

  it('rejects empty, negative and malformed positions', () => {
    for (const time of ['', '-1', '0:60', '1:60:01', '0:1.2507', ':10', '1:1:1:1']) {
      expect(parseTimecode(time)).toBeUndefined()
    }
  })
})
