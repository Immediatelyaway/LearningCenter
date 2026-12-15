import type { LayoutLine, PageTranscript } from './scanLayout'
import { readMarkdown } from './markdown'

const key=(s:string)=>s.replace(/[\s*∗]/g,'').toLowerCase()
const abstract=/^(abstract|摘要)$/i

// Match the OCR text against short lines in the original. Geometry supplies
// formatting only: never substitute the PDF's (sometimes broken) font encoding.
function matchLines(text:string,lines:Map<string,LayoutLine>){
  const normalized=key(text)
  const exact=lines.get(normalized)
  if(exact)return [exact]
  if(!normalized || normalized.length>1000)return []
  const result:LayoutLine[]=[]
  let rest=normalized
  while(rest && result.length<16){
    const next=Array.from(lines.entries()).find(([k,line])=>line.center && k.length>=5 && rest.startsWith(k))
    if(!next)return []
    result.push(next[1])
    rest=rest.slice(next[0].length)
  }
  return rest?[]:result
}

function applyLines(el:HTMLElement,matched:LayoutLine[]){
  if(!matched.length)return
  if(matched.every(line=>line.center))el.style.textAlign='center'
  else if(matched.some(line=>line.raised.length))el.style.textAlign='left'
  if(el.querySelector('code,img,[data-latex]'))return
  if(matched.length===1 && !matched[0].raised.length)return
  const walker=document.createTreeWalker(el,NodeFilter.SHOW_TEXT)
  const nodes:Text[]=[]
  while(walker.nextNode())nodes.push(walker.currentNode as Text)
  let consumed=0
  const breaks=new Set<number>()
  const supers=new Set<number>()
  for(const line of matched){
    if(consumed && el.tagName==='P')breaks.add(consumed)
    const source=key(line.text)
    for(const run of line.raised){
      const token=key(run.text)
      if(!token)continue
      const pos=key(line.text.slice(0,run.before)).length
      for(let n=0;n<token.length;n++)supers.add(consumed+pos+n)
    }
    consumed+=source.length
  }
  let offset=0
  for(const node of nodes){
    const frag=document.createDocumentFragment()
    const styled=node.parentElement?.closest('sup,sub')
    let sup:HTMLElement|undefined
    for(const ch of node.data){
      const k=key(ch)
      if(breaks.has(offset)){
        if(!k && /\s/.test(ch))continue
        const parent=styled||node
        if((frag.lastChild||parent.previousSibling)?.nodeName!=='BR'){
          if(styled && !frag.childNodes.length)styled.before(document.createElement('br'))
          else frag.append(document.createElement('br'))
        }
        breaks.delete(offset)
      }
      if(!styled && supers.has(offset) && !/\s/.test(ch)){
        if(!sup){sup=document.createElement('sup');frag.append(sup)}
        sup.append(ch)
      }else{
        sup=undefined
        frag.append(ch)
      }
      offset+=k.length
    }
    frag.normalize()
    node.replaceWith(frag)
  }
}

export function scanMarkup(page:PageTranscript,warnings:Set<string>,onSource:(value:string)=>void,paper:boolean){
  const template=document.createElement('template')
  const figures=page.figures||[]
  const lines=new Map((page.lines||[]).map(line=>[key(line.text),line]))
  const used=new Set<number>()
  const source=page.text.replace(/^\[\[CENTER\]\][ \t]*(#{1,6} +)/gim,'$1[[CENTER]]')
  const marker=/\[\[(?:CENTER|FIG\d+)\]\]/gi
  template.innerHTML=readMarkdown(source,warnings,value=>onSource(value.replace(marker,'')))
  const root=template.content
  const insert=(n:number,before?:Element)=>{
    const figure=figures[n]
    if(!figure || used.has(n))return
    const p=document.createElement('p'),img=document.createElement('img')
    img.src=figure.src
    img.alt=figure.label||'原稿第 '+page.page+' 页插图 '+(n+1)
    p.append(img)
    root.insertBefore(p,before||null)
    used.add(n)
  }
  for(const block of Array.from(root.children)){
    if(!/^(P|H[1-6])$/.test(block.tagName))continue
    let el=block as HTMLElement
    const ref=el.textContent?.trim().match(/^(?:\[\[CENTER\]\]\s*)?\[\[FIG(\d+)\]\]$/i)
    if(ref){
      if(!figures[Number(ref[1])-1]){el.textContent='[插图待核对]';continue}
      insert(Number(ref[1])-1,el)
      el.remove()
      continue
    }
    if(el.firstChild?.nodeType===Node.TEXT_NODE && /^\[\[CENTER\]\]/i.test(el.firstChild.textContent||'')){
      el.firstChild.textContent=el.firstChild.textContent!.replace(/^\[\[CENTER\]\]\s*/i,'')
      el.style.textAlign='center'
    }
    const text=el.textContent?.trim()||''
    const isAbstract=abstract.test(key(text))
    if(paper && (isAbstract || (el.tagName!=='P' && !(page.page===1 && el===root.querySelector('h1') && !/^\d/.test(text))))){
      const section=text.match(/^(\d{1,2}|[A-Z](?=[.\s]))((?:\.\d+)*)(?:[.、]?\s+|(?=[A-Z\u4e00-\u9fff]))/)
      const level=isAbstract?2:section?Math.min(6,2+section[2].split('.').length-1):0
      if(level && el.tagName!=='H'+level){
        const h=document.createElement('h'+level)
        h.style.textAlign=el.style.textAlign
        h.append(...el.childNodes)
        el.replaceWith(h)
        el=h
      }
      if(section && el.firstChild?.nodeType===Node.TEXT_NODE)
        el.firstChild.textContent=el.firstChild.textContent!.replace(/^(\d{1,2}(?:\.\d+)*)(?=[A-Z\u4e00-\u9fff])/,'$1 ')
    }
    applyLines(el,matchLines(text,lines))
  }
  // Some models omit placeholder blocks. Prefer the caption or the following
  // paragraph to appending the original to the end of the page.
  figures.forEach((figure,n)=>{
    if(used.has(n))return
    const anchor=key(figure.anchor).slice(0,18)
    const caption=figure.label.match(/^(?:fig(?:ure)?\.?|图)\s*\d+/i)?.[0]
    const before=Array.from(root.children).find(el=>{
      const text=key(el.textContent||'')
      return (anchor && text.startsWith(anchor)) || (caption && text.startsWith(key(caption)))
    })
    insert(n,before)
  })
  return template.innerHTML
}
