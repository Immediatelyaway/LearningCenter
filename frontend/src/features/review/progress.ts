import type { Day } from './review'

export const answers = (day:Day) => day.again+day.hard+day.good+day.easy
export function studyTime(ms:number) {
  if (!ms) return '0 分钟'
  if (ms < 60000) return '不足 1 分钟'
  const minutes=Math.floor(ms/60000)
  return minutes<60 ? minutes+' 分钟' : Math.floor(minutes/60)+' 小时'+(minutes%60 ? ' '+minutes%60+' 分钟':'')
}

export function summarize(days:Day[]) {
  let streak=0,count=0,again=0,hard=0,good=0,easy=0,watched=0
  for (const day of days) {
    count+=answers(day)
    again+=day.again
    hard+=day.hard
    good+=day.good
    easy+=day.easy
    watched+=day.watchedMs
  }
  // Today can still be completed, so retain an unbroken streak ending yesterday.
  for (const day of [...days].reverse()) {
    if (answers(day)>0) streak++
    else if (day!==days.at(-1)) break
  }
  return {streak,count,again,hard,good,easy,watched}
}
