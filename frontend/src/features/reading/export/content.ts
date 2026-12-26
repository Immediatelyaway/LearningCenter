import type { JSONContent as Node } from '@tiptap/core'
import type { Node as PMNode } from '@tiptap/pm/model'
import type { ReadingNote, ReadingWord, Translation, Passage } from '../tools/types'
import { indexBlocks, placeSelectionTranslations } from '../passages'
import { isEmbeddedImage } from '../model'

export type { Node }
export interface Source {
  title:string; doc:PMNode; notes:ReadingNote[]; words:ReadingWord[]; translations:Translation[]
  selection:Passage|null
}
export interface Options {
  scope:'full'|'selection'; title:boolean; notes:boolean; words:boolean; translations:boolean
  paper:'a4'|'letter'; size:number
}
export interface Manuscript { name:string; blocks:Node[]; width:number; height:number; size:number }
const paragraph=(text:string):Node=>({ type:'paragraph',content:[{type:'text',text}] })
const heading=(text:string,level=2):Node=>({type:'heading',attrs:{level},content:paragraph(text).content})

// Text and PDF tables have no merged-cell markup. Reserve each covered position
// so the following cells remain under their original headers.
export function tableGrid(rows:Node[]){
  const through:number[]=[]
  return rows.map((row,i)=>{
    const cells:Node[]=[]
    for(const cell of row.content||[]){
      while(through[cells.length]>i)cells.push({})
      const width=Math.max(1,Math.min(64,Math.floor(+cell.attrs?.colspan||1)))
      const height=Math.max(1,Math.floor(+cell.attrs?.rowspan||1))
      for(let j=0;j<width;j++){
        through[cells.length]=i+height
        cells.push(j?{}:cell)
      }
    }
    while(through[cells.length]>i)cells.push({})
    return cells
  })
}
export function plain(node:Node):string {
  switch(node.type){
    case 'text':return node.text||''
    case 'hardBreak':return '\n'
    case 'formula':return String(node.attrs?.latex||'')
    case 'image':return String(node.attrs?.alt||'图片')
    default:return (node.content||[]).map(plain).join(node.type==='tableRow'?'\t':node.type==='paragraph'||node.type==='heading'||node.type==='codeBlock'?'':'\n')
  }
}
export function manuscript(source:Source, options:Options):Manuscript {
  const {doc,title,selection}=source
  const name=title.replace(/\.(?:docx|pdf|txt|md|markdown)$/i,'').trim() || '未命名文档'
  const blocks:Node[]=[]
  if (options.scope==='selection') {
    if (!selection || selection.to>doc.content.size || selection.from>=selection.to) throw Error('请先选中要导出的正文。')
    doc.slice(selection.from,selection.to,true).content.forEach(n=>blocks.push(n.toJSON()))
  } else {
    const translated = new Map<number,Node[]>()
    function append(pos:number,text:string) {
      const extra=translated.get(pos) || []
      extra.push({type:'blockquote',content:[paragraph(text)]})
      translated.set(pos,extra)
    }
    if(options.translations) {
      const current=new Map(indexBlocks(doc).map(b=>[b.pos,b.text]))
      for(const t of source.translations){
        if(!t.selection && t.source===current.get(t.pos) && t.text.trim())append(t.pos,t.text)
      }
      for(const t of placeSelectionTranslations(doc,source.translations))append(t.endPos,t.source+'\n'+t.text)
    }
    doc.forEach((n,pos)=>blocks.push(n.toJSON(),...translated.get(pos)||[]))
    if(options.notes && source.notes.length){
      blocks.push(heading('批注'))
      for(const item of source.notes){
        if(item.quote)blocks.push({type:'blockquote',content:[paragraph(item.quote)]})
        if(item.body)blocks.push(paragraph(item.body))
      }
    }
    if(options.words && source.words.length){
      const grid=(fields:string[],header=false):Node=>({type:'tableRow',content:fields.map(text=>({
        type:header?'tableHeader':'tableCell',content:[paragraph(text||'—')],
      }))})
      blocks.push(heading('词汇表'),{type:'table',content:[grid(['词汇','释义','原文'],true),...source.words.map(w=>grid([w.lemma,w.definition,w.quote]))]})
    }
  }
  if(options.title && !(blocks[0]?.type==='heading' && plain(blocks[0]).trim()===name))blocks.unshift(heading(name,1))
  const [width,height]=options.paper==='a4'?[595,842]:[612,792]
  return {name,blocks,width,height,size:options.size}
}

export function fileName(value:string,ext:string) {
  const stem=value.replace(/[\u0000-\u001f\\/:*?"<>|]/g,'_').trim().slice(0,100).replace(/[. ]+$/,'') || '文档'
  return (/^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(stem)?'_':'')+stem+'.'+ext
}
export function safeLink(value:unknown){
  if(typeof value!=='string'||!/^(https?:\/\/|mailto:)/i.test(value))return ''
  try { return new URL(value).href } catch { return '' }
}
export function imageSource(node:Node):string {
  return isEmbeddedImage(node.attrs?.src) ? node.attrs!.src : ''
}
export function marks(node:Node){
  const result:Record<string,Record<string,any>>={}
  for(const mark of node.marks||[])result[mark.type]=mark.attrs||{}
  return result
}
export function fontSize(value:unknown,base:number){
  const match=String(value).match(/^([\d.]+)(pt|px)$/)
  if(!match || !Number(match[1]))return base
  return Math.max(7,Math.min(48,Number(match[1])*(match[2]==='px'?.75:1)))
}
export function hex(value:unknown){
  if(typeof value!=='string')return
  if(/^#[\da-f]{6}$/i.test(value))return value
  const rgb=value.match(/^rgb\((\d+),\s*(\d+),\s*(\d+)\)$/)
  if(rgb)return '#'+rgb.slice(1).map(c=>Math.min(255,+c).toString(16).padStart(2,'0')).join('')
}

export function pictureLoader(){
  const cache=new Map<string,Promise<{bytes:Uint8Array;w:number;h:number;jpeg:boolean}>>()
  async function convert(src:string){
    const image=new Image()
    image.src=src
    await image.decode()
    const w=image.naturalWidth,h=image.naturalHeight
    if(!w||!h)throw Error('文档中有无法读取的图片。')
    const jpeg=src.startsWith('data:image/jpeg;')
    if(jpeg||src.startsWith('data:image/png;')){
      return {w,h,jpeg,bytes:Uint8Array.from(atob(src.split(',')[1]),c=>c.charCodeAt(0))}
    }
    const canvas=document.createElement('canvas')
    canvas.width=w;canvas.height=h
    canvas.getContext('2d')!.drawImage(image,0,0)
    const blob=await new Promise<Blob|null>(resolve=>canvas.toBlob(resolve))
    if(!blob)throw Error('图片过大，请缩小后重试。')
    return {w,h,jpeg:false,bytes:new Uint8Array(await blob.arrayBuffer())}
  }
  return async (node:Node,width:number,height:number)=>{
    const src=imageSource(node)
    if(!src)throw Error('文档含不可用的图片，请先检查正文。')
    if(!cache.has(src))cache.set(src,convert(src))
    const img=await cache.get(src)!
    const w=Math.min(width,(Number(node.attrs?.width)||img.w)*.75,height*img.w/img.h)
    return {src,...img,w,h:w*img.h/img.w}
  }
}
