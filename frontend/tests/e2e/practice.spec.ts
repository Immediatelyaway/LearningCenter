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

  await page.goto('/practice')
  await page.getByRole('radio',{name:'提交后判题',exact:true}).check()
  await page.getByRole('checkbox',{name:'视频词汇',exact:true}).uncheck()
  await page.getByRole('checkbox',{name:'收藏单词',exact:true}).check()
  await page.getByRole('checkbox',{name:'按题型指定数量'}).check()
  await page.getByLabel('听单词写单词题数',{exact:true}).fill('1')
  await page.getByLabel('听台词写句子题数',{exact:true}).fill('1')
  await expect(page.getByRole('checkbox',{name:'视频台词',exact:true})).toBeChecked()
  await startExercise(page)

  await page.waitForURL(/round=\d+/)
  const roundId=new URL(page.url()).searchParams.get('round')
  const saved=await data<{questions:{mode:string;answer:string}[]}>(await page.request.get('/api/v1/practice/rounds/'+roundId))
  const wordIndex=saved.questions.findIndex(item=>item.mode==='listen-word')
  const lineIndex=saved.questions.findIndex(item=>item.mode==='listen-line')
  expect(saved.questions.map(question=>question.answer).sort()).toEqual(['Please listen carefully.','moonbeam'])
  const jump=(index:number)=>page.getByRole('navigation',{name:'答题导航',exact:true}).getByRole('button',{name:new RegExp(`^第 ${index+1} 题，`)}).click()
  await jump(lineIndex)
  await expect(page.locator('#practice-question-title')).toHaveText('听原声，写出英文台词')
  await expect(page.getByText('Please listen carefully.',{exact:true})).toHaveCount(0)
  const playLine=page.getByRole('button',{name:'播放原声',exact:true})
  await playLine.click()
  const player=page.locator('audio')
  await expect.poll(async()=>player.evaluate((el:HTMLAudioElement)=>el.paused ? 0 : el.currentTime)).toBeGreaterThanOrEqual(.8)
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
  await expect(page.getByText(/已记录本题答案/)).toBeVisible()
  await expect.poll(async()=>{
    const round=await data<{state:{responses:Record<string,string>}}>(await page.request.get('/api/v1/practice/rounds/'+roundId))
    return Object.values(round.state.responses)
  }).toEqual(['MOONBEAM!'])
  await page.reload()
  await expect(page.getByRole('textbox',{name:'听写单词',exact:true})).toHaveValue('MOONBEAM!')
  await jump(lineIndex)
  await page.getByRole('textbox',{name:'听写台词',exact:true}).fill('Please listen quickly.')
  await page.getByRole('button',{name:'确认答案',exact:true}).click()
  await expect(page.getByText('Please listen carefully.',{exact:true})).toHaveCount(0)
  await page.getByRole('button',{name:'结束练习',exact:true}).click()
  await page.getByRole('button',{name:'提交练习',exact:true}).click()
  await expect(page.getByRole('heading',{name:'练习小结',exact:true})).toBeVisible()
  const lineReview=page.locator('details').filter({hasText:'听原声，写出英文台词'})
  await expect(lineReview.locator('summary')).toContainText('答错')
  await lineReview.locator('summary').click()
  await expect(lineReview.getByRole('link',{name:video.filename})).toBeVisible()
  await expect(lineReview).toContainText('Please listen quickly.')
  await expect(page.locator('details').filter({hasText:'听发音，写出单词'}).locator('summary')).toContainText('答对')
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
  await page.getByRole('checkbox',{name:'视频词汇',exact:true}).uncheck()
  await page.getByRole('checkbox',{name:'英文选中文',exact:true}).uncheck()
  await page.getByRole('checkbox',{name:'听台词写句子',exact:true}).check()
  await startExercise(page)
  await page.getByRole('button',{name:'播放原声',exact:true}).click()
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('test:local-playback'))).toBe(key)
  await expect.poll(()=>page.locator('audio').evaluate((audio:HTMLAudioElement)=>audio.paused ? 0 : audio.currentTime)).toBeGreaterThanOrEqual(.75)
  await page.getByRole('button',{name:'停止播放',exact:true}).click()
  await expect(page.locator('audio')).toHaveCount(0)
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
  const summary = page.getByRole('heading', { name: '练习小结', exact: true })
  const finish = page.getByRole('button', { name: '结束练习', exact: true })
  const settings = page.getByRole('button', { name: '返回设置', exact: true })
  const reveal = page.getByRole('button', { name: '查看答案', exact: true })
  const videoWords = page.getByRole('checkbox', { name: '视频词汇', exact: true })
  const englishToChinese = page.getByRole('checkbox', { name: '英文选中文', exact: true })
  const chineseToEnglish = page.getByRole('checkbox', { name: '中文选英文', exact: true })
  const fill = page.getByRole('checkbox', { name: '首字母填空', exact: true })
  const self = page.getByRole('checkbox', { name: '认识判断', exact: true })

  const sources = page.getByRole('group', { name: '题目来源', exact: true })
  const optionBounds = await Promise.all(['视频词汇', '收藏单词', '收藏台词'].map(name =>
    sources.getByText(name, { exact: true }).boundingBox()))
  expect(Math.abs(optionBounds[0]!.y - optionBounds[1]!.y)).toBeLessThanOrEqual(1)
  expect(Math.abs(optionBounds[0]!.y - optionBounds[2]!.y)).toBeLessThanOrEqual(1)
  const submitRound = async () => {
    await finish.click()
    await expect(page.getByRole('heading',{name:'题目总览',exact:true})).toBeVisible()
    const overview=page.getByRole('table').filter({ has:page.getByRole('columnheader',{ name:'序号' }) })
    await expect(overview.getByRole('columnheader',{ name:'序号' })).toHaveAttribute('aria-sort','ascending')
    await overview.getByRole('button',{ name:'序号',exact:true }).click()
    await expect(overview.getByRole('columnheader',{ name:'序号' })).toHaveAttribute('aria-sort','descending')
    await page.getByRole('button',{name:'提交练习',exact:true}).click()
    await expect(summary).toBeVisible()
  }
  await page.getByLabel('自测名称').fill('视频词汇判题复验')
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
    const examNavigation=page.getByRole('navigation',{ name:'自我检测导航' })
    await examNavigation.getByRole('button',{ name:'考生须知',exact:true }).click()
    await expect(page.getByRole('heading',{ name:'考生须知',exact:true })).toBeVisible()
    await examNavigation.getByRole('button',{ name:'答题页面',exact:true }).click()
    await page.getByRole('button',{ name:'答题布局',exact:true }).click()
    const layout=page.getByRole('dialog',{ name:'答题布局',exact:true })
    await layout.getByRole('button',{ name:'多题',exact:true }).click()
    await layout.getByRole('button',{ name:'关闭',exact:true }).click()
    const questionList=page.getByRole('region',{ name:'题目列表',exact:true })
    await expect(questionList.getByRole('heading',{ name:'答题卡',exact:true })).toHaveCount(2)
    await expect(questionList.getByRole('heading',{ name:'题目描述',exact:true })).toHaveCount(0)
    await page.getByRole('button',{ name:'答题布局',exact:true }).click()
    await layout.getByRole('button',{ name:'单题',exact:true }).click()
    await layout.getByRole('button',{ name:'纵向',exact:true }).click()
    await layout.getByRole('button',{ name:'关闭',exact:true }).click()
    const splitter=page.getByRole('separator',{ name:'调整题目和答题卡的比例' })
    await expect(splitter).toHaveAttribute('aria-orientation','horizontal')
    await splitter.focus()
    await splitter.press('ArrowDown')
    await expect(splitter).toHaveAttribute('aria-valuenow','55')
    await expect(stem).toHaveText(word)
    const options = page.getByRole('radio')
    expect(await options.count()).toBeGreaterThanOrEqual(2)
    const choices=await options.all()
    const wrongChoice=(await Promise.all(choices.map(async choice=>({choice,text:await choice.getAttribute('aria-label')}))))
      .find(option=>option.text?.trim().replace(/\s+/g,' ')!==eligible.get(word))!
    await wrongChoice.choice.check()
    await page.getByRole('button', { name: '确认答案', exact: true }).click()
    const learning=page.getByRole('dialog',{name:'学习提升',exact:true})
    await expect(learning).toBeVisible()
    await expect(learning.getByRole('heading',{name:word,exact:true})).toBeVisible()
    await expect(learning.getByRole('button',{name:'发音',exact:true})).toBeVisible()
    await learning.getByRole('button',{name:'继续答题',exact:true}).click()
    await expect(answer).toHaveAttribute('data-status', 'incorrect')
    await page.getByRole('button', { name: '下一题', exact: true }).click()
    const next = (await stem.innerText()).trim()
    expect(eligible.has(next)).toBe(true)
    expect(next).not.toBe(word)
    await reveal.click()
    await expect(answer).toContainText(next)
    await page.getByRole('button', { name: '上一题', exact: true }).click()
    await expect(stem).toHaveText(word)
    await expect(answer).toBeVisible()
    await page.getByRole('button', { name: '下一题', exact: true }).click()
    await submitRound()
    await examNavigation.getByRole('button',{ name:'整体分析',exact:true }).click()
    await expect(page.getByRole('heading',{ name:'整体分析',exact:true })).toBeVisible()
    const analysis=page.getByRole('region',{ name:'题型作答统计' })
    await expect(analysis.getByRole('row').filter({hasText:'英文选中文'}).getByRole('cell')).toHaveText(['2','0','1','1','0'])
    const grip=analysis.getByRole('separator',{ name:'调整题型列宽' })
    const originalWidth=Number(await grip.getAttribute('aria-valuenow'))
    await grip.press('ArrowRight')
    await expect.poll(async()=>Number(await grip.getAttribute('aria-valuenow'))).toBeGreaterThan(originalWidth)
    await settings.click()
    await page.getByRole('link',{name:'查看全部自测',exact:true}).click()
    const record=page.getByRole('row').filter({hasText:'视频词汇判题复验'})
    await expect(record).toContainText('已完成')
    await record.getByRole('button',{name:'查看结果',exact:true}).click()
    await expect(summary).toBeVisible()
    await settings.click()
  })

  await test.step('reverse choice and restrict another round to saved video words', async () => {
    await englishToChinese.uncheck()
    await chineseToEnglish.check()
    await count.fill('1')
    await startExercise(page)
    await expect(stem).toHaveText(/\p{Script=Han}/u)
    await reveal.click()
    await expect(answer).toBeVisible()
    await submitRound()
    await settings.click()

    const topic = vocabulary.tags.find(tag => tag.kind === 'TOPIC'
      && vocabulary.words.some(word => word.lemma === 'significant' && word.tagCodes.includes(tag.code)))
    if (topic) {
      await pick(page, '选择主题', topic.name)
      await expect(page.getByRole('list',{name:'已选主题',exact:true})).toContainText(topic.name)
    }
    await page.getByRole('checkbox', { name: '只抽已收藏单词', exact: true }).check()
    await chineseToEnglish.uncheck()
    await self.check()
    await startExercise(page)
    await expect(stem).toHaveText('significant')
    await reveal.click()
    await expect(answer).toContainText('significant')
    await submitRound()
    await settings.click()
  })

  await test.step('fill a favorite line and self-assess it on a narrow screen', async () => {
    await page.setViewportSize({ width: 390, height: 844 })
    expect(await page.locator('main').evaluate(view => view.scrollWidth <= view.clientWidth)).toBe(true)
    await videoWords.uncheck()
    await page.getByRole('checkbox', { name: '收藏台词', exact: true }).check()
    await self.uncheck()
    await fill.check()
    await startExercise(page)
    await expect(stem).toHaveText('练习使人进步。')
    await expect(page.getByText('P_______ m____ p_______.', { exact: true })).toBeVisible()
    await page.getByRole('textbox', { name: '填写英文答案', exact: true }).fill('practice makes progress')
    await page.getByRole('button', { name: '确认答案', exact: true }).click()
    await expect(answer).toContainText('答对')
    await expect(answer).toContainText('Practice makes progress.')
    expect(await page.locator('main').evaluate(view => view.scrollWidth <= view.clientWidth)).toBe(true)
    await submitRound()
    await settings.click()
    await fill.uncheck()
    await self.check()
    await startExercise(page)
    await expect(stem).toHaveText('Practice makes progress.')
    await page.getByRole('button', { name: '不认识', exact: true }).click()
    await page.getByRole('dialog',{name:'学习提升'}).getByRole('button',{name:'继续答题'}).click()
    await expect(answer).toContainText('练习使人进步。')
    await submitRound()
    await expect(summary).toBeVisible()
    await expect(page.locator('.practice-totals')).toContainText('不认识')
    await page.getByRole('button', { name: '再练一次', exact: true }).click()
    await expect(stem).toHaveText('Practice makes progress.')
    await expect(answer).toHaveCount(0)
    await submitRound()
    await settings.click()
  })

  await test.step('draw a saved word on its own after resetting its video filters', async () => {
    await page.getByRole('checkbox', { name: '收藏台词', exact: true }).uncheck()
    await page.getByRole('checkbox', { name: '收藏单词', exact: true }).check()
    await pick(page, '选择视频')
    await pick(page, '选择主题')
    await pick(page, '选择级别')
    await startExercise(page)
    await expect(stem).toHaveText('significant')
    await page.getByRole('button', { name: '认识', exact: true }).click()
    await expect(answer).toContainText('认识')
  })

  await test.step('defer scoring, reopen from history, and submit the saved response', async () => {
    await settings.click()
    await page.getByLabel('自测名称').fill('延迟判题复验')
    await page.getByRole('radio',{name:'提交后判题',exact:true}).check()
    await page.getByRole('checkbox',{name:'按题型指定数量'}).check()
    await page.getByLabel('首字母填空题数').fill('1')
    await startExercise(page)
    await expect(stem).toBeVisible()
    await page.getByRole('textbox',{name:'填写英文答案'}).fill('wrong answer')
    await page.getByRole('button',{name:'确认答案',exact:true}).click()
    await expect(answer).toHaveCount(0)
    await expect(page.getByRole('dialog',{name:'学习提升'})).toHaveCount(0)
    await settings.click()
    await page.getByRole('button',{name:'展开侧栏',exact:true}).click()
    await page.getByRole('link',{name:'查看全部自测',exact:true}).click()
    const unfinished=page.getByRole('row').filter({hasText:'延迟判题复验'})
    await unfinished.getByRole('button',{name:'继续答题',exact:true}).click()
    await expect(page.getByRole('textbox',{name:'填写英文答案'})).toHaveValue('wrong answer')
    await page.reload()
    await expect(page.getByRole('textbox',{name:'填写英文答案'})).toHaveValue('wrong answer')
    await submitRound()
    await expect(page.locator('.practice-totals')).toContainText('答错')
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
  await expect(page.getByRole('navigation', { name: '自我检测导航' })).toBeVisible()
  await page.getByRole('button', { name: '答题布局', exact: true }).click()
  const layout = page.getByRole('dialog', { name: '答题布局', exact: true })
  await layout.getByRole('button', { name: '多题', exact: true }).click()
  await layout.getByRole('button', { name: '关闭', exact: true }).click()
  const list = page.getByRole('region', { name: '题目列表', exact: true })
  const navigator = page.getByRole('navigation', { name: '答题导航' })
  const firstQuestion = list.getByRole('region', { name: /^1\./u })
  const firstPrompt = firstQuestion.getByRole('heading', { name: /^1\./u })
  const finalPrompt = list.getByRole('heading', { name: /^30\./u })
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

  const jumpToLastQuestion = () => navigator.getByRole('button', { name: /^第 30 题，/u }).click()
  await jumpToLastQuestion()
  await expect(finalPrompt).toBeFocused()
  await expect(finalPrompt).toBeInViewport()
  await expect(firstPrompt).not.toBeInViewport()
  await page.getByRole('button', { name: '上一题', exact: true }).click()
  await expect(list.getByRole('heading', { name: /^29\./u })).toBeInViewport()

  await page.setViewportSize({ width: 390, height: 844 })
  await jumpToLastQuestion()
  await expect(finalPrompt).toBeInViewport()
  const finalQuestion = list.getByRole('region', { name: /^30\./u })
  const assess = finalQuestion.getByRole('button', { name: '认识', exact: true })
  await expect(assess).toBeInViewport()
  await assess.click()
  await expect(finalQuestion.getByRole('status')).toContainText('认识')
  await expect(navigator.getByRole('button', { name: '第 30 题，认识', exact: true })).toHaveAttribute('aria-current', 'step')
  expect(await list.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
})
