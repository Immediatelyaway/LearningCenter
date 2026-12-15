export interface RecognitionCapabilities {
  audioExcerptEnabled?: boolean
  available: boolean
  testEngineEnabled: boolean
  whisperEnabled: boolean
  whisperModel: string
  providerAsrEnabled: boolean
  agentEnabled?: boolean
  agentModelConfigured?: boolean
  localOllamaUrl?: string
  freeTranslationEnabled?: boolean
  modes: string[]
}

type SpeechEngine = 'WHISPER' | 'OPENAI_ASR'

export interface RecognitionPreferences {
  speechEngine: SpeechEngine
}

export function recognitionPreferences(value: unknown): RecognitionPreferences {
  const setting = (value && typeof value === 'object' ? value : {}) as Partial<RecognitionPreferences>
  return {
    speechEngine: setting.speechEngine === 'OPENAI_ASR' ? 'OPENAI_ASR' : 'WHISPER',
  }
}
