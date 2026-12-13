import { ref } from 'vue'
import { api, query } from '../../api/http'

export type PlanStatus = 'PLANNED' | 'COMPLETED' | 'CANCELLED'

export interface PlanVideo {
  id:string
  title:string
  durationMs:number | null
  available:boolean
  mediaKind?:'AUDIO' | 'VIDEO' | null
  positionMs:number
  playbackCompleted:boolean
  completed:boolean
}

export interface Edge {from:string;to:string}
export interface LearningPlan {
  dependencies?:Edge[]
  id: string
  parentId: string | null
  title: string
  notes: string
  startDate: string
  dueDate: string
  status: PlanStatus
  progressPercent: number
  videos: PlanVideo[]
  createdAt: string
  updatedAt: string
}

export interface PlanDetail {
  plan: LearningPlan
  children: LearningPlan[]
  branches: Record<string,LearningPlan[]>
  parent: LearningPlan | null
  cancelledAncestor: boolean
  canAddChild: boolean
}

export interface PlanInput {
  dependencies?:Edge[]
  title: string
  notes: string
  startDate: string
  dueDate: string
  videoIds: string[]
}

export interface ActivityDay {
  date: string
  watchedMs: number
  videoCount: number
}

export interface LearningActivity {
  days: ActivityDay[]
  watchedMs: number
  videoCount: number
  activeDays: number
  longestStreak: number
  currentStreak: number
}

const plans = '/learning-plans'
export const planChanges = ref<{ deletedId?: string }>({})

export const readPlans = (from:string, to:string, signal:AbortSignal) =>
  api<LearningPlan[]>(plans+query({ from,to }),{ signal })

export const readPlanDetail = (id:string, signal:AbortSignal) =>
  api<PlanDetail>(plans+'/'+encodeURIComponent(id),{ signal })

export async function createPlan(input:PlanInput & { parentId:string | null }) {
  const saved=await api<LearningPlan>(plans,{ method:'POST',body:input })
  planChanges.value={}
  return saved
}

export async function editPlan(id:string, input:PlanInput) {
  const saved=await api<LearningPlan>(plans+'/'+encodeURIComponent(id),{ method:'PATCH',body:input })
  planChanges.value={}
  return saved
}

export async function appendToChild(child:LearningPlan, ids:string[]) {
  // PATCH replaces membership. Merge with the latest child without rewriting its edges or metadata.
  const {plan}=await readPlanDetail(child.id,new AbortController().signal)
  if(plan.status==='CANCELLED' || plan.parentId!==child.parentId) throw new Error('子计划已变更，请刷新后重试。')
  const videoIds=[...new Set([...plan.videos.map(v=>v.id),...ids])]
  await api(plans+'/'+encodeURIComponent(plan.id),{method:'PATCH',body:{videoIds}})
  planChanges.value={}
}

export async function setVideoCompletion(planId:string, videoId:string, completed:boolean) {
  const saved=await api<PlanDetail>(plans+'/'+encodeURIComponent(planId)+'/videos/'+encodeURIComponent(videoId)+'/completion', {
    method:'PUT',body:{completed},
  })
  planChanges.value={}
  return saved
}

export async function deletePlan(id:string) {
  await api<void>(plans+'/'+encodeURIComponent(id),{ method:'DELETE' })
  planChanges.value={ deletedId:id }
}

export const readActivity = (year:number,timeZone:string,signal:AbortSignal) =>
  api<LearningActivity>('/learning-activity'+query({ year,timeZone }),{ signal })

export const planStatus:Record<PlanStatus,string> = {
  PLANNED:'待完成', COMPLETED:'已完成', CANCELLED:'已取消',
}
export const planStatusOrder:Record<PlanStatus,number> = { PLANNED:0, COMPLETED:1, CANCELLED:2 }

export function coversPlanDate(plan:Pick<LearningPlan,'startDate'|'dueDate'>, date:string) {
  return date>=plan.startDate && date<=plan.dueDate
}

export function groupPlansByParent(plans:LearningPlan[]) {
  const byId=new Map(plans.map(plan=>[plan.id,plan]))
  const groups=new Map<string,{ plan:LearningPlan; schedule:LearningPlan[] }>()
  for (const item of plans) {
    if (item.status==='CANCELLED') continue
    let root=item
    while (root.parentId) {
      const parent=byId.get(root.parentId)
      if (!parent || parent.status==='CANCELLED') break
      root=parent
    }
    if (root.parentId) continue
    const group=groups.get(root.id) ?? { plan:root,schedule:[] }
    group.schedule.push(item)
    groups.set(root.id,group)
  }
  return [...groups.values()]
}

export function withoutPlanBranch(plans:LearningPlan[], deletedId:string) {
  const parents=new Map(plans.map(plan=>[plan.id,plan.parentId]))
  return plans.filter(plan=>{
    for (let id:string|null=plan.id;id;id=parents.get(id) ?? null) {
      if (id===deletedId) return false
    }
    return true
  })
}

export interface VideoDrag {event:PointerEvent;planId:string;videoId:string}

export function directVideos(plan:LearningPlan, children:LearningPlan[]) {
  const grouped=new Set(children.flatMap(child=>child.videos.map(video=>video.id)))
  return plan.videos.filter(video=>!grouped.has(video.id))
}

export function playbackPercent(video:PlanVideo) {
  if (video.playbackCompleted) return 100
  if (!video.durationMs) return 0
  return Math.min(100,Math.max(0,Math.floor(100*video.positionMs/video.durationMs)))
}

export function createsCycle(edges:Edge[],from:string,to:string) {
  const seen=new Set([to])
  for (const node of seen) {
    if (node===from) return true
    for (const edge of edges) if (edge.from===node) seen.add(edge.to)
  }
  return false
}
