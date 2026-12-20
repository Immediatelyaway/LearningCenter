import { api } from '../../api/http'

export async function favoriteDocument(text?:string) {
  const document=await api<{id:string;title:string}>('/documents/favorites',{method:'POST',body:{text}})
  if (!document?.id) throw new Error('无法打开收藏文档，请重试。')
  return document
}
