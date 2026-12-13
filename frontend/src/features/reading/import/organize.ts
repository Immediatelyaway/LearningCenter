import { paragraphSeparator } from './format'
import type { JSONContent } from '@tiptap/core'
import type { ImportedReading } from './index'
import { api, ApiError, errorText } from '../../../api/http'
import { importModelRequest } from './retry'

type Format=ImportedReading['format']
type Hint='center'|'bold'|'italic'|'caption'|'list'|'endsSentence'|'section'
type Block={index:number;text:string;type:string;page?:number;hints?:Hint[];canJoin?:boolean}
export type Suggestion={index:number;action:'heading'|'paragraph'|'join';level?:number;reason:string}
export type OrganizeOptions={pageBlocks?:number[];protectedBreaks?:number[];warn?:(message:string)=>void}

// Full original nodes stay local. Include only the prose and evidence needed to classify its layout.
export function blockText(node:JSONContent){
  return (node.content||[]).map(c=>c.text || '').join('')
}
function describe(node:JSONContent,index:number):Block{
  const line=node.type==='paragraph'||node.type==='heading'
  const text=line?blockText(node).trim():''
  if(!text || text.length>12000 || node.content?.some(c=>c.type!=='text'||c.marks?.some(m=>m.type==='code'))){
    return {index,text:'',type:'locked'}
  }
  const hints:Hint[]=[]
  if(node.attrs?.textAlign==='center')hints.push('center')
  for(const [hint,mark] of [['bold','bold'],['italic','italic']] as const){
    if(node.content?.every(c=>!c.text?.trim() || c.marks?.some(m=>m.type===mark)))hints.push(hint)
  }
  if(/^(?:fig(?:ure)?\.?|table|algorithm|图|表)\s*[\dIVX]+\s*[:.： ]/iu.test(text))hints.push('caption')
  if(/^(?:[-•◦▪*]\s|\([a-z0-9]+\)\s|[a-z]\)\s)/iu.test(text))hints.push('list')
  if(/[.!?。！？;；][”’"')\]]*$/u.test(text))hints.push('endsSentence')
  if(/^(?:abstract|keywords|introduction|background|related work|methods?|results|discussion|conclusions?|references|appendix|摘要|引言|关键词|参考文献|附录)$/iu.test(text))hints.push('section')
  return {index,text,type:node.type==='paragraph'?'paragraph':'heading'+node.attrs?.level,...(hints.length?{hints}:{})}
}
function describeDocument(doc:JSONContent,format:Format,pageBlocks?:number[],protectedBreaks:number[]=[]){
  const nodes=doc.content||[]
  const blocks=nodes.map(describe)
  const boundaries=new Set(protectedBreaks)
  if(format==='PDF' && pageBlocks?.reduce((a,b)=>a+b,0)===nodes.length){
    // A page boundary remains a hard boundary even if adjacent text ends mid-sentence.
    let offset=0
    for(const [index,count] of pageBlocks!.entries())for(let n=0;n<count;n++)blocks[offset++].page=index+1
  }
  for(const [index,block] of blocks.entries()){
    if(block.type!=='paragraph')continue
    const prev=blocks[index-1]
    block.canJoin=!boundaries.has(index) && (format==='PDF'||format==='TXT') && prev?.type==='paragraph' &&
      prev.page===block.page && !prev.hints?.some(hint=>['caption','list','endsSentence','section'].includes(hint)) &&
      !block.hints?.some(hint=>['caption','list','section'].includes(hint)) &&
      nodes[index-1].attrs?.textAlign===nodes[index].attrs?.textAlign
  }
  return blocks
}
export function groups(doc:JSONContent,format:Format,pageBlocks?:number[],protectedBreaks:number[]=[]){
  const requests:Block[][]=[]
  let pending:Block[]=[],size=0
  function flush(){
    if(pending.some(item=>item.type==='paragraph'||format==='PDF'&&item.type.startsWith('heading')))requests.push(pending)
    size=0;pending=[]
  }
  for(const block of describeDocument(doc,format,pageBlocks,protectedBreaks)){
    if(block.type==='locked')continue
    if(pending.length>=80 || size+block.text.length>12000){
      const previous=pending.at(-1)
      flush()
      if(block.canJoin && previous && previous.index===block.index-1 && previous.text.length+block.text.length<=12000){
        pending.push({...previous,canJoin:false})
        size=previous.text.length
      }
    }
    size+=block.text.length
    pending.push(pending.at(-1)?.index===block.index-1?block:{...block,canJoin:false})
  }
  flush()
  return requests
}
function validate(source:Block[],format:Format,changes:Suggestion[]){
  const error=()=>new Error('智能体返回的排版建议不符合原文结构，已保留本机解析结果。')
  if(!Array.isArray(changes) || changes.length>source.length)throw error()
  const seen=new Set<number>(),lookup=new Map(source.map(block=>[block.index,block]))
  const promoted=new Set(changes.filter(c=>c?.action==='heading').map(c=>c.index))
  for(const change of changes){
    if(!change || !Number.isInteger(change.index)||seen.has(change.index)||typeof change.reason!=='string'||!change.reason.trim()||change.reason.length>160)throw error()
    const {index,action,level}=change
    if(Object.keys(change).length!==(action==='heading'?4:3)||/[\u0000-\u001F\u007F]/.test(change.reason))throw error()
    seen.add(index)
    const block=lookup.get(index),kind=block?.type
    if(!kind || kind==='locked')throw error()
    if(action==='heading'){
      if((kind!=='paragraph'&&(format!=='PDF'||!kind.startsWith('heading')||kind==='heading'+level))||
        block.hints?.some(hint=>hint==='caption'||hint==='list')||typeof level!=='number'||!Number.isInteger(level)||level<1||level>6)throw error()
    }else if(action==='join'){
      if(!block.canJoin||promoted.has(index-1))throw error()
    }else if(action!=='paragraph'||format!=='PDF'||!kind.startsWith('heading'))throw error()
  }
}
export async function organize(doc:JSONContent,format:Format,modelId:string,signal:AbortSignal,progress:(status:string)=>void,options:OrganizeOptions={}){
  const batches=groups(doc,format,options.pageBlocks,options.protectedBreaks)
  const changes:Suggestion[]=[]
  for(const [index,blocks] of batches.entries()){
    signal.throwIfAborted()
    const pages=blocks.map(block=>block.page).filter(page=>page!==undefined)
    const first=pages[0],last=pages.at(-1)
    const range=first?(first===last?' · 原稿第 '+first+' 页':' · 原稿第 '+first+'–'+last+' 页'):''
    const stage='分析段落结构 · '+(index+1)+' / '+batches.length+range
    try{
      const result=await importModelRequest(signal,stage,progress,()=>
        api<{changes:Suggestion[]}>('/documents/organize',{method:'POST',signal,body:{format,modelId:modelId||undefined,blocks}}))
      signal.throwIfAborted()
      validate(blocks,format,result.changes)
      const preceding=batches[index-1]?.at(-1)?.index ?? -1
      const previousHeading=changes.at(-1)
      changes.push(...result.changes.filter(change=>change.index>preceding &&
        !(change.action==='join' && previousHeading?.action==='heading' && previousHeading.index===change.index-1))
        .sort((a,b)=>a.index-b.index))
    }catch(error){
      signal.throwIfAborted()
      if(index===0 || !options.warn || error instanceof ApiError && [401,403].includes(error.status))throw error
      options.warn('智能体完成了 '+index+' / '+batches.length+' 批。'+errorText(error)+' 剩余部分沿用本机解析，请核对后导入。')
      break
    }
  }
  return changes.sort((a,b)=>a.index-b.index)
}
// Only reuse original nodes and marks. A model never supplies a replacement string or HTML.
export function applySuggestions(doc:JSONContent,format:Format,changes:Suggestion[],pageBlocks?:number[],protectedBreaks:number[]=[]){
  if(!changes.length)return doc
  const nodes=doc.content||[]
  validate(describeDocument(doc,format,pageBlocks,protectedBreaks),format,changes)
  const byIndex=new Map(changes.map(item=>[item.index,item]))
  const content:JSONContent[]=[]
  for(const [index,node] of nodes.entries()){
    const change=byIndex.get(index)
    if(!change){content.push(node);continue}
    if(change.action==='heading')content.push({...node,type:'heading',attrs:{...node.attrs,level:change.level}})
    else if(change.action==='paragraph'){
      const attrs={...node.attrs}
      delete attrs.level
      content.push({...node,type:'paragraph',attrs})
    }else{
      const prev=content.pop()!
      const gap=paragraphSeparator(blockText(nodes[index-1]),blockText(node))
      content.push({...prev,content:[...prev.content||[],...(gap?[{type:'text',text:gap}]:[]),...node.content||[]]})
    }
  }
  return {...doc,content}
}
