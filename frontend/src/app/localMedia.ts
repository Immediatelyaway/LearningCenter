import { windowsDesktop } from './windowsDesktop'

interface LocalMediaBridge {
  postMessage(request: Record<string, unknown>): Promise<unknown>
}

export interface PickedLocalMedia {
  key: string
  filename: string
  sizeBytes: number
  durationMs?: number
  index?: number
}

interface DesktopFiles {
  media: PickedLocalMedia[]
  documents: { name: string; type: string; base64: string; index?: number }[]
  skipped: number
}

type LinkedMedia = { localFileKey?: string | null; sizeBytes: number; originalFilename: string }

function bridge(name: 'linguaLocalMedia' | 'linguaLocalFiles' | 'linguaLocalAudio' | 'linguaLocalWaveform' | 'linguaLocalCover' | 'linguaRelinkFolder' | 'linguaDirectFolder' = 'linguaLocalMedia') {
  if (windowsDesktop && (name === 'linguaLocalMedia' || name === 'linguaLocalAudio' || name === 'linguaLocalCover' || name === 'linguaRelinkFolder' || name === 'linguaDirectFolder')) return windowsDesktop
  return (window as Window & { webkit?: { messageHandlers?: Record<string, LocalMediaBridge> } })
    .webkit?.messageHandlers?.[name]
}

export const desktopLocalMedia = Boolean(bridge())
export const desktopLocalFiles = Boolean(bridge('linguaLocalFiles'))
export async function localRecognitionDuration(account:string, video:LinkedMedia) {
  const ms = await bridge('linguaLocalAudio')?.postMessage({
    action:'recognitionDuration', account, key:video.localFileKey, sizeBytes:video.sizeBytes,
  })
  return typeof ms==='number' && Number.isSafeInteger(ms) && ms>0 ? ms : 0
}

export async function authorizeLocalRecognition(account:string, video:LinkedMedia) {
  const allowed = await bridge('linguaLocalAudio')?.postMessage({
    action:'authorizeRecognition', account, key:video.localFileKey, sizeBytes:video.sizeBytes,
  })
  if (allowed!==true) throw new Error('请重新关联本地视频后再识别。')
}

export const desktopAudioExcerpt = Boolean(bridge('linguaLocalAudio'))
const isLocalUrl = (url: unknown): url is string =>
  typeof url==='string' && ((!!windowsDesktop && /^\/api\/v1\/desktop-media\/[a-f0-9-]{36}$/i.test(url)) || /^http:\/\/127\.0\.0\.1:\d+\/[\da-f-]+$/i.test(url))

export async function pickLocalMedia(account: string) {
  return await bridge()?.postMessage({ action:'pick', account }) as PickedLocalMedia[] | undefined
}

// Only the native paste command can issue a one-use token. Never send file paths or media bytes.
export function onDesktopFilePaste(accept: (token: string) => boolean) {
  function receive(event: Event) {
    if (!desktopLocalFiles || event.defaultPrevented || !(event instanceof CustomEvent)) return
    const token = event.detail?.token
    if (typeof token === 'string' && token && accept(token)) event.preventDefault()
  }
  window.addEventListener('lingua-desktop-files', receive)
  return () => window.removeEventListener('lingua-desktop-files', receive)
}

export async function readDesktopFiles(account: string, token?: string) {
  const native = bridge('linguaLocalFiles')
  if (!native) throw new Error('请升级桌面版以直接添加本地文件。')
  const batch = await native.postMessage(token ? { action:'paste', account, token } : { action:'pick', account }) as DesktopFiles
  const documents = batch.documents.map(({name,type,base64,index}) => {
    const binary = atob(base64)
    const bytes = new Uint8Array(binary.length)
    for (let i=0; i<binary.length; i++) bytes[i] = binary.charCodeAt(i)
    return Object.assign(new File([bytes],name,{type}),{index})
  })
  return { media:batch.media, documents, skipped:batch.skipped }
}

export async function openLocalMedia(account: string, video: LinkedMedia, action: 'playback' | 'find' | 'relink' | 'compatiblePlayback') {
  if (!video.localFileKey) return undefined
  const url = await bridge()?.postMessage({
    action, account, key:video.localFileKey, sizeBytes:video.sizeBytes, filename:video.originalFilename,
  })
  return isLocalUrl(url) || (typeof url==='string' && /^http:\/\/127\.0\.0\.1:\d+\/[\da-f-]+\/index\.m3u8$/i.test(url)) ? url : undefined
}

export const desktopFolderRelink = Boolean(bridge('linguaRelinkFolder'))

export const desktopDirectFolder = Boolean(bridge('linguaDirectFolder'))

export async function relinkFolder(account:string, files:unknown, directory:unknown, direct=false) {
  const native=bridge(direct?'linguaDirectFolder':'linguaRelinkFolder')
  if (!native || !Array.isArray(files)) throw new Error('请在新版桌面应用中打开这个对话。')
  const entries=files.map(({key,filename,sizeBytes})=>({key:String(key),filename:String(filename),sizeBytes:Number(sizeBytes)}))
  const result=await native.postMessage({action:'relinkFolder',account,files:entries,directory:(!windowsDesktop || direct) && typeof directory==='string'?directory:''}) as {linked:number;skipped:number[]}|null
  if (result===null) return null
  const count=result?.linked
  if (typeof count!=='number' || !Number.isInteger(count) || count<0 || count>files.length) throw new Error('本地匹配结果无效。')
  if (!Array.isArray(result.skipped) || result.skipped.length>10 || !result.skipped.every(i=>Number.isInteger(i) && i>=0 && i<files.length)) throw new Error('本地匹配明细无效。')
  return [count,...result.skipped].join(',')
}

export const desktopCover = Boolean(bridge('linguaLocalCover'))

export async function readLocalCover(account: string, key: string, sizeBytes: number) {
  const jpeg = await bridge('linguaLocalCover')?.postMessage({action:'firstFrame',account,key,sizeBytes})
  return typeof jpeg==='string' && jpeg.length ? 'data:image/jpeg;base64,' + jpeg : undefined
}

export async function localWaveform(account: string, video: LinkedMedia) {
  const native = bridge('linguaLocalWaveform')
  if (!native || !video.localFileKey) return
  const peaks = await native.postMessage({
    action:'waveform', account, key:video.localFileKey, sizeBytes:video.sizeBytes, filename:video.originalFilename,
  })
  if (!Array.isArray(peaks) || !peaks.length || peaks.length > 32_000 || !peaks.every(Number.isFinite)) {
    throw new Error('无法读取本地波形。')
  }
  return peaks as number[]
}

export async function extractLocalAudio(account: string, video: LinkedMedia, startMs: number, endMs: number) {
  const native = bridge('linguaLocalAudio')
  if (!native || !video.localFileKey) throw new Error('请使用支持音轨截取的映语桌面版。')
  const url = await native.postMessage({
    action:'extractAudio', account, key:video.localFileKey, sizeBytes:video.sizeBytes, filename:video.originalFilename,
    startMs, endMs,
  })
  if (!isLocalUrl(url)) throw new Error('无法读取桌面端截取的音轨。')
  try {
    const response = await fetch(url)
    if (!response.ok) throw new Error('无法读取桌面端截取的音轨。')
    const audio = await response.blob()
    return new File([audio],'excerpt.m4a',{type:'audio/mp4'})
  } finally {
    void native.postMessage({action:'releaseAudio',account,url}).catch(()=>{})
  }
}
