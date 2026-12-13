import { uniqueId } from '../app/uniqueId'
import { isSupportedMediaFile } from '../app/mediaFiles'
import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { api, ApiError, errorText } from '../api/http'
import { useNotices } from './notices'
import { useTasks } from './tasks'

export interface UploadLimits { maxFileBytes: number; quotaBytes: number; chunkSize: number; fileConcurrency: number; chunkConcurrency: number }
type UploadStatus = 'waiting' | 'uploading' | 'paused' | 'missing' | 'failed' | 'processing' | 'cancelled'
interface UploadSession {
  id: string; uploadId: string; expectedSize: number; chunkSize: number; status: string
  receivedParts: (number | { partNumber: number })[]; confirmedBytes: number; videoId?: string; taskId?: string
}
interface UploadItem {
  key: string; name: string; size: number; folderId: string; target: string; fingerprint: string
  id?: string; taskId?: string; videoId?: string; status: UploadStatus; confirmed: number; speed: number; error?: string
}
let hashWorker: Worker | undefined
let hashId = 0
const hashes = new Map<number, { resolve: (hex: string) => void; reject: (error: Error) => void }>()
function digest(blob: Blob) {
  hashWorker ??= new Worker(new URL('../features/library/upload-hash.worker.ts', import.meta.url), { type: 'module' })
  hashWorker.onmessage = ({ data }) => {
    const pending = hashes.get(data.id)
    hashes.delete(data.id)
    if (data.error) pending?.reject(new Error(data.error))
    else pending?.resolve(data.hex)
  }
  hashWorker.onerror = () => {
    hashes.forEach(pending => pending.reject(new Error('无法校验文件分片。')))
    hashes.clear()
    hashWorker?.terminate()
    hashWorker = undefined
  }
  const id = ++hashId
  return new Promise<string>((resolve, reject) => {
    hashes.set(id, { resolve, reject })
    hashWorker!.postMessage({ id, blob })
  })
}
function fingerprint(file: File) {
  const sample = 64 * 1024
  return digest(new Blob([file.name, String(file.size), file.slice(0, sample), file.slice(Math.max(sample, file.size - sample))]))
}

export const useUploads = defineStore('uploads', () => {
  const items = ref<UploadItem[]>([])
  const limits = ref<UploadLimits | null>(null)
  const running = computed(() => items.value.filter(item => item.status === 'uploading').length)
  const files = new Map<string, File>()
  const controllers = new Map<string, AbortController>()
  const inFlight = new Map<string, Promise<void>>()
  const cancelling = new Set<string>()
  let storageKey = ''
  let sessionVersion = 0
  const tasks = useTasks()
  const notices = useNotices()
  let storageWarning = false
  function persist() {
    if (!storageKey) return
    try {
      localStorage.setItem(storageKey, JSON.stringify(items.value.filter(item => item.status !== 'cancelled')))
    } catch {
      if (!storageWarning) notices.show('浏览器无法保存上传队列。上传会继续，请在完成前保持页面打开。',true)
      storageWarning = true
    }
  }
  function restore(userId: string) {
    sessionVersion++
    storageWarning = false
    storageKey = 'workspace-uploads:' + userId
    try {
      items.value = JSON.parse(localStorage.getItem(storageKey) ?? '[]').map((item: UploadItem) => ({ ...item, speed: 0,
        status: item.status === 'processing' ? 'processing' : 'missing' }))
    } catch { items.value = [] }
  }
  function detach() {
    sessionVersion++
    controllers.forEach(controller => controller.abort())
    controllers.clear()
    inFlight.clear()
    cancelling.clear()
    files.clear()
    persist()
    items.value = []
    storageKey = ''
  }
  async function getLimits() { return limits.value ?? (limits.value = await api<UploadLimits>('/uploads/limits')) }
  function pump() {
    if (!storageKey) return
    const available = (limits.value?.fileConcurrency ?? 2) - controllers.size
    if (available <= 0) return
    const candidates = items.value.filter(item => item.status === 'waiting' && !cancelling.has(item.key) && !controllers.has(item.key))
    for (const item of candidates.slice(0, available)) {
      const transfer = send(item)
      inFlight.set(item.key, transfer)
      void transfer.finally(() => {
        if (inFlight.get(item.key) === transfer) inFlight.delete(item.key)
      })
    }
  }
  async function enqueueBatch(selected: File[], folderId: string, target: string) {
    const version = sessionVersion
    const config = await getLimits()
    const keys: string[] = []
    const valid = selected.filter(file => isSupportedMediaFile(file.name) && file.size > 0 && file.size <= config.maxFileBytes)
    const accepted = new Map<string, File>()
    // Only read a handful of file samples at a time, preserving the user's selection order.
    for (let i=0; i<valid.length; i+=4) {
      if (version !== sessionVersion) return []
      const group = valid.slice(i,i+4)
      const prints = await Promise.all(group.map(fingerprint))
      group.forEach((file,index) => accepted.set(prints[index],file))
    }
    if (version !== sessionVersion) return []
    const existing = new Map<string, UploadItem>()
    for (const item of items.value) {
      if (item.folderId !== folderId || !accepted.has(item.fingerprint)) continue
      if (cancelling.has(item.key)) throw new Error('所选文件正在停止上传，请稍后再试。')
      if (item.status !== 'processing' && item.status !== 'cancelled') existing.set(item.fingerprint,item)
    }
    for (const [print,file] of accepted) {
      const prior = existing.get(print)
      const key = prior?.key ?? uniqueId()
      files.set(key, file)
      if (prior) {
        if (prior.status !== 'uploading') prior.status = 'waiting'
      } else {
        items.value.push({ key, name: file.name, size: file.size, folderId, target, fingerprint: print, status: 'waiting', confirmed: 0, speed: 0 })
      }
      keys.push(key)
    }
    persist()
    pump()
    return keys
  }
  async function add(selected: File[], folderId: string, target: string) {
    const keys = new Set(await enqueueBatch(selected, folderId, target))
    return items.value.filter(item => keys.has(item.key)).map(item => item.name)
  }
  function markProcessing(item: UploadItem, completed: { taskId?: string; videoId?: string }) {
    Object.assign(item, { taskId: completed.taskId, videoId: completed.videoId, confirmed: item.size, status: 'processing' })
    files.delete(item.key)
    void tasks.sync().catch(() => {})
  }
  async function send(item: UploadItem) {
    const file = files.get(item.key)
    if (!file) { item.status = 'missing'; return }
    const controller = new AbortController()
    const { signal } = controller
    controllers.set(item.key, controller)
    item.status = 'uploading'
    item.error = undefined
    try {
      const config = await getLimits()
      if (signal.aborted) return
      // Let an in-flight reservation return its ID so a stop can release it on the server.
      const session = item.id
        ? await api<UploadSession>('/uploads/' + item.id, { signal })
        : await api<UploadSession>('/uploads', { method: 'POST', body: { filename: item.name, sizeBytes: item.size, folderId: item.folderId, fingerprint: item.fingerprint } })
      item.id = session.uploadId || session.id
      item.confirmed = session.confirmedBytes
      persist()
      if (session.taskId) { markProcessing(item, session); return }
      if (signal.aborted) return
      const received = new Set(session.receivedParts.map(part => typeof part === 'number' ? part : part.partNumber))
      const count = Math.ceil(file.size / session.chunkSize)
      const queue = Array.from({ length: count }, (_, index) => index).filter(index => !received.has(index))
      const started = Date.now()
      const baseline = item.confirmed
      async function consume() {
        while (!signal.aborted && queue.length) {
          const index = queue.shift()!
          const blob = file!.slice(index * session.chunkSize, (index + 1) * session.chunkSize, 'application/octet-stream')
          const checksum = await digest(blob)
          if (signal.aborted) return
          const result = await api<UploadSession>('/uploads/' + item.id + '/parts/' + index, { method: 'PUT', body: blob, signal, headers: { 'X-Chunk-SHA256': checksum } })
          item.confirmed = Math.max(item.confirmed, result?.confirmedBytes ?? Math.min(item.size, item.confirmed + blob.size))
          item.speed = (item.confirmed - baseline) * 1000 / Math.max(1, Date.now() - started)
          persist()
        }
      }
      await Promise.all(Array.from({ length: Math.min(config.chunkConcurrency, queue.length) }, consume))
      if (signal.aborted) return
      // Completion is transactional. Keep its response to resolve a concurrent stop.
      const complete = await api<{ taskId: string; videoId: string }>('/uploads/' + item.id + '/complete', { method: 'POST' })
      markProcessing(item, complete)
    } catch (error) {
      if (!signal.aborted) {
        controller.abort()
        item.status = 'failed'
        item.error = errorText(error)
        if (error instanceof Error && 'status' in error && (error.status === 404 || error.status === 410)) item.id = undefined
      }
    } finally {
      if (controllers.get(item.key) === controller) controllers.delete(item.key)
      item.speed = 0
      persist()
      pump()
    }
  }
  function pause(item: UploadItem) {
    controllers.get(item.key)?.abort()
    item.status = 'paused'
    item.speed = 0
    persist()
  }
  function resume(item: UploadItem) {
    if (cancelling.has(item.key)) return
    item.status = files.has(item.key) ? 'waiting' : 'missing'
    persist()
    pump()
  }
  async function reconnect(item: UploadItem, file: File) {
    if (file.size !== item.size || await fingerprint(file) !== item.fingerprint) throw new Error('所选文件与原文件不匹配。')
    files.set(item.key, file)
    resume(item)
  }
  async function cancelBatch(keys: string[]) {
    const version = sessionVersion
    const selection = new Set(keys)
    const batch = items.value.filter(item => selection.has(item.key) && !cancelling.has(item.key)
      && item.status !== 'processing' && item.status !== 'cancelled')
    // Mark and pause the whole selection before the first asynchronous request.
    for (const item of batch) {
      cancelling.add(item.key)
      pause(item)
    }
    const results = await Promise.allSettled(batch.map(async item => {
      try {
        await inFlight.get(item.key)
        if (version !== sessionVersion || item.status === 'processing') return
        if (item.id) {
          try { await api('/uploads/' + item.id, { method: 'DELETE' }) }
          catch (error) {
            if (!(error instanceof ApiError) || ![404,409,410].includes(error.status)) throw error
            if (error.status === 409) {
              if (error.code !== 'UPLOAD_NOT_OPEN') throw error
              const session = await api<UploadSession>('/uploads/' + item.id)
              if (session.taskId) { markProcessing(item, session); return }
            }
          }
        }
        item.status = 'cancelled'
        item.error = undefined
        files.delete(item.key)
      } catch (error) {
        item.error = errorText(error)
        throw error
      } finally {
        cancelling.delete(item.key)
        persist()
      }
    }))
    const failed = results.find(result => result.status === 'rejected')
    if (failed) throw failed.reason
  }
  function cancel(item: UploadItem) {
    return cancelBatch([item.key])
  }
  function remove(item: UploadItem) {
    if (!['processing', 'cancelled'].includes(item.status)) return
    items.value = items.value.filter(other => item.key !== other.key)
    persist()
  }
  return { items, running, getLimits, restore, detach, add, enqueueBatch, pause, resume, reconnect, cancel, cancelBatch, remove }
})
