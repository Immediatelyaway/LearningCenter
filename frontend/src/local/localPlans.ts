import { createsCycle, type LearningPlan, type PlanDetail, type PlanInput } from '../features/plans/plans'
import { isPlanDate, shiftDays, todayKey } from '../features/plans/planDates'
import type { Video } from '../types/model'

export type History = Record<string,Record<string,number>>
export function activity(history:History,year:string) {
  const all=new Set<string>()
  const days=Object.entries(history).filter(([date])=>date.startsWith(year+'-')).sort(([a],[b])=>a.localeCompare(b))
    .map(([date,videos])=>{
      Object.keys(videos).forEach(id=>all.add(id))
      return {date,videoCount:Object.keys(videos).length,watchedMs:Object.values(videos).reduce((a,b)=>a+b,0)}
    })
  let longestStreak=0,run=0,last='',watchedMs=0
  for (const day of days) {
    run=last && shiftDays(last,1)===day.date ? run+1 : 1
    last=day.date
    longestStreak=Math.max(longestStreak,run)
    watchedMs+=day.watchedMs
  }
  return {days,watchedMs,videoCount:all.size,activeDays:days.length,longestStreak,currentStreak:last>=shiftDays(todayKey(),-1)?run:0}
}

export interface PlanStore {nextId:number; plans:LearningPlan[]}

export function planRequest(state:PlanStore,media:Video[],path:string,params:URLSearchParams,method:string,
                            patch:Partial<PlanInput>&{parentId?:string|null; completed?:boolean}) {
  const [, ,id, ,videoId]=path.split('/')
  const now=new Date().toISOString()
  const videos=new Map(media.map(v=>[v.id,v]))
  const all=state.plans
  const children=(parent:string)=>all.filter(p=>p.parentId===parent)
  const present=(plan:LearningPlan):LearningPlan=>{
    let progress=0
    const list=plan.videos.map(old=>{
      const item=videos.get(old.id)
      const durationMs=item?.durationMs||old.durationMs, positionMs=item?.positionMs??old.positionMs
      const playbackCompleted=item?.completed??old.playbackCompleted
      const completed=old.completed||playbackCompleted
      progress+=completed ? 1 : durationMs ? Math.min(1,positionMs/durationMs) : 0
      return {...old,available:!!item && item.mediaStatus!=='源文件不可用',durationMs,positionMs,playbackCompleted,completed}
    })
    const done=list.length>0 && list.every(v=>v.completed)
    return {...plan,videos:list,status:done?'COMPLETED':'PLANNED',
      progressPercent:done?100:Math.min(99,Math.floor(progress*100/(list.length||1)))}
  }
  if(method==='GET' && !id) return all.filter(p=>p.startDate<=params.get('to')! && p.dueDate>=params.get('from')!).map(present)
  let plan=all.find(p=>p.id===id)
  if(method==='POST') {
    plan={id:String(state.nextId++),parentId:patch.parentId||null,title:'',notes:'',startDate:'',dueDate:'',
      videos:[],status:'PLANNED',createdAt:now,updatedAt:now,progressPercent:0}
    all.push(plan)
  }
  if(!plan) throw Error('找不到该计划。')
  if(method==='DELETE') {
    const deleted=new Set([id])
    for(const parent of deleted) children(parent).forEach(p=>deleted.add(p.id))
    state.plans=all.filter(p=>!deleted.has(p.id))
    return
  }
  const parent=all.find(p=>p.id===plan.parentId)
  const branches=()=>Object.fromEntries(all.map(p=>[p.id,children(p.id).map(present)]))
  const detail=():PlanDetail=>({plan:present(plan),children:children(plan.id).map(present),branches:branches(),
    parent:parent?present(parent):null,cancelledAncestor:false,canAddChild:true})
  if(method==='GET') return detail()
  if(method==='PUT' && videoId) {
    if(!plan.videos.some(v=>v.id===videoId)) throw Error('此资源已移出计划。')
    let root=plan
    while(root.parentId) root=all.find(p=>p.id===root.parentId)!
    const affected=new Set([root.id])
    for(const key of affected) children(key).forEach(p=>affected.add(p.id))
    for(const p of all.filter(p=>affected.has(p.id))) {
      const video=p.videos.find(v=>v.id===videoId)
      if(video) { video.completed=!!patch.completed;p.updatedAt=now }
    }
    return detail()
  }
  if(method!=='POST' && method!=='PATCH') throw Error('不支持此计划操作。')
  const title=(patch.title??plan.title).trim()
  const startDate=patch.startDate??plan.startDate, dueDate=patch.dueDate??plan.dueDate
  const ids=new Set(patch.videoIds??plan.videos.map(v=>v.id))
  if(!title || !isPlanDate(startDate) || !isPlanDate(dueDate) || dueDate<startDate) throw Error('请检查计划标题和日期。')
  if(plan.parentId && (!parent || parent.startDate>startDate || parent.dueDate<dueDate ||
    [...ids].some(key=>!parent.videos.some(v=>v.id===key)))) throw Error('日期和资源需在父计划范围内。')
  if(children(plan.id).some(child=>child.startDate<startDate||child.dueDate>dueDate||child.videos.some(v=>!ids.has(v.id))))
    throw Error('请先调整超出范围的子计划。')
  const dependencies=patch.dependencies??(plan.dependencies||[]).filter(e=>ids.has(e.from)&&ids.has(e.to))
  for(const edge of dependencies) {
    if (!ids.has(edge.from)||!ids.has(edge.to)||edge.from===edge.to||createsCycle(dependencies,edge.from,edge.to))
      throw Error('路线不能形成循环或引用计划外的资源。')
  }
  const selected=[...ids].map(key=>{
    const prior=plan.videos.find(v=>v.id===key)||parent?.videos.find(v=>v.id===key)
    if(prior) return {...prior}
    const v=videos.get(key)
    if(!v) throw Error('资源不可用，请重新选择。')
    return {id:key,title:v.name,available:true,mediaKind:v.mediaKind,durationMs:v.durationMs,positionMs:v.positionMs,
      playbackCompleted:v.completed,completed:false}
  })
  Object.assign(plan,{title,startDate,dueDate,dependencies,videos:selected,updatedAt:now,notes:patch.notes??plan.notes})
  return present(plan)
}
