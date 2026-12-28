import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { expect, test, type APIResponse, type Page, type TestInfo } from '@playwright/test'
import { skipQuickSetup } from './quickSetup'

type Vocabulary = {
  words: { lemma: string; tagCodes: string[] }[]
  tags: { code: string; name: string; kind: 'TOPIC' | 'LEVEL' }[]
}

async function data<T>(response: APIResponse): Promise<T> {
  expect(response.ok(), await response.text()).toBe(true)
  return (await response.json()).data as T
}

async function register(page: Page) {
  const username = 'practice_' + Date.now().toString(36) + Math.floor(Math.random() * 1000)
  await page.goto('/register')
  await page.getByLabel('用户名', { exact: true }).fill(username)
  await page.getByLabel('邮箱', { exact: true }).fill(username + '@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button', { name: '创建账户' }).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await expect(page.getByRole('heading', { name: '我的资料库' })).toBeVisible()
  const csrf = await data<{ token: string; headerName: string }>(await page.request.get('/api/v1/auth/csrf'))
  return { [csrf.headerName]: csrf.token }
}

async function fixtureVideo(page: Page, info: TestInfo, headers: Record<string, string>, title: string, color: string, srt: string,
  {withAudio=false,mode='BILINGUAL_LEARNING_FIRST'}={}) {
  await page.goto('/library')
  const filename = title + '.mp4'
  const file = info.outputPath(filename)
  execFileSync('ffmpeg', ['-v','error','-y','-f','lavfi','-i',`color=c=${color}:s=160x120:r=12`,
    ...(withAudio ? ['-f','lavfi','-i','sine=frequency=440:sample_rate=44100','-c:a','aac'] : []),
    '-t','4','-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',file])
  await page.getByLabel('上传资源', { exact: true }).setInputFiles({ name: filename, mimeType: 'video/mp4', buffer: readFileSync(file) })
  await page.getByRole('button', { name: '开始上传' }).click()
  const upload = page.getByRole('dialog', { name: '上传资源' })
  await upload.getByRole('button', { name: /^关闭（后台上传）$|^关闭进度$/ }).click()
  const row = page.getByRole('row').filter({ hasText: filename })
  await expect(row).toBeVisible({ timeout: 35_000 })
  await expect(row.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0, { timeout: 35_000 })
  await row.getByRole('button', { name: filename }).click()
  await expect(page).toHaveURL(/\/study\/\d+$/)
  const id = page.url().split('/').at(-1)!
  const track = await data<{ id: string }>(await page.request.post(`/api/v1/videos/${id}/subtitles/import`, {
    headers, multipart: {
      learningLanguage: 'en', nativeLanguage: 'zh-CN', mode,
      file: { name: 'practice.srt', mimeType: 'text/plain', buffer: Buffer.from(srt) },
    },
  }))
  return { id, trackId: track.id, filename }
}

async function pick(page: Page, name: string, option?: string) {
  await page.getByRole('button', { name: new RegExp(`^${name}`) }).click()
  const popup = page.getByRole('dialog', { name, exact: true })
  if (option) {
    if (name==='选择视频') await popup.getByRole('button', {name:new RegExp(option)}).click()
    else await popup.getByRole('checkbox', { name: option, exact: true }).check()
  } else {
    const clear = popup.getByRole('button', { name: '清空', exact: true })
    if (await clear.isEnabled()) await clear.click()
  }
  await popup.getByRole('button', { name: /应用筛选/ }).click()
}

const startExercise = (page: Page) => page.getByRole('button', { name: '开始练习', exact: true }).click()

test('practice plays word pronunciation and bounded original audio, then resumes and grades both listening types', async ({ page }, info) => {
  await page.addInitScript(()=>{
    Object.defineProperty(window,'speechSynthesis',{value:{
      getVoices:()=>[],
      cancel:()=>{},
      speak:(utterance:SpeechSynthesisUtterance)=>{
        window.sessionStorage.setItem('test:spoken-word',utterance.text)
        setTimeout(()=>utterance.onend?.(new Event('end') as SpeechSynthesisEvent),20)
      },
    }})
  })
  const headers=await register(page)
  const video=await fixtureVideo(page,info,headers,'原声听写素材','0x41567f',
    '1\n00:00:00,800 --> 00:00:02,400\nPlease listen carefully.\n', {withAudio:true,mode:'LEARNING'})
  await fixtureVideo(page,info,headers,'无音轨素材','0x71564f',
    '1\n00:00:00,500 --> 00:00:02,000\nThis clip has no audio.\n',{mode:'LEARNING'})
  const stored=await data<{id:string}>(await page.request.post('/api/v1/wordbook',{
    headers,data:{lemma:'moonbeam',language:'en',customDefinition:'月光'},
  }))
  expect(stored.id).toBeTruthy()

  // Previously created and agent-created mixed rounds still play both kinds of audio.
  const saved=await data<{summary:{id:string};questions:{mode:string;answer:string}[]}>(await page.request.post('/api/v1/practice/rounds/draw',{
    headers,data:{title:'混合听写',judgeMode:'AFTER_SUBMIT',requested:2,settings:{
      sources:['FAVORITE_WORDS','VIDEO_LINES'],videoIds:[],topicCodes:[],levelCodes:[],favoritesOnly:false,
      modes:['listen-word','listen-line'],quotas:{'listen-word':1,'listen-line':1},
    }},
  }))
  const roundId=saved.summary.id
  await page.goto('/practice?round='+roundId)
  const wordIndex=saved.questions.findIndex(item=>item.mode==='listen-word')
  const lineIndex=saved.questions.findIndex(item=>item.mode==='listen-line')
  expect(saved.questions.map(question=>question.answer).sort()).toEqual(['Please listen carefully.','moonbeam'])
  const jump=(index:number)=>page.getByRole('navigation',{name:'答题导航',exact:true}).getByRole('button',{name:new RegExp(`^第 ${index+1} 题，`)}).click()
  await jump(lineIndex)
  await expect(page.locator('#practice-question-title')).toHaveText('听原声，写出英文台词')
  await expect(page.getByText('Please listen carefully.',{exact:true})).toHaveCount(0)
  const playLine=page.getByRole('button',{name:'播放原声',exact:true})
  await playLine.click()
  const player=page.locator('.media-excerpt video')
  await expect.poll(async()=>player.evaluate((el:HTMLVideoElement)=>el.paused ? 0 : el.currentTime)).toBeGreaterThanOrEqual(.8)
  await expect(player).toHaveCount(0,{timeout:5000})
  await playLine.click()
  await expect(player).toHaveCount(1)
  await jump(wordIndex)
  await expect(player).toHaveCount(0)

  await expect(page.locator('#practice-question-title')).toHaveText('听发音，写出单词')
  await expect(page.getByText('moonbeam',{exact:true})).toHaveCount(0)
  await page.getByRole('button',{name:'播放发音',exact:true}).click()
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('test:spoken-word'))).toBe('moonbeam')
  await page.getByRole('textbox',{name:'听写单词',exact:true}).fill('MOONBEAM!')
  await page.getByRole('button',{name:'确认答案',exact:true}).click()
  await expect(page.locator('.practice-answer')).toHaveAttribute('data-status','correct')
  await expect.poll(async()=>{
    const round=await data<{state:{responses:Record<string,string>}}>(await page.request.get('/api/v1/practice/rounds/'+roundId))
    return Object.values(round.state.responses)
  }).toEqual(['MOONBEAM!'])
  await page.reload()
  await expect(page.getByRole('textbox',{name:'听写单词',exact:true})).toHaveValue('MOONBEAM!')
  await jump(lineIndex)
  await page.getByRole('textbox',{name:'听写台词',exact:true}).fill('Please listen quickly.')
  await page.getByRole('button',{name:'确认答案',exact:true}).click()
  const answer=page.locator('.practice-answer')
  await expect(answer).toHaveAttribute('data-status','incorrect')
  await expect(answer.getByRole('link',{name:new RegExp(video.filename)})).toBeVisible()
  await expect(answer).toContainText('Please listen quickly.')
  await expect(answer).toContainText('Please listen carefully.')
  await expect(page.getByText('已完成 100%')).toBeVisible()
  await page.getByRole('button',{name:'自测概要'}).click()
  await expect(page.getByRole('img',{name:'正确率 50%'})).toBeVisible()
})

test('desktop listening streams linked media through the local playback bridge', async ({page},info)=>{
  const key='16a9b8c9-5cf8-4ad5-a46d-665c057e7867'
  await page.addInitScript(token=>{
    Object.defineProperty(window,'webkit',{value:{messageHandlers:{linguaLocalMedia:{postMessage:async (request:{action:string;key:string})=>{
      if (request.action!=='playback' || request.key!==token) return null
      sessionStorage.setItem('test:local-playback',request.key)
      return new URL('/'+token,location.origin).href
    }}}}})
  },key)
  const headers=await register(page)
  const file=info.outputPath('original.wav')
  execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','sine=frequency=440:sample_rate=44100','-t','4',file])
  const recording=readFileSync(file)
  await page.route('**/'+key,route=>route.fulfill({contentType:'audio/wav',body:recording}))
  const video=await data<{id:string}>(await page.request.post('/api/v1/library/local-files',{
    headers,data:{key,filename:'本机原声.wav',sizeBytes:recording.length,durationMs:4000},
  }))
  await data(await page.request.post(`/api/v1/videos/${video.id}/subtitles/import`,{headers,multipart:{
    learningLanguage:'en',nativeLanguage:'zh-CN',mode:'LEARNING',
    file:{name:'local.srt',mimeType:'text/plain',buffer:Buffer.from('1\n00:00:00,750 --> 00:00:02,400\nRead out loud.\n')},
  }}))
  const playback=await data<{url:string|null;downloadUrl:string|null}>(await page.request.get(`/api/v1/videos/${video.id}/playback`))
  expect(playback).toMatchObject({url:null,downloadUrl:null})
  await page.goto('/practice')
  await page.getByRole('checkbox',{name:'仅收藏'}).uncheck()
  await page.getByRole('checkbox',{name:'词汇',exact:true}).uncheck()
  await page.getByRole('checkbox',{name:'台词',exact:true}).check()
  await page.getByRole('checkbox',{name:'英文选中文'}).uncheck()
  await page.getByRole('checkbox',{name:'听台词写句子'}).check()
  await startExercise(page)
  await page.getByRole('button',{name:'播放原声',exact:true}).click()
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('test:local-playback'))).toBe(key)
  await expect.poll(()=>page.locator('.media-excerpt video').evaluate((audio:HTMLVideoElement)=>audio.paused ? 0 : audio.currentTime)).toBeGreaterThanOrEqual(.75)
  await page.getByRole('button',{name:'停止播放',exact:true}).click()
  await expect(page.locator('.media-excerpt video')).toHaveCount(0)
  await page.getByRole('textbox',{name:'听写台词',exact:true}).fill('READ OUT LOUD!')
  await page.getByRole('button',{name:'确认答案',exact:true}).click()
  await expect(page.locator('.practice-answer')).toHaveAttribute('data-status','correct')
})

test('practice draws scoped video words and favorite lines with four question types', async ({ page }, info) => {
  const headers = await register(page)
  const first = await fixtureVideo(page, info, headers, '发音自测第一课', '0x41567f',
    '1\n00:00:00,100 --> 00:00:01,900\nChallenge, significant, evidence, context.\n挑战、重要、证据、语境。\n\n'
    + '2\n00:00:02,000 --> 00:00:03,800\nPractice makes progress.\n练习使人进步。\n')
  const second = await fixtureVideo(page, info, headers, '发音自测第二课', '0x71564f',
    '1\n00:00:00,100 --> 00:00:02,500\nHello, summit.\n你好，山顶。\n')
  const subtitles = await data<{ items: { resourceId: string; revision: number; learningText: string }[] }>(
    await page.request.get(`/api/v1/subtitle-tracks/${first.trackId}/segments`))
  const favorite = subtitles.items.find(cue => cue.learningText === 'Practice makes progress.')!
  await data(await page.request.put(`/api/v1/favorite-lines/segments/${favorite.resourceId}`, {
    headers, data: { revision: favorite.revision },
  }))
  const savedWord = await data<{ id: string }>(await page.request.post('/api/v1/wordbook', {
    headers, data: { lemma: 'significant', language: 'en', customDefinition: '为自测收藏的重要词语' },
  }))
  expect(savedWord.id).toBeTruthy()

  const vocabulary = await data<Vocabulary>(await page.request.get(`/api/v1/videos/${first.id}/vocabulary-distribution`))
  const practice = await data<{ words: (Vocabulary['words'][number] & { definitionNative: string })[] }>(
    await page.request.get(`/api/v1/videos/${first.id}/practice-words`))
  const sharedLevel = vocabulary.tags.find(tag => tag.kind === 'LEVEL'
    && practice.words.some(word => word.lemma === 'significant' && word.tagCodes.includes(tag.code))
    && practice.words.filter(word => word.tagCodes.includes(tag.code)).length >= 2)
  const eligible = new Map(practice.words.filter(word => !sharedLevel || word.tagCodes.includes(sharedLevel.code))
    .map(word => [word.lemma, word.definitionNative.trim().replace(/\s+/g, ' ')]))
  expect(eligible.size).toBeGreaterThanOrEqual(2)
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '自我检测', exact: true }).click()
  await expect(page).toHaveURL(/\/practice$/)
  await expect(page.getByRole('heading', { name: '创建自测', exact: true })).toBeVisible()
  const count = page.getByLabel('题目数量', { exact: true })
  const stem = page.locator('#practice-question-title')
  const answer = page.getByRole('status').and(page.locator('.practice-answer'))
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  const choose=async(name:string)=>{
    const option=page.getByRole('checkbox',{name,exact:true})
    const group=page.getByRole('group').filter({has:option}).last()
    for (const selected of await group.getByRole('checkbox',{checked:true}).all()) await selected.uncheck()
    await option.check()
  }
  const fresh=async()=>{
    await button('自测概要').click()
    await button('新建自测').click()
    await page.getByText('抽题范围',{exact:true}).click()
  }
  await expect(page.getByLabel('自测名称')).toHaveValue(/^自测\d{8}$/)
  await page.getByText('抽题范围',{exact:true}).click()
  await page.getByLabel('自测名称').fill('视频词汇判题复验')
  await page.getByRole('checkbox',{name:'仅收藏'}).uncheck()
  const folder=await data<{id:string}>(await page.request.post('/api/v1/folders',{headers,data:{name:'自测素材'}}))
  await data(await page.request.patch('/api/v1/videos/'+first.id,{headers,data:{folderId:folder.id}}))


  await test.step('choose a video and level, answer and reveal two distinct words', async () => {
    const filterButtons = ['选择视频', '选择主题', '选择级别'].map(label=>page.getByRole('button',{name:new RegExp('^'+label)}))
    for (const button of filterButtons) await expect(button).toBeVisible()
    const filterBounds = (await Promise.all(filterButtons.map(button=>button.boundingBox()))).map(bounds=>bounds!.y)
    expect(filterBounds[0]).toBeLessThan(filterBounds[1])
    expect(filterBounds[1]).toBeLessThan(filterBounds[2])
    await page.getByRole('button',{name:'选择视频',exact:true}).click()
    const videoPicker=page.getByRole('dialog',{name:'选择视频',exact:true})
    const pickerHeight=(await videoPicker.boundingBox())!.height
    await videoPicker.getByRole('button',{name:'图标视图',exact:true}).click()
    await videoPicker.getByRole('button',{name:'自测素材',exact:true}).click()
    await expect(videoPicker.getByRole('navigation',{name:'目录路径'})).toContainText('自测素材')
    await videoPicker.getByRole('button',{name:first.filename,exact:true}).click()
    await videoPicker.getByRole('button',{name:'详细视图',exact:true}).click()
    await expect(videoPicker.getByRole('button',{name:new RegExp(first.filename)})).toHaveAttribute('aria-pressed','true')
    expect(Math.abs((await videoPicker.boundingBox())!.height-pickerHeight)).toBeLessThan(3)
    await videoPicker.getByRole('button',{name:'应用筛选',exact:true}).click()
    await pick(page, '选择视频', second.filename)
    const selectedVideos = page.getByRole('list',{name:'已选视频',exact:true})
    await expect(selectedVideos.getByRole('listitem')).toHaveText([first.filename,second.filename])
    await selectedVideos.getByRole('button',{name:'移除视频 '+second.filename,exact:true}).click()
    await expect(selectedVideos.getByRole('listitem')).toHaveText([first.filename])
    if (sharedLevel) {
      await pick(page, '选择级别', sharedLevel.name)
      await expect(page.getByRole('list',{name:'已选级别',exact:true})).toContainText(sharedLevel.name)
    }
    await count.fill('2')
    await startExercise(page)
    await expect(stem).toBeVisible()
    const word = (await stem.innerText()).trim()
    expect(eligible.has(word)).toBe(true)
    await page.getByRole('radio',{name:eligible.get(word)!,exact:true}).check()
    await button('确认答案').click()
    await expect(answer).toHaveAttribute('data-status','correct')
    await button('下一题').click()
    await expect(stem).not.toHaveText(word)
    await button('查看答案').click()
    await expect(answer).toHaveAttribute('data-status','revealed')
    await expect(page.getByText('已完成 100%')).toBeVisible()
    await button('自测概要').click()
    await expect(page.getByRole('img',{name:'正确率 100%'})).toBeVisible()
    await button('抽题记录').click()
    const row=page.getByRole('row').filter({hasText:'视频词汇判题复验'})
    await expect(row).toContainText('已完成')
    await row.getByRole('button',{name:'回顾答题'}).click()
    await expect(answer).toHaveAttribute('data-status','revealed')
  })
  await test.step('reverse choice and select only saved words in this video', async()=>{
    await fresh()
    await choose('中文选英文')
    await count.fill('1')
    await startExercise(page)
    await expect(stem).toHaveText(/\p{Script=Han}/u)
    await page.getByRole('radio').first().check()
    await button('确认答案').click()
    await expect(page.getByText('已完成 100%')).toBeVisible()
    await fresh()
    await choose('认识判断')
    await page.getByRole('checkbox',{name:'仅收藏'}).check()
    await startExercise(page)
    await expect(stem).toHaveText('significant')
    await button('认识').click()
    await expect(answer).toHaveAttribute('data-status','known')
  })
  await test.step('hide word filters on lines and restore a draft from history', async()=>{
    await fresh()
    await choose('台词')
    await choose('首字母填空')
    await expect(page.getByRole('button',{name:/选择主题|选择级别/})).toHaveCount(0)
    await startExercise(page)
    await expect(stem).toHaveText('练习使人进步。')
    const input=page.getByRole('textbox',{name:'填写英文答案'})
    const saved=page.waitForResponse(r=>r.request().method()==='PUT' && /practice\/rounds\/\d+\/progress$/.test(r.url()))
    await input.fill('wrong answer')
    await saved
    await page.reload()
    await expect(input).toHaveValue('wrong answer')
    await button('确认答案').click()
    await expect(answer).toHaveAttribute('data-status','incorrect')
    await expect(answer).toContainText('Practice makes progress.')
    await button('学习提升').click()
    await expect(page.getByRole('dialog',{name:'学习提升'})).toBeVisible()
  })
})

test('practice rail and a 30-question list support desktop and mobile navigation', async ({ page }) => {
  const headers = await register(page)
  const rail = page.getByRole('navigation', { name: '主导航' })
  const practiceLink = rail.getByRole('link', { name: '自我检测', exact: true })
  await expect(rail.getByRole('link', { name: '学习计划', exact: true }).locator('+ a'))
    .toHaveAttribute('aria-label', '自我检测')
  await expect(page.getByRole('complementary', { name: '资源导航' }).getByRole('link', { name: '自我检测', exact: true }))
    .toHaveCount(0)
  await practiceLink.click()
  await expect(page.getByRole('heading', { name: '创建自测', exact: true })).toBeVisible()

  const questions = Array.from({ length: 30 }, (_, index) => {
    const number = index + 1
    const english = `This is the English study example for question ${number}.`
    const chinese = `这是第 ${number} 题的中文学习例句，用来确认多题模式下较长的选项可以完整显示。`
    const item = { id: `sentence:${number}`, kind: 'sentence', english, chinese }
    if (number % 3 === 2) {
      return { id: `fill:${number}`, item, mode: 'fill', prompt: chinese, answer: english, hint: 'T___ i_ t__ E______', options: [] }
    }
    if (number % 3 === 0) return { id: `self:${number}`, item, mode: 'self', prompt: english, answer: chinese, options: [] }
    return { id: `en-zh:${number}`, item, mode: 'en-zh', prompt: english, answer: chinese,
      options: [chinese, '另一个中文选项。', '一个长度明显不同的干扰项。', '最后一个测试用译文。'] }
  })
  const round = await data<{ summary: { id: string } }>(await page.request.post('/api/v1/practice/rounds', {
    headers,
    data: {
      title: '三十题排版复验', judgeMode: 'IMMEDIATE', requested: questions.length, questions,
      settings: { sources: ['FAVORITE_LINES'], videoIds: [], topicCodes: [], levelCodes: [],
        modes: ['en-zh', 'fill', 'self'], favoritesOnly: false },
    },
  }))
  await page.goto(`/practice?round=${round.summary.id}`)
  await expect(practiceLink).toHaveAttribute('aria-current', 'page')
  await expect(page.getByRole('navigation', { name: '自我检测导航' })).toHaveCount(0)
  await page.getByRole('button', { name: '答题布局', exact: true }).click()
  const layout = page.getByRole('dialog', { name: '答题布局', exact: true })
  await layout.getByRole('button', { name: '多题', exact: true }).click()
  await layout.getByRole('button', { name: '关闭', exact: true }).click()
  const list = page.getByRole('region', { name: '题目列表', exact: true })
  const navigator = page.getByRole('navigation', { name: '答题导航' })
  const firstQuestion = list.getByRole('region', { name: questions[0].prompt, exact:true })
  const firstPrompt = firstQuestion.getByRole('heading', { name: questions[0].prompt, exact:true })
  const finalPrompt = list.getByRole('heading', { name: questions[29].prompt, exact:true })
  await expect(list.getByRole('heading', { name: '答题卡', exact: true })).toHaveCount(30)
  await expect(list.getByRole('heading', { name: '题目描述', exact: true })).toHaveCount(0)
  const stemBounds = (await firstPrompt.boundingBox())!
  const answerBounds = (await firstQuestion.getByRole('heading', { name: '答题卡', exact: true }).boundingBox())!
  expect(answerBounds.y).toBeGreaterThan(stemBounds.y + stemBounds.height)
  await expect(firstQuestion.getByRole('radio')).toHaveCount(4)
  expect(await list.evaluate(container =>
    container.scrollHeight > container.clientHeight && !Array.from(container.querySelectorAll('section div')).some(element => {
      const { overflowY } = getComputedStyle(element)
      return ['auto', 'scroll'].includes(overflowY) && element.scrollHeight > element.clientHeight
    }),
  )).toBe(true)

  // Implicit grid rows must retain enough height for the longest item, even with many rows.
  expect(await list.locator('.exam-inline').evaluateAll(tiles=>tiles.every(tile=>tile.scrollHeight<=tile.clientHeight+1))).toBe(true)
  const jumpToLastQuestion = () => navigator.getByRole('button', { name: /^第 30 题，/u }).click()
  await jumpToLastQuestion()
  await expect(finalPrompt).toBeFocused()
  await expect(finalPrompt).toBeInViewport()
  await expect(firstPrompt).not.toBeInViewport()
  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByRole('button',{name:'展开题号栏'}).click()
  await jumpToLastQuestion()
  await expect(finalPrompt).toBeInViewport()
  const finalQuestion = list.getByRole('region', { name: questions[29].prompt, exact:true })
  const assess = finalQuestion.getByRole('button', { name: '认识', exact: true })
  await expect(assess).toBeInViewport()
  await assess.click()
  await expect(finalQuestion.getByRole('status')).toContainText('认识')
  await page.getByRole('button',{name:'展开题号栏'}).click()
  await expect(navigator.getByRole('button', { name: '第 30 题，认识', exact: true })).toHaveAttribute('aria-current', 'step')
  expect(await list.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
})

test('multi-source setup, focus, column layouts and bookmarks work on desktop and mobile', async ({page})=>{
  const questions=Array.from({length:5},(_,i)=>{
    const english='keep up with '+['the news','the class','my family','schoolwork','changes'][i]
    return {id:'self:'+i,mode:'self',prompt:english,answer:'跟上',options:[],
      item:{id:'phrase:'+i,kind:'word',english,chinese:'跟上'}}
  })
  const summary={id:'18',title:'短语练习',favorite:false,submitted:false,requested:5,questionCount:5,
    createdAt:'2026-12-01T00:00:00Z',updatedAt:'2026-12-01T00:00:00Z'}
  const round={summary,questions,revision:1,favoriteQuestions:[] as number[],state:{position:0,statuses:{},responses:{},finished:false}}
  let exists=false
  const defaults:Record<string,unknown>={
    '/users/me':{id:'1',username:'test'},'/users/me/preferences':{preferences:{quickSetupPending:false}},
    '/folders/tree':{rootId:'1',items:[]},'/library/search':{items:[],total:0},
    '/auth/csrf':{headerName:'X-CSRF-Token',token:'test'},
  }
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.slice(7)
    const reply=(data:unknown)=>route.fulfill({json:{data}})
    if (path==='/practice/rounds/available') {
      const total=req.postDataJSON().favoritesOnly ? 5 : 9001
      return reply({total,maximum:Math.min(total,5000)})
    }
    if (path==='/practice/rounds/draw') {
      exists=true
      return reply(round)
    }
    if (path==='/practice/rounds') {
      const items=exists && (!url.searchParams.has('favoritesOnly') || summary.favorite) ? [summary] : []
      return reply({items,total:items.length})
    }
    if (path.startsWith('/practice/rounds/18/bookmarks/')) {
      const n=Number(path.split('/').at(-1))
      const mark=req.postDataJSON().favorite
      if (n===0) summary.favorite=mark
      else round.favoriteQuestions=mark ? [n] : []
      return route.fulfill({status:204})
    }
    if (path==='/practice/rounds/18/progress') {
      round.state=req.postDataJSON().state
      summary.submitted=round.state.finished
      round.revision++
      return reply({revision:round.revision,submitted:summary.submitted})
    }
    if (path==='/practice/rounds/18') {
      if (req.method()==='DELETE') { exists=false; return route.fulfill({status:204}) }
      return reply(round)
    }
    return reply(defaults[path]??[])
  })
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  const option=(name:string)=>page.getByRole('checkbox',{name,exact:true})
  await page.setViewportSize({width:1366,height:820})
  await page.goto('/practice')
  await expect(page.getByLabel('自测名称')).toHaveValue(/^自测\d{8}$/)
  await expect(page.getByText('判题方式')).toHaveCount(0)
  const count=page.getByLabel('题目数量',{exact:true})
  await expect(option('仅收藏')).toBeChecked()
  await option('词汇').uncheck()
  await expect(count).toBeDisabled()
  await option('台词').check()
  await expect(button('选择视频')).toBeHidden()
  await page.locator('.practice-scope summary').click()
  await expect(button('选择视频')).toBeVisible()
  await expect(button('选择级别')).toBeHidden()
  await option('短语').check()
  await expect(button('选择级别')).toBeVisible()
  await option('英文选中文').uncheck()
  await expect(count).toBeDisabled()
  await option('认识判断').check()
  await option('听台词写句子').check()
  await option('仅收藏').uncheck()
  await expect(count).toHaveAttribute('max','5000')
  await count.fill('5001')
  await expect(count).toHaveValue('5000')
  await option('仅收藏').check()
  await expect(count).toHaveAttribute('max','5')
  await expect(button('10 题')).toBeDisabled()
  await page.getByLabel('自测名称').clear()
  await expect(count).toBeDisabled()
  await page.getByLabel('自测名称').fill(summary.title)
  await button('5 题').click()
  const request=page.waitForRequest(r=>r.url().endsWith('/practice/rounds/draw'))
  await startExercise(page)
  expect((await request).postDataJSON()).toMatchObject({title:summary.title,requested:5,
    settings:{sources:['LINES','PHRASES'],modes:['self','listen-line'],favoritesOnly:true}})
  await expect(page.locator('.exam-toolbar button')).toHaveCount(3)
  await button('全屏专注').click()
  await expect(page.locator('.practice-exam')).toHaveCSS('width','1366px')
  await page.keyboard.press('Escape')
  await expect(button('全屏专注')).toBeVisible()
  const nav=page.getByRole('navigation',{name:'答题导航'})
  await button('收起题号栏').click()
  await expect(nav).toBeHidden()
  await button('展开题号栏').click()
  await button('收藏第 1 题').click()
  await expect(button('取消收藏第 1 题')).toBeVisible()
  await button('不认识').click()
  await expect(page.getByRole('progressbar',{name:'答题进度'})).toHaveJSProperty('value',1)
  await expect(page.getByRole('progressbar',{name:'答题进度'})).toHaveAttribute('aria-valuetext','20%')
  for(const [filter,count] of Object.entries({收藏:1,未作答:4,错题:1,全部:5})) {
    await nav.getByRole('button',{name:filter,exact:true}).click()
    await expect(nav.locator('.numbers button')).toHaveCount(count)
  }
  const list=page.getByRole('region',{name:'题目列表'})
  const columns=()=>list.evaluate(el=>getComputedStyle(el).gridTemplateColumns.split(' ').length)
  for(const [label,count] of Object.entries({单栏:1,双栏:2,三栏:3})) {
    await button('答题布局').click()
    await button('多题').click()
    await button(label).click()
    await page.keyboard.press('Escape')
    await expect.poll(columns).toBe(count)
  }
  await expect(list.locator('[data-current-question]')).toHaveCSS('box-shadow','none')
  await expect.poll(()=>list.locator('.exam-inline').evaluateAll(cards=>{
    const boxes=cards.map(el=>el.getBoundingClientRect())
    return boxes[3].top < boxes[0].bottom && boxes[3].top >= boxes[1].bottom
  })).toBe(true)
  for(let i=0;i<4;i++) await button('认识').first().click()
  await expect(page.getByText('已完成 100%')).toBeVisible()
  await page.reload()
  await expect(button('取消收藏第 1 题')).toBeVisible()
  await button('自测概要').click()
  await expect(page.getByRole('img',{name:'正确率 80%'})).toBeVisible()
  await button('查看第 2 题').click()
  await expect(page.locator('#practice-question-title')).toHaveText(questions[1].prompt)
  await page.setViewportSize({width:390,height:844})
  await expect.poll(columns).toBe(1)
  await button('展开题号栏').click()
  await nav.getByRole('button',{name:/第 5 题/}).click()
  await expect(nav).toBeHidden()
  await expect(page.locator('#practice-question-title')).toBeInViewport()
  expect(await list.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
  await page.setViewportSize({width:1366,height:820})
  await button('自测概要').click()
  await button('抽题记录').click()
  const recent=page.getByRole('navigation',{name:'最近自测'}).getByRole('link')
  await recent.click({button:'right'})
  await page.getByRole('menuitem',{name:'收藏自测'}).click()
  await expect(recent.locator('[aria-label="已收藏"]')).toBeVisible()
  await page.getByRole('link',{name:'收藏自测',exact:true}).click()
  await expect(button('取消收藏')).toBeVisible()
  await recent.click({button:'right'})
  await page.getByRole('menuitem',{name:'删除自测'}).click()
  await button('取消').click()
  await expect(recent).toBeVisible()
  await button('删除自测').click()
  await button('确认删除').click()
  await expect(page.getByText('还没有收藏的自测。')).toBeVisible()
  await expect(recent).toHaveCount(0)
})
