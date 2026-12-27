import { describe, expect, it } from 'vitest'
import { recentGroup } from '../../src/features/study/recent'
import { choicesFor, ordered, type VideoCard } from '../../src/features/practice/videoPractice'

describe('recent study and video practice',()=>{
  it('groups by local dates across New Year and month boundaries',()=>{
    const now=new Date(2027,0,2,0,2)
    const groups=[0,1,2,3,6,7,29,30].map(age=>recentGroup(new Date(2027,0,2-age,0,1).toISOString(),now))
    expect(groups).toEqual(['今天','昨天','三天内','七天内','七天内','30 天内','30 天内','更早'])
    expect(recentGroup(new Date(2027,0,1,23,59).toISOString(),now)).toBe('昨天')
    expect(recentGroup(undefined,now)).toBe('更早')
  })
  const card=(key:string,meaning:string):VideoCard=>({key,meaning,material:'WORDS',prompt:key,examples:[]})
  it('does not introduce unrelated or duplicate options and falls back to recognition',()=>{
    const word=card('coast','海岸')
    const alternatives:VideoCard[]=[word,card('COAST','岸'),card('shore',' 海岸 '),card('blank',''),
      {...card('set out','出发'),material:'PHRASES'}]
    expect(choicesFor(word,alternatives)).toEqual([])
    expect(choicesFor(card('empty',''),alternatives)).toEqual([])
    const deck=[...alternatives,card('harbor','港口')]
    expect(choicesFor(word,deck).map(c=>c.key).sort()).toEqual(['coast','harbor'])
  })
  it('puts due items before new ones and does not mutate the source list',()=>{
    const graded=(key:string,t:number):VideoCard=>({...card(key,key),progress:{id:'1',outcome:'known',dueAt:new Date(t).toISOString()}})
    const deck=[graded('later',300),card('new','新'),graded('due',100)]
    expect(ordered(deck,200).map(c=>c.key)).toEqual(['due','new','later'])
    expect(deck[0].key).toBe('later')
  })
})
