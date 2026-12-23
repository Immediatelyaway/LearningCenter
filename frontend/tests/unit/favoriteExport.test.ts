import { afterEach, describe, expect, it, vi } from 'vitest'
import { fileName, fromWord, makeBook, readFavorites, type Options } from '../../src/features/favorites/export/book'
import { pages, wrap } from '../../src/features/favorites/export/layout'
import type { Word } from '../../src/types/model'

const sample:Word = {
  id:'2',lemma:'steer clear of',language:'en',masteryStatus:'LEARNING',createdAt:'',
  customDefinition:'避开',note:'个人记录',entry:{id:'3',lemma:'steer clear of',language:'en',categories:[],
    senses:[{partOfSpeech:'',definitionNative:'避开',definitionLearning:''},{partOfSpeech:'phrase',definitionNative:'远离',definitionLearning:''}]},
  contexts:[{videoTitle:'短片',startMs:61000,learningText:'Steer clear of trouble.',nativeText:''}],
}
const options:Options={title:'Test',template:'list',source:false,notes:false,phonetic:false}
const phrase=fromWord(sample)
const line={kind:'line' as const,text:'Go home.',meaning:'回家。',source:'电影'}
afterEach(()=>vi.unstubAllGlobals())

describe('收藏导出',()=>{
  it('保留短语的不同义项与时间，默认不附加个人备注',()=>{
    expect(phrase).toMatchObject({kind:'phrase',meaning:'避开\nphr. 远离',source:'短片 · 01:01'})
    const output=JSON.stringify(makeBook([phrase],options))
    expect(output).not.toContain('个人记录')
    expect(output).not.toContain('短片')
    expect(fileName('a:/x?','xlsx')).toBe('a__x_-Excel.xlsx')
  })

  it('双栏尾行保留单个词条，混合预览仍显示完整条数和正确标题',()=>{
    const book=makeBook([phrase,line],{...options,template:'cards'},1)
    expect(book.count).toBe(2)
    expect(book.sheets[0].labels[1]).toContain('译文')
    expect(book.sheets[0].rows[0].slice(2)).toEqual([[],[]])
  })

  it('默写题干不泄露释义、读音或个人备注，答案保留所选信息',()=>{
    const book=makeBook([{...phrase,phonetic:'IPA'},line],{...options,template:'recall',notes:true,phonetic:true})
    const [questions,answers]=book.sheets.map(sheet=>JSON.stringify(sheet.rows))
    for (const value of ['IPA','个人记录','避开','回家。']) {
      expect(questions).not.toContain(value)
      expect(answers).toContain(value)
    }
  })

  it('处理超过一页的单条台词并完整输出末尾，保留手动换行',()=>{
    const text='Go '.repeat(3000)+'end'
    const book=makeBook([{...line,text}],options)
    const output=[...pages(book,book.sheets[0],s=>s.length*6)]
    expect(output.length).toBeGreaterThan(1)
    const words=output.flat().filter(m=>m.type==='text' && m.bold && m.x>60 && m.size===10.5)
    expect(words.map(m=>m.type==='text'?m.text:'').join(' ')).toBe(text)
    expect(wrap('hello\n世界',3,s=>s.length)).toEqual(['hel','lo','世界'])
  })

  it('拒绝分页期间重复或缺失的数据，避免导出不完整的收藏',async()=>{
    vi.stubGlobal('fetch',vi.fn(async()=>Response.json({data:{items:[sample],total:2}})))
    await expect(readFavorites(true,'',new AbortController().signal,()=>{})).rejects.toThrow('重新加载')
  })
})
