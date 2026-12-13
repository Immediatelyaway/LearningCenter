import { api, ApiError, query } from '../../api/http'

export async function lookupWordFavorite(identity: { entryId?: string; lemma: string; language: string }) {
  const result = await api<{id?: string}>('/wordbook/lookup' + query(identity))
  return result.id
}

export async function removeWordFavorite(id: string) {
  try { await api('/wordbook/' + id, { method:'DELETE' }) }
  catch (error) {
    if (!(error instanceof ApiError && error.status===404)) throw error
  }
}
