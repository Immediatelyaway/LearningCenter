const digits = (value:number) => String(value).padStart(2,'0')
const key = (date:Date) => `${String(date.getUTCFullYear()).padStart(4,'0')}-${digits(date.getUTCMonth()+1)}-${digits(date.getUTCDate())}`
const fromKey = (value:string) => new Date(`${value}T00:00:00Z`)
const weekdaysBefore = (value:string) => (fromKey(value).getUTCDay()+6)%7
const fullDate = new Intl.DateTimeFormat('zh-CN',{ dateStyle:'full',timeZone:'UTC' })

export function todayKey() {
  const date=new Date()
  return `${date.getFullYear()}-${digits(date.getMonth()+1)}-${digits(date.getDate())}`
}

export const longDateLabel = (value:string) => fullDate.format(fromKey(value))

export function isPlanDate(value:unknown): value is string {
  if (typeof value!=='string' || !/^\d{4}-\d{2}-\d{2}$/.test(value) || value<'1000-01-01') return false
  const date=fromKey(value)
  return Number.isFinite(date.getTime()) && key(date)===value
}

export function shiftDays(value:string, days:number) {
  const date=fromKey(value)
  date.setUTCDate(date.getUTCDate()+days)
  return key(date)
}

export function shiftMonths(value:string, months:number) {
  const date=fromKey(value)
  const day=date.getUTCDate()
  date.setUTCMonth(date.getUTCMonth()+months+1,0)
  date.setUTCDate(Math.min(day,date.getUTCDate()))
  return key(date)
}

export function monthRange(value:string) {
  const from=value.slice(0,7)+'-01'
  const last=fromKey(from)
  last.setUTCMonth(last.getUTCMonth()+1,0)
  return { from,to:key(last) }
}

export function monthWeeks(value:string) {
  const {from,to}=monthRange(value)
  const skip=weekdaysBefore(from)
  const count=Number(to.slice(-2))
  return Array.from({ length:Math.ceil((skip+count)/7) },(_,week)=>
    Array.from({length:7},(_,weekday)=>{
      const index=week*7+weekday-skip
      return index>=0 && index<count ? shiftDays(from,index) : ''
    }))
}

export function yearWeeks(year:number) {
  const start=`${year}-01-01`, end=`${year}-12-31`
  const first=shiftDays(start,-weekdaysBefore(start))
  const count=Math.ceil(((fromKey(end).getTime()-fromKey(first).getTime())/86_400_000+1)/7)
  return Array.from({length:count},(_,week)=>Array.from({ length:7 },(_,weekday)=>{
    const day=shiftDays(first,week*7+weekday)
    return day>=start && day<=end ? day : ''
  }))
}

export function studyDuration(ms:number) {
  if (ms>0 && ms<1000) return '不到 1 秒'
  const minutes=Math.floor(ms/60_000)
  const hours=Math.floor(minutes/60)
  if (hours) return `${hours} 小时${minutes%60 ? ` ${minutes%60} 分钟` : ''}`
  return minutes ? `${minutes} 分钟` : `${Math.floor(ms/1000)} 秒`
}
