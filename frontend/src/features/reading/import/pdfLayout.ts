import { paragraphSeparator } from './format'
/** PDF user space uses a lower-left origin. Lines retain the original text and the
 * corresponding escaped markup together so layout recovery can't desync a mark. */
export type PdfLine={
  html:string;text:string;size:number;x:number;y:number;right:number;heading?:number;bold:boolean
  raised?:{before:number;text:string}[]; paragraph?:number; table?:boolean; endY?:number; visual?:boolean
}
export type PdfRule={start:number;end:number;at:number}
export type PdfRules={horizontal:PdfRule[];vertical:PdfRule[]}
export type PdfBox=[left:number,bottom:number,right:number,top:number]
export type PdfCrop={box:PdfBox,before?:PdfLine,label:string,replace?:PdfLine[],kind?:'equation'}

const close=(a:number,b:number)=>Math.abs(a-b)<1.6
const order=(a:PdfLine,b:PdfLine)=>b.y-a.y || a.x-b.x
function stops(values:number[]) {
  const unique:number[]=[]
  for (const val of values.sort((a,b)=>a-b)) {
    if (!unique.length || !close(unique[unique.length-1],val)) unique.push(val)
  }
  return unique
}

// Only a closed grid with shared horizontal and vertical edges is treated as a
// table. Two lines of aligned prose, leader dots, rules and underlining are not grids.
function tables(lines:PdfLine[],rules:PdfRules,warnings:Set<string>) {
  const {vertical,horizontal}=rules
  if (vertical.length<3 || horizontal.length<3) return lines
  const groups:{start:number;end:number;edges:number[]}[]=[]
  for (const line of vertical) {
    const group=groups.find(g=>close(g.start,line.start) && close(g.end,line.end))
    if (group) group.edges.push(line.at)
    else groups.push({...line,edges:[line.at]})
  }
  let result=lines
  for (const {start,end,edges} of groups) {
    const xs=stops(edges)
    if (xs.length<3 || xs.length>51) continue
    const left=xs[0],right=xs[xs.length-1]
    const ys=stops(horizontal.filter(l=>close(l.start,left) && close(l.end,right) && l.at>=start-1.6 && l.at<=end+1.6).map(l=>l.at)).reverse()
    if (ys.length<3 || !close(ys[0],end) || !close(ys[ys.length-1],start) || ys.length*xs.length>4000) continue
    const inside=result.filter(l=>l.y>start && l.y<end && l.x>=left-1 && l.x<right)
    if (inside.length<3 || inside.some(l=>l.table)) continue
    const grid=Array.from({length:ys.length-1},()=>Array.from({length:xs.length-1},()=>[] as PdfLine[]))
    let valid=true
    for (const line of inside) {
      const col=xs.findIndex(v=>v>line.x+1)-1
      const row=ys.findIndex(v=>v<line.y)-1
      if (!grid[row]?.[col] || line.right>xs[col+1]+1) {valid=false;break}
      grid[row][col].push(line)
    }
    if (!valid || grid.some(row=>row.every(c=>!c.length))) continue
    const inOrder:PdfLine[]=[]
    const rows=grid.map((row,i)=>{
      const tag=i===0 && row.every(cell=>cell.length && cell.every(l=>l.bold))?'th':'td'
      const cells=row.map(cell=>{
        cell.sort(order)
        inOrder.push(...cell)
        return '<'+tag+'><p>'+cell.map(line=>line.html).join('<br>')+'</p></'+tag+'>'
      })
      return '<tr>'+cells.join('')+'</tr>'
    })
    const table:PdfLine={...inside[0],table:true,x:left,y:end,endY:start,right,
      text:inOrder.map(l=>l.text).join('\n'),html:'<table><tbody>'+rows.join('')+'</tbody></table>'}
    const contents=new Set(inside)
    result=result.flatMap(l=>l===inside[0] ? [table] : contents.has(l) ? [] : [l])
    warnings.add('已按 PDF 网格还原表格，请核对单元格和表头。')
  }
  return result
}

function columns(lines:PdfLine[],start:number,end:number,warnings:Set<string>) {
  if (lines.length<6) return lines
  const width=end-start
  const middle=(start+end)/2
  const left=(line:PdfLine)=>line.x<middle-line.size*.15
  const spanning=(line:PdfLine)=>line.x<middle-width*.1 && line.right>middle+width*.1
  const sorted=lines.slice().sort(order)
  const classified=new Map<PdfLine,PdfLine[]>()
  let group:PdfLine[]=[]
  function flush() {
    const a=group.filter(left),b=group.filter(l=>!left(l))
    // Confirm columns with long prose at the usual margins, then keep
    // headings, figures, and short lines in their respective column.
    const prose=(part:PdfLine[])=>part.filter(l=>!l.table && l.right-l.x>6*l.size && /\p{L}/u.test(l.text))
    const la=prose(a).filter(l=>l.right<=middle+l.size*.6)
    const rb=prose(b).filter(l=>l.x<start+width*.64)
    if (la.length>=3 && rb.length>=3 &&
      Math.min(la[0].y,rb[0].y)-Math.max(la.at(-1)!.y,rb.at(-1)!.y)>la[0].size*1.5 &&
      Math.min(...rb.map(l=>l.x))-Math.max(...la.map(l=>l.right))>=la[0].size*.55) {
      const ordered=[...a,...b]
      for (const l of ordered) classified.set(l,ordered)
    }
    group=[]
  }
  for (const line of sorted) {
    if (spanning(line)) {flush();continue}
    group.push(line)
  }
  flush()
  if (!classified.size) return lines
  warnings.add('检测到 PDF 双栏，已按先左后右整理，请核对阅读顺序。')
  // Preserve the operator order outside confirmed column groups, e.g. inline
  // fractions whose numerator and denominator lie on different baselines.
  const emitted=new Set<PdfLine[]>()
  return lines.flatMap(line=>{
    const part=classified.get(line)
    if (!part) return [line]
    if (emitted.has(part)) return []
    emitted.add(part)
    return part
  })
}

// Paper-review templates print consecutive numbers in narrow gutters alongside
// prose baselines. Demand alignment, a stable gutter and a real sequence before
// removing them. A single year, table value, numbered list or page footer stays.
export function removePdfLineNumbers(lines:PdfLine[],start:number,end:number,warnings:Set<string>) {
  const bins=new Map<number,PdfLine[]>()
  for(const line of lines){
    if(line.table || line.text.trim().length<16 || !/\p{L}/u.test(line.text))continue
    const bin=Math.floor(line.y/4)
    const group=bins.get(bin) || []
    group.push(line)
    bins.set(bin,group)
  }
  const tracks:{anchor:number;side:number;narrow:boolean;marks:PdfLine[]}[]=[]
  const width=end-start
  for(const marker of lines){
    if(marker.table || marker.heading || !/^\d{1,4}$/.test(marker.text.trim()))continue
    const bin=Math.floor(marker.y/4)
    for(const prose of [-1,0,1].flatMap(n=>bins.get(bin+n)||[])){
      const size=prose.size
      if(Math.abs(prose.y-marker.y)>Math.min(3,size*.27) || marker.size>size*1.04 ||
          marker.right-marker.x>size*2.3)continue
      const side=marker.right<=prose.x?-1:marker.x>=prose.right?1:0
      if(!side)continue
      const narrow=marker.size<=size*.91
      if(!narrow && !(marker.x<start+width*.05 || marker.right>end-width*.05))continue
      const gap=side===-1?prose.x-marker.right:marker.x-prose.right
      if(gap<size*.7 || gap>size*(side===-1?4:6))continue
      const anchor=side===-1?marker.right:marker.x
      let track=tracks.find(t=>t.side===side && Math.abs(t.anchor-anchor)<2)
      if(!track)tracks.push(track={anchor,side,narrow,marks:[]})
      track.narrow &&= narrow
      if(!track.marks.includes(marker))track.marks.push(marker)
    }
  }
  const omit=new Set<PdfLine>()
  for(const track of tracks){
    let run:PdfLine[]=[]
    const flush=()=>{
      if(run.length>=(track.narrow?5:8))for(const marker of run)omit.add(marker)
      run=[]
    }
    for(const marker of track.marks.sort(order)){
      const last=run.at(-1)
      if(last && (Number(marker.text)!==Number(last.text)+1 || last.y-marker.y>Math.max(last.size,marker.size)*5))flush()
      run.push(marker)
    }
    flush()
    // Once the printed sequence is proven, recover entries beside centered
    // headings, short lines, and figure labels, where no long prose anchor
    // exists. Only match the same small font on the confirmed outer margin.
    const proven=track.marks.filter(l=>omit.has(l)).sort(order)
    const outer=track.side===-1?track.anchor<start+width*.095:track.anchor>end-width*.095
    const agrees=(marker:PdfLine,known:PdfLine)=>{
      const delta=Number(marker.text)-Number(known.text),dy=known.y-marker.y
      return delta!==0 && Math.abs(delta)<=10 && delta*dy>0 &&
        Math.abs(dy)>=Math.abs(delta)*Math.max(1,marker.size*.75) &&
        Math.abs(dy)<=Math.abs(delta)*Math.max(25,marker.size*7)+150
    }
    if(!outer || !track.narrow || proven.length<5)continue
    for(const marker of lines){
      if(marker.table || marker.heading || !/^\d{1,4}$/.test(marker.text.trim()) ||
        Math.abs((track.side===-1?marker.right:marker.x)-track.anchor)>=2 ||
        Math.abs(marker.size-proven[0].size)>Math.max(.35,proven[0].size*.12))continue
      if(proven.some(known=>agrees(marker,known)))omit.add(marker)
    }
  }
  if(omit.size)warnings.add('已从正文移除连续的页边行号，孤立数字和表格中的数值保留。')
  return lines.filter(line=>!omit.has(line))
}

/** Three or more matching horizontal rules can bound a borderless table.
 * Recover editable cells when the entire table matches one consistent column
 * layout. In other cases pdfCrops will retain the full visual table. */
function horizontalTables(lines:PdfLine[],rules:PdfRules,pageWidth:number,warnings:Set<string>) {
  let result=lines
  for(const caption of lines.filter(l=>/^(?:table\s+[\dIVX]+|表\s*\d+)(?:[ .:：-]|$)/i.test(l.text.trim()))){
    const crop=captionedTable(result,rules,caption,pageWidth)
    if(!crop)continue
    const [x,bottom,right,top]=crop.box
    const inside=result.filter(l=>l!==caption && l.x>=x-1 && l.right<=right+2 && l.y>=bottom && l.y<top).sort(order)
    if(inside.length<6 || inside.length>1500 || inside.some(l=>l.table))continue
    const rows:PdfLine[][]=[]
    for(const line of inside){
      const row=rows.at(-1)
      if(row && Math.abs(row[0].y-line.y)<line.size*.35)row.push(line)
      else rows.push([line])
    }
    const cols=rows[0].length
    if(cols<2 || cols>30 || rows.length<3 || rows.some(row=>row.length!==cols))continue
    for(const row of rows)row.sort((a,b)=>a.x-b.x)
    const edges=rows[0].slice(1).map((cell,i)=>(cell.x+rows[0][i].right)/2)
    if(rows.some(row=>edges.some((edge,i)=>row[i].right>edge+2 || row[i+1].x<edge-2)))continue
    const html=rows.map((row,i)=>{
      const tag=i===0?'th':'td'
      return '<tr>'+row.map(l=>'<'+tag+'><p>'+l.html+'</p></'+tag+'>').join('')+'</tr>'
    }).join('')
    const contents=new Set(inside),first=result.find(l=>contents.has(l))!
    const table:PdfLine={...first,table:true,heading:undefined,x,y:top,endY:bottom,right,
      text:rows.flat().map(l=>l.text).join('\n'),html:'<table><tbody>'+html+'</tbody></table>'}
    result=result.flatMap(line=>line===first?[table]:contents.has(line)?[]:[line])
    warnings.add('已按 PDF 横线与对齐关系还原表格，请核对单元格和表头。')
  }
  return result
}

export function orderPdfLines(lines:PdfLine[],rules:PdfRules,start:number,end:number,warnings:Set<string>) {
  if (lines.length>5000 || rules.horizontal.length+rules.vertical.length>2000) {
    warnings.add('部分 PDF 页面元素过多，已保留原始读取顺序，请核对分栏和表格。')
    return lines
  }
  const cleaned=removePdfLineNumbers(tables(lines,rules,warnings),start,end,warnings)
  return columns(horizontalTables(cleaned,rules,end-start,warnings),start,end,warnings)
}

const captionPattern=/^(?:(fig(?:ure)?\.?|table)\s*([\dIVX]+[a-z]?)(?:[ .:：-]|$)|([图表])\s*(\d+)(?:[ .:：-]|$))/i
const overlap=(a:PdfBox,b:PdfBox)=>b[0]<a[2] && b[2]>a[0] && b[1]<a[3] && b[3]>a[1]
const area=(box:PdfBox)=>Math.max(0,box[2]-box[0])*Math.max(0,box[3]-box[1])
const widthOf=(box:PdfBox)=>box[2]-box[0]
const heightOf=(box:PdfBox)=>box[3]-box[1]
const centerOf=(box:PdfBox)=>(box[0]+box[2])/2
const union=(a:PdfBox,b:PdfBox):PdfBox=>[Math.min(a[0],b[0]),Math.min(a[1],b[1]),Math.max(a[2],b[2]),Math.max(a[3],b[3])]
const distance=(a:PdfBox,b:PdfBox)=>Math.max(a[0]-b[2],b[0]-a[2],a[1]-b[3],b[1]-a[3],0)
const lineBox=(line:PdfLine):PdfBox=>[line.x,line.endY??line.y,line.right,line.y+line.size]

function captionedTable(lines:PdfLine[],rules:PdfRules,caption:PdfLine,width:number):PdfCrop|undefined {
  const first=rules.horizontal.filter(rule=>
    rule.end-rule.start>=width*.22 && Math.abs(rule.start-caption.x)<width*.12 &&
    rule.at<caption.y && caption.y-rule.at<caption.size*2
  ).sort((a,b)=>b.at-a.at)[0]
  if(!first)return
  const shared=rules.horizontal.filter(rule=>close(rule.start,first.start) && close(rule.end,first.end) &&
    rule.at<=first.at+.5 && first.at-rule.at<width*.55).sort((a,b)=>b.at-a.at)
  const end=shared.at(-1)
  if(!end || shared.length<3 || first.at-end.at<5*caption.size)return
  const box:PdfBox=[first.start-1,end.at-1,first.end+1,first.at+1]
  const inside=lines.filter(line=>line!==caption && line.x>=box[0]-1 && line.right<=box[2]+2 && line.y>=box[1] && line.y<box[3])
  if(inside.length<6 || inside.some(line=>line.table))return
  return {box,before:inside[0],label:caption.text.trim().slice(0,140)}
}

export function pdfEquationCrops(lines:PdfLine[],page:PdfBox):PdfCrop[] {
  const width=widthOf(page),mid=centerOf(page)
  const labels=lines.filter(line=>!line.table && !line.heading && /^\(\d{1,3}\)$/.test(line.text.trim()) &&
    (Math.abs(line.right-mid)<line.size*1.6 || line.right>page[2]-width*.12))
  if(labels.length<2 || labels.length>120 || lines.length>5000)return []
  const crops:PdfCrop[]=[]
  const claimed=new Set<PdfLine>()
  for(const label of labels){
    const right=label.right>mid+width*.12
    const boxLeft=right?mid:page[0]+width*.055
    const boxRight=right?Math.min(page[2],label.right+label.size*.8):mid
    const nearby=lines.filter(line=>!line.table && line.x>=boxLeft && line.right<=boxRight+2 &&
      Math.abs(line.y-label.y)<label.size*5.7).sort(order)
    const noOperators=(text:string)=>text.replace(/\b(?:median|mean|max|min|sin|cos|exp|log|mod|IQR|argmax|otherwise)\b/gi,'')
    const words=(line:PdfLine)=>(noOperators(line.text).match(/\p{Script=Latin}{2,}/gu)||[]).length
    const mathSyntax=/[=±×÷∑∏∫∂∈∉∩∪⋅⊂≥≤∥α-ωℝ𝑎-𝓏]/u
    const prose=(line:PdfLine)=>{
      if((noOperators(line.text).match(/\p{Script=Latin}{4,}/gu)||[]).length>=3)return true
      const attachedToMargin=line.x<boxLeft+width*.052
      const startsWithWords=/^\p{Script=Latin}{2,}[,:]?\s+\p{Script=Latin}{3,}\b/u.test(line.text)
      if(attachedToMargin && /^\p{Script=Latin}{3,},\s/u.test(line.text))return true
      if(mathSyntax.test(line.text) && !startsWithWords)return false
      return words(line)>=3 || attachedToMargin &&
        (words(line)>=2 || /^\p{Script=Latin}{3,}[:.,;]?$/u.test(noOperators(line.text).trim()))
    }
    const breaks=(line:PdfLine)=>line!==label && (line.heading || labels.includes(line) || prose(line))
    const above=nearby.filter(line=>line.y>label.y && breaks(line)).at(-1)
    const below=nearby.find(line=>line.y<label.y && breaks(line))
    const formula=nearby.filter(line=>line===label || (!above||line.y<above.y) && (!below||line.y>below.y))
    if(formula.length<2 || formula.some(line=>claimed.has(line)) ||
      !mathSyntax.test(formula.map(line=>line.text).join('')))continue
    // Avoid swallowing centered titles or regular prose between equations.
    if(formula.some(line=>line!==label && prose(line)))continue
    const content=lines.filter(line=>formula.includes(line))
    const [x,y,end,top]=content.map(lineBox).reduce(union)
    if(widthOf([x,y,end,top])<label.size*3 || top-y>label.size*9)continue
    for(const line of content)claimed.add(line)
    const bottom=Math.min(y-label.size*.25,Math.max(y-label.size*.65,below?below.y+below.size*.82:-Infinity))
    const upper=Math.min(top+1,above?above.y-label.size*.26:Infinity)
    crops.push({box:[x-2,bottom,end+2,upper],before:content[0],
      label:'原稿公式 '+label.text.trim(),replace:content,kind:'equation'})
  }
  return crops
}

export function pdfCrops(lines:PdfLine[],pictures:PdfBox[],paths:PdfBox[],page:PdfBox,rules:PdfRules={horizontal:[],vertical:[]}) {
  const width=widthOf(page),height=heightOf(page)
  const mid=centerOf(page)
  const captions=lines.filter(line=>!line.table && captionPattern.test(line.text.trim()))
  const cropped:PdfCrop[]=pdfEquationCrops(lines,page)
  const graphics=pictures.filter(box=>widthOf(box)>=8 && heightOf(box)>=8 && area(box)<area(page)*.82)
  for(const caption of captions){
    const isTable=/^(table|表)/i.test(caption.text.trim())
    const block=lines.find(line=>line.table && distance(lineBox(line),lineBox(caption))<caption.size*2)
    if(isTable && block)continue
    // Extend to the column boundary for centered or multiline captions, but
    // never sweep up drawings in the adjacent column.
    const column=caption.right<mid ? [page[0],mid] : caption.x>mid ? [mid,page[2]] : [page[0],page[2]]
    // Unequal columns can straddle the page midpoint. A neighbouring
    // caption identifies the gutter more reliably than the page centre.
    for(const other of captions){
      if(Math.abs(other.y-caption.y)>3*caption.size)continue
      if(other.right<caption.x)column[0]=Math.max(column[0],(other.right+caption.x)/2)
      if(other.x>caption.right)column[1]=Math.min(column[1],(caption.right+other.x)/2)
    }
    const y=caption.y
    const above = !isTable
    if(isTable){
      const table=captionedTable(lines,rules,caption,width)
      if(table){cropped.push(table);continue}
    }
    const columnWidth=column[1]-column[0]
    const previousCaption=captions.filter(line=>line.y>y && line.x<column[1] && line.right>column[0])
      .sort((a,b)=>a.y-b.y)[0]
    const aboveCaption=(box:PdfBox)=>box[1]>y+caption.size*.75 && box[3]<Math.min(previousCaption?.y||Infinity,y+height*.37) &&
      box[0]>=column[0]-2 && box[2]<=column[1]+2
    const uninterrupted=(box:PdfBox)=>!lines.some(line=>line!==caption &&
      line.y>y+caption.size && line.y<box[1] && line.x>=column[0] && line.right<=column[1]+2 &&
      line.right-line.x>columnWidth*.64 && line.text.trim().length>40)
    if(above){
      // A grid of raster panels may have one source label row between each
      // image row. Keep the captioned figure and all of those labels as a unit.
      const panels=graphics.filter(box=>aboveCaption(box) && uninterrupted(box))
      if(panels.length>=2){
        const box=panels.reduce(union)
        if(widthOf(box)>columnWidth*.25 && box[1]-y<Math.min(caption.size*9,height*.14)){
          const labels=lines.filter(line=>line!==caption && line.x>=box[0]-caption.size*1.6 &&
            line.right<=box[2]+caption.size*1.6 && line.y>y+caption.size*.8 &&
            line.y<box[3]+caption.size*3 && line.text.trim().length<60 &&
            line.right-line.x<columnWidth*.56 && !line.table)
          for(const label of labels){
            box[0]=Math.min(box[0],label.x);box[1]=Math.min(box[1],label.y-caption.size*.2)
            box[2]=Math.max(box[2],label.right);box[3]=Math.max(box[3],label.y+label.size)
          }
          cropped.push({box,before:caption,label:caption.text.trim().slice(0,140)})
          continue
        }
      }
    }
    // Pick the closest group of drawing operations before a figure caption or
    // after a table caption. Ignore small character strokes, whole-page fills
    // and rules distant from the caption.
    const candidates=[...graphics,...paths].filter(box=>{
      const gap=above?box[1]-y:y-box[3]
      return gap>=caption.size*.35 && gap<height*.32 &&
        centerOf(box)>=column[0] && centerOf(box)<=column[1] &&
        widthOf(box)>caption.size*1.5 && area(box)<area(page)*.65
    }).sort((a,b)=>above?a[1]-b[1]:b[3]-a[3])
    if(!candidates.length)continue
    const first=candidates[0]
    if((above?first[1]-y:y-first[3])>caption.size*6)continue
    // A normal prose line between the drawing and caption usually marks the
    // end of a different figure. Include chart labels and table cell text
    // when the region is bounded by visible rules or filled shapes.
    let box=first
    for(const part of candidates.slice(1)){
      if(distance(box,part)>caption.size*2.5)continue
      const merged=union(box,part)
      if(heightOf(merged)<height*.45 && widthOf(merged)<=column[1]-column[0]+caption.size*2)box=merged
    }
    if(widthOf(box)<caption.size*4 || heightOf(box)<caption.size*1.7)continue
    const bounds=above?[column[0],y+caption.size, column[1],box[1]]:[column[0],box[3],column[1],y]
    if(lines.some(line=>line!==caption && line.text.length>=25 && overlap(lineBox(line),bounds as PdfBox)))continue
    cropped.push({box,before:above?caption:lines.find(line=>line.y<=box[3] && overlap([line.x,page[1],line.right,page[3]],box)),
      label:caption.text.trim().slice(0,140)})
  }
  for(const graphic of graphics){
    if(cropped.some(c=>overlap(c.box,graphic) && area(union(c.box,graphic))<area(c.box)*1.15))continue
    const existing=cropped.find(c=>overlap(c.box,graphic) && !c.label)
    if(existing){existing.box=union(existing.box,graphic);continue}
    const before=lines.find(line=>line.y<graphic[1] && line.right>graphic[0] && line.x<graphic[2])
    cropped.push({box:graphic,before,label:''})
  }
  const ordinal=new Map(lines.map((line,index)=>[line,index]))
  return cropped.sort((a,b)=> (a.before?ordinal.get(a.before)!:lines.length) -
    (b.before?ordinal.get(b.before)!:lines.length) || b.box[3]-a.box[3] || a.box[0]-b.box[0])
}

export function pdfParagraphs(pages:PdfLine[][],onPage?:(html:string,count:number)=>void,protectedBreaks?:number[]) {
  // Count characters rather than runs, so fragmented headings do not dominate body size.
  const counts=new Map<number,number>()
  for (const lines of pages) for(const line of lines) {
    if(line.table || line.visual) continue
    const size=Math.round(line.size*2)/2
    counts.set(size,(counts.get(size)||0)+line.text.length)
  }
  const bodySize=Array.from(counts).sort((a,b)=>b[1]-a[1])[0]?.[0] || 12
  const sizes=Array.from(counts.keys()).filter(size=>size>bodySize*1.11).sort((a,b)=>b-a)
  const output:string[]=[]
  for (const lines of pages) {
    const start=output.length
    let prev:PdfLine|undefined,previousHeading=0
    for (const [i,line] of lines.entries()) {
      if (line.table || line.visual) {output.push(line.html);prev=undefined;previousHeading=0;continue}
      const rank=sizes.indexOf(Math.round(line.size*2)/2)
      const candidate=rank>=0 && line.text.trim().length<130 && /\p{L}/u.test(line.text) &&
        (line.bold || line.size>=bodySize*1.23)
      const subsection=line.bold && line.text.length<=110 && /^(\d+(?:\.\d+)+)\.?\s+\p{L}/u.exec(line.text)
      const heading=line.heading || (subsection ? Math.min(subsection[1].split('.').length+1,6) :
        candidate ? Math.min(rank+1,6) : 0)
      if (heading) {
        const aligned=prev && (Math.abs(prev.x-line.x)<line.size*.8 || Math.abs(prev.x+prev.right-line.x-line.right)<line.size*1.4)
        const continued=prev && (!prev.paragraph || !line.paragraph || prev.paragraph===line.paragraph) && previousHeading===heading && aligned && prev.text.trim().length>=20 &&
          prev.y>line.y && prev.y-line.y<=line.size*1.65 && Math.abs(prev.size-line.size)<1 &&
          prev.bold===line.bold && !/[.!?。！？]$/.test(prev.text.trim()) &&
          !/^(?:[IVX]+\.|\d+(?:\.\d+)*\.)\s/.test(line.text)
        if(continued && prev){
          const join=/[\p{Script=Han}\-\s]$/u.test(prev.text)?'':' '
          output[output.length-1]=output[output.length-1].slice(0,-5)+join+line.html+'</h'+heading+'>'
        }else output.push('<h'+heading+'>'+line.html+'</h'+heading+'>')
        prev=line
        previousHeading=heading
        continue
      }
      const size=line.size
      const gap=prev ? prev.y-line.y : Infinity
      const tagged=prev?.paragraph!=null && line.paragraph!=null
      const sameParagraph=tagged && prev!.paragraph===line.paragraph
      const bullet=/^[•●▪◦○]$/u.test(prev?.text.trim()||'') && Math.abs(gap)<size*.55 &&
        prev!.right<=line.x+1 && line.x-prev!.right<size*2.5
      const listStart=/^(?:[•●▪◦○]|\d+[.)、](?!\d)|[a-z][.)]\s)/iu.test(line.text)
      const aligned=prev && Math.abs(prev.x-line.x)<size*.65
      const firstLineIndent=prev && prev.x>line.x && prev.x-line.x<=size*2.5 && prev.right-prev.x>=size*12
      const boundary=prev && (tagged && !sameParagraph || listStart || !bullet &&
        (gap<=0 || gap>size*2.1 || !aligned && !firstLineIndent && !sameParagraph))
      // A sentence may finish exactly at the right margin inside a paragraph.
      // Require a nearby body line reaching the same edge before using that evidence.
      const endsSentence=prev && /[。！？.!?:：][”’"）)]*$/u.test(prev.text.trimEnd())
      const rightEdge=prev?.right ?? 0
      const fullLine=endsSentence && prev && prev.text.trim().length>=16 && rightEdge-prev.x>size*12 &&
        lines.slice(Math.max(0,i-4),i+4).some(other=>other!==prev && !other.table && !other.visual &&
          !other.heading && Math.abs(other.size-size)<1 && Math.abs(other.x-line.x)<size &&
          Math.abs(other.right-rightEdge)<size*2 && Math.abs(other.y-line.y)<size*8)
      if (prev && !previousHeading && !boundary && (bullet || sameParagraph ||
          gap<=size*1.75 && Math.abs(prev.size-size)<Math.max(1,size*.15) && (!endsSentence || fullLine))) {
        const separator=bullet?' ':paragraphSeparator(prev.text,line.text)
        output[output.length-1]=output[output.length-1].slice(0,-4)+separator+line.html+'</p>'
      } else {
        if(boundary)protectedBreaks?.push(output.length)
        output.push('<p>'+line.html+'</p>')
      }
      prev=line
      previousHeading=0
    }
    onPage?.(output.slice(start).join(''),output.length-start)
  }
  return output.join('')
}
