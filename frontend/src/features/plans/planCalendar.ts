import { coversPlanDate, planStatusOrder, type LearningPlan } from './plans'

type Entry = Pick<LearningPlan,'id'|'title'|'startDate'|'dueDate'|'status'>
export type CalendarGroup = { plan:Entry; schedule:Entry[] }
type Segment = { plan:Entry; startsWeek:boolean; endsWeek:boolean; span:number }
export function planWeek(week:string[], groups:CalendarGroup[], laneCount=2) {
  const days=week.map(date=>({ date, plans:[] as Entry[], lanes:Array<Segment | null>(laneCount).fill(null) }))
  const ordered=[...groups].sort(({plan:a},{plan:b})=>planStatusOrder[a.status]-planStatusOrder[b.status] ||
    a.startDate.localeCompare(b.startDate) || b.dueDate.localeCompare(a.dueDate) || a.id.localeCompare(b.id))
  for (const { plan,schedule } of ordered) {
    const covered=days.filter(day=>day.date && schedule.some(item=>coversPlanDate(item,day.date)))
    if (!covered.length) continue
    for (const day of covered) day.plans.push(plan)
    const lane=covered[0].lanes.findIndex((_,index)=>covered.every(day=>!day.lanes[index]))
    if (lane<0) continue
    // Give the title the width of each continuous stretch, without covering gaps between child dates.
    for (let first=0;first<covered.length;) {
      let end=first+1
      while (end<covered.length && days.indexOf(covered[end])===days.indexOf(covered[end-1])+1) end++
      for (let index=first;index<end;index++) {
        covered[index].lanes[lane]={ plan,startsWeek:index===first,endsWeek:index===end-1,span:end-first }
      }
      first=end
    }
  }
  return days.map(day=>({ ...day,overflow:day.plans.length-day.lanes.filter(Boolean).length }))
}
