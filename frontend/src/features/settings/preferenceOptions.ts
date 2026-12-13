import { defaultAccent } from '../../app/accent'
import { subtitleLanguage } from '../study/languages'

export const accentOptions = [
  { hex:defaultAccent, name:'黑色' }, { hex:'#514cdf', name:'靛紫' }, { hex:'#2563eb', name:'蓝色' },
  { hex:'#08785d', name:'松绿' }, { hex:'#a63d6c', name:'玫红' }, { hex:'#815430', name:'棕色' },
]

export function subtitlePreferenceLanguages(values: Record<string, unknown>) {
  const source = subtitleLanguage(String(values.recognitionSourceLanguage || values.learningLanguage || ''), 'en')
  const target = subtitleLanguage(String(values.translationTargetLanguage || values.nativeLanguage || ''), 'zh-CN')
  return { source, target }
}

export function preferredStudyLevels(values: Record<string, unknown>): string[] {
  const levels = values.studyLevelCodes
  return Array.isArray(levels) ? levels.filter((code): code is string => typeof code==='string' && !!code.trim()) : []
}

export function playbackDefaults(values: Record<string, unknown>) {
  const volume = typeof values.playbackVolume==='number' ? values.playbackVolume : 100
  return {
    playbackVolume: Number.isFinite(volume) ? Math.max(0,Math.min(100,volume)) : 100,
    resumePlayback: values.resumePlayback !== false,
    videoCaptions: values.videoCaptions !== false,
    followCaptions: values.followCaptions !== false,
  }
}

export function practiceDefaults(values: Record<string, unknown>) {
  const count = typeof values.practiceQuestionCount==='number' ? values.practiceQuestionCount : 10
  return {
    practiceQuestionCount: Number.isInteger(count) && count>=1 && count<=100 ? count : 10,
    practiceJudgeMode: values.practiceJudgeMode === 'AFTER_SUBMIT' ? 'AFTER_SUBMIT' as const : 'IMMEDIATE' as const,
  }
}

export const strengthOptions = [
  { value:'FAST', name:'极速' }, { value:'BALANCED',name:'均衡' }, { value:'PRECISE',name:'精细' },
] as const

export function defaultAgentStrength(values: Record<string, unknown>) {
  return strengthOptions.find(item=>item.value===values.agentStrength)?.value ?? 'BALANCED'
}
