import { PDFDocument, rgb, type PDFImage } from 'pdf-lib'
import fontkit from '@pdf-lib/fontkit'
import { unzlibSync } from 'fflate'
import fontUrl from '@fontsource/noto-sans-sc/files/noto-sans-sc-chinese-simplified-400-normal.woff?url'
import type { Book } from './book'
import { canvasMeasure, pageHeight, pages, pageWidth } from './layout'

// PDF viewers need a TrueType stream. Rebuild the bundled WOFF tables locally.
// Embed the whole font because subsetting this font can drop outlines in PDFium.
function unpackFont(woff: Uint8Array) {
  const src = new DataView(woff.buffer, woff.byteOffset, woff.byteLength)
  const count = src.getUint16(12)
  const data = new Uint8Array(src.getUint32(16))
  const out = new DataView(data.buffer)
  const power = Math.floor(Math.log2(count))
  out.setUint32(0, src.getUint32(4))
  out.setUint16(4, count)
  out.setUint16(6, 16 << power)
  out.setUint16(8, power)
  out.setUint16(10, count * 16 - (16 << power))
  let offset = 12 + count * 16
  for (let i = 0; i < count; i++) {
    const p = 44 + i * 20, q = 12 + i * 16
    const start = src.getUint32(p+4), size = src.getUint32(p+8), length = src.getUint32(p+12)
    const block = woff.subarray(start, start + size)
    data.set(size < length ? unzlibSync(block) : block, offset)
    out.setUint32(q, src.getUint32(p))
    out.setUint32(q+4, src.getUint32(p+16))
    out.setUint32(q+8, offset)
    out.setUint32(q+12, length)
    offset += (length + 3) & ~3
  }
  return data
}

function color(value:string) {
  const n = parseInt(value.slice(1),16)
  return rgb((n>>16)/255,((n>>8)&255)/255,(n&255)/255)
}

export async function pdfCanvas(title:string, signal:AbortSignal) {
  const result = await fetch(fontUrl,{signal})
  if (!result.ok) throw new Error('无法加载 PDF 字体，请刷新后重试。')
  const doc = await PDFDocument.create()
  doc.setTitle(title)
  doc.setCreator('映语')
  doc.registerFontkit(fontkit)
  const font = await doc.embedFont(unpackFont(new Uint8Array(await result.arrayBuffer())), {
    // Localized Latin numerals lack a ToUnicode mapping in this font. Keep digits copyable.
    subset:false, features:{liga:false,clig:false,locl:false},
  })
  const available = new Set(font.getCharacterSet())
  const supports = (ch:string)=>available.has(ch.codePointAt(0)!)
  const system = canvasMeasure()
  const widths = new Map<string,number>()
  function measure(text:string,size:number) {
    let total=0
    for(const ch of text) {
      let w=widths.get(ch)
      if (w===undefined) {
        w=supports(ch) ? font.widthOfTextAtSize(ch,1) : system(ch,1)
        widths.set(ch,w)
      }
      total+=w
    }
    return total*size
  }

  // Preserve IPA symbols and uncommon characters outside the bundled font via local system fonts.
  const images=new Map<string,PDFImage>()
  async function fallback(text:string,fill:string) {
    const key=fill+text
    let image=images.get(key)
    if (!image) {
      const canvas=document.createElement('canvas')
      canvas.width=Math.ceil(measure(text,64))+20
      canvas.height=100
      const ctx=canvas.getContext('2d')!
      ctx.font='64px Arial, "Microsoft YaHei", sans-serif'
      ctx.fillStyle=fill
      ctx.fillText(text,10,73)
      image=await doc.embedPng(canvas.toDataURL())
      images.set(key,image)
    }
    return image
  }

  return {doc,font,measure,supports,fallback,color}
}

export async function pdfFile(book:Book, signal:AbortSignal, progress:(n:number)=>void) {
  const {doc,font,measure,supports,fallback}=await pdfCanvas(book.title,signal)
  let n=0
  for(const sheet of book.sheets) {
    for(const marks of pages(book,sheet,measure)) {
      signal.throwIfAborted()
      const page=doc.addPage([pageWidth,pageHeight])
      for (const mark of marks) {
        const y=pageHeight-mark.y, ink=color(mark.fill)
        if(mark.type==='box') {
          page.drawRectangle({x:mark.x,y:y-mark.height,width:mark.width,height:mark.height,color:ink})
          continue
        }
        const {size,text}=mark
        let x=mark.x
        const runs:string[]=[]
        for(const ch of text) {
          if (!runs.length || supports(ch)!==supports(runs.at(-1)!)) runs.push(ch)
          else runs[runs.length-1]+=ch
        }
        for(const run of runs) {
          if (supports(run)) {
            page.drawText(run,{x,y,font,size,color:ink})
          } else {
            const image=await fallback(run,mark.fill)
            const scale=size/64
            page.drawImage(image,{x:x-10*scale,y:y-27*scale,...image.scale(scale)})
          }
          x+=measure(run,size)
        }
      }
      progress(++n)
      if (n%4===0) await new Promise(resolve=>setTimeout(resolve,0))
    }
  }
  return doc.save()
}
