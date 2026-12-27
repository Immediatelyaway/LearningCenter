export const focusOptions = [
  ['BALANCED','综合提升'], ['VOCABULARY','词汇记忆'], ['LISTENING','精听理解'], ['SPEAKING','口语表达'],
] as const
export type Focus = typeof focusOptions[number][0]
export const taskNames = {
  REVIEW:'到期复习', LISTEN:'音视频练习', LIBRARY:'选择素材',
  PRACTICE:'自我检测', FAVORITES:'复用收藏', WORDS:'积累词汇',
}
export type Action = keyof typeof taskNames
export interface Plan {
  date:string; focus:Focus; minutes:number; ai:boolean; reason:string; videoId:string|null
  steps:{action:Action;minutes:number;instruction:string}[]
  completed?:Action[]
}

export function currentPlan(input:unknown, date:string):Plan|undefined {
  const plan = input as Plan
  if (!plan || plan.date!==date || !Array.isArray(plan.steps) || !plan.steps.length || plan.steps.length>3 ||
    !Number.isInteger(plan.minutes) || plan.minutes<5 || plan.minutes>60 || typeof plan.ai!=='boolean' ||
    (plan.videoId!=null && (typeof plan.videoId!=='string' || !/^[1-9]\d*$/.test(plan.videoId))) ||
    !focusOptions.some(([key])=>key===plan.focus) || !validText(plan.reason) ||
    !plan.steps.every(s=>s && typeof s.action==='string' && Object.prototype.hasOwnProperty.call(taskNames,s.action) &&
      validText(s.instruction) && Number.isInteger(s.minutes) && s.minutes>=1 && s.minutes<=60) ||
    plan.steps.reduce((n,s)=>n+s.minutes,0)!==plan.minutes) return
  const tasks=new Set(plan.steps.map(s=>s.action))
  if (tasks.size!==plan.steps.length || (plan.completed!=null &&
    (!Array.isArray(plan.completed) || plan.completed.length>tasks.size ||
      new Set(plan.completed).size!==plan.completed.length || plan.completed.some(action=>!tasks.has(action))))) return
  return plan
}

function validText(value:unknown) {
  return typeof value==='string' && value.length<=180 && !!value.trim()
}

export function destination(action:Action,videoId:string|null) {
  switch(action) {
    case 'LIBRARY': return '/library'
    case 'PRACTICE': return '/practice'
    case 'WORDS': return '/dictionary'
    case 'FAVORITES': return '/favorites'
    case 'LISTEN': return videoId && /^\d+$/.test(videoId) ? '/study/'+videoId+'?back=/review' : '/library'
    case 'REVIEW': return '/review'
  }
}
