import { lite } from '../../app/edition'
import { isSupportedMediaFile, mediaFileAccept } from '../../app/mediaFiles'
import { acceptDocs, isReadingFile } from '../reading/model'

export const resourceAccept = lite ? mediaFileAccept : mediaFileAccept + ',' + acceptDocs
export type UploadBatch = { folderId: string; title: string; files: File[] }

// Keep unsupported candidates in the media queue so users see the rejection reason.
export function splitResources<T extends Pick<File, 'name'>>(files: readonly T[]) {
  const documents: T[] = []
  const media: T[] = []
  for (const file of files) {
    if (!lite && isReadingFile(file.name)) documents.push(file)
    else media.push(file)
  }
  return { documents, media }
}

export function uploadIssue(file: Pick<File, 'name' | 'size'>, maxBytes?: number) {
  if (!lite && isReadingFile(file.name)) return file.size ? '' : '空文件'
  if (!isSupportedMediaFile(file.name)) return '格式不支持'
  if (!file.size) return '空文件'
  return maxBytes !== undefined && file.size > maxBytes ? '超出单文件上限' : ''
}
