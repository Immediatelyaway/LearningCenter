import { test, expect, type Page } from '@playwright/test'
import type { AgentChat, AgentGroup, ChatDetail } from '../../src/features/agent/agentChat'
import type { SavedRound } from '../../src/features/practice/practiceRounds'
import { skipQuickSetup } from './quickSetup'

async function register(page: Page) {
  const username='agent_'+Date.now()+'_'+Math.floor(Math.random()*9999)
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('邮箱',{exact:true}).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await expect(page.getByRole('heading',{name:'我的资料库'})).toBeVisible()
}

test('workspace agent supports model and approval choices, grouped chats, and inspectable execution', async ({page}) => {
  await register(page)
  const chats = new Map<string,ChatDetail>()
  let groups: AgentGroup[] = []
  let initialChat: AgentChat | undefined
  let turnRequest: Record<string,unknown> | undefined
  let questionResponse = ''
  const stamp = new Date().toISOString()
  await page.route('**/api/v1/agent/**',async route => {
    const req=route.request()
    const path=new URL(req.url()).pathname.replace('/api/v1/agent','')
    const search=new URL(req.url()).searchParams.get('q')?.toLowerCase()
    const method=req.method()
    if (path==='/models') return route.fulfill({
      json:{items:[{id:'41',name:'低耗文本',provider:'本机服务'},{id:'42',name:'视觉基座',provider:'本机服务',vision:true}],defaultModelId:'41'},
    })
    if (path==='/groups' && method==='GET') return route.fulfill({json:groups})
    if (path==='/groups' && method==='POST') {
      const group={id:'7',name:req.postDataJSON().name as string}
      groups=[group]
      return route.fulfill({status:201,json:group})
    }
    if (path==='/chats' && method==='GET') return route.fulfill({json:[...chats.values()]
      .filter(value=>!search || [value.chat.title,...value.messages.map(message=>message.text)].some(text=>text.toLowerCase().includes(search)))
      .map(value=>value.chat)})
    if (path==='/chats' && method==='POST') {
      const chat: AgentChat={...req.postDataJSON(),id:'12',favorited:false,updatedAt:stamp,busy:false}
      initialChat={...chat}
      chats.set(chat.id,{chat,messages:[]})
      return route.fulfill({status:201,json:chat})
    }
    const match=/^\/chats\/(\d+)(?:\/(turns|resolve))?$/.exec(path)
    const detail=match ? chats.get(match[1]) : undefined
    if (!detail) return route.fulfill({status:404,json:{message:'找不到对话'}})
    if (method==='PATCH') {
      detail.chat={...detail.chat,...req.postDataJSON()}
      return route.fulfill({json:detail.chat})
    }
    if (match?.[2]==='turns') {
      turnRequest=req.postDataJSON()
      detail.messages=[{id:'1',role:'USER',text:String(turnRequest?.text),createdAt:stamp,attachments:[{name:'notes.txt',kind:'TEXT',size:7}]}]
      detail.pending={id:'10',kind:'APPROVAL',tool:'READ_SUBTITLES',title:'允许读取字幕？',description:'读取课程片段中的字幕。',
        options:[{value:'approve',label:'批准读取'},{value:'decline',label:'拒绝'}]}
      return route.fulfill({status:202,json:detail})
    }
    if (match?.[2]==='resolve') {
      const choice=req.postDataJSON()
      if (choice.pendingId==='10' && choice.decision==='approve') {
        detail.pending={id:'11',kind:'QUESTION',tool:'READ_SUBTITLES',title:'需要读取哪个片段？',options:[]}
      } else if (choice.pendingId==='11') {
        questionResponse=choice.decision
        detail.pending=null
        detail.messages.push({id:'2',role:'TOOL',text:'读到一条字幕。',createdAt:stamp,
          details:{tool:'READ_SUBTITLES',videoId:'911',videoTitle:'课程片段',trackId:'712',cues:[{startMs:9000,text:'How are you?',translation:'你好。'}]}})
        detail.messages.push({id:'3',role:'ASSISTANT',text:'已整理英文问候表达。',createdAt:stamp,details:{videoId:'911',videoTitle:'课程片段'}})
      }
      return route.fulfill({status:202,json:detail})
    }
    return route.fulfill({json:detail})
  })

  const rail=page.getByRole('navigation',{name:'主导航'})
  await rail.getByRole('link',{name:'智能体',exact:true}).click()
  const sidebar=page.getByRole('navigation',{name:'聊天记录'})
  await sidebar.getByRole('button',{name:'新建聊天文件夹'}).click()
  const groupDialog=page.getByRole('dialog',{name:'新建聊天文件夹'})
  await groupDialog.getByLabel('文件夹名称').fill('英语问候')
  await groupDialog.getByRole('button',{name:'创建',exact:true}).click()
  await sidebar.getByRole('button',{name:'在此新建聊天'}).click()

  const composer=page.getByRole('form',{name:'智能体消息'})
  const suggestions=page.getByRole('region',{name:'试试这些任务'})
  const input=composer.getByRole('textbox',{name:'聊天消息'})
  await expect(page.getByRole('heading',{name:'需要帮助吗？'})).toHaveCSS('text-align','center')
  await expect(suggestions.getByRole('button')).toHaveText(['生成自测','创建计划','分析学习','上传视频','更多任务'])
  const more = suggestions.getByRole('button',{name:'更多任务',exact:true})
  await expect(more).toHaveAttribute('aria-expanded','false')
  await expect(suggestions.getByRole('button',{name:'搜索台词',exact:true})).toBeHidden()
  await more.press('Enter')
  await expect(more).toHaveAttribute('aria-expanded','true')
  await suggestions.getByRole('button',{name:'搜索台词'}).click()
  await expect(input).toHaveValue('在台词中搜索 make progress')
  await expect(input).toBeFocused()
  expect(await input.evaluate((field: HTMLTextAreaElement)=>field.value.slice(field.selectionStart,field.selectionEnd))).toBe('make progress')
  await suggestions.getByRole('button',{name:'导出视频清单'}).click()
  await expect(input).toHaveValue('导出资料库视频清单为 Word')
  const chooseVideo=page.waitForEvent('filechooser')
  await suggestions.getByRole('button',{name:'上传视频'}).click()
  await chooseVideo
  await expect(input).toHaveValue('上传视频')
  expect(initialChat).toBeUndefined()
  const wideViewport=page.viewportSize()!
  await page.setViewportSize({width:390,height:740})
  await expect(suggestions.getByRole('button',{name:'导出视频清单'})).toBeVisible()
  expect(await suggestions.evaluate(element=>element.scrollWidth<=element.clientWidth)).toBe(true)
  await more.press('Space')
  await expect(more).toHaveAttribute('aria-expanded','false')
  await expect(suggestions.getByRole('button',{name:'导出视频清单'})).toBeHidden()
  await page.setViewportSize(wideViewport)
  await expect(page.getByRole('complementary',{name:'资源导航'}).getByText('智能体',{exact:true})).toBeVisible()
  await composer.getByRole('button',{name:'选择模型',exact:true}).click()
  await expect(page.getByRole('listbox',{name:'可用模型'})).toHaveCount(0)
  await page.getByRole('button',{name:'选择基座模型'}).click()
  await expect(page.getByRole('listbox',{name:'可用模型'}).getByRole('option')).toHaveCount(2)
  await expect(page.getByRole('listbox',{name:'可用模型'}).getByRole('option',{selected:true})).toHaveCount(0)
  await page.getByRole('option',{name:/本机服务 · 视觉基座/}).click()
  await expect.poll(async () => (await (await page.request.get('/api/v1/users/me/preferences')).json()).data.preferences.agentModelId)
    .toBe('42')
  await expect(page.getByRole('listbox',{name:'可用模型'})).toHaveCount(0)
  await page.keyboard.press('Escape')
  await page.getByRole('combobox',{name:'工具批准设置'}).click()
  await page.getByRole('option',{name:'逐项确认'}).click()
  await composer.getByRole('button',{name:'思考强度：均衡'}).click()
  await page.getByRole('slider',{name:'思考强度'}).press('End')
  await expect(composer.getByRole('button',{name:'思考强度：精细'})).toBeVisible()
  await page.keyboard.press('Escape')
  await composer.locator('input[type=file]').setInputFiles({name:'notes.txt',mimeType:'text/plain',buffer:Buffer.from('Welcome')})
  await expect(composer.getByRole('list',{name:'已选附件'})).toContainText('notes.txt')
  await composer.getByRole('button',{name:'预览 notes.txt'}).click()
  const preview=page.getByRole('dialog',{name:'notes.txt'})
  await expect(preview).toContainText('Welcome')
  await preview.getByRole('button',{name:'关闭'}).click()
  await composer.getByRole('textbox',{name:'聊天消息'}).fill('帮我读取课程字幕')
  await composer.getByRole('button',{name:'发送消息'}).click()
  await expect(page).toHaveURL(/\/agent\/12$/)
  await expect(suggestions).toHaveCount(0)
  const prompt=page.getByRole('region',{name:'待你处理'})
  await expect(prompt).toContainText('允许读取字幕？')
  expect(initialChat).toMatchObject({groupId:'7',modelId:'42',approval:'ASK',strength:'PRECISE'})
  expect(turnRequest).toMatchObject({text:'帮我读取课程字幕',attachments:[{name:'notes.txt',kind:'TEXT',content:'Welcome'}]})
  await expect(composer.getByRole('button',{name:'思考强度：精细'})).toContainText('视觉基座')
  await expect(page.getByRole('combobox',{name:'工具批准设置'})).toContainText('逐项确认')
  await prompt.getByRole('button',{name:'批准读取'}).click()

  await prompt.getByLabel('回答智能体').fill('开头片段')
  await prompt.getByRole('button',{name:'提交回答'}).click()
  await expect(page.getByText('已整理英文问候表达。')).toBeVisible()
  expect(questionResponse).toBe('开头片段')
  await page.locator('.turn-history > summary').click()
  const trace=page.getByRole('article',{name:'工具执行记录'})
  const cue=trace.getByRole('link',{name:'定位到 00:09'})
  await expect(cue).toBeHidden()
  await trace.getByText('读取字幕').click()
  await expect(cue).toBeVisible()
  await expect(cue).toHaveAttribute('href','/study/911?at=9000&track=712')
  await expect(trace).toContainText('How are you?')

  await page.getByRole('button',{name:'收藏聊天',exact:true}).click()
  await sidebar.getByRole('button',{name:'只看收藏的聊天'}).click()
  await expect(sidebar.getByRole('link',{name:'帮我读取课程字幕'})).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button',{name:'取消收藏聊天',exact:true})).toBeVisible()
  await expect(sidebar.getByRole('region',{name:'英语问候'})).toContainText('帮我读取课程字幕')
  await sidebar.getByRole('button',{name:'搜索聊天'}).click()
  const search=page.getByRole('dialog',{name:'搜索聊天'})
  await search.getByRole('searchbox',{name:'搜索聊天'}).fill('英文问候表达')
  await expect(search.getByRole('link',{name:'帮我读取课程字幕'})).toBeVisible()
  await page.keyboard.press('Escape')

  await page.getByRole('button',{name:'整理聊天'}).click()
  const manage=page.getByRole('dialog',{name:'整理聊天'})
  await manage.getByLabel('聊天名称').fill('课堂问候')
  await manage.getByRole('combobox',{name:'聊天文件夹'}).click()
  await page.getByRole('option',{name:'最近聊天'}).click()
  await manage.getByRole('button',{name:'保存'}).click()
  await expect(page.getByRole('heading',{name:'课堂问候'})).toBeVisible()
  await expect(sidebar.getByRole('region',{name:'最近聊天'})).toContainText('课堂问候')

  await composer.getByRole('button',{name:'思考强度：精细'}).click()
  await page.getByRole('button',{name:'选择基座模型'}).click()
  await page.getByRole('button',{name:'清除模型选择'}).click()
  await expect.poll(()=>chats.get('12')?.chat.modelId).toBeNull()
  await expect.poll(async () => (await (await page.request.get('/api/v1/users/me/preferences')).json()).data.preferences.agentModelId)
    .toBe('')
  await page.reload()
  await expect(composer.getByRole('button',{name:'选择模型',exact:true})).toBeEnabled()
  await input.fill('目前我有多少视频？')
  await expect(composer.getByRole('button',{name:'发送消息'})).toBeEnabled()
})

test('workspace agent creates a playable IELTS round and a calendar plan after approval', async ({page}) => {
  await register(page)
  const data = async <T>(path: string): Promise<T> => {
    const response = await page.request.get('/api/v1'+path)
    expect(response.ok(), await response.text()).toBe(true)
    return (await response.json()).data as T
  }
  const plans = () => data<{title:string;startDate:string;dueDate:string}[]>('/learning-plans?from=2027-01-01&to=2027-01-05')
  const rounds = () => data<{total:number}>('/practice/rounds')
  const rail=page.getByRole('navigation',{name:'主导航',exact:true})
  await rail.getByRole('link',{name:'智能体',exact:true}).click()
  const composer = page.getByRole('form',{name:'智能体消息'})
  const send = async (message: string) => {
    await composer.getByRole('textbox',{name:'聊天消息'}).fill(message)
    await composer.getByRole('button',{name:'发送消息',exact:true}).click()
  }
  const prompt = page.getByRole('region',{name:'待你处理'})
  const approve = prompt.getByRole('button',{name:'批准',exact:true})

  await send('帮我随机生成100个雅思单词测试的题')
  await expect(approve).toBeVisible()
  expect((await rounds()).total).toBe(0)
  await approve.click()
  const practiceLink = page.getByRole('link',{name:/开始答题/})
  await expect(practiceLink).toHaveAttribute('href',/^\/practice\?round=\d+$/)
  const chat = new URL(page.url()).pathname
  const roundId = (await practiceLink.getAttribute('href'))!.split('=')[1]
  const round = await data<SavedRound>('/practice/rounds/'+roundId)
  expect((await rounds()).total).toBe(1)
  expect(round.summary.requested).toBe(100)
  expect(round.summary.questionCount).toBeGreaterThan(0)
  expect(round.summary.questionCount).toBeLessThanOrEqual(100)
  expect(round.questions).toHaveLength(round.summary.questionCount)
  expect(round.settings).toMatchObject({sources:['DICTIONARY'],levelCodes:['IELTS']})
  if (process.env.WORKSPACE_AGENT_EXPECT_100_IELTS==='true') expect(round.summary.questionCount).toBe(100)
  if (round.summary.questionCount<100) {
    await expect(page.getByText(/当前范围的可用题目不足 100 题/)).toBeVisible()
  }
  await practiceLink.click()
  await expect(page).toHaveURL(/\/practice\?round=\d+$/)
  const exam = page.getByRole('region',{name:'正式答题',exact:true})
  await exam.getByRole('radio',{name:round.questions[0].answer,exact:true}).check()
  await exam.getByRole('button',{name:'确认答案',exact:true}).click()
  await expect.poll(async () => (await data<SavedRound>('/practice/rounds/'+roundId)).state.responses[round.questions[0].id])
    .toBe(round.questions[0].answer)
  await exam.getByRole('button',{name:'自测概要',exact:true}).click()
  await page.getByRole('dialog',{name:'自测概要'}).getByRole('button',{name:'新建自测'}).click()
  await expect(page.getByRole('checkbox',{name:'词汇',exact:true})).toBeChecked()
  await page.getByRole('checkbox',{name:'仅收藏'}).uncheck()
  await page.getByText('抽题范围',{exact:true}).click()
  await page.getByRole('button',{name:/^选择级别/}).click()
  const levels=page.getByRole('dialog',{name:'选择级别'})
  const clearLevels=levels.getByRole('button',{name:'清空',exact:true})
  if (await clearLevels.isEnabled()) await clearLevels.click()
  await levels.getByRole('checkbox',{name:'雅思',exact:true}).check()
  await levels.getByRole('button',{name:/应用筛选/}).click()
  const manualCount=Math.min(5,round.summary.questionCount)
  await page.getByLabel('题目数量',{exact:true}).fill(String(manualCount))
  const manualDraw = page.waitForResponse(response => response.url().endsWith('/practice/rounds/draw')
    && response.request().method()==='POST')
  await page.getByRole('button',{name:'开始练习',exact:true}).click()
  const manualResponse = await manualDraw
  expect(manualResponse.ok(), await manualResponse.text()).toBe(true)
  const manualRound = (await manualResponse.json()).data as SavedRound
  expect(manualRound.summary.requested).toBe(manualCount)
  expect(manualRound.summary.questionCount).toBe(Math.min(5,round.summary.questionCount))
  await expect(page).toHaveURL('/practice?round='+manualRound.summary.id)

  await page.goto(chat)
  await send('创建学习计划：雅思复习，2027-01-01 至 2027-01-05')
  await expect(approve).toBeVisible()
  expect(await plans()).toEqual([])
  await approve.click()
  const planLink = page.getByRole('link',{name:/查看计划/})
  await expect(planLink).toHaveAttribute('href',/^\/plans\?/)
  const planLocation = new URL((await planLink.getAttribute('href'))!,page.url())
  expect(planLocation.searchParams.get('date')).toBe('2027-01-01')
  expect(planLocation.searchParams.get('plan')).toMatch(/^\d+$/)
  expect(await plans()).toMatchObject([{title:'雅思复习',startDate:'2027-01-01',dueDate:'2027-01-05'}])
  const persistedChat = await data<ChatDetail>(chat.replace('/agent/','/agent/chats/'))
  expect(persistedChat.chat.modelId).toBeNull()
  await planLink.click()
  await expect(page.getByRole('dialog',{name:'雅思复习',exact:true})).toBeVisible()
})

test('desktop links media without an upload and agent opens its recovery controls', async ({page}) => {
  await page.addInitScript(() => {
    const calls: string[] = []
    Object.defineProperty(window, 'localFileCalls', { value:calls })
    Object.defineProperty(window, 'webkit', { value:{messageHandlers:{linguaLocalMedia:{postMessage:async (request: { action:string }) => {
      calls.push(request.action)
      if (request.action==='pick') {
        return [{ key:'53585500-4ea9-4e24-9867-5a2205855377', filename:'Lesson source.wav', sizeBytes:12000, durationMs:4300 }]
      }
      return null
    }}}} })
  })
  await register(page)
  const created = page.waitForResponse(r=>r.url().endsWith('/library/local-files') && r.request().method()==='POST')
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'添加资源',exact:true}).click()
  const response = await created
  expect(response.ok(), await response.text()).toBe(true)
  const {data: resource} = await response.json()
  await expect(page.getByRole('row').getByRole('button',{name:/Lesson source\.wav/})).toBeVisible()
  const persisted = await page.request.get('/api/v1/videos/'+resource.id+'/playback')
  expect((await persisted.json()).data).toMatchObject({url:null, downloadUrl:null, durationMs:4300, mediaKind:'AUDIO'})

  await page.getByRole('navigation',{name:'主导航'}).getByRole('link',{name:'智能体',exact:true}).click()
  await page.getByRole('textbox',{name:'聊天消息'}).fill('查找本地源文件：Lesson source.wav')
  await page.getByRole('button',{name:'发送消息',exact:true}).click()
  await page.getByRole('link',{name:/Lesson source.wav.*查找或重新定位/}).click()
  await expect(page).toHaveURL('/study/'+resource.id+'?locate=1')
  const recovery = page.getByRole('region',{name:'本地源文件'})
  await recovery.getByRole('button',{name:'查找源文件',exact:true}).click()
  await expect(recovery.getByText('未恢复链接。你可以手动选择源文件。')).toBeVisible()
  await recovery.getByRole('button',{name:'手动重新定位',exact:true}).click()
  const calls = await page.evaluate(() => (window as Window & { localFileCalls?: string[] }).localFileCalls)
  expect(calls).toEqual(['pick','playback','find','relink'])

  const navigation = page.getByRole('navigation',{name:'主导航'})
  await navigation.getByRole('link',{name:'任务中心',exact:true}).click()
  await page.getByRole('link',{name:'添加资源',exact:true}).click()
  await expect.poll(()=>page.evaluate(() => (window as Window & { localFileCalls?: string[] }).localFileCalls?.at(-1))).toBe('pick')
  await expect(page.getByRole('dialog',{name:'上传副本'})).toHaveCount(0)
})

test('desktop opens its guest workspace without a manual login and can return to it', async ({page}) => {
  const identifier = 'desktop_test_' + Date.now()
  await page.addInitScript((name)=>{
    Object.defineProperty(window,'webkit',{value:{messageHandlers:{
      linguaDesktopGuest:{postMessage:async()=>({identifier:name,password:'test-guest-secret-long-enough'})},
    }}})
  },identifier)
  await page.goto('/library')
  await page.getByRole('dialog',{name:'快速设置',exact:true}).getByRole('button',{name:'跳过',exact:true}).click()
  await expect(page.getByRole('heading',{name:'我的资料库',exact:true})).toBeVisible()
  const me = async () => (await (await page.request.get('/api/v1/users/me')).json()).data as {id:string;username:string}
  const guest = await me()
  expect(guest.username).toBe(identifier)
  await page.getByRole('button',{name:'账户菜单',exact:true}).click()
  await page.getByRole('button',{name:'切换登录方式',exact:true}).click()
  await expect(page.getByRole('heading',{name:'登录',exact:true})).toBeVisible()
  await page.getByRole('button',{name:'免登录使用',exact:true}).click()
  await expect(page.getByRole('heading',{name:'我的资料库',exact:true})).toBeVisible()
  expect((await me()).id).toBe(guest.id)
})

test('video vocabulary self-test draws tagged words beyond the opening subtitle excerpt', async ({page}) => {
  await register(page)
  const csrf = (await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers = {[csrf.headerName]:csrf.token}
  const title = '公司狗测试片段'
  const linked = await page.request.post('/api/v1/library/local-files',{
    headers, data:{key:'989287a3-916a-454e-a633-f3df387545b7',filename:title+'.mp4',sizeBytes:4000,durationMs:12000},
  })
  expect(linked.ok(),await linked.text()).toBe(true)
  const video = (await linked.json()).data
  const cues = Array.from({length:9},(_,i)=>{
    const text = i<8 ? 'Hello.' : 'Significant evidence in context at the summit.'
    return (i+1)+'\n00:00:0'+i+',000 --> 00:00:0'+i+',900\n'+text
  }).join('\n\n')+'\n'
  const imported = await page.request.post('/api/v1/videos/'+video.id+'/subtitles/import',{headers,multipart:{
    learningLanguage:'en',nativeLanguage:'zh-CN',mode:'LEARNING',
    file:{name:'vocabulary.srt',mimeType:'text/plain',buffer:Buffer.from(cues)},
  }})
  expect(imported.ok(),await imported.text()).toBe(true)
  await page.getByRole('navigation',{name:'主导航'}).getByRole('link',{name:'智能体',exact:true}).click()
  await page.getByRole('textbox',{name:'聊天消息'}).fill('用「'+title+'」生成 3 道六级和雅思词汇自测')
  await page.getByRole('button',{name:'发送消息',exact:true}).click()
  await page.getByRole('region',{name:'待你处理'}).getByRole('button',{name:'批准',exact:true}).click()
  const start = page.getByRole('link',{name:/开始答题/})
  await expect(start).toHaveAttribute('href',/^\/practice\?round=\d+$/)
  const id = (await start.getAttribute('href'))!.split('=')[1]
  const round = (await (await page.request.get('/api/v1/practice/rounds/'+id)).json()).data as SavedRound
  expect(round.settings).toMatchObject({sources:['VIDEO_WORDS'],videoIds:[video.id],levelCodes:['CET6','IELTS']})
  expect(round.summary.questionCount).toBe(3)
  expect(round.questions.every(question=>question.item.origin?.videoId===video.id && Number(question.item.origin?.startMs)>=8000)).toBe(true)
})

test('pasted subtitle batches match prior attachments, preserve existing tracks and show skipped files',async ({page},info)=>{
  await register(page)
  const csrf=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers={[csrf.headerName]:csrf.token}
  const videos:string[]=[]
  for(let i=1;i<=9;i++) {
    const response=await page.request.post('/api/v1/library/local-files',{headers,data:{
      key:crypto.randomUUID(),filename:i===9?'可手动指定.mp4':i+'. 听力课程（Unit '+i+'）.mp4',sizeBytes:5000,durationMs:4000,
    }})
    expect(response.ok(),await response.text()).toBe(true)
    videos.push((await response.json()).data.id)
  }
  const existing=await page.request.post('/api/v1/videos/'+videos[0]+'/subtitles/import',{headers,multipart:{
    learningLanguage:'en',nativeLanguage:'zh-CN',mode:'LEARNING',
    file:{name:'existing.srt',mimeType:'text/plain',buffer:Buffer.from('1\n00:00:00,000 --> 00:00:00,800\nKeep the original.\n')},
  }})
  expect(existing.ok(),await existing.text()).toBe(true)
  const readCues=async (index:number)=>{
    const tracks=(await (await page.request.get('/api/v1/videos/'+videos[index]+'/subtitle-tracks')).json()).data
    return tracks.length ? (await (await page.request.get('/api/v1/subtitle-tracks/'+tracks[0].id+'/segments')).json()).data.items : []
  }
  const unexpected:string[]=[]
  page.on('request',req=>{
    if (req.method()==='POST' && /\/(uploads|recognition|recognitions|local-files)(\/|$)/.test(req.url())) unexpected.push(req.url())
  })
  await page.goto('/agent')
  const field=page.getByRole('textbox',{name:'聊天消息'})
  await field.fill('帮我导入字幕')
  const send=page.getByRole('button',{name:'发送消息'})
  await expect(send).toBeEnabled()
  const paste=await field.evaluate(el=>{
    const content=new DataTransfer()
    content.setData('text/plain','ordinary text')
    const plain=el.dispatchEvent(new ClipboardEvent('paste',{clipboardData:content,cancelable:true,bubbles:true}))
    const files=new DataTransfer()
    for(let i=1;i<=10;i++) {
      const data=JSON.stringify({segments:[{start:0,end:0.8,text:'Unit '+i,translation:'第 '+i+' 课'}]})+' '.repeat(31000)
      files.items.add(new File([i===8 ? '{' : data],i+'. 听力课程 (Unit '+i+') .json',{type:'application/json'}))
    }
    const batch=el.dispatchEvent(new ClipboardEvent('paste',{clipboardData:files,cancelable:true,bubbles:true}))
    return {plain,batch}
  })
  expect(paste).toEqual({plain:true,batch:false})
  await expect(field).toHaveValue('帮我导入字幕')
  await expect(page.getByRole('list',{name:'已选附件'}).getByRole('listitem')).toHaveCount(10)
  await send.click()
  const prompt=page.getByRole('region',{name:'待你处理'})
  await expect(prompt).toContainText('7 份可导入')
  await expect(prompt).toContainText('1 份会替换已有字幕')
  await expect(prompt.getByRole('listitem')).toHaveCount(10)
  await prompt.screenshot({path:info.outputPath('subtitle-review.png')})
  await prompt.getByRole('button',{name:'需留意 4'}).click()
  await expect(prompt.getByRole('listitem')).toHaveCount(4)
  await prompt.getByRole('button',{name:'取消',exact:true}).click()
  await expect(field).toBeEnabled()
  expect(await readCues(1)).toHaveLength(0)
  await field.fill('上传文件，这些文件对应着资源库的视频名称，然后请你帮我导入')
  await send.click()
  await expect(prompt).toContainText('确认字幕对应关系')
  await page.reload()
  await prompt.getByRole('button',{name:'需留意 4'}).click()
  await prompt.getByRole('listitem').filter({hasText:'9. 听力课程'}).getByRole('button',{name:'指定资源'}).click()
  const picker=page.getByRole('dialog',{name:'选择资源'})
  await expect(picker.getByRole('button',{name:'重新匹配'})).toBeDisabled()
  await picker.getByText('可手动指定.mp4',{exact:true}).click()
  await picker.getByRole('button',{name:'重新匹配'}).click()
  await expect(prompt).toContainText('8 份可导入')
  expect(await readCues(8)).toHaveLength(0)
  await prompt.getByRole('button',{name:'仅导入无字幕的 7 份'}).click()
  await expect(page.locator('.agent-reply').last()).toContainText('已导入 7 份字幕')
  expect((await readCues(8))[0].learningText).toBe('Unit 9')
  expect((await readCues(0))[0].learningText).toBe('Keep the original.')
  expect((await readCues(6))[0].learningText).toBe('Unit 7')
  expect(await readCues(7)).toHaveLength(0)
  expect(unexpected).toEqual([])
})

test('chat context menu targets the clicked chat and requires confirmation',async({page})=>{
  await register(page)
  const csrf=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const url='/api/v1/agent/chats'
  const create=async(title:string)=>(await (await page.request.post(url,{headers:{[csrf.headerName]:csrf.token},data:{title}})).json()).data.id
  const current=await create('当前对话')
  const other=await create('其他对话')
  await page.goto('/agent/'+current)
  const action=async(title:string,name:string)=>{
    await page.locator('.agent-history-link').filter({hasText:title}).click({button:'right'})
    await page.getByRole('menuitem',{name,exact:true}).click()
  }
  for (const [theme, color] of [['light','rgb(255, 255, 255)'],['dark','rgb(26, 26, 26)']]) {
    await page.evaluate(value=>document.documentElement.dataset.theme=value,theme)
    await page.locator('.agent-history-link').filter({hasText:'其他对话'}).click({button:'right'})
    await expect(page.locator('.actions-popup')).toHaveCSS('background-color',color)
    await page.keyboard.press('Escape')
    await expect(page.locator('.actions-popup')).toHaveCount(0)
  }
  await action('其他对话','永久删除聊天')
  const dialog=page.getByRole('dialog',{name:'永久删除聊天？'})
  await expect(dialog).toContainText('其他对话')
  await dialog.getByRole('button',{name:'取消'}).click()
  expect((await page.request.get(url+'/'+other)).ok()).toBeTruthy()
  await action('其他对话','永久删除聊天')
  await dialog.getByRole('button',{name:'永久删除'}).click()
  await expect(dialog).toBeHidden()
  expect((await page.request.get(url+'/'+other)).status()).toBe(404)
  await expect(page).toHaveURL('/agent/'+current)
  await action('当前对话','重命名')
  await page.getByLabel('聊天名称').fill('新名称')
  await page.getByRole('button',{name:'保存',exact:true}).click()
  await expect(page.locator('h1').filter({hasText:'新名称'})).toBeVisible()
  await page.getByRole('button',{name:'搜索聊天'}).click()
  await page.locator('.agent-search-title').filter({hasText:'新名称'}).click({button:'right'})
  await page.getByRole('menuitem',{name:'永久删除聊天'}).click()
  await dialog.getByRole('button',{name:'永久删除'}).click()
  await expect(page).toHaveURL('/agent')
  expect((await page.request.get(url+'/'+current)).status()).toBe(404)
})
