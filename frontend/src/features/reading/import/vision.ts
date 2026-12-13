import { api } from '../../../api/http'
import { importModelRequest } from './retry'
import { openReadingPdf, readPdf, type PdfRepair } from './pdf'
import { readMarkdown } from './markdown'
import { checkImport } from './audit'
export type PageTranscript={page:number;text:string;confirmed:boolean}

async function withPDF<T>(file:File,fn:(doc:Awaited<ReturnType<typeof openReadingPdf>['promise']>)=>Promise<T>){
  if(file.size>50*1024*1024)throw new Error('PDF 超过 50 MiB，请拆分后导入。')
  const job=openReadingPdf(new Uint8Array(await file.arrayBuffer()),true)
  try{
    const doc=await job.promise
    if(doc.numPages>800)throw new Error('PDF 超过 800 页，请拆分后导入。')
    return await fn(doc)
  }catch(error){
    if(error instanceof Error && error.name==='PasswordException')throw new Error('请先解除 PDF 密码保护后重新导入。')
    throw error
  }finally{await job.destroy()}
}
// Only send suspect pages when usable text and scanned pages share a PDF.
export async function scanPlan(file:File){
  if(file.size>50*1024*1024)throw new Error('PDF 超过 50 MiB，请拆分后导入。')
  const layout:PdfRepair={html:[],text:[],gaps:[],warnings:[]}
  await readPdf(file,new Set(),undefined,layout)
  const count=layout.html.length
  const repair=layout.gaps.length>0 && layout.gaps.length<count ? layout : undefined
  return {count,repair}
}
type Page=Awaited<ReturnType<Awaited<ReturnType<typeof openReadingPdf>['promise']>['getPage']>>
async function raster(page:Page){
  const base=page.getViewport({scale:1})
  const viewport=page.getViewport({scale:Math.min(3,2048/Math.max(base.width,base.height))})
  const canvas=document.createElement('canvas')
  canvas.width=Math.ceil(viewport.width)
  canvas.height=Math.ceil(viewport.height)
  try {
    await page.render({canvas,viewport,background:'#fff'}).promise
    for(const q of [.9,.78,.62]){
      const image=canvas.toDataURL('image/jpeg',q)
      if(image.startsWith('data:image/jpeg;base64,') && image.length<=4*1024*1024)return image
    }
    throw new Error('此页无法生成清晰的识别图片，请压缩或拆分 PDF。')
  }finally{canvas.width=canvas.height=0;page.cleanup()}
}
export const previewPage=(file:File,n:number)=>withPDF(file,async pdf=>raster(await pdf.getPage(n)))

export async function recognize(file:File,modelId:string,signal:AbortSignal,progress:(status:string)=>void,repair?:PdfRepair){
  if(!modelId)throw new Error('请选择支持视觉识别的模型。')
  return withPDF(file,async pdf=>{
    const pages:PageTranscript[]=[]
    let total=0
    const targets=repair?.gaps ?? Array.from({length:pdf.numPages},(_,i)=>i+1)
    for(const page of targets){
      signal.throwIfAborted()
      const stage='识别原稿第 '+page+' 页 · '+(pages.length+1)+' / '+targets.length
      progress('准备原稿第 '+page+' 页')
      const image=await raster(await pdf.getPage(page))
      signal.throwIfAborted()
      const result=await importModelRequest(signal,stage,progress,()=>
        api<{markdown:string}>('/documents/recognize-page',{method:'POST',body:{modelId,page,image},signal}))
      if(typeof result.markdown!=='string')throw new Error('第 '+page+' 页没有返回可核对的文字。')
      total+=result.markdown.length
      if(total>2_000_000)throw new Error('识别结果超过 200 万字，请拆分后重试。')
      pages.push({page,text:result.markdown,confirmed:false})
    }
    return pages
  })
}
export function scannedDocument(file:File,pages:PageTranscript[],repair?:PdfRepair){
  const warnings=new Set<string>(repair?.warnings)
  const original=repair?.text.slice() || []
  const rendered=repair?.html.slice() || []
  for(const page of pages){
    if(!page.confirmed)throw new Error('请核对第 '+page.page+' 页。')
    const index=page.page-1
    // Keep any readable text (e.g. page number) when the reviewer confirms an empty transcription.
    if(repair && !page.text.trim())continue
    rendered[index]=readMarkdown(page.text,warnings,text=>{original[index]=text})
  }
  if(repair)warnings.add('已按原稿页序合并校对结果。其他页沿用本机解析，复杂版式请对照原稿核对。')
  const html=rendered.join('\n')
  const title=file.name.replace(/\.pdf$/i,'').trim().slice(0,160)||'扫描文稿'
  // Verify Markdown conversion independently. Visual transcription always needs human review.
  const template=document.createElement('template')
  const pageBlocks=rendered.map(markup=>{template.innerHTML=markup;return template.content.childElementCount})
  const result=checkImport({format:repair?'PDF':'MD',title,html,pageBlocks,sourceText:original.join(''),warnings:[...warnings]})
  return {...result,format:'PDF' as const}
}

// Retain the original figure beside any editable tables recognized inside it.
export async function recognizeFigureTables(original:ReturnType<typeof checkImport>,modelId:string,signal:AbortSignal,progress:(s:string)=>void){
  const nodes=original.doc.content||[],result:typeof nodes=[],counts:number[]=[],breaks:number[]=[]
  const protectedSet=new Set(original.protectedBreaks)
  let page=0,end=original.pageBlocks?.[0]??nodes.length,added=0
  for(const [i,node] of nodes.entries()){
    while(original.pageBlocks && i>=end && page+1<original.pageBlocks.length)end+=original.pageBlocks[++page]
    if(protectedSet.has(i))breaks.push(result.length)
    result.push(node)
    counts[page]=(counts[page]||0)+1
    const picture=node.content?.length===1 && node.content[0].type==='image'?node.content[0]:undefined
    if(!picture || !/^data:image\/(png|jpeg);base64,/.test(picture.attrs?.src||''))continue
    signal.throwIfAborted()
    const stage='识别第 '+(page+1)+' 页插图中的表格'
    try{
      const img=new Image()
      img.src=picture.attrs!.src
      await img.decode()
      const canvas=document.createElement('canvas')
      canvas.width=img.naturalWidth
      canvas.height=img.naturalHeight
      const ctx=canvas.getContext('2d')!
      ctx.fillStyle='white';ctx.fillRect(0,0,canvas.width,canvas.height);ctx.drawImage(img,0,0)
      const image=canvas.toDataURL('image/jpeg',.94)
      canvas.width=canvas.height=0
      const answer=await importModelRequest(signal,stage,progress,()=>api<{markdown:string}>('/documents/recognize-page',{method:'POST',body:{page:page+1,modelId,image},signal}))
      const html=readMarkdown(answer.markdown,new Set())
      const template=document.createElement('template')
      template.innerHTML=html
      const tables=Array.from(template.content.children).filter(el=>el.tagName==='TABLE')
      if(!tables.length)continue
      const parsed=checkImport({format:'MD',title:'表格',html:tables.map(el=>el.outerHTML).join(''),warnings:[]})
      for(const t of parsed.doc.content||[])if(t.type==='table'){result.push(t);counts[page]++;added++}
    }catch(e){
      signal.throwIfAborted()
      original.warnings.push(stage+'失败，已保留原图。')
      break
    }
  }
  if(added){
    original.doc={...original.doc,content:result}
    if(original.pageBlocks)original.pageBlocks=original.pageBlocks.map((_,i)=>counts[i]||0)
    original.protectedBreaks=breaks
    original.warnings.push('请对照原图核对新增的 '+added+' 张可编辑表格，尤其是小数和跨列标题。')
    original.checks.push({label:'插图识表',value:added+' 张'})
  }
}
