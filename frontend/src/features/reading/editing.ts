import { DOMParser as DocumentParser } from '@tiptap/pm/model'
import { getSchema, Node, InputRule, type Editor, type Extensions, type JSONContent, type NodeViewRenderer } from '@tiptap/core'
import StarterKit from '@tiptap/starter-kit'
import { TextStyle, Color, FontSize } from '@tiptap/extension-text-style'
import { TableKit } from '@tiptap/extension-table'
import TextAlign from '@tiptap/extension-text-align'
import Highlight from '@tiptap/extension-highlight'
import Subscript from '@tiptap/extension-subscript'
import Superscript from '@tiptap/extension-superscript'
import Image from '@tiptap/extension-image'
import Placeholder from '@tiptap/extension-placeholder'
import DOMPurify from 'dompurify'
import katex from 'katex'
import 'katex/dist/katex.min.css'
import { isEmbeddedImage } from './model'

export function typeset(dom:HTMLElement, source:string, display=false) {
  const latex=source.slice(0,4096)
  try {
    katex.render(latex,dom,{displayMode:display,trust:false,maxExpand:500,maxSize:12,throwOnError:true,strict:'ignore'})
    return true
  } catch {
    dom.textContent=latex
    return false
  }
}

const Formula=Node.create({
  name:'formula',inline:true,group:'inline',atom:true,selectable:true,
  addAttributes:()=>({
    latex:{default:'',parseHTML:e=>e.getAttribute('data-latex')},
    display:{default:false,parseHTML:e=>e.dataset.display==='true'},
  }),
  parseHTML:()=>[{tag:'span[data-latex]'}],
  renderHTML({node}){
    const span=document.createElement('span')
    span.className='reading-formula'
    span.dataset.latex=String(node.attrs.latex)
    span.dataset.display=String(!!node.attrs.display)
    span.setAttribute('aria-label',span.dataset.latex)
    span.title='编辑公式'
    if (!typeset(span,span.dataset.latex,node.attrs.display)) span.classList.add('incomplete')
    return span
  },
  renderText:({node})=>'$'+node.attrs.latex+'$',
  addInputRules(){
    return [new InputRule({
      find:/\$(?!\s)([^$\n]{1,1024})\$$/,
      handler:({state,range,match})=>{
        if (state.doc.resolve(range.from).parent.type.spec.code) return
        state.tr.replaceWith(range.from,range.to,this.type.create({latex:match[1]}))
      },
    })]
  },
})
// Store a single intrinsic-width override. Both the reader and editor shrink it to fit
// narrow pages, without writing this temporary fit back to the document.
function imageWidth(value:unknown) {
  const width=Number(value)
  return Number.isSafeInteger(width) && width>0 && width<=16384 ? width : null
}
export function resizeImage(editor:Editor,pos:number,width:number|null) {
  const {state,view}=editor
  const current=state.doc.nodeAt(pos)
  if(current?.type.name!=='image' || (width!==null && !imageWidth(width)) || current.attrs.width===width)return
  const tr=state.tr.setNodeAttribute(pos,'width',width)
  if(current.attrs.height!=null)tr.setNodeAttribute(pos,'height',null)
  view.dispatch(tr)
}
const imageView:NodeViewRenderer=({node,editor,getPos})=>{
  const dom=document.createElement('span')
  dom.className='editor-picture'
  dom.contentEditable='false'
  const img=document.createElement('img')
  img.draggable=false
  img.loading='lazy'
  img.decoding='async'
  if(isEmbeddedImage(node.attrs.src))img.src=node.attrs.src
  dom.append(img)
  function sync(){
    img.alt=String(node.attrs.alt||'')
    const width=imageWidth(node.attrs.width)
    if(width)img.width=width
    else img.removeAttribute('width')
  }
  sync()
  // Pointer capture also covers touch and pen input. A drag creates only one undo step.
  let stop:(()=>void)|undefined
  for(const side of ['left','right']){
    const handle=document.createElement('span')
    handle.dataset.resizeHandle=side
    handle.title='拖动调整图片宽度'
    handle.setAttribute('aria-hidden','true')
    handle.onpointerdown=event=>{
      if(event.button!==0 || !event.isPrimary || stop)return
      const pos=getPos()
      if(pos==null || !dom.parentElement)return
      event.preventDefault()
      event.stopPropagation()
      editor.commands.setNodeSelection(pos)
      handle.setPointerCapture(event.pointerId)
      const start=img.getBoundingClientRect().width
      const max=dom.parentElement.clientWidth
      const centered=!dom.closest('[style*="text-align: left"],[style*="text-align: right"]')
      const scale=(side==='left'?-1:1)*(centered ? 2 : 1)
      let width=0
      handle.onpointermove=move=>{
        if(move.pointerId!==event.pointerId)return
        width=Math.round(Math.min(max,Math.max(24,start+(move.clientX-event.clientX)*scale)))
        img.width=width
      }
      stop=()=>{
        handle.onpointermove=handle.onpointerup=handle.onlostpointercapture=handle.onpointercancel=null
        if(handle.hasPointerCapture(event.pointerId))handle.releasePointerCapture(event.pointerId)
        stop=undefined
        sync()
      }
      handle.onlostpointercapture=handle.onpointercancel=stop
      handle.onpointerup=up=>{
        if(up.pointerId!==event.pointerId)return
        stop?.()
        const target=getPos()
        if(target!=null && width>0 && width!==Math.round(start))resizeImage(editor,target,width)
      }
    }
    dom.append(handle)
  }
  return {
    dom,
    stopEvent:event=>event.target instanceof HTMLElement && !!event.target.dataset.resizeHandle,
    ignoreMutation:()=>true,
    update(next){
      if(next.type!==node.type || next.attrs.src!==node.attrs.src)return false
      node=next
      sync()
      return true
    },
    destroy(){stop?.()},
  }
}
// Keep reading independent of third-party image hosts, even for pasted HTML.
const EmbeddedImage=Image.extend({
  addInputRules:()=>[],
  addNodeView:()=>imageView,
  addAttributes(){
    return {...this.parent?.(),width:{default:null,parseHTML:el=>imageWidth(el.getAttribute('width'))}}
  },
  parseHTML:()=>[{tag:'img[src]',getAttrs:(e)=>isEmbeddedImage(e.getAttribute('src'))?{}:false}],
  renderHTML({node}){
    if (!isEmbeddedImage(node.attrs.src)) return ['span',{},'图片不可用']
    return ['img',{src:node.attrs.src,alt:String(node.attrs.alt || ''),width:imageWidth(node.attrs.width),loading:'lazy',decoding:'async'}]
  },
}).configure({inline:true,allowBase64:true})
export function extensions():Extensions {
  return [StarterKit.configure({trailingNode:false,link:{openOnClick:false,defaultProtocol:'https',autolink:false,
    isAllowedUri:url=>/^(https?:\/\/|mailto:)/i.test(url)}}),
    TextStyle,Color,FontSize,TextAlign.configure({types:['heading','paragraph','tableCell','tableHeader']}),Highlight.configure({multicolor:true}),
    Superscript,Subscript,TableKit.configure({table:{resizable:false}}),EmbeddedImage,Formula,
    Placeholder.configure({placeholder:'输入正文，或输入 / 插入内容块…'})]
}
export const readingSchema=getSchema(extensions())
export function cleanHTML(source:string){
  const dom=DOMPurify.sanitize(source,{
    ALLOWED_TAGS:['p','div','span','h1','h2','h3','h4','h5','h6','em','i','strong','b','a','u','s','del','strike','mark','br','hr','blockquote','ul','ol','li','pre','code','sup','sub','table','thead','tbody','tr','td','th','img'],
    ALLOWED_ATTR:['src','alt','width','title','href','style','data-latex','data-display','data-color','class','type','start','colspan','rowspan'],
    ALLOW_DATA_ATTR:false,RETURN_DOM_FRAGMENT:true,
  })
  if(!dom)throw new Error('文档内容无效。')
  for(const el of dom.querySelectorAll('[class]')) if(el.localName!=='code' || !/^language-[\w.+#-]{1,48}$/.test(el.className)) el.removeAttribute('class')
  for(const image of dom.querySelectorAll('img')) if(!isEmbeddedImage(image.getAttribute('src'))) image.replaceWith(image.alt || '')
  for(const a of dom.querySelectorAll('a')) if(!/^(https?:\/\/|mailto:)/i.test(a.getAttribute('href')||'')) a.removeAttribute('href')
  for(const el of dom.querySelectorAll<HTMLElement>('[style]')){
    const {color,fontWeight,fontStyle,fontSize,textDecoration,textAlign,backgroundColor,verticalAlign}=el.style
    el.removeAttribute('style')
    Object.assign(el.style,{color,fontWeight,fontStyle,textDecoration,textAlign,backgroundColor,verticalAlign})
    if(/^(?:1[0-9]|[2-6][0-9]|7[0-2])px$/.test(fontSize))el.style.fontSize=fontSize
  }
  const container=document.createElement('div')
  container.append(dom)
  return container.innerHTML
}
export function convertHTML(source:string,preserveWhitespace=false):JSONContent{
  const container=document.createElement('div')
  container.innerHTML=cleanHTML(source)
  const parsed=DocumentParser.fromSchema(readingSchema).parse(container,{preserveWhitespace})
  parsed.check()
  if (!parsed.textContent.trim() && !parsed.content.toString().match(/\b(image|formula)\b/)) throw new Error('没有提取到可编辑内容。若是扫描件，请先做文字识别。')
  return parsed.toJSON()
}

