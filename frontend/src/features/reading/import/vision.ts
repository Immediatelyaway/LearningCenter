import { api, ApiError } from '../../../api/http'
import { importModelRequest, waitForRetry } from './retry'
import { openReadingPdf } from './pdf'
import { readMarkdown } from './markdown'
import { checkImport } from './audit'
import { sha256 } from '@noble/hashes/sha2'

export type PageTranscript={page:number;text:string}
export type ScanTask={id:string;attempt:number}
const path='/documents/recognition'
const action=(task:ScanTask,name:string)=>path+'/'+task.id+'/'+name+'?attempt='+task.attempt
export function saveScan(task:ScanTask,body:unknown,signal:AbortSignal){
  return importModelRequest(signal,'正在保存',()=>{},()=>
    api<import('../model').DocumentInfo>(action(task,'save'),{method:'POST',body,signal}),3)
}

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

export async function recognize(file:File,modelId:string,signal:AbortSignal,progress:(status:string)=>void,
  started:(task:ScanTask)=>void){
  if(!modelId)throw new Error('请选择支持视觉识别的模型。')
  return withPDF(file,async pdf=>{
    const digest=Array.from(sha256(new Uint8Array(await file.arrayBuffer())),b=>b.toString(16).padStart(2,'0')).join('')
    const total=pdf.numPages
    const task=await importModelRequest(signal,'准备识别',progress,()=>
      api<ScanTask & {pages:string[]}>(path,{method:'POST',body:{title:file.name.slice(0,255),modelId,pages:total,digest},signal}))
    started({id:task.id,attempt:task.attempt})
    const pages=task.pages.map((text,i)=>({page:i+1,text}))
    let spacing=350
    try{
      for(let page=pages.length+1;page<=total;page++){
        signal.throwIfAborted()
        const stage='识别中 '+Math.floor((page-1)*100/total)+'% · 第 '+page+' / '+total+' 页'
        progress(stage)
        const image=await raster(await pdf.getPage(page))
        const result=await importModelRequest(signal,stage,progress,async extendedTimeout=>{
          try{
            return await api<{markdown:string}>(action(task,'page'),{method:'POST',body:{modelId,page,image,extendedTimeout},signal})
          }catch(error){
            if(error instanceof ApiError && (error.code==='AI_RATE_LIMITED' || error.status===429))
              spacing=Math.min(15_000,Math.max(spacing*2,2500))
            throw error
          }
        })
        if(typeof result.markdown!=='string')throw new Error('未收到有效的识别结果，请继续识别。')
        pages.push({page,text:result.markdown})
        if(page<total){
          progress('识别中 '+Math.floor(page*100/total)+'%')
          await waitForRetry(spacing,signal)
          spacing=Math.max(350,Math.round(spacing*.9))
        }
      }
      return pages
    }catch(error){
      await api(action(task,'pause')+'&cancelled='+signal.aborted,{
        method:'POST',announceUnauthorized:false,signal:AbortSignal.timeout(3000),
      }).catch(()=>{})
      throw error
    }
  })
}

export function scannedDocument(file:File,pages:PageTranscript[]){
  const warnings=new Set<string>()
  const original:string[]=[]
  const rendered=pages.map(({text},i)=>readMarkdown(text,warnings,value=>{original[i]=value}))
  const html=rendered.join('\n')
  const title=file.name.replace(/\.pdf$/i,'').trim().slice(0,160)||'扫描文稿'
  // Verify Markdown conversion independently. Review remains available before saving.
  const template=document.createElement('template')
  const pageBlocks=rendered.map(markup=>{template.innerHTML=markup;return template.content.childElementCount})
  const result=checkImport({format:'MD',title,html,pageBlocks,sourceText:original.join(''),warnings:[...warnings]})
  return {...result,format:'PDF' as const}
}
