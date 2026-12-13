import { h, type FunctionalComponent, type VNode, type VNodeChild } from 'vue'
import type { Node as PMNode } from '@tiptap/pm/model'
import { typeset } from './editing'

const containers:Record<string,string>={
  orderedList:'ol',bulletList:'ul',listItem:'li',blockquote:'blockquote',
  table:'table',tableRow:'tr',tableCell:'td',tableHeader:'th',
}

// The model returns plain text. Only the source document supplies structure and formulas.
function inline(source:PMNode,text:string):VNodeChild[] {
  const content:VNodeChild[]=[]
  let start=0
  source.forEach(child=>{
    if(child.type.name!=='formula')return
    const latex=String(child.attrs.latex)
    const token='$'+latex+'$'
    const at=text.indexOf(token,start)
    if(at<0)return
    const display=!!child.attrs.display
    if(at>start)content.push(text.slice(start,at))
    content.push(h('span',{class:'reading-formula','data-display':display,
      key:at+':'+display+':'+latex,onVnodeMounted:vnode=>typeset(vnode.el as HTMLElement,latex,display)}))
    start=at+token.length
  })
  if(start<text.length)content.push(text.slice(start))
  return content
}

const TranslatedBlock:FunctionalComponent<{node:PMNode;text:string}>=({node,text})=>{
  function paragraph(source:PMNode,value:string){
    const heading=source.type.name==='heading'
    const tag=heading && /^[1-6]$/.test(source.attrs.level)?'h'+source.attrs.level:source.type.name==='codeBlock'?'pre':'p'
    return h(tag,{dir:'auto',role:heading?'presentation':undefined,
      style:{textAlign:source.attrs.textAlign || undefined}},inline(source,value))
  }
  if(node.isTextblock)return paragraph(node,text)
  const lines=text.split(/\r?\n/)
  let next=0
  function render(source:PMNode):VNode {
    if(source.isTextblock){
      if(!source.childCount){
        if(!lines[next]?.trim() && next<lines.length)next++
        return h('p')
      }
      const count=1+source.content.content.filter(child=>child.type.name==='hardBreak').length
      const start=next
      next+=count
      return paragraph(source,lines.slice(start,next).join('\n'))
    }
    const tag=containers[source.type.name] || 'div'
    const attrs=tag==='td'||tag==='th'?{rowspan:source.attrs.rowspan,colspan:source.attrs.colspan}
      :tag==='ol'?{start:source.attrs.start,type:source.attrs.type}:null
    const children=source.content.content.map(render)
    return h(tag,attrs,tag==='table'?[h('tbody',children)]:children)
  }
  const result=render(node)
  // A provider may have joined lines. Avoid assigning values to the wrong cells.
  return next===lines.length?result:h('p',{dir:'auto'},text)
}
export default TranslatedBlock
