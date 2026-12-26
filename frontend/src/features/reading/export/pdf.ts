import { PDFString, degrees, type PDFImage, pushGraphicsState, popGraphicsState, setStrokingColor, setLineWidth, setTextRenderingMode, TextRenderingMode } from 'pdf-lib'
import { pdfCanvas } from '../../favorites/export/pdf'
import { fontSize, hex, marks, pictureLoader, plain, safeLink, tableGrid, type Manuscript, type Node } from './content'

interface Style {
  size:number; ink:string; bg?:string; bold?:boolean; italic?:boolean; strike?:boolean; underline?:boolean
  shift?:number; link?:string
}
interface Run { text:string; width:number; style:Style; image?:PDFImage }
interface Line { runs:Run[]; width:number; height:number }

export async function createPdf(book:Manuscript, signal:AbortSignal, report:(page:number)=>void){
  const {doc,font,measure,supports,fallback,color}=await pdfCanvas(book.name,signal)
  const {width,height,size}=book, margin=52, content=width-2*margin, bottom=height-54
  const ink='#202833', grey='#637080', rule='#D5DEE7'
  const load=pictureLoader(), images=new Map<string,PDFImage>()
  let page=doc.addPage([width,height]),y=margin
  async function ensure(need:number){
    signal.throwIfAborted()
    if(y>margin && y+need>bottom){
      page=doc.addPage([width,height])
      y=margin
      report(doc.getPageCount())
      await new Promise(resolve=>setTimeout(resolve,0))
    }
  }
  function box(x:number,top:number,w:number,h:number,fill:string){
    page.drawRectangle({x,y:height-top-h,width:w,height:h,color:color(fill)})
  }
  async function write(text:string,x:number,baseline:number,style:Style){
    const {size,ink}=style
    const width=measure(text,size),base=baseline-(style.shift||0)
    if(style.bg)box(x,base-size,width,size*1.28,style.bg)
    if(style.strike)box(x,base-size*.31,width,.7,ink)
    if(style.underline||style.link)box(x,base+1.6,width,.6,ink)
    if(style.link){
      page.node.addAnnot(doc.context.register(doc.context.obj({
        Type:'Annot',Subtype:'Link',Border:[0,0,0],Rect:[x,height-base-2,x+width,height-base+size],
        A:{Type:'Action',S:'URI',URI:PDFString.of(style.link.replace(/[()\\]/g,c=>encodeURIComponent(c).replace('(','%28').replace(')','%29')))},
      })))
    }
    let chunk=''
    // System glyphs fill the gaps in the bundled Simplified Chinese font.
    for(const ch of text+'\u0000'){
      if(chunk && (!ch.charCodeAt(0) || supports(ch)!==supports(chunk) || chunk.length>256)){
        if(supports(chunk)){
          const options={x,y:height-base,font,size,color:color(ink),ySkew:degrees(style.italic?10:0)}
          if(style.bold)page.pushOperators(pushGraphicsState(),setStrokingColor(options.color),setLineWidth(size*.024),setTextRenderingMode(TextRenderingMode.FillAndOutline))
          page.drawText(chunk,options)
          if(style.bold)page.pushOperators(popGraphicsState())
        }else{
          const img=await fallback(chunk,ink)
          page.drawImage(img,{x:x-10*size/64,y:height-base-27*size/64,...img.scale(size/64)})
        }
        x+=measure(chunk,size)
        chunk=''
      }
      chunk+=ch
    }
  }
  async function lines(nodes:Node[],room:number,base:number,bold:boolean,code=false){
    const result:Line[]=[]
    let line:Line={runs:[],height:base*1.52,width:0}
    function flush(){
      result.push(line)
      line={runs:[],height:base*1.52,width:0}
    }
    function add(text:string,style:Style){
      const width=measure(text,style.size)
      if(line.width && line.width+width>room)flush()
      if(width>room && [...text].length>1){
        for(const c of text)add(c,style)
        return
      }
      const prev=line.runs.at(-1)
      if(prev?.style===style){prev.text+=text;prev.width+=width}
      else line.runs.push({text,width,style})
      line.width+=width
      line.height=Math.max(line.height,style.size*1.5)
    }
    for(const node of nodes){
      if(node.type==='image'){
        if(line.runs.length)flush()
        const pic=await load(node,room,bottom-margin-30)
        let image=images.get(pic.src)
        if(!image){
          image=await (pic.jpeg?doc.embedJpg(pic.bytes):doc.embedPng(pic.bytes))
          images.set(pic.src,image)
        }
        line.runs.push({text:'',image,width:pic.w,style:{ink,size:base}})
        line.width=pic.w;line.height=pic.h+6
        flush()
        continue
      }
      const m=marks(node),link=safeLink(m.link?.href)
      const pt=Math.min(room,fontSize(m.textStyle?.fontSize,base))
      const style:Style={
        size:m.superscript||m.subscript?pt*.75:pt,shift:m.superscript?pt*.36:m.subscript?-pt*.2:0,
        bold:bold||!!m.bold, italic:!!m.italic||node.type==='formula', underline:!!m.underline, strike:!!m.strike,
        link,ink:hex(m.textStyle?.color)||(link?'#235996':ink),
        bg:m.highlight?(hex(m.highlight.color)||'#FFF1A3'):m.code?'#E9EFF4':undefined,
      }
      const value=plain(node).replaceAll('\t','    ').replace(/\r/g,'')
      for(const token of value.match(/[a-zA-Z0-9]+(?:['’][a-zA-Z]+)*|[^]/gu)||[]){
        if(token==='\n')flush()
        else if(code||token!==' '||line.width)add(token,style)
      }
    }
    if(line.runs.length||!result.length)flush()
    return result
  }
  async function drawLine(line:Line,x:number,top:number,room:number,alignment?:string){
    if(alignment==='center'||!alignment && line.runs[0]?.image)x+=(room-line.width)/2
    if(alignment==='right')x+=room-line.width
    for(const run of line.runs){
      if(run.image)page.drawImage(run.image,{x,y:height-top-line.height+3,width:run.width,height:line.height-6})
      else await write(run.text,x,top+line.height*.5+run.style.size*.36,run.style)
      x+=run.width
    }
  }
  async function table(rows:Node[],x:number,room:number){
    // Split very wide tables into column groups rather than shrinking text to illegibility.
    const matrix=tableGrid(rows)
    const cols=Math.max(1,...matrix.map(r=>r.length)), per=Math.max(1,Math.floor(room/54))
    const pt=Math.max(9,size-1), pad=5
    for(let first=0;first<cols;first+=per){
      const count=Math.min(cols-first,per),cellWidth=room/count
      let header:Line[][]|undefined,headerHeight=0
      const rowHeight=(c:Line[])=>c.reduce((h,line)=>h+line.height,0)
      async function paint(cells:Line[][],isHeader:boolean){
        const h=Math.max(...cells.map(rowHeight))+2*pad
        box(x,y,room,h,rule)
        for(const [i,lines] of cells.entries()){
          const at=x+i*cellWidth
          box(at+.5,y+.5,cellWidth-1,h-1,isHeader?'#E7EEF4':'#FFFFFF')
          let top=y+pad
          for(const line of lines){await drawLine(line,at+pad,top,cellWidth-2*pad);top+=line.height}
        }
        y+=h
      }
      const indices=Array.from({length:count},(_,i)=>i)
      for(const [index,row] of matrix.entries()){
        const isHeader=!index && row.every(c=>c.type==='tableHeader'||!c.type)
        const cells:Line[][]=[]
        for(let i=0;i<count;i++){
          const cell=row[first+i]
          const children:Node[]=[]
          for(const [n,item] of (cell?.content||[]).entries()){
            if(n)children.push({type:'hardBreak'})
            if(['paragraph','heading','codeBlock'].includes(item.type||''))children.push(...item.content||[])
            else children.push({type:'text',text:plain(item)})
          }
          cells.push(await lines(children,cellWidth-2*pad,pt,cell?.type==='tableHeader'))
        }
        const fullHeight=Math.max(...cells.map(rowHeight))+2*pad
        const repeat=async(need:number)=>{
          if(y+need<=bottom)return
          await ensure(need)
          if(header && y===margin && y+headerHeight+need<=bottom)await paint(header,true)
        }
        if(fullHeight<=bottom-margin)await repeat(fullHeight+(isHeader && matrix.length>1?pt*1.52+2*pad:0))
        if(isHeader && fullHeight<(bottom-margin)/3){header=cells;headerHeight=fullHeight}
        let offset=0
        while(offset<Math.max(...cells.map(c=>c.length))){
          const chunk=cells.map(()=>[] as Line[])
          const used=cells.map(()=>0)
          const min=Math.max(...cells.map(c=>c[offset]?.height||0))+pad*2
          await repeat(min)
          do{
            for(const i of indices){
              const line=cells[i][offset]
              if(line){chunk[i].push(line);used[i]+=line.height}
            }
            offset++
          }while(cells.some(c=>c[offset]) && y+2*pad+Math.max(...used.map((h,i)=>h+(cells[i][offset]?.height||0)))<=bottom)
          await paint(chunk,isHeader)
        }
      }
      y+=10
    }
  }
  async function render(nodes:Node[],indent=0,quote=false,marker=''){
    const x=margin+indent,room=content-indent
    for(const [i,node] of nodes.entries()){
      signal.throwIfAborted()
      const children=node.content||[]
      if(node.type==='blockquote')await render(children,Math.min(content-60,indent+16),true)
      else if(node.type==='orderedList'||node.type==='bulletList'){
        for(const [n,child] of children.entries()){
          const label=node.type==='orderedList'?String((+node.attrs?.start||1)+n)+'.':'•'
          await render(child.content||[],Math.min(content-60,indent+Math.max(22,measure(label,size)+7)),quote,label)
        }
      }else if(node.type==='horizontalRule'){
        await ensure(18);box(x,y+5,room,1,rule);y+=18
      }else if(node.type==='table')await table(children,x,room)
      else{
        const heading=node.type==='heading',code=node.type==='codeBlock'
        const base=heading?size+[7,4,2,1,0,0][(node.attrs?.level||1)-1]:code?size-1:size
        const padding=code?8:0
        const chunks=await lines(children,room-2*padding,base,heading,code)
        if(heading && y>margin)y+=9
        for(const [j,line] of chunks.entries()){
          const next=chunks[j+1]
          const keep=heading && !next?size*1.8:next&&(j===0||j+2===chunks.length)?next.height:0
          await ensure(line.height+keep)
          if(quote)box(x-11,y,2,line.height,'#8CA9BB')
          if(code)box(x,y,room,line.height,'#F1F4F7')
          if(!i && !j && marker)await write(marker,x-7-measure(marker,size),y+line.height*.5+size*.36,{ink,size})
          await drawLine(line,x+padding,y,room-2*padding,node.attrs?.textAlign)
          y+=line.height
        }
        y+=marker?4:8
      }
    }
  }
  await render(book.blocks)
  const pages=doc.getPages()
  for(const [i,p] of pages.entries()){
    page=p
    const num=(i+1)+' / '+pages.length
    await write(num,(width-measure(num,9))/2,height-24,{ink:grey,size:9})
  }
  signal.throwIfAborted()
  return doc.save()
}
