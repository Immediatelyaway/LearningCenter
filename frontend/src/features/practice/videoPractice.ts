export const materials={WORDS:'单词',PHRASES:'短语',LINES:'台词'}
export const outcomes={known:'认识',unknown:'不认识',correct:'答对',incorrect:'答错'}
export interface Progress {id:string;outcome:keyof typeof outcomes;dueAt:string}
export interface Example {trackId?:string;startMs:number;endMs?:number;learningText:string;nativeText?:string}
export interface VideoCard {
  key:string;material:keyof typeof materials;prompt:string;meaning:string;examples:Example[];progress?:Progress
}
export interface VideoDeck {playable:boolean;localPlayable:boolean;title:string;items:VideoCard[]}

export function ordered(cards:VideoCard[],now:number) {
  // New favorites and forgotten items come before material still fresh in memory.
  const due=(item:VideoCard)=>item.progress?Date.parse(item.progress.dueAt):0
  const tier=(item:VideoCard)=>!item.progress?1:due(item)<=now?0:2
  return [...cards].sort((a,b)=>tier(a)-tier(b)||due(a)-due(b))
}
export function choicesFor(card:VideoCard,deck:VideoCard[]) {
  if (!card.meaning?.trim()) return []
  const normalize=(s:string)=>s.trim().toLowerCase().replace(/\s+/gu,' ')
  const options=[card],meanings=new Set([normalize(card.meaning)])
  const start=Math.floor(Math.random()*deck.length)
  for(let i=0;i<deck.length && options.length<4;i++){
    const c=deck[(start+i)%deck.length]
    if (card.material!==c.material || !c.meaning?.trim() || normalize(c.prompt)===normalize(card.prompt)) continue
    const meaning=normalize(c.meaning)
    if (!meanings.has(meaning)) { options.push(c);meanings.add(meaning) }
  }
  if (options.length<2) return []
  for(let i=options.length-1;i>0;i--){
    const j=Math.floor(Math.random()*(i+1))
    ;[options[i],options[j]]=[options[j],options[i]]
  }
  return options
}
