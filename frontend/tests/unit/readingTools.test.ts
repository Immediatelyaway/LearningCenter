import { describe,expect,it,vi } from 'vitest'
import { chunks, newNote, reusableTranslations, translateBlocks } from '../../src/features/reading/tools/documentTools'
import type { Translation } from '../../src/features/reading/tools/types'

const languages={sourceLanguage:'en',targetLanguage:'zh-CN'}

describe('document reading tools',()=>{
  it('creates a note with an exact, stable copy of the selection',()=>{
    const selection={pos:13,from:16,to:21,text:'Hello'}
    const note=newNote('  Greeting  ',selection)
    selection.text='world'
    expect(note).toMatchObject({body:'Greeting',quote:'Hello',pos:13,from:16,to:21})
    expect(newNote('Standalone')).toMatchObject({pos:0,quote:''})
  })

  it('preserves Unicode and source boundaries in large selections',()=>{
    const text='an opening. '+'文'.repeat(49)+'🦋'.repeat(23)+' end'
    const parts=chunks(text,13)
    expect(parts.join('')).toBe(text)
    expect(parts.every(p=>p.length<=13 && p.length>0 && !/[\uD800-\uDBFF]$/.test(p))).toBe(true)
  })

  it('deduplicates repeated paragraphs, respects batch limits and reconnects translated fragments',async()=>{
    const blocks=Array.from({length:48},(_,pos)=>({pos,text:String(pos)}))
    blocks.push({pos:57,text:'0'},{pos:60,text:'大'.repeat(13122)})
    const saved:Translation[]=[]
    const translate=vi.fn(async (texts:string[])=>texts)
    await translateBlocks(blocks,languages,new AbortController().signal,translate,rows=>saved.push(...rows))
    expect(saved).toHaveLength(blocks.length)
    expect(saved.filter(row=>row.source==='0').map(row=>row.pos)).toEqual([0,57])
    expect(saved.find(row=>row.pos===60)?.text).toBe(blocks.at(-1)?.text)
    expect(translate.mock.calls.flatMap(([parts])=>parts).filter(text=>text==='0')).toHaveLength(1)
    for(const [batch] of translate.mock.calls) {
      expect(batch.length).toBeLessThanOrEqual(30)
      expect(batch.join('').length).toBeLessThanOrEqual(6000)
    }
  })

  it('reuses only unchanged source text in the same language pair after edits',()=>{
    const previous=[{...languages,pos:1,source:'One',text:'一'},{...languages,pos:5,source:'Two',text:'二'}]
    const next=[{pos:3,text:'One'},{pos:5,text:'Third'}]
    expect(reusableTranslations(next,previous,languages)).toEqual([{...previous[0],pos:3}])
    expect(reusableTranslations(next,previous,{...languages,targetLanguage:'de'})).toEqual([])
  })

  it('does not publish a partial paragraph, an unmatched response or a cancelled batch',async()=>{
    const save=vi.fn()
    const controller=new AbortController()
    const blocks=[{pos:1,text:'L'.repeat(6001)}]
    await expect(translateBlocks(blocks,languages,controller.signal,async texts=>texts[0].length===1 ? [] : ['开头'],save)).rejects.toThrow('数量')
    await expect(translateBlocks(blocks,languages,controller.signal,async texts=>{controller.abort();return texts},save)).rejects.toThrow()
    expect(save).not.toHaveBeenCalled()
  })
})
