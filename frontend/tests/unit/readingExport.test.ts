import { expect, test } from 'vitest'
import { readingSchema } from '../../src/features/reading/editing'
import { fileName, manuscript, safeLink, type Source, type Node, type Options } from '../../src/features/reading/export/content'
import { textFile } from '../../src/features/reading/export/text'
import { wordFile } from '../../src/features/reading/export/word'
import { strFromU8, unzipSync } from 'fflate'

const options:Options={scope:'full',size:12,paper:'a4',title:true,notes:false,words:false,translations:false}
const p=(text:string)=>({type:'paragraph',content:[{type:'text',text}]})
function make(content:Node[]):Source{
  return {title:'研读.markdown',doc:readingSchema.nodeFromJSON({type:'doc',content}),translations:[],notes:[],words:[],selection:null}
}

test('names and hyperlinks are safe for Windows, Word and Markdown',()=>{
  expect(fileName('a/b?.  ','pdf')).toBe('a_b_.pdf')
  expect(fileName('NUL','docx')).toBe('_NUL.docx')
  expect(safeLink('file:///private')).toBe('')
  expect(safeLink('javascript:alert(1)')).toBe('')
  expect(safeLink('https://example.org/a b')).toBe('https://example.org/a%20b')
})

test('export keeps only the selected text and excludes private appendices',()=>{
  const s=make([p('A short note'),p('Private')])
  s.selection={from:3,to:8,text:'short',pos:0}
  s.notes.push({id:'n',pos:0,body:'Notes',quote:'Private',createdAt:''})
  expect(textFile(manuscript(s,{...options,title:false,scope:'selection',notes:true}),false)).toBe('short\n')
})

test('only one document title, fenced code is not interrupted by its contents',()=>{
  const s=make([{...p('研读'),type:'heading',attrs:{level:1}},{...p('```\nhello'),type:'codeBlock'}])
  const md=textFile(manuscript(s,options),true)
  expect(md.match(/# 研读/g)).toHaveLength(1)
  expect(md).toContain('````\n```\nhello\n````')
})

test('merged cells stay aligned across Word, Markdown and TSV',async()=>{
  const cell=(t:string,attrs={})=>({type:'tableCell',attrs,content:[p(t)]})
  const source=make([{type:'table',content:[
    {type:'tableRow',content:[cell('A',{rowspan:2}),cell('B',{colspan:2})]},
    {type:'tableRow',content:[cell('C'),cell('D')]},
  ]}])
  const book=manuscript(source,{...options,paper:'letter'})
  expect(textFile(book,false)).toContain('A\tB\t\n\tC\tD')
  expect(textFile(book,true)).toContain('|  | C | D |')
  const zip=unzipSync(await wordFile(book,new AbortController().signal))
  const xml=strFromU8(zip['word/document.xml'])
  expect(xml).toContain('<w:vMerge/>')
  expect(xml).toContain('<w:gridSpan w:val="2"')
  expect(xml).toContain('w:w="12240" w:h="15840"')
})
