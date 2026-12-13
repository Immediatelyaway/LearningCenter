import { localWaveform } from '../../app/localMedia'
import type { Video } from '../../types/model'

// Uploaded resources normally have server peaks. Older desktop builds only expose playback.
// Bound the fallback decoder so that opening a large recording cannot exhaust the web view.
export async function readWaveform(video: Video, url: string, account: string | undefined, signal: AbortSignal) {
  const limit = 64 * 1024 * 1024
  const canDecode = video.durationMs && video.durationMs <= 30 * 60_000 && video.sizeBytes <= limit
  if (video.localFileKey && account) {
    try {
      const native = await localWaveform(account, video)
      if (native) return native
    } catch (error) {
      // WebKit can still decode some linked files rejected by AVAudioFile.
      if (!canDecode) throw error
    }
    signal.throwIfAborted()
  }
  if (!canDecode) {
    throw new Error(video.localFileKey ? '请升级桌面版以读取长音频波形。' : '暂无波形数据，仍可拖动定位。')
  }
  const response = await fetch(url, { signal })
  if (!response.ok || Number(response.headers.get('Content-Length')) > limit) throw new Error('无法读取波形数据。')
  const file = await response.arrayBuffer()
  signal.throwIfAborted()
  const audio = await new OfflineAudioContext(1, 1, 8000).decodeAudioData(file)
  signal.throwIfAborted()
  const stride = Math.max(Math.ceil(audio.sampleRate / 40), Math.ceil(audio.length / 32000))
  const peaks = new Array<number>(Math.ceil(audio.length / stride)).fill(0)
  for (let channel = 0; channel < audio.numberOfChannels; channel++) {
    const samples = audio.getChannelData(channel)
    for (let bin = 0; bin < peaks.length; bin++) {
      let peak = peaks[bin]
      const end = Math.min(samples.length, (bin + 1) * stride)
      for (let i = bin * stride; i < end; i++) peak = Math.max(peak, Math.abs(samples[i]))
      peaks[bin] = Math.min(1, peak)
    }
  }
  return peaks
}
