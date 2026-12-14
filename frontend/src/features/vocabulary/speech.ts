import { ref } from 'vue'

export const pronunciationBusy = ref(false)
const polishedVoices = /natural|enhanced|premium|neural|google|samantha|ava|allison|susan|daniel|karen|moira|tingting|mei-jia/i
const specialtyVoices = /albert|bad news|bahh|bells|boing|bubbles|cellos|deranged|hysterical|good news|jester|junior|organ|superstar|trinoids|whisper|wobble|zarvox/i

function chooseVoice(voices: SpeechSynthesisVoice[], locale: string) {
  const language = locale.toLowerCase().split('-')[0]
  const candidates = voices.filter(voice => voice.lang.toLowerCase().split('-')[0] === language && !specialtyVoices.test(voice.name))
  const score = (voice: SpeechSynthesisVoice) => Number(voice.lang.toLowerCase() === locale.toLowerCase()) * 4
    + Number(polishedVoices.test(voice.name)) * 3 + Number(voice.default)
  return candidates.sort((first, second) => score(second) - score(first))[0]
}

function playRecording(source: string, signal?: AbortSignal) {
  signal?.throwIfAborted()
  const audio = new Audio(source)
  return new Promise<void>((resolve, reject) => {
    const timer = window.setTimeout(() => finish(false), 12_000)
    const finish = (completed: boolean) => {
      window.clearTimeout(timer)
      signal?.removeEventListener('abort', cancel)
      audio.onended = audio.onerror = null
      if (completed) resolve()
      else { audio.pause(); reject(new Error('词汇录音不可用')) }
    }
    const cancel = () => { audio.pause(); finish(true) }
    signal?.addEventListener('abort', cancel, { once:true })
    audio.onended = () => finish(true)
    audio.onerror = () => finish(false)
    void audio.play().catch(() => finish(false))
  })
}

function playVoice(text: string, locale: string, signal?: AbortSignal) {
  signal?.throwIfAborted()
  if (!('speechSynthesis' in window)) throw new Error('当前浏览器没有可用的发音服务。')
  const synth = window.speechSynthesis
  const utterance = new SpeechSynthesisUtterance(text)
  const voice = chooseVoice(synth.getVoices(), locale)
  if (voice) utterance.voice = voice
  utterance.lang = voice?.lang || locale
  utterance.rate = 0.9
  return new Promise<void>((resolve, reject) => {
    const finish = (completed: boolean) => {
      window.clearTimeout(timer)
      signal?.removeEventListener('abort', cancel)
      utterance.onend = utterance.onerror = null
      if (completed) resolve()
      else reject(new Error('当前浏览器未能播放发音。'))
    }
    const cancel = () => { finish(true); synth.cancel() }
    const timer = window.setTimeout(() => { finish(false); synth.cancel() }, 20_000)
    signal?.addEventListener('abort', cancel, { once:true })
    utterance.onend = () => finish(true)
    utterance.onerror = () => finish(false)
    synth.speak(utterance)
  })
}

export async function speak(text: string, language: string, source?: string, preference = 'US', signal?: AbortSignal) {
  if (pronunciationBusy.value || !text.trim()) return
  pronunciationBusy.value = true
  try {
    if(import.meta.env.MODE==='apple') {
      const {invoke}=await import('../../local/runtime')
      await invoke('speak',{word:text,locale:preference})
      return
    }
    if (source) {
      try {
        const url = new URL(source, window.location.origin)
        if (url.protocol === 'https:' || url.origin === window.location.origin) {
          await playRecording(url.href, signal)
          return
        }
      } catch { /* Use a matching browser voice if the recording is unavailable. */ }
    }
    const locale = language.toLowerCase().split('-')[0] === 'en'
      ? (preference === 'UK' ? 'en-GB' : 'en-US') : language
    await playVoice(text, locale, signal)
  } finally {
    pronunciationBusy.value = false
  }
}
