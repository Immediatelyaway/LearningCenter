import { sha256 } from '@noble/hashes/sha2'

self.onmessage = async ({ data }: MessageEvent<{ id: number; blob: Blob }>) => {
  try {
    const bytes = new Uint8Array(await data.blob.arrayBuffer())
    // Safari only exposes SubtleCrypto on HTTPS and loopback.
    const hash = crypto.subtle ? await crypto.subtle.digest('SHA-256', bytes) : sha256(bytes)
    const hex = Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('')
    self.postMessage({ id: data.id, hex })
  } catch {
    self.postMessage({ id: data.id, error: '无法校验文件分片。' })
  }
}
