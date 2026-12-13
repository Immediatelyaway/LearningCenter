import { afterEach, describe, expect, it, vi } from 'vitest'
import { loadPracticeCards, loadPracticeOptions } from '../../src/features/practice/practiceSources'
import type { PracticeScope } from '../../src/features/practice/practiceSources'

const topic = { code:'TOPIC_SCIENCE', name:'科学' }
const level = { code:'CEFR_B1', name:'B1' }
const signal = new AbortController().signal

const config: PracticeScope = {
  sources:['VIDEO_WORDS', 'FAVORITE_WORDS', 'FAVORITE_LINES'],
  videoIds:['7'], topicCodes:[topic.code], levelCodes:[level.code], favoritesOnly:true,
}

function stubApi(responses: Record<string, unknown>) {
  const read = vi.fn(async (path: string) => {
    if (!(path in responses)) throw new Error('Unexpected request ' + path)
    return new Response(JSON.stringify({ data:responses[path] }), {
      headers:{ 'Content-Type':'application/json' },
    })
  })
  vi.stubGlobal('fetch', read)
  return read
}

afterEach(() => vi.unstubAllGlobals())

describe('practice material', () => {
  it('loads category types separately from the videos available to the account', async () => {
    const videos = [{ id:'7', title:'示例视频', subtitleStatus:'READY' }]
    stubApi({
      '/api/v1/auth/csrf':{ token:'fixture', headerName:'X-CSRF-TOKEN' },
      '/api/v1/library/search':{ items:videos, total:1 },
      '/api/v1/dictionary/categories':[topic, level],
    })
    expect(await loadPracticeOptions(signal)).toEqual({ videos, topics:[topic], levels:[level] })
  })

  it('applies video scope, word tags and stars while keeping translated lines in scope', async () => {
    const mock = stubApi({
      '/api/v1/wordbook/highlights':{ en:['orbit','science'] },
      '/api/v1/videos/7/practice-words':{
        trackId:'31', words:[
          { lemma:'orbit', definitionNative:'轨道', tagCodes:[topic.code,level.code], startMs:700 },
          { lemma:'science', definitionNative:'科学', tagCodes:[topic.code], startMs:100 },
          { lemma:'probe', definitionNative:'探测器', tagCodes:[topic.code,level.code], startMs:20 },
        ],
      },
      '/api/v1/wordbook?page=1&size=100&videoId=7':{ items:[
        { lemma:'orbit', language:'en-US', entry:{ categories:[topic,level], senses:[{definitionNative:'轨道'}] }, contexts:[{videoId:'7'}] },
        { lemma:'aside', language:'en', entry:{ categories:[topic,level], senses:[{definitionNative:'一边'}] }, contexts:[{videoId:'8'}] },
      ], total:2 },
      '/api/v1/favorite-lines?page=1&size=100':{ items:[
        { id:'19', snapshot:{ language:'en', learningText:'Look up.', nativeText:'抬头看。', videoId:'7', trackId:'31', startMs:30 }, videoAvailable:true },
        { id:'20', snapshot:{ language:'en', learningText:'Keep going.', nativeText:'', videoId:'7' }, videoAvailable:true },
        { id:'21', snapshot:{ language:'en', learningText:'Give it a try.', nativeText:'试试看。', videoId:'8' }, videoAvailable:true },
      ], total:3 },
    })
    const options = { videos:[{id:'7',title:'示例视频'},{id:'8',title:'其他视频'}], topics:[topic], levels:[level] }
    const cards = await loadPracticeCards(options,config,signal)
    expect(cards.map(card => card.id)).toEqual(['word:orbit','line:19'])
    expect(cards[0].origin).toEqual({videoId:'7',videoTitle:'示例视频',trackId:'31',startMs:700})
    expect(mock.mock.calls.map(([path]) => path)).not.toContain('/api/v1/videos/8/practice-words')
  })
})
