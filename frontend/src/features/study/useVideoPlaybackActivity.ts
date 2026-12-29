import { computed, shallowRef, triggerRef, watch, type Ref } from 'vue'
import { api, csrfHeaders } from '../../api/http'
import { trackPlaybackActivity, unrecordedPlayback, type PlaybackRange, type VideoActivity, type PlaybackClock } from './playbackActivity'

const refreshInterval = 60_000

export function useVideoPlaybackActivity(player: Ref<PlaybackClock | undefined>, videoId: () => string | undefined) {
  const observed = shallowRef<PlaybackRange[]>([])
  const saved = shallowRef<VideoActivity>()
  const totalMs = computed(() => saved.value ? saved.value.watchedMs + unrecordedPlayback(observed.value, saved.value) : null)
  let current: { path: string; refresh: (force?: boolean) => void } | undefined

  watch(videoId, (id, _, cleanup) => {
    observed.value = []
    saved.value = undefined
    current = undefined
    if (!id) return

    const controller = new AbortController()
    const path = '/videos/' + id + '/learning-activity'
    let reading = false
    let lastRead = 0
    async function refresh(force = false) {
      if (reading || controller.signal.aborted || (!force && Date.now() - lastRead < refreshInterval)) return
      reading = true
      lastRead = Date.now()
      try {
        const snapshot = await api<VideoActivity>(path, { signal:controller.signal, announceUnauthorized:false })
        if (controller.signal.aborted || !Array.isArray(snapshot?.recentRanges)) return
        observed.value = observed.value.filter(range => range.endMs > snapshot.recentFromMs)
        saved.value = snapshot
      } catch {
        // Recording continues if reading the saved total fails.
      } finally {
        reading = false
      }
    }

    function onFocus() { void refresh() }
    function onOnline() { void refresh(true) }
    current = { path, refresh }
    window.addEventListener('focus', onFocus)
    window.addEventListener('online', onOnline)
    cleanup(() => {
      controller.abort()
      window.removeEventListener('focus', onFocus)
      window.removeEventListener('online', onOnline)
    })
    void refresh()
  }, { immediate:true })

  watch([player, videoId], ([element, id], _, cleanup) => {
    const activity = current
    if (!element || !id || !activity) return
    cleanup(trackPlaybackActivity(element, async ranges => {
      await api(activity.path, { method:'POST', keepalive:true, announceUnauthorized:false, body:{ranges} })
      activity.refresh()
    }, () => { void csrfHeaders().catch(() => {}) }, range => {
      if (activity !== current) return
      const last = observed.value.at(-1)
      if (last && range.endMs<=last.endMs) return
      if (last && last.endMs >= range.startMs) last.endMs = range.endMs
      else observed.value.push(range)
      triggerRef(observed)
    }))
  }, { immediate:true, flush:'post' })

  return totalMs
}
