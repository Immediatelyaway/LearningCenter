import type { ReadingBlock, ReadingWord } from './types'

export type ReadingTerm = Pick<ReadingWord,'id'|'lemma'|'language'|'definition'> & {forms:string[]}

// Keep punctuation and spaces as separate tokens. This allows multi-word entries
// without matching a short headword inside an unrelated word, e.g. art in article.
const unspaced=String.raw`[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Thai}]`
const letter='(?!'+unspaced+')'+String.raw`[\p{L}\p{M}\p{N}_]`
const run='(?:'+letter+')+'
const tokens=new RegExp(unspaced+'|'+run+"(?:['’‐‑-]"+run+")*|\\s+|.",'gu')
function normalize(token:string){
  return token.normalize('NFKC').toLowerCase().replaceAll('’',"'").replace(/[‐‑]/g,'-').replace(/^\s+$/u,' ')
}

interface Branch {
  children:Map<string,Branch>
  terms?:ReadingTerm[]
}
export function readingWordIndex(favorites:readonly ReadingTerm[]){
  const root:Branch={children:new Map()}
  for(const term of favorites){
    for(const spelling of [term.lemma,...term.forms]){
      let node=root
      for(const piece of spelling.trim().matchAll(tokens)){
        const key=normalize(piece[0])
        let next=node.children.get(key)
        if(!next){next={children:new Map()};node.children.set(key,next)}
        node=next
      }
      if(node!==root)(node.terms??=[]).push(term)
    }
  }
  return root
}

export function documentFavorites(blocks:readonly ReadingBlock[],root:Branch):ReadingWord[]{
  if(!root.children.size)return []
  const found=new Map<string,ReadingWord>()
  type PartialMatch={node:Branch;start:number}
  for(const block of blocks){
    let pending:PartialMatch[]=[]
    for(const piece of block.text.matchAll(tokens)){
      const key=normalize(piece[0])
      const first=root.children.get(key)
      if(!first && !pending.length)continue
      const next:PartialMatch[]=[]
      const end=piece.index+piece[0].length
      function match(node:Branch,start:number){
        if(node.children.size)next.push({node,start})
        for(const term of node.terms??[]){
          if(found.has(term.id))continue
          const {id,lemma,language,definition}=term
          found.set(id,{id,lemma,language,definition,pos:block.pos,quote:block.text.slice(start,end)})
        }
      }
      for(const {node,start} of pending){
        const child=node.children.get(key)
        if(child)match(child,start)
      }
      if(first)match(first,piece.index)
      pending=next
    }
  }
  return [...found.values()]
}
