import { unzipSync } from 'fflate'
import { escapeHtml, safeLink, styled, type RunStyle } from './format'
import { officeMath } from './omml'
import { alternate, attr, child, children, isOn, readNumbering, readTable, value, visibleBlocks } from './wordStructure'

type CharacterStyle=RunStyle & {hidden?:boolean}
const highlights = new Map(Object.entries({
  black:'000000',blue:'0000ff',cyan:'00ffff',green:'00ff00',magenta:'ff00ff',red:'ff0000',yellow:'ffff00',white:'ffffff',
  darkBlue:'000080',darkCyan:'008080',darkGreen:'008000',darkMagenta:'800080',darkRed:'800000',darkYellow:'808000',
  darkGray:'808080',lightGray:'c0c0c0',
}))

function runStyle(el?:Element):CharacterStyle {
  const style:CharacterStyle={}
  for (const prop of children(el)) {
    const val=attr(prop,'val')
    switch(prop.localName) {
      case 'bCs': style.bold??=isOn(prop); break
      case 'iCs': style.italic??=isOn(prop); break
      case 'b': style.bold=isOn(prop); break
      case 'vanish': style.hidden=isOn(prop); break
      case 'i': style.italic=isOn(prop); break
      case 'u': style.underline=isOn(prop); break
      case 'strike': case 'dstrike': style.strike=isOn(prop); break
      case 'vertAlign': style.script=val; break
      case 'highlight': style.highlight=val && highlights.has(val) ? '#'+highlights.get(val) : undefined; break
      case 'shd': {
        const fill=attr(prop,'fill')
        if (!style.highlight && fill && fill!=='auto') style.highlight='#'+fill
        break
      }
      case 'color': style.color=val ? '#'+val : undefined; break
    }
  }
  return style
}

interface ParagraphStyle {
  level?:number
  numId?:string
  indent?:number
  align?:string
  run:CharacterStyle
}
function paragraphStyle(p:Element|undefined,base:ParagraphStyle):ParagraphStyle {
  if (!p) return base
  const num=child(p,'numPr')
  const level=value(p,'outlineLvl')
  return {
    ...base, level:level===undefined ? base.level : Number(level)+1,
    align:value(p,'jc') || base.align,
    indent:Number(value(num,'ilvl') || base.indent || 0),
    numId:value(num,'numId') ?? base.numId,
  }
}

function readStyles(styles?:Element) {
  const sources=new Map<string,Element>()
  const stylesById=new Map<string,ParagraphStyle>()
  const defaults=child(styles,'docDefaults')
  const normal=paragraphStyle(child(child(defaults,'pPrDefault'),'pPr'),{run:runStyle(child(child(defaults,'rPrDefault'),'rPr'))})
  let defaultStyle='Normal'
  for (const el of children(styles)) {
    const id=attr(el,'styleId')
    if (id) sources.set(id,el)
    if (id && attr(el,'type')==='paragraph' && ['1','true','on'].includes(attr(el,'default') || '')) defaultStyle=id
  }
  function resolve(id?:string,depth=0,character=false):ParagraphStyle {
    if (!id || depth>20) return character ? {run:{}} : normal
    const cached=stylesById.get(id)
    if (cached) return cached
    const el=sources.get(id)
    const base=resolve(value(el,'basedOn'),depth+1,attr(el,'type')==='character')
    const style={...paragraphStyle(child(el,'pPr'),base),run:{...base.run,...runStyle(child(el,'rPr'))}}
    const name=value(el,'name') || id
    const heading=name.match(/^(?:heading|标题|標題|überschrift|titre|título)\s*([1-9])$/i)
    if (heading) style.level=Number(heading[1])
    else if (/^(?:title|标题|標題)$/i.test(name)) style.level=1
    stylesById.set(id,style)
    return style
  }
  return (id?:string)=>resolve(id || defaultStyle)
}

async function unpack(file:File) {
  const bytes=new Uint8Array(await file.arrayBuffer())
  let total=0, count=0
  const seen=new Set<string>()
  try {
    return unzipSync(bytes,{filter:entry=>{
      if (++count>5000) throw new Error()
      if (!/^word\/(?:(?:document|styles|numbering|footnotes|endnotes)\.xml|_rels\/(?:document|footnotes|endnotes)\.xml\.rels|media\/[^/\\]+\.(?:png|jpe?g|gif|webp))$/i.test(entry.name)) return false
      if (seen.has(entry.name) || entry.originalSize>24*1024*1024 || (total+=entry.originalSize)>48*1024*1024) throw new Error()
      seen.add(entry.name)
      return true
    }})
  } catch {
    throw new Error('无法展开 Word 文件，请检查文档是否已加密、损坏或包含过多内容。')
  }
}

export async function readWord(file:File,warnings:Set<string>,onSourceText?:(text:string)=>void) {
  const entries=await unpack(file)
  function xml(name:string) {
    const bytes=entries['word/'+name]
    if (!bytes) return
    const data=new TextDecoder(bytes[0]===0xff ? 'utf-16le' : bytes[0]===0xfe ? 'utf-16be' : 'utf-8').decode(bytes)
    if (/<!DOCTYPE|<!ENTITY|<\?xml-stylesheet/i.test(data)) throw new Error('文档包含不支持的外部声明，请另存为标准 Word 文档。')
    const doc=new DOMParser().parseFromString(data,'application/xml')
    if (doc.getElementsByTagNameNS('*','parsererror').length) throw new Error('Word 文档结构有误，请修复后重试。')
    return doc.documentElement
  }
  const body=child(xml('document.xml'),'body')
  if (!body) throw new Error('文件中没有 Word 正文，请确认使用了 .docx 格式。')
  const style=readStyles(xml('styles.xml'))
  if (body.getElementsByTagNameNS('*','commentReference').length) warnings.add('Word 旁注尚未提取，请在原件中核对批注。')
  if (body.getElementsByTagNameNS('*','headerReference').length || body.getElementsByTagNameNS('*','footerReference').length) {
    warnings.add('仅提取 Word 正文和注释，页眉与页脚未导入。')
  }
  const number=readNumbering(xml('numbering.xml'),warnings)
  function relationships(part:string) {
    const result=new Map<string,string>()
    for (const rel of children(xml('_rels/'+part+'.xml.rels'))) {
      const target=attr(rel,'Target'),id=attr(rel,'Id')
      if (target && id) result.set(id,target.replace(/^\/word\//,'').replace(/^\.\//,''))
    }
    return result
  }
  let rels=relationships('document')
  const noteBodies=new Map<string,Element>()
  for (const kind of ['footnote','endnote']) {
    for(const el of children(xml(kind+'s.xml'))) {
      if (el.localName===kind && (!attr(el,'type') || attr(el,'type')==='normal')) noteBodies.set(kind+':'+attr(el,'id'),el)
    }
  }
  type Note={label:string; part:string; body?:Element}
  const notes=new Map<string,Note>()
  let currentNote:Note|undefined
  function noteReference(el:Element) {
    const kind=el.localName==='footnoteReference'?'footnote':'endnote'
    const key=kind+':'+attr(el,'id')
    const result=notes.get(key)
    if (result) return result.label
    if (currentNote) return ''
    const note={label:String(notes.size+1),part:kind+'s',body:noteBodies.get(key)}
    notes.set(key,note)
    if (note.body) warnings.add('脚注和尾注已按出现顺序编号，注释正文放在文末。')
    else warnings.add('部分脚注或尾注的正文缺失，请对照原件核对。')
    return note.label
  }
  function runProperties(el:Element,base:CharacterStyle) {
    const props=child(el,'rPr'), id=value(props,'rStyle')
    return {...base,...(id ? style(id).run : {}),...runStyle(props)}
  }
  function shapeText(el:Element) {
    const boxes=Array.from(el.getElementsByTagNameNS('*','txbxContent'))
    return boxes.filter(box=>!box.parentElement?.closest('txbxContent'))
  }

  let imageBytes=0
  function image(el:Element) {
    const blip=el.getElementsByTagNameNS('*','blip')[0]
    const legacy=el.getElementsByTagNameNS('*','imagedata')[0]
    const name=rels.get(attr(blip,'embed') || attr(legacy,'id') || '') || ''
    const data=entries['word/'+name]
    const type=name.split('.').pop()?.toLowerCase().replace(/^jpg$/,'jpeg')
    const desc=attr(el.getElementsByTagNameNS('*','docPr')[0],'descr') || ''
    if (!data || !type || !/^media\/[^/\\]+\.(png|gif|jpe?g|webp)$/i.test(name) || imageBytes+data.length>6*1024*1024) {
      warnings.add('部分图片或嵌入对象无法读取，可能过大、仅有外部链接或格式不支持，已保留可用的图片说明。')
      return escapeHtml(desc)
    }
    imageBytes+=data.length
    let raw=''
    for (let i=0;i<data.length;i+=8192) raw+=String.fromCharCode(...data.subarray(i,i+8192))
    return '<img alt="'+escapeHtml(desc)+'" src="data:image/'+type+';base64,'+btoa(raw)+'">'
  }


  function paragraph(el:Element) {
    const props=child(el,'pPr')
    return paragraphStyle(props,style(value(props,'pStyle')))
  }
  const special=new Map([['tab','\t'],['ptab','\t'],['noBreakHyphen','‑'],['softHyphen','\u00ad']])
  function inline(el:Element,base:CharacterStyle,depth=0):string {
    if (depth>48) throw new Error('文档内容嵌套过深，请拆分后重试。')
    const join=(parent:Element,run=base)=>children(parent).map(c=>inline(c,run,depth+1)).join('')
    const reference=(label:string)=>base.script==='superscript'?label:'<sup>'+label+'</sup>'
    if (special.has(el.localName)) return special.get(el.localName)!
    switch (el.localName) {
      case 't': return escapeHtml(el.textContent || '')
      case 'br': case 'cr': return '<br>'
      case 'footnoteReference': case 'endnoteReference': return reference(noteReference(el))
      case 'footnoteRef': case 'endnoteRef': return currentNote?reference(currentNote.label):''
      case 'AlternateContent': {
        const chosen=alternate(el)
        return chosen?join(chosen):''
      }
      case 'drawing': case 'pict': case 'object': {
        const boxes=shapeText(el)
        if (!boxes.length) return image(el)
        warnings.add('浮动文本框已按锚点插入正文，位置和换行可能与原稿不同。')
        return boxes.map(box=>visibleBlocks(box).map(p=>{
          if (p.localName==='p') return join(p,paragraph(p).run)
          if (p.localName==='tbl') {
            warnings.add('文本框中的表格已按单元格顺序转为文字。')
            return Array.from(p.getElementsByTagNameNS('*','p')).map(cell=>join(cell,paragraph(cell).run)).join('<br>')
          }
          return ''
        }).join('<br>')).join('<br>')
      }
      case 'sym': {
        const code=parseInt(attr(el,'char')||'',16)
        warnings.add('Word 字体符号可能依赖原设备的字体，请核对特殊符号。')
        return code>0 && code<=0x10ffff?escapeHtml(String.fromCodePoint(code)):''
      }
      case 'oMath': case 'oMathPara': return officeMath(el,el.localName==='oMathPara',warnings)
      case 'r': {
        const run=runProperties(el,base)
        return run.hidden?'':styled(join(el,run),run)
      }
      case 'hyperlink': {
        const link=safeLink(rels.get(attr(el,'id')||'') || '')
        const content=join(el)
        return link ? '<a href="'+link+'">'+content+'</a>' : content
      }
      case 'ruby': {
        warnings.add('注音文字已保留原文，未保留上方注音。')
        const main=child(el,'rubyBase')
        return main ? join(main) : ''
      }
      case 'sdt': case 'sdtContent': case 'ins': case 'smartTag': case 'moveTo': case 'fldSimple':
      case 'customXml': case 'dir': case 'bdo': return join(el)
      default: return ''
    }
  }

  const alignments=new Map([['center','center'],['right','right'],['end','right'],['both','justify'],['left','left']])
  function blocks(el:Element,depth=0):string {
    if (depth>24) throw new Error('表格嵌套层级过深，请简化后重试。')
    const parts:string[]=[]
    const lists:Array<{type:string;id:string;level:number}>=[]
    function endLists(keep=0) {
      while (lists.length>keep) parts.push('</li></'+lists.pop()!.type+'>')
    }
    for (const block of visibleBlocks(el)) {
      if (block.localName==='p') {
        const fmt=paragraph(block)
        const h=fmt.level && fmt.level>0 && fmt.level<=9 ? Math.min(6,fmt.level) : 0
        if (h && h!==fmt.level) warnings.add('七至九级标题已保留标题文字并按六级显示。')
        const tag=h ? 'h'+h : 'p'
        const align=alignments.get(fmt.align || '')
        const content=children(block).map(c=>inline(c,fmt.run)).join('')
        const level=Math.max(0,Math.min(8,fmt.indent || 0))
        const item=fmt.numId && fmt.numId!=='0' ? number(fmt.numId,level) : undefined
        if (h && item) warnings.add('自动编号标题保留了标题层级，未保留编号。')
        if (fmt.numId && item && !h) {
          const {type,attrs}=item
          while(lists.length && lists.at(-1)!.level>level) endLists(lists.length-1)
          const list=lists.at(-1)
          if (list?.level===level && (list.type!==type || list.id!==fmt.numId)) endLists(lists.length-1)
          if (lists.at(-1)?.level===level) parts.push('</li><li>')
          else {
            lists.push({type,id:fmt.numId,level})
            parts.push('<'+type+attrs+'><li>')
          }
        } else endLists()
        parts.push('<'+tag+(align?' style="text-align:'+align+'"':'')+'>'+content+'</'+tag+'>')
      } else if (block.localName==='tbl') {
        endLists()
        parts.push(readTable(block,cell=>blocks(cell,depth+1),warnings))
      } else if (block.localName==='oMathPara' || block.localName==='oMath') {
        endLists()
        parts.push('<p>'+officeMath(block,true,warnings)+'</p>')
      } else if (block.localName==='altChunk') {
        warnings.add('正文中有嵌入的外部文稿未展开，请在 Word 中合并为普通正文后重新导入。')
      }
    }
    endLists()
    return parts.join('')
  }

  // Independently traverse the visible XML, not the generated markup. Unknown wrappers with
  // w:t descendants must remain in this reference so missing text is caught by the audit.
  function source(el:Element,base:CharacterStyle={},depth=0):string{
    if(depth>96) throw new Error('Word 正文嵌套过深，请简化后重试。')
    const name=el.localName
    if (special.has(name)) return special.get(name)!
    switch(name){
      case 'del': case 'moveFrom': case 'rt': case 'sdtPr': case 'sdtEndPr':
      case 'oMath': case 'oMathPara': case 'instrText': case 'delText': return ''
      case 't': return el.textContent || ''
      case 'sym': {
        const code=parseInt(attr(el,'char')||'',16)
        return code>0 && code<=0x10ffff ? String.fromCodePoint(code) : ''
      }
      case 'br': case 'cr': return '\n'
      case 'footnoteReference': case 'endnoteReference': return noteReference(el)
      case 'footnoteRef': case 'endnoteRef': return currentNote?.label || ''
      case 'AlternateContent': {
        const chosen=alternate(el)
        return chosen?source(chosen,base,depth+1):''
      }
      case 'drawing': case 'pict': case 'object':
        return shapeText(el).map(box=>source(box,base,depth+1)).join('\n')
      case 'p': base=paragraph(el).run; break
      case 'tr': if (child(child(el,'trPr'),'del')) return ''; break
      case 'r': {
        base=runProperties(el,base)
        if (base.hidden) return ''
        break
      }
      default: if (name.endsWith('Pr')) return ''
    }
    return children(el).map(c=>source(c,base,depth+1)).join('')+(name==='p'?'\n':'')
  }

  let html=blocks(body)
  const text=onSourceText ? [source(body)] : []
  const noteRels=new Map<string,Map<string,string>>()
  if (notes.size) html+='<hr>'
  for (const note of notes.values()) {
    if (!note.body) continue
    currentNote=note
    if (!noteRels.has(note.part)) noteRels.set(note.part,relationships(note.part))
    rels=noteRels.get(note.part)!
    html+=blocks(note.body)
    if (onSourceText) text.push(source(note.body))
  }
  onSourceText?.(text.join('\n'))
  return html
}
