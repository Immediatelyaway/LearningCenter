import { onBeforeUnmount, ref } from 'vue'
import { api } from '../api/http'
import { desktopLocalMedia, openLocalMedia } from '../app/localMedia'
import { useSession } from '../stores/session'
import type { Video } from '../types/model'

interface Excerpt { key: string; videoId: string; startMs: number; endMs: number }

export function canPlayExcerpt(item:{playable:boolean;localPlayable?:boolean}) {
  return item.playable || (!!item.localPlayable && desktopLocalMedia)
}

export function useMediaExcerpt(onError: (error: unknown) => void) {
  const session=useSession()
  async function resolveUrl(id:string,signal:AbortSignal) {
    const source=await api<{url?:string | null;localFileKey?:string | null}>('/videos/'+id+'/playback',{signal})
    if (!source.localFileKey || source.url) return source.url
    const account=session.user?.id
    if (!desktopLocalMedia || !account) throw new Error('请在保存该文件的桌面版中播放原声。')
    const video=await api<Video>('/videos/'+id,{signal})
    signal.throwIfAborted()
    if (account!==session.user?.id || video.localFileKey!==source.localFileKey) throw new Error('文件关联已变更，请重新打开。')
    const url=await openLocalMedia(account,video,'playback')
    if (!url) throw new Error('请打开来源资源，重新定位本地文件。')
    return url
  }
  const audio = ref<HTMLAudioElement>()
  const preview = ref<{ key: string; url: string; start: number; end: number }>()
  const audioLoading = ref('')
  const readyToPlay = ref(false)
  let request: AbortController | undefined
  let cutoff: ReturnType<typeof setTimeout> | undefined

  function clearCutoff() {
    if (cutoff !== undefined) clearTimeout(cutoff)
    cutoff = undefined
  }

  function stopAudio() {
    request?.abort()
    clearCutoff()
    audio.value?.pause()
    preview.value = undefined
    audioLoading.value = ''
    readyToPlay.value = false
  }

  async function playExcerpt({ key, videoId, startMs, endMs }: Excerpt) {
    if (preview.value?.key === key && readyToPlay.value) {
      await startAudio()
      return
    }
    const toggled = audioLoading.value === key || preview.value?.key === key
    stopAudio()
    if (toggled) return
    const pending = new AbortController()
    request = pending
    audioLoading.value = key
    try {
      const url = await resolveUrl(videoId,pending.signal)
      if (pending.signal.aborted) return
      if (!url) throw new Error('该视频的原声暂不可用')
      preview.value = { key, url, start: startMs / 1000, end: endMs / 1000 }
    } catch (error) {
      if (!pending.signal.aborted) onError(error)
    } finally {
      if (!pending.signal.aborted) audioLoading.value = ''
    }
  }

  function prepareAudio() {
    if (!preview.value || !audio.value) return
    if (audio.value.duration <= preview.value.start) {
      audioError()
      return
    }
    if (Math.abs(audio.value.currentTime - preview.value.start) > .01) {
      audio.value.currentTime = preview.value.start
    } else void startAudio()
  }

  async function startAudio() {
    const item = preview.value
    const element = audio.value
    if (!item || !element) return
    readyToPlay.value = false
    try { await element.play() }
    catch (error) {
      if (preview.value === item) {
        if (error instanceof DOMException && error.name==='NotAllowedError') {
          readyToPlay.value = true
          return
        }
        stopAudio()
        onError(new Error('这段原声暂不可播放'))
      }
    }
  }

  function limitAudio() {
    if (preview.value && audio.value && audio.value.currentTime >= preview.value.end - .015) stopAudio()
  }

  function followPlayback() {
    clearCutoff()
    if (!audio.value || !preview.value || audio.value.paused) return
    const left = (preview.value.end - audio.value.currentTime) * 1000 / audio.value.playbackRate
    if (left <= 15) stopAudio()
    else cutoff = setTimeout(() => {
      limitAudio()
      followPlayback()
    }, left)
  }

  function audioError() {
    if (!preview.value) return
    stopAudio()
    onError(new Error('这段原声暂不可播放'))
  }

  onBeforeUnmount(stopAudio)
  return { audio, preview, audioLoading, readyToPlay, stopAudio, playExcerpt, prepareAudio, startAudio, limitAudio,
    followPlayback, clearCutoff, audioError }
}
