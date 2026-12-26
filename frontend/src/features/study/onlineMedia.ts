import { parseTimecode } from './timecode'

export interface TabClip { audio:Blob; ms:number; skipStart:string; skipEnd:string }

export function recognitionWindow(clip:TabClip, videoStart:string) {
  const start = parseTimecode(videoStart)
  const skip = parseTimecode(clip.skipStart)
  const tail = parseTimecode(clip.skipEnd)
  if (start === undefined || skip === undefined || tail === undefined) return
  const duration = clip.ms - skip - tail
  if (duration < 1000 || start + duration > 604800000) return
  return {start, end:start + duration, skip}
}

// Only decorate the platform URL at the point of use. Keep the saved resource identity stable.
export function originalAt(url:string, ms:number | undefined) {
  if (!ms || ms < 1000 || ms > 604800000) return url
  const target = new URL(url)
  const seconds = Math.floor(ms/1000)
  switch (target.hostname) {
    case 'www.bilibili.com':
    case 'www.youtube.com': target.searchParams.set('t',String(seconds)); break
    case 'vimeo.com': target.hash = 't=' + seconds + 's'; break
    default: return url
  }
  return target.href
}
