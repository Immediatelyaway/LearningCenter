import { defineStore } from 'pinia'
import { ref, watch } from 'vue'
import { api, query } from '../../api/http'
import { useSession } from '../../stores/session'

export interface FavoriteLine {
  id: string
  segmentId?: string | null
  contextId?: string | null
  snapshot: {
    language: string
    learningText: string
    nativeText: string
    videoId?: string | null
    videoTitle?: string | null
    trackId?: string | null
    startMs: number | null
    endMs: number | null
  }
  createdAt: string
  videoAvailable: boolean
  playable: boolean
  localPlayable?: boolean
  mediaKind?: 'AUDIO' | 'VIDEO' | null
  coverUrl?: string | null
}

type Target = { segmentId: string; revision: number; videoId?: string }
  | { contextId: string }

export const useSentenceFavorites = defineStore('sentenceFavorites', () => {
  const session = useSession()
  const segments = ref(new Set<string>())
  const contexts = ref(new Set<string>())
  const pendingKeys = ref(new Set<string>())
  const loaded = new Set<string>()
  const requests = new Map<string, Promise<void>>()
  const sync = { flush:'sync' } as const
  let generation = 0

  watch(() => session.user?.id, () => {
    generation++
    segments.value.clear()
    contexts.value.clear()
    pendingKeys.value.clear()
    loaded.clear()
    requests.clear()
  }, sync)

  function ensure(key: string, url: string, saved: Set<string>) {
    if (loaded.has(key)) return Promise.resolve()
    const active = requests.get(key)
    if (active) return active
    const version = generation
    const task = api<string[]>(url).then(ids => {
      if (version !== generation) return
      ids.forEach(id => saved.add(id))
      loaded.add(key)
    }).finally(() => {
      if (requests.get(key) === task) requests.delete(key)
    })
    requests.set(key, task)
    return task
  }

  const ensureVideo = (videoId: string) =>
    ensure('video:' + videoId, '/videos/' + videoId + '/favorite-segments', segments.value)
  const ensureContext = (contextId: string) =>
    ensure('context:' + contextId, '/favorite-lines/contexts' + query({ ids:contextId }), contexts.value)

  function key(target: Target) {
    return 'segmentId' in target ? 'segments/' + target.segmentId : 'contexts/' + target.contextId
  }

  async function toggle(target: Target) {
    const path = key(target)
    if (pendingKeys.value.has(path)) return
    const version = generation
    pendingKeys.value.add(path)
    try {
      const isSegment = 'segmentId' in target
      if (isSegment && target.videoId) await ensureVideo(target.videoId)
      else if (!isSegment) await ensureContext(target.contextId)
      if (version !== generation) return
      const id = isSegment ? target.segmentId : target.contextId
      const current = isSegment ? segments.value : contexts.value
      const remove = current.has(id)
      await api('/favorite-lines/' + path, {
        method: remove ? 'DELETE' : 'PUT',
        body: !remove && isSegment ? { revision:target.revision } : undefined,
      })
      if (version !== generation) return
      if (remove) current.delete(id)
      else current.add(id)
      return !remove
    } finally {
      if (version === generation) pendingKeys.value.delete(path)
    }
  }

  async function remove(line: FavoriteLine) {
    const version = generation
    await api('/favorite-lines/' + line.id, { method:'DELETE' })
    if (version !== generation) return
    if (line.segmentId) segments.value.delete(line.segmentId)
    if (line.contextId) contexts.value.delete(line.contextId)
  }

  async function restore(line: FavoriteLine) {
    const version = generation
    const saved = await api<FavoriteLine>('/favorite-lines/' + line.id + '/restore', { method:'PUT' })
    if (version !== generation) return
    if (saved.segmentId) segments.value.add(saved.segmentId)
    if (saved.contextId) contexts.value.add(saved.contextId)
  }

  return {
    ensureVideo, ensureContext, toggle, remove, restore,
    has: (segmentId: string) => segments.value.has(segmentId),
    hasContext: (contextId: string) => contexts.value.has(contextId),
    isPending: (target: Target) => pendingKeys.value.has(key(target)),
  }
})
