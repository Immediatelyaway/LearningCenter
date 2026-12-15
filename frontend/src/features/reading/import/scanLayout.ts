import { cropImage, extractPage, type AssetBudget } from './pdf'
import { pdfCrops, type PdfBox, type PdfLine } from './pdfLayout'
import type { PDFPageProxy } from 'pdfjs-dist/legacy/build/pdf.mjs'

export type Figure={src:string;label:string;anchor:string;box:PdfBox}
export type LayoutLine={text:string;center:boolean;raised:NonNullable<PdfLine["raised"]>}
export type PageTranscript={page:number;text:string;figures?:Figure[];lines?:LayoutLine[]}

function layoutLines(lines:PdfLine[],[left,,right]:number[]):LayoutLine[]{
  const sizes=lines.map(line=>line.size).sort((a,b)=>a-b)
  const typical=sizes[Math.floor(sizes.length/2)]||12
  return lines.flatMap(line=>{
    if(line.table || line.text.length>300 || !line.text.trim())return []
    const raised=line.raised||[]
    const maxWidth=line.size>typical*1.3 ? .83 : raised.length ? .58 : .46
    const center=Math.abs(line.x+line.right-left-right)<(right-left)*.025 &&
      line.right-line.x<(right-left)*maxWidth && line.text.trim().length>=2
    return center||raised.length?[{text:line.text,center,raised}]:[]
  })
}

function intersects(a:PdfBox,b:PdfBox){
  return a[0]<b[2] && a[2]>b[0] && a[1]<b[3] && a[3]>b[1]
}

// Use the clean page for crops, a separate masked copy for OCR. Checkpoints
// contain references only. Rebuild their images from the source on resume.
export async function scanPage(page:PDFPageProxy,budget:AssetBudget,transcribe:(canvas:HTMLCanvasElement)=>Promise<string>):Promise<PageTranscript>{
  const base=page.getViewport({scale:1})
  const viewport=page.getViewport({scale:Math.min(3,2048/Math.max(base.width,base.height))})
  const full=document.createElement('canvas'),crop=document.createElement('canvas'),masked=document.createElement('canvas')
  const width=full.width=Math.ceil(viewport.width),height=full.height=Math.ceil(viewport.height)
  const figures:Figure[]=[]
  const add=(box:PdfBox,label='',anchor='')=>{
    const [x,y,r,b]=box
    if(r-x<24 || b-y<20 || (r-x)*(b-y)>width*height*.8 || figures.some(f=>intersects(f.box,box)))return
    const src=cropImage(full,crop,x,y,r-x,b-y,budget)
    if(!src)return
    figures.push({src,label,anchor,box})
    return '[[FIG'+figures.length+']]'
  }
  try{
    await page.render({canvas:full,viewport,background:'#fff',annotationMode:0}).promise
    const geometry=await extractPage(page,null,new Set()).catch(()=>null)
    const lines=geometry?layoutLines(geometry.lines,page.view):[]
    if(geometry && !geometry.possibleScan && geometry.lines.length<5000){
      const {lines,pictures,paths,rules}=geometry
      const regions=pdfCrops(lines,pictures,paths,page.view as PdfBox,rules)
      for(const {box,label,before,kind} of regions){
        if(kind || /^(?:table|表)/i.test(label))continue
        // Off-page paths in embedded PDF forms can extend far outside the
        // visible chart. Bound those by its full-width caption.
        const bounds:PdfBox=before && label && box[2]>page.view[2] && before.right-before.x>(page.view[2]-page.view[0])*.55
          ?[box[0],box[1],Math.max(before.right+4,box[0]),box[3]]:box
        const [a,b,c,d]=viewport.convertToViewportRectangle(bounds)
        const x=Math.max(0,Math.floor(Math.min(a,c))-3),y=Math.max(0,Math.floor(Math.min(b,d))-(label?9:3))
        const r=Math.min(width,Math.ceil(Math.max(a,c))+3),bottom=Math.min(height,Math.ceil(Math.max(b,d))+3)
        // Uncaptioned backgrounds, page scans and small icons should stay visible.
        if(!label && ((r-x)*(bottom-y)<width*height*.006 || (r-x)*(bottom-y)>width*height*.48 ||
          lines.some(l=>l.y>box[1] && l.y<box[3] && l.x<box[2] && l.right>box[0] && l.text.length>55)))continue
        const ref=add([x,y,r,bottom],label,before?.text.trim().slice(0,60))
        if(!ref)continue
        if(figures.length===1){
          masked.width=width
          masked.height=height
          masked.getContext('2d')!.drawImage(full,0,0)
        }
        const ctx=masked.getContext('2d')!
        ctx.fillStyle='#fff'
        ctx.fillRect(x,y,r-x,bottom-y)
        ctx.fillStyle='#111'
        ctx.textAlign='center'
        ctx.textBaseline='middle'
        ctx.font='bold '+Math.min(38,(bottom-y)*.7)+'px monospace'
        ctx.fillText(ref,(x+r)/2,(y+bottom)/2,r-x)
      }
    }
    const result=await transcribe(figures.length?masked:full)
    const text=result.replace(/^\s*\[\[CROP:\s*(\d{1,4})\s*,\s*(\d{1,4})\s*,\s*(\d{1,4})\s*,\s*(\d{1,4})\s*\]\]\s*$/gim,
      (_,x,y,r,b)=>{
        const box:PdfBox=[Math.floor(x*width/1000),Math.floor(y*height/1000),Math.ceil(r*width/1000),Math.ceil(b*height/1000)]
        if(r>1000 || b>1000)return '\n\n[插图范围待核对]\n\n'
        if(figures.some(f=>intersects(f.box,box)))return '\n\n'
        return '\n\n'+(add(box)||'[插图待核对]')+'\n\n'
      })
    return {page:page.pageNumber,text,figures,lines}
  }finally{
    full.width=full.height=crop.width=crop.height=masked.width=masked.height=0
    page.cleanup()
  }
}
