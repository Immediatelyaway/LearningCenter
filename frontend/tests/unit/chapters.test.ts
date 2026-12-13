import { describe, expect, it } from 'vitest'
import { indexChapters, isHiddenByChapter, revealChapter } from '../../src/features/reading/chapters'

const rows=[
  {pos:0,text:'Before headings'},
  {pos:13,text:'First',level:1},
  {pos:20,text:'Indented',level:3},
  {pos:30,text:'Indented text'},
  {pos:45,text:'Deep',level:4},
  {pos:51,text:'Deep text'},
  {pos:62,text:'Sibling',level:2},
  {pos:71,text:'Second main chapter',level:1},
  {pos:90,text:'',level:2},
  {pos:92,text:'The final paragraph'},
]

describe('reading chapters',()=>{
  const index=indexChapters(rows)

  it('groups paragraphs and headings by actual ancestors despite skipped levels',()=>{
    expect(index.chapters.map(h=>[h.pos,h.depth])).toEqual([[13,0],[20,1],[45,2],[62,1],[71,0]])
    expect([...index.branches]).toEqual([13,20,45,71])
    expect(index.parents.get(62)).toBe(13)
    expect(index.parents.get(92)).toBe(71)
    expect(index.parents.get(0)).toBeUndefined()
  })

  it('keeps only the collapsed section heading visible within a hidden subtree',()=>{
    const folded=new Set([13,45])
    expect(rows.filter(row=>!isHiddenByChapter(row.pos,index,folded)).map(row=>row.pos)).toEqual([0,13,71,90,92])
    expect(isHiddenByChapter(45,index,new Set([45]))).toBe(false)
  })

  it('opens just the necessary ancestors when locating a paragraph or heading',()=>{
    const folded=new Set([13,20,45,71])
    expect(revealChapter(51,index,folded)).toEqual(new Set([71]))
    expect(revealChapter(45,index,folded)).toEqual(new Set([45,71]))
    expect(revealChapter(13,index,folded)).toBeUndefined()
    expect(folded.size).toBe(4)
  })
})
