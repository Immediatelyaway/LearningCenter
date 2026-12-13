import type { JSONContent } from '@tiptap/core'
import { DOMSerializer } from '@tiptap/pm/model'
import { convertHTML, readingSchema, typeset } from '../editing'
import type { ImportedReading } from './index'

export type Check = { label:string; value:string; issue?:string }
export interface CheckedImport {
  title:string;format:ImportedReading['format'];doc:JSONContent;checks:Check[];warnings:string[];pageBlocks?:number[];protectedBreaks?:number[]
}
const serializer=DOMSerializer.fromSchema(readingSchema)
// Compare structure without running KaTeX on every formula or attaching images to the page.
const inspectSerializer=new DOMSerializer({...serializer.nodes,formula(node){
  return ['span',{'data-latex':node.attrs.latex,'data-display':String(node.attrs.display)}]
}, image(node){return ['img',{alt:node.attrs.alt||''}]}},serializer.marks)
const compact=(s:string)=>s.replace(/\s+/gu,'').normalize('NFC')
const markNames:Record<string,string>={B:'strong',I:'em',DEL:'s',STRIKE:'s'}
function inspect(root:DocumentFragment|HTMLElement){
  const structure:string[]=[],headings:string[]=[],math:string[]=[],images:string[]=[]
  const runs:{key:string,text:string}[]=[]
  const visible:string[]=[]
  let tables=0,lists=0
  // Include mark boundaries, not just counts: shifted highlighting is also an error.
  function visit(node:Node, inherited:string[],depth:number){
    if(depth>100)throw new Error('内容层级过深，请简化文档后再导入。')
    if(node.nodeType===Node.TEXT_NODE){
      const raw=node.textContent || ''
      visible.push(raw)
      const text=compact(raw)
      if(!text)return
      const key=[...new Set(inherited)].sort().join('|')
      const last=runs.at(-1)
      if(last?.key===key)last.text+=text
      else runs.push({key,text})
      return
    }
    if(!(node instanceof HTMLElement))return
    const tag=node.tagName,style=node.style
    const mark=markNames[tag] || tag.toLowerCase()
    const marks=inherited.slice()
    if(['em','strong','u','s','sup','sub','code'].includes(mark))marks.push(mark)
    if(mark==='mark')marks.push('mark:'+(node.dataset.color||'').toLowerCase())
    if(style.color && style.color!=='inherit')marks.push('color:'+style.color)
    if(tag==='A' && node.getAttribute('href'))marks.push('href:'+node.getAttribute('href'))
    if(tag==='IMG')images.push(node.getAttribute('alt') || '')
    if(node.hasAttribute('data-latex'))math.push(JSON.stringify([node.dataset.latex,node.dataset.display==='true']))
    if(/^H[1-6]$/.test(tag))headings.push(tag+':'+compact(node.textContent||''))
    if(tag==='TABLE')tables++
    if(tag==='OL'||tag==='UL')lists++
    if(style.textAlign)structure.push('align:'+style.textAlign)
    const structural=/^(TABLE|TR|TH|TD|OL|UL|LI|BLOCKQUOTE|PRE|HR)$/.test(tag)
    if(structural){
      const attrs=tag==='OL'?[node.getAttribute('start')||'1',node.getAttribute('type')||'1']:
        tag==='TD'||tag==='TH'?[node.getAttribute('colspan')||'1',node.getAttribute('rowspan')||'1']:[]
      structure.push([tag,...attrs].join('/'))
    }
    node.childNodes.forEach(child=>visit(child,marks,depth+1))
    if(/^(H[1-6]|P|BR|DIV|LI|PRE|TD|TH|BLOCKQUOTE|HR|TR)$/.test(tag))visible.push('\n')
    if(structural)structure.push('/'+tag)
  }
  root.childNodes.forEach(node=>visit(node,[],0))
  // Ignore layout whitespace but catch accidental joins such as "day one" → "dayone".
  const boundaries=visible.join('').normalize('NFC').replace(/([\p{Script=Latin}\p{N}])\s+(?=[\p{Script=Latin}\p{N}])/gu,'$1\uE000').replace(/\s+/gu,'')
  return {boundaries,text:runs.map(run=>run.text).join('').normalize('NFC'),runs,structure,headings,math,images,tables,lists}
}
export function textDifference(source:string,after:string){
  const a=compact(source),b=compact(after)
  if(a===b)return
  let offset=0
  while(offset<a.length && offset<b.length && a[offset]===b[offset])offset++
  const quote=(s:string)=>s.slice(Math.max(0,offset-6),offset+16)||'空'
  return '发现文字差异。原文「'+quote(a)+'」，转换后「'+quote(b)+'」。'
}
export function auditImport(file:ImportedReading,doc:JSONContent):Check[]{
  // The template stays inert. It is only inspected, never mounted or copied to the reader.
  const template=document.createElement('template')
  template.innerHTML=file.html
  const before=inspect(template.content)
  const node=readingSchema.nodeFromJSON(doc)
  node.check()
  const after=inspect(inspectSerializer.serializeFragment(node.content))
  const sample=document.createElement('span')
  // Exercise the very same bounded, untrusted formula renderer as the reader.
  const failedFormula=after.math.slice(0,256).findIndex(entry=>{
    const [latex,display]=JSON.parse(entry)
    return !typeset(sample,latex,display)
  })
  const formulaIssue=failedFormula>=0?'第 '+(failedFormula+1)+' 个公式无法排版，已保留源码，请在编辑器中核对。':
    after.math.length>256?'已核对所有公式源码，仅试排了前 256 个公式，请复查其余公式。':undefined
  const same=(a:unknown,b:unknown)=>JSON.stringify(a)===JSON.stringify(b)
  const diff=textDifference(file.sourceText??before.text,after.text) || textDifference(before.text,after.text)
    || (before.boundaries!==after.boundaries?'转换后部分单词或数字间的空格发生变化，请核对分词。':undefined)
  return [
    {label:'正文',value:Array.from(after.text).length.toLocaleString()+' 字',issue:diff},
    {label:'标题',value:after.headings.length+' 处',issue:same(before.headings,after.headings)?undefined:'部分标题级别或文字发生变化。'},
    {label:'强调样式',value:after.runs.filter(r=>r.key).length+' 处',issue:!diff && !same(before.runs,after.runs)?'部分文字样式、链接或标注范围发生变化。':undefined},
    {label:'表格与列表',value:after.tables+' 表 / '+after.lists+' 列表',issue:same(before.structure,after.structure)?undefined:'表格、列表、引用或对齐方式存在差异。'},
    {label:'公式与图片',value:after.math.length+' 式 / '+after.images.length+' 图',issue:same(before.math,after.math)&&same(before.images,after.images)?formulaIssue:'公式或内嵌图片未能完整转换。'},
  ]
}
export function checkImport(file:ImportedReading):CheckedImport{
  const doc=convertHTML(file.html,file.format!=='MD')
  const checks=auditImport(file,doc)
  const {title,format,warnings}=file
  // Only expose page comparison when the editor kept the original block boundaries.
  const pageBlocks=file.pageBlocks?.reduce((a,b)=>a+b,0)===doc.content?.length?file.pageBlocks:undefined
  const protectedBreaks=pageBlocks?file.protectedBreaks:undefined
  return {title,format,warnings,doc,checks,pageBlocks,protectedBreaks}
}
