import { describe,it,expect } from 'vitest'
import { activity,planRequest,type PlanStore } from '../../src/local/localPlans'
import { searchWords,wordCount } from '../../src/local/lexicon'
import type { Video } from '../../src/types/model'
import type { PlanDetail } from '../../src/features/plans/plans'

const items=['a','b'].map(id=>({id,name:id+'.mp4',durationMs:10000,positionMs:4000,completed:false} as Video))
const input={title:'Test',notes:'',startDate:'2026-01-01',dueDate:'2026-01-08',videoIds:['a','b']}
function setup(){
  const db:PlanStore={plans:[],nextId:1}
  const request=(path:string,method:string,patch:Parameters<typeof planRequest>[5]={},videos=items)=>
    planRequest(db,videos,'/learning-plans'+path,new URLSearchParams('from=2026-01-01&to=2026-01-30'),method,patch) as PlanDetail
  request('','POST',input)
  return request
}
describe('local learning plans',()=>{
  it('reconciles positions, child membership and manual completion',()=>{
    const req=setup()
    req('','POST',{...input,parentId:'1',videoIds:['b']})
    expect(req('/1','GET').plan.progressPercent).toBe(40)
    req('/2/videos/b/completion','PUT',{completed:true})
    expect(req('/1','GET').plan.progressPercent).toBe(70)
    expect(req('/1','GET').children[0].status).toBe('COMPLETED')
    expect(req('/1','GET',{},[]).plan.videos[0].available).toBe(false)
  })
  it('validates edges and rejects cycles',()=>{
    const req=setup()
    req('/1','PATCH',{dependencies:[{from:'a',to:'b'}]})
    expect(()=>req('/1','PATCH',{dependencies:[{from:'b',to:'a'},{from:'a',to:'b'}]})).toThrow()
    req('/1','PATCH',{videoIds:['a']})
    expect(req('/1','GET').plan.dependencies).toEqual([])
  })
  it('enforces parent ranges and removes descendants',()=>{
    const req=setup()
    req('','POST',{...input,parentId:'1'})
    expect(()=>req('/1','PATCH',{videoIds:['a']})).toThrow()
    req('/1','DELETE')
    expect(req('','GET')).toEqual([])
  })
  it('sums daily activity without counting repeat videos twice',()=>{
    expect(activity({'2026-02-02':{a:12},'2026-02-03':{a:15,b:25},'2025-10-05':{a:14}},'2026'))
      .toMatchObject({videoCount:2,activeDays:2,watchedMs:52,longestStreak:2})
  })
})
describe('embedded dictionary',()=>{
  it('supports Chinese meanings, inflections and exact lookup',()=>{
    expect(wordCount).toBeGreaterThan(20000)
    expect(searchWords(new URLSearchParams('q=went'),[]).items.map(i=>i.lemma)).toContain('go')
    expect(searchWords(new URLSearchParams('q=学习&match=MEANING'),[]).total).toBeGreaterThan(0)
    expect(searchWords(new URLSearchParams('q=abandon&match=EXACT'),[]).items[0].lemma).toBe('abandon')
  })
  it('filters by saved words and exam together',()=>{
    expect(searchWords(new URLSearchParams('category=saved,cet4'),['abandon']).total).toBe(1)
  })
})
