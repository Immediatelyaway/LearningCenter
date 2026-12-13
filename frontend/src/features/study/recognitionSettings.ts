export interface RecognitionCapabilities {
  audioExcerptEnabled?: boolean
  available: boolean
  testEngineEnabled: boolean
  whisperEnabled: boolean
  whisperModel: string
  ocrEnabled: boolean
  ocrLanguages: string[]
  providerAsrEnabled: boolean
  agentEnabled?: boolean
  agentModelConfigured?: boolean
  localOllamaUrl?: string
  freeTranslationEnabled?: boolean
  modes: string[]
}

export const ocrRegions = [
  ['BOTTOM', '画面底部'],
  ['MIDDLE', '画面中部'],
  ['TOP', '画面顶部'],
] as const

export const ocrRates = [1, 2, 4] as const
type OcrRegion = typeof ocrRegions[number][0]
type OcrRate = typeof ocrRates[number]
type SpeechEngine = 'WHISPER' | 'OPENAI_ASR'

export interface RecognitionPreferences {
  speechEngine: SpeechEngine
  ocrLanguage: string
  ocrRegion: OcrRegion
  ocrFps: OcrRate
}

export function recognitionPreferences(value: unknown): RecognitionPreferences {
  const setting = (value && typeof value === 'object' ? value : {}) as Partial<RecognitionPreferences>
  return {
    speechEngine: setting.speechEngine === 'OPENAI_ASR' ? 'OPENAI_ASR' : 'WHISPER',
    ocrLanguage: setting.ocrLanguage === 'zh-CN' ? 'zh-CN' : 'en',
    ocrRegion: ocrRegions.find(([region]) => region === setting.ocrRegion)?.[0] ?? 'BOTTOM',
    ocrFps: ocrRates.find(fps => fps === setting.ocrFps) ?? 2,
  }
}
