export const children=(el?:Element)=>Array.from(el?.children || [])
export const child=(el:Element|undefined,name:string)=>children(el).find(c=>c.localName===name)
export const attr=(el:Element|undefined,name:string)=>Array.from(el?.attributes || []).find(a=>a.localName===name)?.value
export const value=(el:Element|undefined,name:string)=>attr(child(el,name),'val')
export const isOn=(el?:Element)=>!!el && !/^(?:false|0|none|off)$/i.test(attr(el,'val') || '')

// Only one rendering of an Office compatibility branch belongs in the text.
export function alternate(el:Element) {
  const choices=children(el).filter(e=>e.localName==='Choice')
  return choices.find(e=>e.getElementsByTagNameNS('*','txbxContent').length)
    || child(el,'Fallback') || choices[0]
}
export function visibleBlocks(el:Element,depth=0):Element[] {
  if (depth>32) throw new Error('Word 内容控件嵌套过深，请简化后重试。')
  return children(el).flatMap(block=>{
    switch (block.localName) {
      case 'del': case 'moveFrom': case 'sdtPr': case 'sdtEndPr': return []
      case 'sdt': case 'sdtContent': case 'ins': case 'moveTo': case 'customXml':
        return visibleBlocks(block,depth+1)
      case 'AlternateContent': {
        const chosen=alternate(block)
        return chosen ? visibleBlocks(chosen,depth+1) : []
      }
      case 'tr': return child(child(block,'trPr'),'del') ? [] : [block]
      default: return [block]
    }
  })
}

type NumberLevel={format?:string; start?:number; restart?:number; pattern?:string}
const markers=new Map(Object.entries({lowerLetter:'a',upperLetter:'A',lowerRoman:'i',upperRoman:'I'}))
function properties(el?:Element) {
  const result:NumberLevel={}
  const format=value(el,'numFmt'),start=Number(value(el,'start')),restart=Number(value(el,'lvlRestart'))
  if (format) result.format=format
  if (Number.isSafeInteger(start)) result.start=start
  if (Number.isInteger(restart)) result.restart=restart
  result.pattern=value(el,'lvlText')
  return result
}
export function readNumbering(numbering:Element|undefined,warnings:Set<string>) {
  const ids=new Map<string,string>()
  const formats=new Map<string,NumberLevel>()
  const overrides=new Map<string,NumberLevel>()
  const counters=new Map<string,Array<number|undefined>>()
  for (const el of children(numbering)) {
    if (el.localName==='num') {
      const id=attr(el,'numId')!
      ids.set(id,value(el,'abstractNumId')!)
      for(const override of children(el).filter(item=>item.localName==='lvlOverride')){
        const level=properties(child(override,'lvl'))
        const restart=Number(value(override,'startOverride'))
        if (Number.isSafeInteger(restart)) level.start=restart
        overrides.set(id+':'+attr(override,'ilvl'),level)
      }
    }
    if (el.localName==='abstractNum') for (const level of children(el)) {
      if (level.localName==='lvl') formats.set(attr(el,'abstractNumId')+':'+attr(level,'ilvl'),properties(level))
    }
  }
  const level=(id:string,i:number)=>({...formats.get(ids.get(id)+':'+i),...overrides.get(id+':'+i)})
  // The same numId resumes after a paragraph, but a new parent item usually restarts its children.
  return (id:string,i:number)=>{
    const {format,start=1,pattern}=level(id,i)
    const counts=counters.get(id) || []
    const ordinal=counts[i]=(counts[i] ?? (start-1))+1
    for(let j=i+1;j<counts.length;j++) {
      const restart=level(id,j).restart ?? j
      if (restart && i<restart) counts[j]=undefined
    }
    counters.set(id,counts)
    if (format==='none') return undefined
    const type=format==='bullet'?'ul':'ol'
    const marker=markers.get(format || '')
    if (type==='ol' && ((!marker && format!=='decimal') || (pattern && pattern!=='%'+(i+1)+'.'))) {
      warnings.add('部分自定义编号的前缀、层级组合或标点可能简化，请核对列表序号。')
    }
    const attrs=(type==='ol' && ordinal!==1?' start="'+ordinal+'"':'') + (marker?' type="'+marker+'"':'')
    return {type,attrs}
  }
}

type Cell={tag:string; width:number; height:number; html:string}
function span(raw?:string) {
  const n=Number(raw)
  return Number.isInteger(n) && n>0 && n<=100 ? n : 1
}
export function readTable(table:Element,render:(cell:Element)=>string,warnings:Set<string>){
  const rows:Cell[][]=[]
  let above=new Map<number,Cell>()
  for(const row of visibleBlocks(table).filter(el=>el.localName==='tr')){
    const tag=isOn(child(child(row,'trPr'),'tblHeader'))?'th':'td'
    const cells:Cell[]=[]
    rows.push(cells)
    const active=new Map<number,Cell>()
    let col=0, horizontal:Cell|undefined
    const skip=value(child(row,'trPr'),'gridBefore')
    if (Number(skip)>0) {
      col=span(skip)
      cells.push({tag,width:col,height:1,html:''})
    }
    for(const item of visibleBlocks(row).filter(el=>el.localName==='tc')) {
      const props=child(item,'tcPr')
      const width=span(value(props,'gridSpan'))
      const vertical=child(props,'vMerge'), across=child(props,'hMerge')
      const html=render(item)
      const parent=above.get(col)
      const vContinue=vertical && attr(vertical,'val')!=='restart'
      if (vContinue && parent && parent.width===width) {
        parent.height++
        active.set(col,parent)
        if (html.replace(/<p><\/p>/g,'')) parent.html+=html
      } else if (across && attr(across,'val')!=='restart' && horizontal) {
        horizontal.width+=width
        if (html.replace(/<p><\/p>/g,'')) horizontal.html+=html
      } else {
        if (vContinue) warnings.add('表格中部分跨行合并区域不规则，已保留单元格文字，请核对列位置。')
        const cell={tag,width,height:1,html}
        cells.push(cell)
        if (vertical) active.set(col,cell)
        horizontal=across?cell:undefined
      }
      col+=width
    }
    above=active
  }
  return '<table><tbody>'+rows.map(row=>'<tr>'+row.map(({tag,width,height,html})=>{
    const attrs=(width>1?' colspan="'+width+'"':'')+(height>1?' rowspan="'+height+'"':'')
    return '<'+tag+attrs+'>'+(html||'<p></p>')+'</'+tag+'>'
  }).join('')+'</tr>').join('')+'</tbody></table>'
}
