import type { Component } from 'vue'
import { BookOpenText, Clock3, FileText, Pencil } from 'lucide-vue-next'
import type { PickedLocalMedia } from '../../app/localMedia'

// Optional capabilities. Only enable these with corresponding server tools.
export const workspaceMedia = false
export const agentName = '智能体'
export const LibraryVideoPicker: Component | undefined = undefined
export const isReadingFile = (_name:string) => false
export function useDocumentIntake() {
  return (_files:File[],_options:unknown) => {throw new Error('未接入文档库')}
}
interface LinkService {
  linkLocalFiles(files:PickedLocalMedia[], folder:string):Promise<{
    linked:{localFileKey:string;id:string}[]; failures:{error:unknown}[]
  }>
}
interface Upload {key:string;name:string;status:string;error?:string;videoId?:string;size:number;confirmed:number}
interface UploadService {
  items:Upload[]
  getLimits():Promise<{maxFileBytes:number}>
  enqueueBatch(files:File[],folder:string,label:string):Promise<string[]>
  resume(row:Upload):void
  cancelBatch(keys:string[]):Promise<void>
}
export const useUploads = ():UploadService|undefined=>undefined
export const useLibrary = ():LinkService|undefined=>undefined
export const quickActions = [
  {title:'总结附件',icon:FileText,prompt:'请提取这份附件的主要观点。',pickFile:true},
  {title:'改写文字',icon:Pencil,prompt:'请帮我润色下面的文字：'},
  {title:'解释概念',icon:BookOpenText,prompt:'请用一个例子解释：'},
  {title:'生成文档',icon:FileText,prompt:'/doc 请根据以下要点写一份文档：'},
  {title:'查询时间',icon:Clock3,prompt:'/time'},
]
export const moreActions:typeof quickActions = []
