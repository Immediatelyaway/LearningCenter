import { describe, expect, it } from 'vitest'
import { compareSpeech, pcmWav } from '../../src/features/study/speaking/alignment'
import { currentPlan, destination } from '../../src/features/review/dailyPlan'
import { answers, studyTime, summarize } from '../../src/features/review/progress'
import { dailyGoal, interval } from '../../src/features/review/review'

describe('daily learning',()=>{
  it('keeps yesterday’s streak while today is still open and counts each rating',()=>{
    const day={date:'2026-12-31',again:0,hard:0,good:0,easy:0,watchedMs:0}
    const days=[
      {...day,good:1},{...day},{...day,again:1,hard:1,watchedMs:61200},
      {...day,easy:1,watchedMs:2500},{...day,date:'2027-01-01'},
    ]
    expect(summarize(days)).toEqual({count:4,again:1,hard:1,good:1,easy:1,streak:2,watched:63700})
    expect(answers(days[2])).toBe(2)
    expect(summarize([]).streak).toBe(0)
    expect(studyTime(3000)).toBe('不足 1 分钟')
    expect(studyTime(61000)).toBe('1 分钟')
    expect(studyTime(3665000)).toBe('1 小时 1 分钟')
    expect(studyTime(3600000)).toBe('1 小时')
    expect([undefined,0,1,200,201,1.5,'2'].map(dailyGoal)).toEqual([10,10,1,200,10,10,10])
    expect([10,360,1440,4320].map(interval)).toEqual(['10 分钟','6 小时','1 天','3 天'])
  })

  it('rejects untrusted routes, stale dates and inconsistent minute budgets',()=>{
    const day='2027-01-01'
    const step={action:'LISTEN',minutes:15,instruction:'听一段'}
    const plan={date:day,minutes:15,focus:'LISTENING',steps:[step],reason:'精听',ai:false,videoId:'71'}
    expect(currentPlan(plan,day)).toEqual(plan)
    expect(currentPlan(plan,'2027-01-02')).toBeUndefined()
    expect(currentPlan({...plan,steps:[{...step,action:'constructor'}]},day)).toBeUndefined()
    expect(currentPlan({...plan,minutes:14},day)).toBeUndefined()
    expect(currentPlan({...plan,steps:[null]},day)).toBeUndefined()
    expect(currentPlan({...plan,steps:[step,step],minutes:30},day)).toBeUndefined()
    expect(currentPlan({...plan,steps:[{...step,minutes:4}],minutes:4},day)).toBeUndefined()
    expect(currentPlan({...plan,videoId:'../admin'},day)).toBeUndefined()
    expect(currentPlan({...plan,completed:['REVIEW']},day)).toBeUndefined()
    expect(currentPlan({...plan,completed:['LISTEN']},day)).toBeDefined()
    expect(currentPlan({...plan,completed:['LISTEN','LISTEN']},day)).toBeUndefined()
    expect(destination('LISTEN','https://example.test')).toBe('/library')
    expect(destination('LISTEN','71')).toBe('/study/71?back=/review')
  })
})

describe('speech shadowing',()=>{
  it('aligns speech despite common contractions, case and punctuation',()=>{
    const result=compareSpeech('I’ll be there. We can’t stay!','I will be there; we cannot stay.')
    expect(result.matched).toBe(result.count)
    expect(result.extra).toBe(0)
    expect(compareSpeech('a long way home','a way back').diff.map(d=>d.state)).toEqual(['correct','missed','correct','different'])
    expect(compareSpeech('try again','please try again').diff[0]).toEqual({state:'extra',heard:'please'})
    expect(compareSpeech('go go home','go home').matched).toBe(2)
    expect(()=>compareSpeech('你好','!')).toThrow('英文')
    expect(()=>compareSpeech('a '.repeat(301),'one')).toThrow('较短')
  })
  it('encodes bounded little-endian signed mono WAV from decoded samples',async()=>{
    expect(()=>pcmWav(new Float32Array(3999))).toThrow('太短')
    const samples=new Float32Array(16000*46)
    samples[0]=-2
    samples[1]=2
    const blob=pcmWav(samples)
    expect(blob.type).toBe('audio/wav')
    expect(blob.size).toBe(44+45*32000)
    const wav=new DataView(await blob.arrayBuffer())
    expect(wav.getUint16(22,true)).toBe(1)
    expect(wav.getUint32(24,true)).toBe(16000)
    expect(wav.getInt16(44,true)).toBe(-32768)
    expect(wav.getInt16(46,true)).toBe(32767)
    expect(wav.getUint32(40,true)).toBe(blob.size-44)
  })
})
