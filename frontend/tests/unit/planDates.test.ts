import { describe, expect, it } from 'vitest'
import { isPlanDate, monthRange, monthWeeks, shiftDays, shiftMonths, studyDuration, yearWeeks } from '../../src/features/plans/planDates'
import { planWeek } from '../../src/features/plans/planCalendar'

describe('learning plan calendar dates',()=>{
  it('keeps calendar days when navigation crosses month length or daylight time changes',()=>{
    expect(shiftMonths('2024-01-31',1)).toBe('2024-02-29')
    expect(shiftMonths('2026-03-31',-1)).toBe('2026-02-28')
    expect(shiftDays('2024-03-10',1)).toBe('2024-03-11')
    expect(monthRange('9999-12-14')).toEqual({ from:'9999-12-01',to:'9999-12-31' })
  })

  it('places dates in a Monday-first calendar without showing other months',()=>{
    const weeks=monthWeeks('2026-12-14')
    expect(weeks[0]).toEqual(['','2026-12-01','2026-12-02','2026-12-03','2026-12-04','2026-12-05','2026-12-06'])
    expect(weeks.flat().filter(Boolean)).toHaveLength(31)
  })

  it('keeps all 366 heat map dates even in a leap year that spans 54 calendar weeks',()=>{
    const weeks=yearWeeks(2012)
    expect(weeks).toHaveLength(54)
    const days=weeks.flat().filter(Boolean)
    expect(days).toHaveLength(366)
    expect(days.at(0)).toBe('2012-01-01')
    expect(days.at(-1)).toBe('2012-12-31')
  })

  it('keeps the last calendar day and displays very short playback as activity',()=>{
    expect(yearWeeks(9999).flat().filter(Boolean).at(-1)).toBe('9999-12-31')
    expect(isPlanDate('9999-12-31')).toBe(true)
    expect(isPlanDate('2026-02-29')).toBe(false)
    expect(isPlanDate('0999-12-31')).toBe(false)
    expect(studyDuration(0)).toBe('0 秒')
    expect(studyDuration(601)).toBe('不到 1 秒')
  })

  it('keeps bars in a consistent lane and counts all active items in crowded dates',()=>{
    const week=monthWeeks('2026-12-09')[1]
    const plans=[
      { id:'a',title:'本周听力',startDate:'2026-12-06',dueDate:'2026-12-11',status:'PLANNED' },
      { id:'b',title:'周中笔记',startDate:'2026-12-09',dueDate:'2026-12-09',status:'COMPLETED' },
      { id:'c',title:'其他安排',startDate:'2026-12-09',dueDate:'2026-12-10',status:'CANCELLED' },
    ] as const
    const visible=planWeek(week,plans.map(plan=>({plan,schedule:[plan]})))
    expect(visible.filter(day=>day.lanes[0]?.plan.id==='a').map(day=>day.date)).toEqual([
      '2026-12-07','2026-12-08','2026-12-09','2026-12-10','2026-12-11',
    ])
    expect(visible[0].lanes[0]?.startsWeek).toBe(true)
    expect(visible[4].lanes[0]?.endsWeek).toBe(true)
    expect(visible[2].plans.map(plan=>plan.id)).toEqual(['a','b','c'])
    expect(visible[2].overflow).toBe(1)
  })

  it('counts a parent once across overlapping child dates and labels a separate child date',()=>{
    const parent={ id:'root',title:'听力',startDate:'2026-12-07',dueDate:'2026-12-08',status:'PLANNED' } as const
    const child={ ...parent,id:'child',startDate:'2026-12-08',dueDate:'2026-12-10' }
    const later={ ...parent,id:'later',startDate:'2026-12-13',dueDate:'2026-12-13' }
    const week=planWeek(monthWeeks('2026-12-09')[1],[{plan:parent,schedule:[parent,child,later]}])
    expect(week[1].plans).toEqual([parent])
    expect(week[4].plans).toEqual([])
    expect(week[0].lanes[0]?.span).toBe(4)
    expect(week[6].lanes[0]).toEqual({plan:parent,startsWeek:true,endsWeek:true,span:1})
  })
})
