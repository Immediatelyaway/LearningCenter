import { describe, expect, it, vi } from 'vitest'
import { createPlaybackSampler, trackPlaybackActivity, unrecordedPlayback } from '../../src/features/study/playbackActivity'

describe('playback activity sampling', () => {
  it('uses elapsed time at different playback speeds', () => {
    const sampler = createPlaybackSampler()
    sampler.start(1000, 0, 2)
    expect(sampler.sample(1250, .5)).toEqual({ startMs:1000, endMs:1250 })
    sampler.start(1250, .5, .5)
    expect(sampler.sample(1500, .625)).toEqual({ startMs:1250, endMs:1500 })
  })

  it('does not convert a pause, seek or stalled media into viewing time', () => {
    const sampler = createPlaybackSampler()
    sampler.start(1000, 0, 1)
    expect(sampler.sample(1250, 0)).toBeUndefined()
    expect(sampler.sample(1500, 20)).toBeUndefined()
    sampler.reset()
    expect(sampler.sample(2000, 20)).toBeUndefined()
    sampler.start(2000, 20, 1)
    expect(sampler.sample(2200, 20.2)).toEqual({ startMs:2000, endMs:2200 })
  })

  it('drops suspended gaps and counts only the observed part of a buffering gap', () => {
    const sampler = createPlaybackSampler()
    sampler.start(1000, 4, 1)
    expect(sampler.sample(2000, 4.2)).toEqual({ startMs:1000, endMs:1200 })
    expect(sampler.sample(12000, 14.2)).toBeUndefined()
    expect(sampler.sample(12300, 14.5)).toEqual({ startMs:12000, endMs:12300 })
  })
})

describe('video duration reconciliation', () => {
  it('adds only observed time missing from the saved total', () => {
    const observed = [
      { startMs:-900, endMs:100 },
      { startMs:200, endMs:400 },
      { startMs:450, endMs:900 },
      { startMs:1000, endMs:1100 },
    ]
    const snapshot = {
      watchedMs:1400,
      recentFromMs:0,
      recentRanges:[
        { startMs:0, endMs:20 },
        { startMs:30, endMs:500 },
        { startMs:530, endMs:600 },
        { startMs:700, endMs:1200 },
      ],
    }
    expect(unrecordedPlayback(observed, snapshot)).toBe(140)
    expect(unrecordedPlayback(observed, { ...snapshot, recentFromMs:1000 })).toBe(0)
  })
})

describe('playback activity delivery', () => {
  it.each([false, true])('retries a failed paused batch when reconnecting (request still pending: %s)', async inFlight => {
    const browser = new EventTarget()
    const media = Object.assign(new EventTarget(), {
      paused:false, seeking:false, ended:false, currentTime:0, playbackRate:1, readyState:3,
    })
    let elapsed = 0
    let reject: (error: Error) => void = () => {}
    const publish = vi.fn().mockImplementationOnce(() => new Promise<void>((_, fail) => { reject = fail }))
      .mockResolvedValue(undefined)
    vi.stubGlobal('window', browser)
    vi.stubGlobal('document', new EventTarget())
    vi.stubGlobal('HTMLMediaElement', { HAVE_FUTURE_DATA:3 })
    vi.stubGlobal('performance', { timeOrigin:1_000, now:() => elapsed })
    const dispose = trackPlaybackActivity(media as unknown as HTMLMediaElement,publish,()=>{})

    try {
      elapsed = 300
      media.currentTime = .3
      media.paused = true
      media.dispatchEvent(new Event('pause'))
      expect(publish).toHaveBeenCalledTimes(1)
      if (!inFlight) {
        reject(new Error('offline'))
        await Promise.resolve()
        await Promise.resolve()
      }
      browser.dispatchEvent(new Event('online'))
      if (inFlight) reject(new Error('offline'))
      await vi.waitFor(() => expect(publish).toHaveBeenCalledTimes(2))
      expect(publish).toHaveBeenLastCalledWith([{ startMs:1000, endMs:1300 }])
    } finally {
      dispose()
      vi.unstubAllGlobals()
    }
  })
})
