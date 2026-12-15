import { getDocument, GlobalWorkerOptions, OPS, Util, type PDFPageProxy } from 'pdfjs-dist/legacy/build/pdf.mjs'
import workerUrl from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?worker&url'
import type { PDFOperatorList, TextItem } from 'pdfjs-dist/types/src/display/api'
import { orderPdfLines, pdfCrops, pdfParagraphs, removePdfLineNumbers, type PdfBox, type PdfLine as Line, type PdfRules } from './pdfLayout'
import { escapeHtml, safeLink, styled, type RunStyle } from './format'
import { normalizePdfText, pdfStructure, restoreTaggedTables, type TaggedCell } from './pdfStructure'

GlobalWorkerOptions.workerSrc=workerUrl
// Keep CJK character maps on the same host. The PDF cannot supply a fetch URL.
const maps=import.meta.glob<string>('/node_modules/pdfjs-dist/cmaps/*.bcmap',{query:'?url&no-inline',import:'default',eager:true})
class LocalMaps {
  async fetch({name}:{name:string}) {
    const url=maps['/node_modules/pdfjs-dist/cmaps/'+name+'.bcmap']
    if (!url) throw new Error('未知的 PDF 字符映射')
    const response=await fetch(url)
    if (!response.ok) throw new Error('无法载入 PDF 字符映射')
    return {cMapData:new Uint8Array(await response.arrayBuffer()),isCompressed:true}
  }
}

type Decoration={left:number;right:number;bottom:number;top:number;style:RunStyle;href?:string;annotation?:boolean}
const maxPages=800
const maxCharacters=2_000_000

// Some producers emit markup annotations, others paint a narrow line or a colored rectangle.
function decorations(ops:PDFOperatorList|null,annotations:Awaited<ReturnType<PDFPageProxy['getAnnotations']>>,rules:PdfRules) {
  const marks:Decoration[]=[]
  const pictures:PdfBox[]=[],paths:PdfBox[]=[]
  let imageArea=0
  for (const a of annotations) {
    const style:RunStyle={}
    const href=a.subtype==='Link' && typeof a.url==='string' ? safeLink(a.url) : undefined
    if (a.subtype==='Underline') style.underline=true
    else if (a.subtype==='StrikeOut') style.strike=true
    else if (a.subtype==='Highlight') {
      const color=a.color
      style.highlight=color?.length===3 ? Util.makeHexColor(color[0],color[1],color[2]) : '#fff09a'
    } else if (!href) continue
    const q=a.quadPoints
    if (q?.length>=8 && typeof q[0]==='number') {
      for (let i=0;i+7<q.length && marks.length<2000;i+=8) {
        marks.push({left:Math.min(q[i],q[i+4]),right:Math.max(q[i+2],q[i+6]),bottom:Math.min(q[i+5],q[i+7]),
          top:Math.max(q[i+1],q[i+3]),annotation:true,style,href})
      }
    } else if (a.rect?.length===4) {
      const [left,bottom,right,top]=a.rect
      marks.push({left,right,bottom,top,annotation:true,style,href})
    }
    if (marks.length>=2000) break
  }
  if (!ops) return {marks,imageArea,pictures,paths}
  let ctx={matrix:[1,0,0,1,0,0],fill:'#000000'}
  const stack:typeof ctx[]=[]
  const image=(matrix=ctx.matrix)=>{
    const box=transformedBox([0,0,1,1],matrix)
    const area=(box[2]-box[0])*(box[3]-box[1])
    imageArea=Math.max(imageArea,area)
    if (pictures.length<600 && area>=64) pictures.push(box)
  }
  for (let i=0;i<ops.fnArray.length;i++) {
    const args=ops.argsArray[i]
    switch(ops.fnArray[i]) {
      case OPS.save: stack.push({...ctx}); break
      case OPS.restore: ctx=stack.pop() || ctx; break
      case OPS.transform: ctx.matrix=Util.transform(ctx.matrix,args); break
      case OPS.paintFormXObjectBegin:
      case OPS.beginGroup: {
        stack.push({...ctx})
        const matrix=ops.fnArray[i]===OPS.beginGroup?args[0]?.matrix:args[0]
        if(matrix)ctx.matrix=Util.transform(ctx.matrix,matrix)
        break
      }
      case OPS.paintFormXObjectEnd:
      case OPS.endGroup: ctx=stack.pop() || ctx; break
      case OPS.setFillRGBColor: ctx.fill=args[0]; break
      case OPS.paintImageXObject:
      case OPS.paintInlineImageXObject:
      case OPS.paintImageMaskXObject: image();break
      case OPS.paintImageXObjectRepeat:
        for(let j=0;j+1<args[3].length && pictures.length<600;j+=2)
          image(Util.transform(ctx.matrix,[args[1],0,0,args[2],args[3][j],args[3][j+1]]))
        break
      case OPS.paintInlineImageXObjectGroup:
      case OPS.paintImageMaskXObjectGroup:
        for(const entry of (ops.fnArray[i]===OPS.paintInlineImageXObjectGroup?args[1]:args[0]).slice(0,600-pictures.length))
          if(entry.transform)image(Util.transform(ctx.matrix,entry.transform))
        break
      case OPS.constructPath: {
        const [mode,,box]=args
        if (!box) break
        if (paths.length<1800 && mode!==OPS.endPath) {
          const extent=transformedBox(box,ctx.matrix)
          if(extent[2]-extent[0]>=10 || extent[3]-extent[1]>=10)paths.push(extent)
        }
        const [a,b,c,d,e,f]=ctx.matrix
        if (b || c) break
        const x1=box[0]*a+e,y1=box[1]*d+f,x2=box[2]*a+e,y2=box[3]*d+f
        const w=Math.abs(x2-x1),h=Math.abs(y2-y1)
        if ((mode===OPS.stroke || mode===OPS.fill || mode===OPS.eoFill) && rules.vertical.length+rules.horizontal.length<=2000) {
          if (w<2 && h>=15) rules.vertical.push({at:(x1+x2)/2,start:Math.min(y1,y2),end:Math.max(y1,y2)})
          if (h<2 && w>=24) rules.horizontal.push({at:(y1+y2)/2,start:Math.min(x1,x2),end:Math.max(x1,x2)})
        }
        if (w<2 || h>60 || marks.length>=2000) break
        const style:RunStyle={}
        if (h<2 && (mode===OPS.stroke || mode===OPS.fill || mode===OPS.eoFill)) style.underline=true
        else if (h>=3 && (mode===OPS.fill || mode===OPS.eoFill) && /^#[a-f\d]{6}$/i.test(ctx.fill)
          && !/^#(..)\1\1$/i.test(ctx.fill)) style.highlight=ctx.fill
        else break
        marks.push({left:Math.min(x1,x2),right:Math.max(x1,x2),top:Math.max(y1,y2),bottom:Math.min(y1,y2),style})
      }
    }
  }
  return {marks,imageArea,pictures,paths}
}

function transformedBox(box:ArrayLike<number>,matrix:number[]):PdfBox{
  const result:PdfBox=[Infinity,Infinity,-Infinity,-Infinity]
  Util.axialAlignedBoundingBox(box,matrix,result)
  return result
}

type Glyph={char:string;width:number;color?:string}
// PDF.js may group text operators into a single TextItem. Recover the original
// advances and inks only if the two streams agree exactly on every visible glyph.
function glyphRuns(ops:PDFOperatorList|null,items:TextItem[]) {
  if (!ops) return
  const glyphs:Glyph[]=[]
  let fill='#000000',cursor=0
  const stack:string[]=[]
  for (let i=0;i<ops.fnArray.length;i++) {
    const args=ops.argsArray[i]
    switch (ops.fnArray[i]) {
      case OPS.save: stack.push(fill);break
      case OPS.restore: fill=stack.pop() || '#000000';break
      case OPS.setFillRGBColor: fill=args[0];break
      case OPS.showText:
        for (const glyph of args[0]) {
          if (typeof glyph==='number' || !glyph?.unicode) continue
          if (glyphs.length>=100000 || glyph.unicode.length>2) return
          glyphs.push({char:glyph.unicode,width:glyph.width,color:fill})
        }
    }
  }
  const runs=new Map<TextItem,Glyph[]>()
  for (const item of items) {
    const data:Glyph[]=[]
    for (const c of item.str) {
      if (/\s/.test(c)) {
        const space=glyphs[cursor]
        if (space && /\s/.test(space.char)) {data.push(space);cursor++}
        else data.push({char:c,width:0,color:data.at(-1)?.color})
        continue
      }
      while (glyphs[cursor] && /\s/.test(glyphs[cursor].char)) cursor++
      if (glyphs[cursor]?.char!==c) return
      data.push(glyphs[cursor++])
    }
    if (data.length) runs.set(item,data)
  }
  if (glyphs.slice(cursor).every(g=>/\s/.test(g.char))) return runs
}

function formatRun(item:TextItem,style:RunStyle,marks:Decoration[],measure:CanvasRenderingContext2D|null,family:string,glyphs?:Glyph[]) {
  const x=Number(item.transform[4]),y=Number(item.transform[5])
  const h=item.height || Math.abs(item.transform[3])
  const ink=glyphs?.[0]?.color
  const mixed=glyphs?.some(g=>g.color!==ink)
  const plain=()=>styled(escapeHtml(normalizePdfText(item.str)),{...style,color:ink})
  if ((!marks.length && !mixed) || !item.width || !h || item.str.length>8000) return plain()
  const intersecting=marks.filter(m=>{
    if (m.left>=x+item.width || m.right<=x) return false
    if (!m.annotation && m.style.underline) return (m.top<=y+0.04*h && m.top>=y-0.28*h) || (m.bottom>=y+.21*h && m.top<=y+.58*h)
    return m.bottom<=y+0.35*h && m.top>=y+0.35*h && m.top-m.bottom<2*h
  })
  if (!intersecting.length && !mixed) return plain()
  // A TextItem can contain several words. Measure advances and fit them to its actual PDF width.
  const characters=Array.from(item.str)
  if (measure) measure.font=(style.italic?'italic ':'')+(style.bold?'bold ':'')+'20px '+family
  const widths=characters.map((c,i)=>glyphs?.[i]?.width || (measure?.measureText(c).width || 10)*50)
  const factor=item.width/widths.reduce((a,b)=>a+b,0)
  let left=x,output='',run='',last='',previous:RunStyle=style,url=''
  function flush(){
    const fragment=styled(escapeHtml(run),previous)
    output+=url?'<a href="'+url+'">'+fragment+'</a>':fragment
    run=''
  }
  for (let index=0;index<characters.length;index++) {
    const width=widths[index]*factor,center=left+width/2
    const matched=intersecting.filter(m=>center>=m.left && center<=m.right)
    const props:RunStyle=Object.assign({color:glyphs?.[index]?.color},style,...matched.map(m=>!m.annotation && m.style.underline && m.bottom>y+.2*h ? {strike:true} : m.style))
    const href=matched.find(m=>m.href)?.href || ''
    const key=JSON.stringify(props)+href
    if (run && key!==last) flush()
    previous=props; url=href; last=key
    run+=normalizePdfText(characters[index])
    left+=width
  }
  flush()
  return output
}

export async function extractPage(page:PDFPageProxy,measure:CanvasRenderingContext2D|null,warnings:Set<string>) {
  const [content,ops,annotations,tree]=await Promise.all([
    page.getTextContent({includeMarkedContent:true}),
    page.getOperatorList().catch(()=>null),
    page.getAnnotations().catch(()=>[]),
    page.getStructTree().catch(()=>null),
  ])
  if (!ops) warnings.add('部分 PDF 页面无法提取字体信息，已保留文字。')
  if (ops) {
    // Font loading is asynchronous even after getOperatorList returns in a browser.
    const names = new Set<string>()
    ops.fnArray.forEach((op,i)=>{ if (op===OPS.setFont) names.add(ops.argsArray[i][0]) })
    const loading = [...names].filter(name=>!page.commonObjs.has(name)).map(name=>new Promise<void>(resolve=>{
      page.commonObjs.get(name,()=>resolve())
    }))
    if (loading.length) await Promise.race([Promise.all(loading),new Promise(resolve=>setTimeout(resolve,350))])
  }
  const {headings,cells,tables,paragraphs}=pdfStructure(tree)
  const rules:PdfRules={horizontal:[],vertical:[]}
  const runs=glyphRuns(ops,content.items.filter((item):item is TextItem=>'str' in item))
  const {marks,imageArea,pictures,paths}=decorations(ops,annotations,rules)
  if (marks.length>=2000) warnings.add('部分页面的样式标记过多，已保留文字，请复核高亮和下划线。')
  const levels:Array<{heading?:number;cell?:TaggedCell;paragraph?:number}>=[]
  const lines:Line[]=[]
  let line:Line|undefined, lastRight=0,space=false,activeCell:TaggedCell|undefined
  let horizontalChars=0,otherChars=0
  for(const item of content.items) {
    if (!('str' in item)) {
      if (item.type==='endMarkedContent') levels.pop()
      else levels.push({paragraph:paragraphs.get(item.id) ?? levels.at(-1)?.paragraph,heading:headings.get(item.id) || levels.at(-1)?.heading,cell:cells.get(item.id) || levels.at(-1)?.cell})
      continue
    }
    const text=normalizePdfText(item.str)
    if (!text.trim()) {
      if (item.hasEOL) {line=undefined; space=false}
      else if (text) space=true
      continue
    }
    const [,,,,x,y]=item.transform
    if (item.dir==='ltr' && Math.abs(item.transform[1])<=.01) horizontalChars+=item.str.length
    else otherChars+=item.str.length
    const size=item.height || Math.abs(item.transform[3]) || 12
    const font=page.commonObjs.has(item.fontName) ? page.commonObjs.get(item.fontName) : undefined
    const bold=!!(font?.bold || font?.black || /bold|heavy|black/i.test(font?.name || ''))
    const italic=!!(font?.italic || /italic|oblique/i.test(font?.name || ''))
    const cellBoundary=x>lastRight+1 && rules.vertical.some(edge=>edge.at>=lastRight && edge.at<=x && edge.start<y && y<edge.end)
    const numericMargin=line && /^\s*\d{1,4}\s*$/.test(line.text) && /\p{L}/u.test(item.str) && x-lastRight>size*.7
    const cell=levels.at(-1)?.cell,heading=levels.at(-1)?.heading
    const paragraph=levels.at(-1)?.paragraph
    if (!line || line.paragraph!==paragraph || cell!==activeCell || Math.abs(y-line.y)>Math.max(line.size,size)*.55 || x-lastRight>size*1.65 || numericMargin ||
      cellBoundary || item.dir==='ltr' && x<line.x-size*.3) {
      line={x,y,size,text:'',html:'',heading,paragraph,bold,right:x+item.width}
      lines.push(line)
      cell?.lines.push(line)
      activeCell=cell
    } else if ((space || x-lastRight>size*.22) && !/^\s/.test(text)) {
      line.html+=' '
      line.text+=' '
    }
    const script=size<.82*line.size && Math.abs(y-line.y)>1 ? (y>line.y ? 'superscript':'subscript') : undefined
    if(script==='superscript') (line.raised??=[]).push({before:line.text.length,text})
    // An affiliation often begins with a superscript before the first
    // full-size glyph has established the baseline.
    if(line.size<size*.82 && line.y-y>1 && /^[0-9*,†‡∗]{1,8}$/.test(line.text.trim())){
      line.raised=[{before:0,text:line.text.trim()}]
      line.y=y
    }
    const family=content.styles[item.fontName]?.fontFamily || 'serif'
    line.html+=formatRun(item,{bold,italic,script},marks,measure,family,runs?.get(item))
    line.text+=text
    line.bold &&= bold
    line.size=Math.max(line.size,size)
    lastRight=x+item.width
    line.right=Math.max(line.right,lastRight)
    space=false
    if (item.hasEOL) line=undefined
  }
  const [left,bottom,right,top]=page.view
  const ordered=restoreTaggedTables(lines,tables,warnings)
  const possibleScan=imageArea>(right-left)*(top-bottom)*.4 && lines.reduce((n,l)=>n+l.text.length,0)<100
  if (otherChars>horizontalChars*.12) {
    warnings.add('部分 PDF 页面含旋转或从右向左的文字，已保留原始读取顺序，请核对排版。')
    return {lines:removePdfLineNumbers(ordered,left,right,warnings),possibleScan,pictures,paths,rules}
  }
  if(otherChars)warnings.add('有少量旋转或从右向左的 PDF 文字，请对照原页核对这些文字。')
  return {lines:orderPdfLines(ordered,rules,left,right,warnings),possibleScan,pictures,paths,rules}
}

export type AssetBudget={remaining:number;count:number;equations:number;omitted:boolean}
export function cropImage(full:HTMLCanvasElement,crop:HTMLCanvasElement,x:number,y:number,width:number,height:number,budget:AssetBudget){
  if(budget.count>=300 || budget.remaining<1024)return ''
  const scale=Math.min(1,1600/Math.max(width,height))
  crop.width=Math.ceil(width*scale)
  crop.height=Math.ceil(height*scale)
  const context=crop.getContext('2d')!
  context.drawImage(full,x,y,width,height,0,0,crop.width,crop.height)
  const limit=Math.min(budget.remaining,620*1024)
  let src=crop.toDataURL('image/png')
  if(src.length>limit)src=[.91,.8,.68,.55].map(quality=>crop.toDataURL('image/jpeg',quality)).find(url=>url.length<=limit) || ''
  if(!/^data:image\/(?:png|jpeg);base64,/.test(src))return ''
  budget.remaining-=src.length
  budget.count++
  return src
}

async function embedCrops(page:PDFPageProxy,lines:Line[],pictures:PdfBox[],paths:PdfBox[],rules:PdfRules,budget:AssetBudget){
  const crops=pdfCrops(lines,pictures,paths,page.view as PdfBox,rules)
  if(!crops.length)return lines
  if(budget.remaining<=0 || budget.count>=300){budget.omitted=true;return lines}
  const base=page.getViewport({scale:1})
  const viewport=page.getViewport({scale:Math.min(2.5,2800/Math.max(base.width,base.height))})
  const full=document.createElement('canvas'),crop=document.createElement('canvas')
  full.width=Math.ceil(viewport.width)
  full.height=Math.ceil(viewport.height)
  const inserted=new Map<Line|undefined,Line[]>()
  const replaced=new Set<Line>()
  try {
    await page.render({canvas:full,viewport,background:'#fff',annotationMode:0}).promise
    for(const {box,before,label,replace,kind} of crops){
      if(budget.remaining<=0 || budget.count>=300){budget.omitted=true;break}
      const [x1,y1,x2,y2]=viewport.convertToViewportRectangle(box)
      const x=Math.max(0,Math.floor(Math.min(x1,x2))-3), y=Math.max(0,Math.floor(Math.min(y1,y2))-3)
      const width=Math.min(full.width,Math.ceil(Math.max(x1,x2))+3)-x
      const height=Math.min(full.height,Math.ceil(Math.max(y1,y2))+3)-y
      if(width<4 || height<3){budget.omitted=true;continue}
      const src=cropImage(full,crop,x,y,width,height,budget)
      if(!src){budget.omitted=true;continue}
      if(kind==='equation')budget.equations++
      for(const line of replace||[])replaced.add(line)
      const alt=label||'原稿第 '+page.pageNumber+' 页插图'
      const visual:Line={visual:true,text:'',bold:false,size:0,x:box[0],y:box[3],right:box[2],
        html:'<p><img src="'+src+'" alt="'+escapeHtml(alt)+'"></p>'}
      const siblings=inserted.get(before)||[]
      siblings.push(visual)
      inserted.set(before,siblings)
    }
  }catch{
    budget.omitted=true
  }finally{
    full.width=full.height=crop.width=crop.height=0
  }
  return [...lines.flatMap(line=>[...(inserted.get(line)||[]),...(replaced.has(line)?[]:[line])]),...(inserted.get(undefined)||[])]
}

export function openReadingPdf(bytes:Uint8Array,render=false) {
  return getDocument({data:bytes,isEvalSupported:false,disableFontFace:true,
    useSystemFonts:true,useWorkerFetch:false,CMapReaderFactory:LocalMaps,maxImageSize:render?25_000_000:12_000_000,
    canvasMaxAreaInBytes:24_000_000,stopAtErrors:render,fontExtraProperties:true})
}

export type PdfRepair = { html:string[]; text:string[]; gaps:number[]; warnings:string[] }
export async function readPdf(file:File,warnings:Set<string>,onSource?:(text:string)=>void,layout?:PdfRepair,blocks?:number[],protectedBreaks?:number[]) {
  const job=openReadingPdf(new Uint8Array(await file.arrayBuffer()))
  try {
    const pdf=await job.promise
    if (pdf.numPages>maxPages) throw new Error('PDF 超过 '+maxPages+' 页，请拆分后导入。')
    const pages:Line[][]=[]
    const measure=document.createElement('canvas').getContext('2d')
    const skipped:number[]=[],uncertain:number[]=[],images:number[]=[]
    let characters=0
    const budget:AssetBudget={remaining:7*1024*1024,count:0,equations:0,omitted:false}
    for (let i=1;i<=pdf.numPages;i++) {
      const page=await pdf.getPage(i)
      try {
        const {lines,possibleScan,pictures,paths,rules}=await extractPage(page,measure,warnings)
        if (!lines.length) skipped.push(i)
        else if (possibleScan) images.push(i)
        for (const line of lines) characters+=line.text.length
        if (characters>maxCharacters) throw new Error('PDF 正文超过 200 万字，请拆分后导入。')
        const converted=lines.length && !possibleScan ? await embedCrops(page,lines,pictures,paths,rules,budget) : lines
        if (converted.some(line=>/[\uFFFD\uE000-\uF8FF]/.test(line.text))) uncertain.push(i)
        pages.push(converted)
      } finally { page.cleanup() }
    }
    if (!characters && !layout) throw new Error('PDF 没有可提取的文字层。可在导入窗口选择「视觉识别」并逐页核对。')
    const pageList=(numbers:number[])=>numbers.slice(0,20).join('、')+(numbers.length>20?' 等 '+numbers.length:'')
    if (skipped.length) warnings.add('第 '+pageList(skipped)+' 页没有文字层，未导入这些页面的内容。可返回文件列表，选择「视觉识别」补充缺页。')
    if (images.length) warnings.add('第 '+pageList(images)+' 页仅提取到少量文字，可能是带页眉或页码的扫描页，请核对图片里的正文。')
    if (uncertain.length) warnings.add('第 '+pageList(uncertain)+' 页包含无法确认的字符或特殊字形，请与原文核对。')
    if(budget.count>budget.equations)warnings.add('已随文稿保存 '+(budget.count-budget.equations)+' 处原稿插图或复杂图表。图片保留原稿外观，可放大查看。')
    if(budget.equations)warnings.add('已保留 '+budget.equations+' 处编号公式的原稿图像，可放大查看。PDF 只提供排版结果，无法直接提取公式源码。')
    if(budget.omitted)warnings.add('部分 PDF 图片无法渲染或超过嵌入上限，请拆分 PDF 后重试。')
    warnings.add('PDF 已按文字层重新排版，请核对复杂分栏、公式、无边框表格及原稿样式。')
    if (layout) {
      layout.warnings=[...warnings]
      layout.gaps=[...skipped,...images,...uncertain].sort((a,b)=>a-b).filter((n,i,list)=>n!==list[i-1])
      layout.text=pages.map(page=>page.map(line=>line.text).join('\n'))
    }
    onSource?.(pages.map(page=>page.map(line=>line.text).join('\n')).join('\n'))
    return pdfParagraphs(pages,(html,count)=>{layout?.html.push(html);blocks?.push(count)},protectedBreaks)
  } catch (err) {
    if (err instanceof Error && err.name==='PasswordException') throw new Error('请先解除 PDF 密码保护后重新导入。')
    if (err instanceof Error && err.name==='InvalidPDFException') throw new Error('无法解析 PDF，请检查文件是否完整。')
    throw err
  } finally { await job.destroy() }
}

