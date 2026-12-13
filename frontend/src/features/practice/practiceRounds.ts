import { api, query } from '../../api/http'
import type { Page } from '../../types/model'
import type { PracticeMode, PracticeQuestion } from './practiceQuestions'
import type { PracticeCard, PracticeScope } from './practiceSources'

export type JudgeMode = 'IMMEDIATE' | 'AFTER_SUBMIT'
export type AnswerStatus = 'correct' | 'incorrect' | 'known' | 'unknown' | 'revealed' | 'submitted'
export interface RoundState {
  position: number
  responses: Record<string, string>
  statuses: Record<string, AnswerStatus>
  finished: boolean
}
export interface RoundSummary {
  id: string
  title: string
  judgeMode: JudgeMode
  requested: number
  questionCount: number
  submitted: boolean
  createdAt: string
  updatedAt: string
}
export interface RoundSettings extends PracticeScope {
  modes: PracticeMode[]
  quotas?: Partial<Record<PracticeMode, number>>
  includeLocalMedia?: boolean
}
export interface SavedRound {
  summary: RoundSummary
  settings: RoundSettings
  questions: PracticeQuestion<PracticeCard>[]
  state: RoundState
  revision: number
}
const rounds = '/practice/rounds'
export const listRounds = (page: number, signal: AbortSignal, sort?: string) => api<Page<RoundSummary>>(rounds+query({page,sort}),{signal})
export const getRound = (id: string, signal: AbortSignal) => api<SavedRound>(rounds+'/'+id,{signal})
export const createRound = (
  body: {title:string; judgeMode:JudgeMode; requested:number; settings:RoundSettings; questions:SavedRound['questions']},
  signal: AbortSignal,
) => api<SavedRound>(rounds,{method:'POST',body,signal})
export const drawRound = (body: {title:string; judgeMode:JudgeMode; requested:number; settings:RoundSettings}, signal: AbortSignal) =>
  api<SavedRound>(rounds+'/draw',{method:'POST',body,signal})
export const saveRound = (id: string, revision: number, state: RoundState) =>
  api<SavedRound>(rounds+'/'+id,{method:'PUT',body:{revision,state}})
export const answerLabels: Record<AnswerStatus, string> = {
  correct:'答对', incorrect:'答错', known:'认识', unknown:'不认识', revealed:'看过答案', submitted:'已作答',
}
export const questionLabels: Record<PracticeMode, string> = {
  'en-zh':'英文选中文', 'zh-en':'中文选英文', fill:'首字母填空', self:'认识判断',
  'listen-word':'听单词写单词', 'listen-line':'听台词写句子',
}
