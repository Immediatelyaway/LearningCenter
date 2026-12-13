import { uniqueId } from '../../../app/uniqueId'
import type { Passage, ReadingBlock, ReadingNote, Translation } from './types'

export function newNote(body:string, passage?:Passage | null):ReadingNote {
  return {
    id: uniqueId(), createdAt:new Date().toISOString(), body:body.trim(), pos:passage?.pos ?? 0,
    quote:passage?.text ?? '', from:passage?.from, to:passage?.to,
  }
}

// Split on a sentence or word boundary where possible. Preserve the original text exactly
// so an edited paragraph never gets a stale translation from a different version.
export function chunks(text:string, limit:number):string[] {
  if (!Number.isInteger(limit) || limit<2) throw new Error('分段长度至少为两个字符。')
  const parts:string[]=[]
  for (let start=0;start<text.length;) {
    let end=Math.min(start+limit,text.length)
    if (end<text.length) {
      const last=text.slice(end-Math.floor(limit/4),end).match(/[。！？.!?\s][^。！？.!?\s]*$/u)
      if (last) end-=last[0].length-1
      if (/[\uD800-\uDBFF]/.test(text[end-1])) --end
    }
    parts.push(text.slice(start,end))
    start=end
  }
  return parts
}

export type Languages = { sourceLanguage:string; targetLanguage:string }
export function reusableTranslations(blocks:ReadingBlock[],translations:Translation[],languages:Languages) {
  const previous=new Map<string,string>()
  for (const item of translations) {
    if (!item.selection && item.sourceLanguage===languages.sourceLanguage && item.targetLanguage===languages.targetLanguage && item.text.trim()) {
      previous.set(item.source,item.text)
    }
  }
  return blocks.flatMap(({pos,text:source})=>{
    const text=previous.get(source)
    return text ? [{pos,source,text,...languages}] : []
  })
}

export async function translateBlocks(
  blocks:ReadingBlock[], languages:Languages, signal:AbortSignal,
  translate:(texts:string[])=>Promise<string[]>, save:(items:Translation[])=>void,
) {
  // Identical source paragraphs only need to be sent once.
  const byText=new Map<string,number[]>()
  for (const {text,pos} of blocks) {
    const positions=byText.get(text)
    if (positions) positions.push(pos)
    else byText.set(text,[pos])
  }
  type Piece={source:string; part:string; last:boolean}
  let pending:Piece[]=[]
  let pendingLength=0
  let partial=''
  async function flush() {
    if (!pending.length) return
    signal.throwIfAborted()
    const results=await translate(pending.map(row=>row.part))
    signal.throwIfAborted()
    if (results.length!==pending.length || results.some(text=>!text?.trim())) throw new Error('译文与原文段落数量不符，请重试。')
    const completed:Translation[]=[]
    pending.forEach(({source,last},i)=>{
      partial+=results[i].trim()
      if (!last) {
        if (!/^(zh|ja)/i.test(languages.targetLanguage)) partial+=' '
        return
      }
      for (const pos of byText.get(source)!) completed.push({pos,source,text:partial,...languages})
      partial=''
    })
    if (completed.length) save(completed)
    pending=[]
    pendingLength=0
  }
  for (const source of byText.keys()) {
    const parts=chunks(source,6_000).filter(text=>text.trim())
    for (let i=0;i<parts.length;i++) {
      const part=parts[i]
      if (pendingLength+part.length>6_000 || pending.length>=30) await flush()
      pending.push({source,part,last:i===parts.length-1})
      pendingLength+=part.length
    }
  }
  await flush()
}
