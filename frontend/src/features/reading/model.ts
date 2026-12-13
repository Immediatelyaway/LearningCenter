import type { JSONContent } from '@tiptap/core'
import type { ReadingNote, ReadingWord, Translation } from './tools/types'

export const documentFormats={DOCX:'Word',PDF:'PDF',MD:'Markdown',TXT:'纯文本',BLANK:'文稿'}
export type DocumentFormat=keyof typeof documentFormats
export interface DocumentInfo {
  folderId?:string | null
  id:string
  title:string
  revision:number
  format:DocumentFormat
  updatedAt:string
}
export type TranslationMode='off'|'below'|'parallel'
export interface ReadingContent {
  version:1
  doc:JSONContent
  notes:ReadingNote[]
  words:ReadingWord[]
  translations:Translation[]
}
export interface ReadingDocument extends DocumentInfo {content:ReadingContent}
export const initialContent=(doc:JSONContent):ReadingContent=>({version:1,doc,notes:[],words:[],translations:[]})
export const acceptDocs='.docx,.pdf,.md,.markdown,.txt'
export function isReadingFile(name:string){return /\.(docx|pdf|md|markdown|txt)$/i.test(name)}
export const isEmbeddedImage=(src:unknown)=>typeof src==='string' && /^data:image\/(?:png|jpeg|gif|webp);base64,[a-z0-9+/=]+$/i.test(src)

