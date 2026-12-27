import { api, query } from '../../api/http'
import type { Page } from '../../types/model'

export const ratings = [
  { value:'AGAIN', label:'忘记了' }, { value:'HARD', label:'有点难' },
  { value:'GOOD', label:'记得' }, { value:'EASY', label:'很熟悉' },
] as const
export type Rating = typeof ratings[number]['value']
export const sources = [
  { value:'WORD', label:'单词' }, { value:'PHRASE', label:'短语' }, { value:'LINE', label:'台词' },
] as const
export type Source = typeof sources[number]['value']
export interface Candidate { id:string; text:string; detail:string|null }
export interface Snapshot {
  kind:'WORD'|'CONTEXT'|'SENTENCE'
  prompt:string; definition:string; learningText:string; nativeText:string; language:string
  videoId?:string; videoTitle?:string; trackId?:string; startMs?:number; endMs?:number
}
export interface Card {
  id:string; snapshot:Snapshot; videoAvailable:boolean; playable:boolean; localPlayable?:boolean
  status:'ACTIVE'|'PAUSED'; revision:number; dueAt:string; lastReviewedAt:string|null
  intervals:Record<Rating,number>
  state:{ reviews:number; lapses:number; streak:number; intervalMinutes:number }
}
export interface ReviewEvent { id:string; itemId:string; rating:Rating; snapshot:Snapshot; reviewedAt:string; nextDueAt:string }
export interface Overview {
  date:string; answered:number; distinctCards:number; due:number; active:number; paused:number
  nextDueAt:string|null; midnight:string
}
export interface Day { date:string; again:number; hard:number; good:number; easy:number; watchedMs:number }
export interface Report { overview:Overview; days:Day[]; upcoming:{ date:string; count:number }[] }
export const zone = () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
export function dailyGoal(value:unknown) {
  return typeof value==='number' && Number.isInteger(value) && value>=1 && value<=200 ? value : 10
}
export function interval(minutes:number) {
  if (minutes < 60) return minutes + ' 分钟'
  if (minutes < 1440) return +(minutes/60).toFixed(1) + ' 小时'
  return +(minutes/1440).toFixed(1) + ' 天'
}
export function localTime(value:string) {
  const d = new Date(value)
  return d.toLocaleString('zh-CN', { month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit',hour12:false })
}
export function prompt(snapshot:Snapshot) {
  return snapshot.kind==='WORD' ? snapshot.prompt : snapshot.learningText || snapshot.nativeText || snapshot.prompt
}
export function kindOf(snapshot:Snapshot) {
  return snapshot.kind!=='WORD' ? '台词' : snapshot.prompt.trim().includes(' ') ? '短语' : '单词'
}
export const reviewApi = {
  overview:(signal:AbortSignal) => api<Overview>('/review/overview'+query({timeZone:zone()}),{signal}),
  progress:(signal:AbortSignal) => api<Report>('/review/progress'+query({timeZone:zone()}),{signal}),
  due:(signal:AbortSignal) => api<Page<Card>>('/review/due'+query({size:20,timeZone:zone()}),{signal}),
  items:(status:Card['status'],page:number,signal:AbortSignal,q='') =>
    api<Page<Card>>('/review/items'+query({status,page,size:20,timeZone:zone(),q}),{signal}),
  history:(page:number,signal:AbortSignal,filters:{q:string;rating:Rating|'';day:string}) =>
    api<Page<ReviewEvent>>('/review/history'+query({page,size:20,timeZone:zone(),...filters}),{signal}),
  answer:(card:Card,rating:Rating,key:string) =>
    api<ReviewEvent>('/review/items/'+card.id+'/answer',{method:'POST',headers:{'Idempotency-Key':key},body:{rating,revision:card.revision}}),
  status:(card:Card,status:Card['status']) =>
    api<Card>('/review/items/'+card.id,{method:'PATCH',body:{status,revision:card.revision}}),
  choices:(kind:Source,q:string,page:number,signal:AbortSignal) =>
    api<Page<Candidate> & {counts:Partial<Record<Source,number>>}>('/review/favorites'+query({kind,q,page}),{signal}),
  enrollBatch:(groups:{kind:Source;ids:string[]}[]) =>
    api<{added:number}>('/review/favorites/batch',{method:'POST',body:groups}),
  enroll:(kind:Source,ids:string[]) =>
    api<{added:number}>('/review/favorites',{method:'POST',body:{kind,ids}}),
}
