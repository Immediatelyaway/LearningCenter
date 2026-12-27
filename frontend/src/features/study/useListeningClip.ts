import { onBeforeUnmount, ref, type Ref } from 'vue'
import type { TimeRange } from './ranges'

type ClipOptions = {
  player: Ref<HTMLMediaElement | undefined>
  totalTime: () => number
  ready: () => boolean
  repeatId: Ref<string | undefined>
  setPlaybackPosition: (ms:number) => void
  onError: (error:unknown) => void
}

/** Use the study player for a bounded clip, including after buffering, seeks and rate changes. */
export function useListeningClip({player,totalTime,ready,repeatId,setPlaybackPosition,onError}: ClipOptions) {
  const listeningClip = ref<(TimeRange & { loop:boolean })>()
  let listeningTimer: number | undefined
  function clearListeningTimer() {
    clearTimeout(listeningTimer)
    listeningTimer = undefined
  }
  function stopListening() {
    clearListeningTimer()
    if (!listeningClip.value) return
    listeningClip.value = undefined
    player.value?.pause()
  }
  function playListening(range: TimeRange, loop: boolean) {
    const el = player.value
    const endMs = Math.min(range.endMs, totalTime())
    if (!el || !ready() || !Number.isFinite(range.startMs)
        || !Number.isFinite(endMs) || range.startMs<0 || endMs<=range.startMs) return
    clearListeningTimer()
    repeatId.value = undefined
    listeningClip.value = { startMs:range.startMs, endMs, loop }
    const clip = listeningClip.value
    setPlaybackPosition(range.startMs)
    void el.play().then(checkListeningBoundary).catch(error => {
      if (listeningClip.value !== clip) return
      stopListening()
      onError(error)
    })
  }
  function checkListeningBoundary() {
    clearListeningTimer()
    const el = player.value
    const clip = listeningClip.value
    if (!el || !clip || el.paused || el.seeking || el.readyState < HTMLMediaElement.HAVE_FUTURE_DATA) return
    const remaining = clip.endMs - el.currentTime * 1000
    if (remaining<=0) {
      if (clip.loop) setPlaybackPosition(clip.startMs)
      else stopListening()
      return
    }
    listeningTimer = window.setTimeout(checkListeningBoundary, Math.max(16, remaining / el.playbackRate))
  }

  onBeforeUnmount(stopListening)
  return { listeningClip, stopListening, playListening, clearListeningTimer, checkListeningBoundary }
}
