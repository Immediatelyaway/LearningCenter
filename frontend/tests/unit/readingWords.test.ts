import { describe, expect, it } from 'vitest'
import { documentFavorites, readingWordIndex, type ReadingTerm } from '../../src/features/reading/tools/readingWords'

function word(lemma:string,forms:string[]=[]):ReadingTerm {
  return {id:lemma,lemma,forms,language:'en',definition:'meaning'}
}
function match(words:ReadingTerm[],...text:string[]){
  return documentFavorites(text.map((text,pos)=>({pos,text})),readingWordIndex(words))
}
describe('favorite words in a document',()=>{
  it('only includes whole words, once, in first occurrence order with the original spelling',()=>{
    const source=[word('art'),word('challenge',['challenges','challenged']),word('no')]
    expect(match(source,'Article or cart?', 'Challenges! No, challenged. ＡＲＴ.')).toEqual([
      {id:'challenge',lemma:'challenge',language:'en',definition:'meaning',quote:'Challenges',pos:1},
      {id:'no',lemma:'no',language:'en',definition:'meaning',quote:'No',pos:1},
      {id:'art',lemma:'art',language:'en',definition:'meaning',quote:'ＡＲＴ',pos:1},
    ])
    expect(match(source,'article, cart, nobody, challenger')).toEqual([])
  })

  it('distinguishes compounds and contractions from their component words',()=>{
    expect(match([word("can't"),word('can'),word('being'),word('well-being')],"I can’t judge well‑being.").map(w=>w.quote))
      .toEqual(['can’t','well‑being'])
  })

  it('matches phrases within one block while retaining punctuation and supporting overlapping entries',()=>{
    const terms=[word('New York'),word('York')]
    expect(match(terms,'New','York','New, York').map(w=>w.lemma)).toEqual(['York'])
    expect(match(terms,'New \tYORK is a city.').map(w=>w.quote)).toEqual(['New \tYORK','YORK'])
  })

  it('finds adjacent CJK words and Latin abbreviations without needing spaces',()=>{
    const terms=[word('MRI'),{...word('膝关节'),language:'zh'}]
    expect(match(terms,'研究膝关节MRI图像').map(w=>w.quote)).toEqual(['膝关节','MRI'])
  })

  it('drops removed favorites and recomputes anchors after edits without stale document entries',()=>{
    const index=readingWordIndex([word('leaf')])
    expect(documentFavorites([{pos:1,text:'leaf'}],index)[0].pos).toBe(1)
    expect(documentFavorites([{pos:2,text:'leaves'}],index)).toEqual([])
    expect(documentFavorites([{pos:4,text:'leaf'}],index)[0].pos).toBe(4)
    expect(match([],'leaf')).toEqual([])
  })
})
