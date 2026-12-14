import raw from './words.tsv?raw'
import type { Category, Entry } from '../types/model'

const names: Record<string,string> = {
  cet4:'大学英语四级',cet6:'大学英语六级',ielts:'雅思',toefl:'托福',gre:'GRE',ky:'考研英语',
  zk:'中考英语',gk:'高考英语',common:'常用英语',saved:'已收藏',
}
export const categories:Category[]=Object.entries(names).map(([code,name])=>({code,name,groupName:'本机词库'}))
const words=raw.trimEnd().split('\n').map(line=>{
  const [lemma,phonetic,definition,tags,changes,freq]=line.split('\t')
  const forms=changes.split('/').flatMap(pair=>pair.includes(':') ? [pair.split(':')[1]] : [])
  return {lemma,key:lemma.toLowerCase(),phonetic,definition,forms,tags:tags.split(' '),rank:Number(freq)||1000000}
})
export const wordCount=words.length

export function searchWords(q:URLSearchParams,favorites:string[]) {
  const term=(q.get('q')||'').toLowerCase().normalize('NFKC').trim()
  const filters=q.get('category')?.split(',')||[]
  const match=q.get('match')
  const saved=new Set(favorites)
  const start=(Number(q.get('page')||1)-1)*25
  const found=words.flatMap(w=>{
    if (!filters.every(code=>code==='saved' ? saved.has(encodeURIComponent(w.lemma)) : code==='common' ? w.rank<=3000 : w.tags.includes(code))) return []
    const score=!term ? 0 : match!=='MEANING' && w.key===term ? 0 : match==='EXACT' ? -1 :
      match!=='MEANING' && w.forms.includes(term) ? 1 :
      match!=='MEANING' && w.key.startsWith(term) ? 2 :
      match!=='MEANING' && w.key.includes(term) ? 3 : w.definition.includes(term) ? 4 : -1
    return score<0 ? [] : [{w,score}]
  }).sort((a,b)=>a.score-b.score||a.w.rank-b.w.rank)
  return {total:found.length,items:found.slice(start,start+25).map(({w}):Entry=>({
    id:encodeURIComponent(w.lemma),lemma:w.lemma,language:'en',phoneticUnspecified:w.phonetic,
    forms:w.forms.map(form=>({form,type:''})),categories:categories.filter(c=>w.tags.includes(c.code)),
    senses:w.definition.split('\\n').map(line=>{
      const pos=line.match(/^[a-z]{1,6}\. /)?.[0]||''
      return {partOfSpeech:pos.trim(),definitionNative:line.slice(pos.length),definitionLearning:''}
    }),
    source:{name:'ECDICT',license:'MIT',version:'39cfb96'},
  }))}
}
