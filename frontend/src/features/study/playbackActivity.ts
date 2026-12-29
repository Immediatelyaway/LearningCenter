export type PlaybackRange = { startMs: number; endMs: number }

export type VideoActivity = { watchedMs: number; recentFromMs: number; recentRanges: PlaybackRange[] }

const maxRangeMs = 30_000
const maxSampleGapMs = 5_000
const timerToleranceMs = 80

// Measure confirmed movement in wall-clock time. A change of 2 seconds at 2× speed counts as 1 second.
export function createPlaybackSampler() {
  let anchor: { at: number; position: number; rate: number } | undefined

  function start(at: number, position: number, rate: number) {
    anchor = { at, position, rate }
  }

  function sample(at: number, position: number): PlaybackRange | undefined {
    if (!anchor || at <= anchor.at) return
    const before = anchor
    start(at, position, before.rate)
    const elapsed = at - before.at
    const movement = (position - before.position) * 1000 / before.rate
    if (!Number.isFinite(movement) || movement <= 0 || elapsed > maxSampleGapMs || movement > elapsed + timerToleranceMs) return
    const duration = Math.round(Math.abs(elapsed - movement) <= timerToleranceMs ? elapsed : Math.min(elapsed, movement))
    return duration ? { startMs: before.at, endMs: before.at + duration } : undefined
  }

  return { start, sample, reset: () => { anchor = undefined } }
}

// Both inputs are in start order. Keep the current session live without double counting
// intervals that the server has received from this player or another tab.
export function unrecordedPlayback(observed: PlaybackRange[], saved: VideoActivity) {
  let extra = 0
  let index = 0
  for (const range of observed) {
    let cursor = Math.max(range.startMs, saved.recentFromMs)
    if (cursor >= range.endMs) continue
    while (index < saved.recentRanges.length && saved.recentRanges[index].endMs <= cursor) index++
    while (index < saved.recentRanges.length && saved.recentRanges[index].startMs < range.endMs) {
      const recorded = saved.recentRanges[index]
      extra += Math.max(0, recorded.startMs - cursor)
      cursor = Math.max(cursor, recorded.endMs)
      if (cursor >= range.endMs) break
      index++
    }
    extra += Math.max(0, range.endMs - cursor)
  }
  return extra
}

export type PlaybackClock = Pick<HTMLMediaElement,'currentTime'|'playbackRate'|'paused'|'ended'|'seeking'|'readyState'> & EventTarget

export function trackPlaybackActivity(player: PlaybackClock, publish: (ranges: PlaybackRange[]) => Promise<unknown>,
                                      prepare: () => void, onRange?: (range: PlaybackRange) => void) {
  const sampler = createPlaybackSampler()
  const now = () => Math.round(performance.timeOrigin + performance.now())
  let pending: PlaybackRange[] = []
  let sending = 0
  let flushAfterFlight = false
  let retryAfterReconnect = false
  let lastSend = now()
  let running = false
  let disposed = false

  function collect() {
    if (!running || player.seeking) return
    const range = sampler.sample(now(), player.currentTime)
    if (!range) return
    onRange?.({ ...range })
    const last = pending.at(-1)
    if (last?.endMs === range.startMs && range.endMs - last.startMs <= maxRangeMs) last.endMs = range.endMs
    else pending.push(range)
    if (pending.length > 128) pending.shift()
  }

  function flush(force = false) {
    if (sending >= (force ? 2 : 1)) {
      if (force && pending.length) flushAfterFlight = true
      return
    }
    const at = now()
    pending = pending.filter(range => range.startMs >= at - 8 * 60_000).slice(-128)
    if (!pending.length) return
    lastSend = at
    const batch = pending.splice(0, 64)
    sending++
    void publish(batch).catch(() => {
      if (!disposed) pending = [...batch, ...pending].slice(-128)
    }).finally(() => {
      sending--
      const retry = retryAfterReconnect && sending === 0
      if (retry) retryAfterReconnect = false
      if (flushAfterFlight || retry) {
        flushAfterFlight = false
        flush(true)
      }
    })
    if (force && pending.length) flush(true)
  }

  function update() {
    collect()
    if (now() - lastSend >= (pending.length >= 32 ? 1000 : 10_000)) flush()
  }

  function start() {
    if (player.paused || player.seeking || player.ended || running) return
    prepare()
    running = true
    sampler.start(now(), player.currentTime, player.playbackRate)
  }

  function stop() {
    collect()
    running = false
    sampler.reset()
    flush(true)
  }

  function rateChange() {
    if (!running) return
    collect()
    sampler.start(now(), player.currentTime, player.playbackRate)
  }

  function visibility() {
    if (document.visibilityState !== 'hidden') return
    collect()
    flush(true)
  }

  function reconnect() {
    collect()
    retryAfterReconnect = sending > 0
    flush(true)
  }

  const events = {
    playing: start, seeked: start, timeupdate: update, seeking: stop,
    waiting: stop, pause: stop, ended: stop, emptied: stop, ratechange: rateChange,
  }
  for (const [name, handler] of Object.entries(events)) player.addEventListener(name, handler, true)
  document.addEventListener('visibilitychange', visibility)
  window.addEventListener('pagehide', stop)
  window.addEventListener('pageshow', start)
  window.addEventListener('online', reconnect)
  if (player.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) start()

  return () => {
    stop()
    disposed = true
    for (const [name, handler] of Object.entries(events)) player.removeEventListener(name, handler, true)
    document.removeEventListener('visibilitychange', visibility)
    window.removeEventListener('pagehide', stop)
    window.removeEventListener('pageshow', start)
    window.removeEventListener('online', reconnect)
  }
}
