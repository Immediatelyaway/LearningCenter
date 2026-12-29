import { api, query } from '../api/http'
import { desktopLocalMedia, openLocalMedia } from '../app/localMedia'
import { useSession } from '../stores/session'
import type { OnlineVideo, Video, Page, Segment } from '../types/model'

interface ClipMedia {
  url?:string|null
  online?:OnlineVideo|null
  title?:string|null
}

export interface ClipSource extends ClipMedia {
  trackId?:string|null
  segmentId?:string|null
  videoId?:string|null
  startMs?:number|null
  endMs?:number|null
}

export function hasClip(source?:ClipSource|null) {
  return !!(source?.videoId || source?.url || source?.online) && source.startMs!=null && source.startMs>=0 &&
    (source.endMs!=null ? source.endMs>source.startMs : !!source.trackId)
}

// Older saved contexts have only a timestamp. Match the actual subtitle, never guess a duration.
export async function clipEnd(source:ClipSource,signal:AbortSignal) {
  if(source.endMs!=null)return source.endMs
  const start=source.startMs!
  const page=await api<Page<Segment>>('/subtitle-tracks/'+encodeURIComponent(source.trackId!)+'/segments'+
    query({fromMs:start,toMs:start+1}),{signal})
  const matches=page.items.filter(row=>row.startMs===start && row.endMs>start)
  const row=matches.find(row=>row.id===source.segmentId || row.resourceId===source.segmentId) ??
    (matches.length===1 ? matches[0] : undefined)
  if(!row)throw new Error('未找到对应字幕，请打开来源视频查看。')
  return row.endMs
}

export function canPlayExcerpt(item:{playable:boolean;localPlayable?:boolean}) {
  return item.playable || (!!item.localPlayable && desktopLocalMedia)
}

export async function resolveClip(id:string, signal:AbortSignal):Promise<ClipMedia> {
  const session=useSession()
  const account=session.user?.id
  const source=await api<ClipMedia & {localFileKey?:string|null}>('/videos/'+id+'/playback',{signal})
  if (!source.localFileKey || source.url) return source
  if (!desktopLocalMedia || !account) {
    if(source.online)return source
    throw new Error('请在保存该文件的桌面版中播放原声。')
  }
  const video=await api<Video>('/videos/'+id,{signal})
  signal.throwIfAborted()
  if (account!==session.user?.id || video.localFileKey!==source.localFileKey) throw new Error('文件关联已变更，请重新打开。')
  try {
    const url=await openLocalMedia(account,video,'playback')
    if (url) return {url,online:video.online,title:video.title}
  } catch(e) {
    if(!video.online)throw e
  }
  if (video.online) return {online:video.online,title:video.title}
  throw new Error('请打开来源资源，重新定位本地文件。')
}
