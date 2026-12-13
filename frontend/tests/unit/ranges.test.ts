import { describe, expect, it } from 'vitest'
import { adjustRange } from '../../src/features/study/ranges'

const cue = { startMs: 1000, endMs: 2500 }
describe('subtitle timeline range operations', () => {
  it('keeps a positive length when either trim handle crosses the other', () => {
    expect(adjustRange(cue, 7000, 'start', 3000)).toEqual({ startMs: 2499, endMs: 2500 })
    expect(adjustRange(cue, 7000, 'end', -2000)).toEqual({ startMs: 1000, endMs: 1001 })
  })

  it('moves an entire cue while preserving its length at video boundaries', () => {
    expect(adjustRange(cue, 7000, 'move', -2500)).toEqual({ startMs: 0, endMs: 1500 })
    expect(adjustRange(cue, 7000, 'move', 9000)).toEqual({ startMs: 5500, endMs: 7000 })
  })
})
