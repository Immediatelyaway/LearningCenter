import { describe, expect, it } from 'vitest'
import { findActiveCue, isWord, tokenize, savedTokenIndices } from '../../src/features/study/timeline'

describe('subtitle timeline', () => {
  const rows = [{startMs:1000,endMs:4000},{startMs:2000,endMs:3000},{startMs:5000,endMs:6000}]
  it('selects the most recently started overlapping cue', () => {
    expect(findActiveCue(rows,2500,3000)).toBe(rows[1])
    expect(findActiveCue(rows,3000,3000)).toBe(rows[0])
  })
  it('clears a cue at its end and between cues', () => {
    expect(findActiveCue(rows,4000,3000)).toBeUndefined()
    expect(findActiveCue(rows,6000,3000)).toBeUndefined()
  })
  it('keeps the latest cue in sidebar gaps and leaves time before the first cue blank', () => {
    expect(findActiveCue(rows,999,3000,true)).toBeUndefined()
    expect(findActiveCue(rows,4000,3000,true)).toBe(rows[0])
    expect(findActiveCue(rows,6000,3000,true)).toBe(rows[2])
  })
  it('keeps apostrophes and hyphens inside searchable tokens', () => {
    const result=tokenize("You'll see real-time results.")
    expect(result.filter(isWord)).toEqual(["You'll","see","real-time","results"])
    expect(result.join('')).toBe("You'll see real-time results.")
  })
})

it('marks only complete saved phrases, retaining overlapping favorites after removal', () => {
  const parts = tokenize("Steer  clear of trouble, steer clear often. Don’t panic!")
  const marked = (...terms:string[]) => Array.from(savedTokenIndices(parts,new Set(terms)),i=>parts[i])
  expect(marked('steer CLEAR of', 'clear of trouble', "don't panic")).toEqual(['Steer','clear','of','trouble','Don’t','panic'])
  expect(marked('clear of trouble')).toEqual(['clear','of','trouble'])
  expect(marked('clear')).toEqual(['clear','clear'])
  expect(marked('trouble steer')).toEqual([])
  expect(marked()).toEqual([])
})
