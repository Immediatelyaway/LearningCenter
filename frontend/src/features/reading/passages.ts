import { DOMSerializer, type Node as PMNode } from '@tiptap/pm/model'
import { readingSchema } from './editing'
import type { ReadingBlock, ReadingNote, Passage, Translation, PlacedSelectionTranslation } from './tools/types'

export interface PageBlock extends ReadingBlock {node:PMNode}
export function indexBlocks(doc:PMNode){
  const rows:PageBlock[]=[]
  doc.forEach((node,pos)=>{
    const text=node.textBetween(0,node.content.size,'\n',leaf=>leaf.type.name==='formula'?'$'+leaf.attrs.latex+'$':leaf.type.name==='hardBreak'?'\n':'').trim()
    rows.push({pos,node,text,level:node.type.name==='heading'?Number(node.attrs.level):undefined})
  })
  return rows
}

function readRange(node:PMNode,from:number,to:number){
  return node.textBetween(from,to,'\n',leaf=>leaf.type.name==='formula'?'$'+leaf.attrs.latex+'$':leaf.type.name==='hardBreak'?'\n':'').trim()
}

export function withDocumentText(doc:PMNode,passage:Passage):Passage|null{
  const {from,to}=passage
  if(from<0 || to>doc.content.size || from>=to)return null
  const text=readRange(doc,from,to)
  return text?{...passage,text}:null
}

export function placeSelectionTranslations(doc:PMNode,items:Translation[]):PlacedSelectionTranslation[]{
  return items.flatMap(item=>{
    const range=item.selection
    if(!range?.id || !Number.isInteger(range.from) || !Number.isInteger(range.to) ||
      range.from<0 || range.to>doc.content.size || range.to<=range.from ||
      item.source!==readRange(doc,range.from,range.to))return []
    const start=doc.resolve(range.from), end=doc.resolve(range.to)
    const endPos=end.depth ? end.before(1) : (end.nodeBefore ? end.pos-end.nodeBefore.nodeSize : end.pos)
    return [{...item,pos:start.depth ? start.before(1) : start.pos,endPos,selection:range}]
  })
}

const serializer=DOMSerializer.fromSchema(readingSchema)
// Text leaves carry absolute ProseMirror offsets. They remain valid across marks, lists and tables.
export function renderSource(block:PageBlock,notes:ReadingNote[]) {
  const positions:number[]=[]
  block.node.descendants((node,pos)=>{if(node.isText) positions.push(block.pos+1+pos)})
  let index=0
  const output=serializer.serializeNode(block.node)
  const walker=document.createTreeWalker(output,NodeFilter.SHOW_TEXT,{
    acceptNode:node=>node.parentElement?.closest('[data-latex]')?NodeFilter.FILTER_REJECT:NodeFilter.FILTER_ACCEPT,
  })
  const leaves:Text[]=[]
  while(walker.nextNode()) leaves.push(walker.currentNode as Text)
  for(const node of leaves){
    const start=positions[index++]
    if(start==null) break
    const value=node.data
    const end=start+value.length
    const relevant=notes.filter(n=>n.from!=null && n.to!=null && n.from<end && n.to>start)
    const cuts=[...new Set([start,end,...relevant.flatMap(n=>[Math.max(start,n.from!),Math.min(end,n.to!)])])].sort((a,b)=>a-b)
    const fragment=document.createDocumentFragment()
    for(let i=0;i<cuts.length-1;i++){
      const span=document.createElement('span')
      const at=cuts[i]
      span.dataset.char=String(at)
      span.textContent=value.slice(at-start,cuts[i+1]-start)
      const note=relevant.find(n=>n.from!<=at && n.to!>at)
      if(note){
        span.dataset.annotation=note.id
        span.title=note.body.slice(0,160)
      }
      fragment.append(span)
    }
    node.replaceWith(fragment)
  }
  return output
}

type CaretDoc=Document & {
  caretPositionFromPoint?:(x:number,y:number)=>{offsetNode:Node;offset:number}|null
  caretRangeFromPoint?:(x:number,y:number)=>Range|null
}
export function wordAt(x:number,y:number,container:HTMLElement){
  const doc=document as CaretDoc
  const caret=doc.caretPositionFromPoint?.(x,y)
  const range=caret?null:doc.caretRangeFromPoint?.(x,y)
  const node=caret?.offsetNode || range?.startContainer
  const index=caret?.offset ?? range?.startOffset
  if(!node || index==null || node.nodeType!==Node.TEXT_NODE || !container.contains(node) || !node.parentElement?.closest('[data-char]')) return
  for(const m of (node.textContent||'').matchAll(/[\p{L}\p{M}]+(?:[’'\-][\p{L}\p{M}]+)*/gu)){
    const at=m.index!
    if(index<at || index>at+m[0].length || m[0].length>72 || /[\p{Script=Han}]/u.test(m[0])) continue
    const next=document.createRange()
    next.setStart(node,at)
    next.setEnd(node,at+m[0].length)
    if(Array.from(next.getClientRects()).some(rect=>x>=rect.left && x<=rect.right && y>=rect.top && y<=rect.bottom)) return next
  }
}

function rangeOffset(node:Node,offset:number,end:boolean){
  const el=node.nodeType===Node.ELEMENT_NODE?node as Element:node.parentElement
  const direct=el?.closest<HTMLElement>('[data-char]')
  if(direct) return Number(direct.dataset.char)+(node.nodeType===Node.TEXT_NODE?offset:offset?(direct.textContent?.length||0):0)
  const adjacent=node.childNodes[offset-(end?1:0)]
  if(!adjacent || adjacent.nodeType!==Node.ELEMENT_NODE) return
  const child=adjacent as HTMLElement
  const span=child.hasAttribute('data-char')?child:Array.from(child.querySelectorAll<HTMLElement>('[data-char]')).at(end?-1:0)
  if(span) return Number(span.dataset.char)+(end?span.textContent?.length||0:0)
}
export function passageFor(range:Range,root:HTMLElement):Passage | null{
  if(range.collapsed || !root.contains(range.commonAncestorContainer))return null
  const text=range.toString().trim()
  const from=rangeOffset(range.startContainer,range.startOffset,false)
  const to=rangeOffset(range.endContainer,range.endOffset,true)
  const el=(range.startContainer.nodeType===Node.TEXT_NODE?range.startContainer.parentElement:range.startContainer as Element)?.closest<HTMLElement>('[data-pos]')
  if(!el || !text || from==null || to==null || to<=from)return null
  return {from,to,text,pos:Number(el.dataset.pos)}
}

