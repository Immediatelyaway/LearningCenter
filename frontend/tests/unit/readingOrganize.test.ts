import { afterEach, describe, expect, it, vi } from 'vitest'
import type { JSONContent } from '@tiptap/core'
import { groups, applySuggestions, organize, type Suggestion } from '../../src/features/reading/import/organize'
import { riskyWarning } from '../../src/features/reading/import/review'
import { readMarkdown } from '../../src/features/reading/import/markdown'

const paragraph=(text:string):JSONContent=>({type:'paragraph',content:[{type:'text',text}]})
const documentOf=(...content:JSONContent[]):JSONContent=>({type:'doc',content})
const join=(index:number):Suggestion=>({action:'join',index,reason:'句中折行'})
const heading=(index:number):Suggestion=>({action:'heading',index,level:2,reason:'章节标题'})

afterEach(()=>{vi.unstubAllGlobals();vi.useRealTimers()})

describe('document structure review',()=>{
  it('only sends eligible plain paragraphs with original indexes, in bounded batches',()=>{
    const doc=documentOf(paragraph('Start'),{type:'table',content:[paragraph('Private table')]},
      {type:'paragraph',content:[{type:'formula',attrs:{latex:'private'}}]},
      {type:'paragraph',content:[{type:'text',text:'private code',marks:[{type:'code'}]}]},
      paragraph('x'.repeat(12001)),paragraph('y'.repeat(12000)),...Array.from({length:81},()=>paragraph('Text')))
    const result=groups(doc,'PDF')
    expect(result.map(rows=>rows.length)).toEqual([1,1,80,2])
    expect(result.map(rows=>rows[0].index)).toEqual([0,5,6,85])
    expect(JSON.stringify(result)).not.toMatch(/private/i)
    expect(()=>applySuggestions(doc,'PDF',[heading(1)])).toThrow()
    expect(()=>applySuggestions(doc,'PDF',[join(5)])).toThrow()
  })

  it('retains text, marks and source nodes when joining paragraphs or assigning headings',()=>{
    const a=paragraph('Title'),b=paragraph('Keep'),c=paragraph('marks.')
    b.content![0].marks=[{type:'italic'},{type:'highlight',attrs:{color:'#ffee00'}}]
    const doc=documentOf(a,b,c,paragraph('第一个'),paragraph('词。'))
    const original=JSON.stringify(doc)
    const after=applySuggestions(doc,'PDF',[join(2),heading(0),join(4)])
    expect(after.content![0]).toMatchObject({type:'heading',attrs:{level:2},content:a.content})
    expect(after.content![1].content).toEqual([...b.content!,{type:'text',text:' '},...c.content!])
    expect(after.content![2].content?.map(t=>t.text).join('')).toBe('第一个词。')
    expect(JSON.stringify(doc)).toBe(original)
  })

  it('rejects rewrites, unknown indexes, conflicting suggestions and structural edits to marked-up sources',()=>{
    const doc=documentOf(paragraph('A'),paragraph('B'))
    for(const bad of [[heading(20)],[join(0)],[heading(1),heading(1)],[join(1),heading(0)],
        [{...heading(0),level:7}],[{...heading(0),text:'substituted'}]]){
      expect(()=>applySuggestions(doc,'PDF',bad)).toThrow()
    }
    expect(()=>applySuggestions(doc,'MD',[join(1)])).toThrow()
    expect(()=>applySuggestions(doc,'DOCX',[join(1)])).toThrow()
  })

  it('supplies page and role hints while keeping original PDF atoms in place',()=>{
    const title:JSONContent={...paragraph('Abstract'),type:'heading',attrs:{level:3},content:[{type:'text',text:'Abstract',marks:[{type:'bold'}]}]}
    const caption=paragraph('Figure 2: tissue area')
    const img={type:'image',attrs:{src:'data:image/png;base64,AAA',alt:'tissue area'}}
    const table={type:'table',content:[{type:'tableRow',content:[{type:'tableCell',attrs:{colspan:2},content:[paragraph('Result')]}]}]}
    const formula={type:'paragraph',content:[{type:'formula',attrs:{latex:'x^2'}}]}
    const doc=documentOf(title,paragraph('Joined lines'),paragraph('can keep their text.'),img,table,formula,caption,paragraph('Other page'))
    const sizes=[7,1]
    const [batch]=groups(doc,'PDF',sizes)
    expect(batch.map(b=>b.index)).toEqual([0,1,2,6,7])
    expect(batch[0]).toMatchObject({page:1,hints:['bold','section']})
    expect(batch[3].hints).toContain('caption')
    expect(batch[4]).toMatchObject({page:2,canJoin:false})
    expect(JSON.stringify(batch)).not.toMatch(/base64|Result|x\^2/)
    expect(()=>applySuggestions(doc,'PDF',[join(7)],sizes)).toThrow()
    expect(()=>applySuggestions(doc,'PDF',[heading(6)],sizes)).toThrow()
    expect(()=>applySuggestions(doc,'DOCX',[heading(0)])).toThrow()
    const edited=applySuggestions(doc,'PDF',[heading(0),join(2)],sizes)
    expect(edited.content![0]).toMatchObject({type:'heading',attrs:{level:2},content:title.content})
    expect(edited.content![2]).toBe(img)
    expect(edited.content![3]).toBe(table)
    expect(edited.content![4]).toBe(formula)
  })
  it('does not join across completed sentences, aligned quotations or page breaks',()=>{
    const title=paragraph('The scene is finished.')
    const continued=paragraph('and then comes a separate paragraph')
    const centered={...paragraph('Aligned citation'),attrs:{textAlign:'center'}}
    const doc=documentOf(title,continued,centered,paragraph('New page'))
    expect(()=>applySuggestions(doc,'PDF',[join(1)],[3,1])).toThrow()
    expect(()=>applySuggestions(doc,'PDF',[join(2)],[3,1])).toThrow()
    expect(()=>applySuggestions(doc,'PDF',[join(3)],[3,1])).toThrow()
  })
  it('carries paragraph context across request limits and honors original paragraph boundaries',async()=>{
    const doc=documentOf(...Array.from({length:82},(_,n)=>paragraph('part '+n)))
    const requests=groups(doc,'PDF',[82],[81])
    expect(requests[1].map(x=>[x.index,x.canJoin])).toEqual([[79,false],[80,true],[81,false]])
    const provider=vi.fn(async(url:string,options:RequestInit)=>{
      if(url.endsWith('/auth/csrf'))return Response.json({data:{token:'t',headerName:'X-CSRF-TOKEN'}})
      const batch=JSON.parse(String(options.body)).blocks
      return Response.json({data:{changes:batch[0].index===79?[join(80)]:[]}})
    })
    vi.stubGlobal('fetch',provider)
    const changes=await organize(doc,'PDF','',new AbortController().signal,()=>{},{pageBlocks:[82],protectedBreaks:[81]})
    const result=applySuggestions(doc,'PDF',changes,[82],[81])
    expect(result.content?.[79].content?.map(t=>t.text).join('')).toBe('part 79 part 80')
    expect(()=>applySuggestions(doc,'PDF',[join(81)],[82],[81])).toThrow()
  })

  it('retains earlier verified suggestions when a later provider batch fails',async()=>{
    vi.useFakeTimers()
    const provider=vi.fn(async (url:string)=>{
      if(url.endsWith('/auth/csrf')) return Response.json({data:{token:'test',headerName:'X-CSRF-TOKEN'}})
      if(provider.mock.calls.filter(([u])=>u.endsWith('/documents/organize')).length===1)
        return Response.json({data:{changes:[heading(0)]}})
      return Response.json({code:'AI_CONNECTION_FAILED',message:'供应商连接超时'},{status:502})
    })
    vi.stubGlobal('fetch',provider)
    const stages:string[]=[],issues:string[]=[]
    const doc=documentOf(...Array.from({length:81},(_,i)=>paragraph('内容 '+i)))
    const pending=organize(doc,'PDF','',new AbortController().signal,s=>stages.push(s),{
      pageBlocks:[60,21],warn:s=>issues.push(s),
    })
    await vi.runAllTimersAsync()
    expect(await pending).toEqual([heading(0)])
    expect(provider.mock.calls.filter(([url])=>url.endsWith('/documents/organize'))).toHaveLength(5)
    expect(stages.at(-1)).toContain('重试 3 / 3')
    expect(stages.slice(0,2)).toEqual(['分析段落结构 · 1 / 2 · 原稿第 1–2 页','分析段落结构 · 2 / 2 · 原稿第 2 页'])
    expect(issues[0]).toMatch(/1 \/ 2.*连接超时.*沿用本机解析/)
  })

  it('distinguishes a detected omission from the general PDF layout notice',()=>{
    expect(riskyWarning('第 2 页没有文字层')).toBe(true)
    expect(riskyWarning('第 4 页包含无法确认的字符或特殊字形')).toBe(true)
    expect(riskyWarning('图片、公式、复杂分栏和部分样式可能缺失或与原稿不同。')).toBe(false)
  })

  it('keeps matrix rows and nested Markdown literal text separate from formatting syntax',()=>{
    const source=['==**Important** words== and ++units++', '$$', '\\begin{matrix}1&2\\\\', '3&4\\end{matrix}', '$$', '', '~~~txt', '==literal== $20', '~~~'].join('\n')
    let reference=''
    const html=readMarkdown(source,new Set(),s=>reference=s)
    expect(html).toContain('1&amp;2\\\\\n3&amp;4')
    expect(html).toContain('data-display="true"')
    expect(reference).toContain('Important words and units')
    expect(reference).toContain('==literal== $20')
    expect(reference).not.toContain('matrix')
  })
})
