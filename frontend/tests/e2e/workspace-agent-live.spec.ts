import { expect, test } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { skipQuickSetup } from './quickSetup'

test('live workspace agent uploads, clarifies a video, summarizes and dispatches approved recognition', async ({ page }, info) => {
  test.setTimeout(150_000)
  const fixture = process.env.WORKSPACE_AGENT_FIXTURE_URL
  test.skip(!fixture,'Requires the isolated workspace model fixture.')
  const username = 'agent_' + Date.now()
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('邮箱',{exact:true}).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await expect(page.getByRole('heading',{name:'我的资料库'})).toBeVisible()
  await page.getByRole('navigation',{name:'主导航'}).getByRole('link',{name:'智能体',exact:true}).click()

  const media = info.outputPath('chat-video.mp4')
  execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','color=c=0x283648:size=640x360:rate=20',
    '-vf','drawtext=text=Practice makes progress:fontsize=32:fontcolor=white:x=(w-tw)/2:y=h*0.8',
    '-t','6','-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',media])
  const composer = page.getByRole('form',{name:'智能体消息'})
  const choosing = page.waitForEvent('filechooser')
  await page.getByRole('button',{name:'上传视频',exact:true}).click()
  await (await choosing).setFiles({name:'对话测试视频.mp4',mimeType:'video/mp4',buffer:readFileSync(media)})
  await composer.getByRole('button',{name:'发送消息'}).click()
  await expect(page).toHaveURL(/\/agent\/\d+$/)
  const chat = page.url().split('/').at(-1)!
  const prompt = page.getByRole('region',{name:'待你处理'})
  // The selected attachment and destination share one confirmation.
  await expect(prompt).toContainText('选择视频并上传')
  await expect(prompt).toContainText('对话测试视频.mp4')
  await expect(prompt).toContainText('我的资料库')
  await prompt.getByRole('button',{name:'开始上传',exact:true}).click()

  async function data(path: string) { return (await (await page.request.get('/api/v1'+path)).json()).data }
  const detail = () => data('/agent/chats/'+chat)
  await expect.poll(async () => (await detail()).messages.some((item: {details?: {videos?: {id:string}[]}}) => item.details?.videos?.length),
    {timeout:35000}).toBe(true)
  const afterUpload = await detail()
  const video = afterUpload.messages.flatMap((item: {details?: {videos?: {id:string}[]}}) => item.details?.videos || [])[0].id
  await expect.poll(async () => (await data('/videos/'+video)).mediaStatus,{timeout:35000}).toBe('READY')

  const csrf = await data('/auth/csrf')
  const headers = {[csrf.headerName]:csrf.token}
  async function post(path: string, values: unknown) {
    const response = await page.request.post('/api/v1'+path,{headers,data:values})
    expect(response.ok(),await response.text()).toBe(true)
    return (await response.json()).data
  }
  const imported = await page.request.post('/api/v1/videos/'+video+'/subtitles/import',{headers,multipart:{
    learningLanguage:'en',nativeLanguage:'zh-CN',mode:'LEARNING',
    file:{name:'course.srt',mimeType:'text/plain',buffer:Buffer.from('1\n00:00:01,000 --> 00:00:03,500\nPractice makes progress\n')},
  }})
  expect(imported.ok(),await imported.text()).toBe(true)
  const played = await page.request.put('/api/v1/videos/'+video+'/study-progress',{headers,data:{positionMs:2400,playbackRate:1,volume:1,completed:false}})
  expect(played.ok(),await played.text()).toBe(true)
  await post('/videos/'+video+'/notes',{positionMs:1200,content:'需要复述这一句'})
  const send = async (message: string) => {
    await composer.getByRole('textbox',{name:'聊天消息'}).fill(message)
    await composer.getByRole('button',{name:'发送消息'}).click()
  }

  await send('目前我有多少视频？')
  await expect(page.locator('.agent-reply').last()).toContainText(/1\s*(个|部|条).*视频|视频.*1\s*(个|部|条)/)
  await page.locator('.turn-history > summary').last().click()
  await expect(page.getByText('我会查看资料库，统计所有目录下的视频。',{exact:true})).toBeVisible()
  const countTrace = page.getByRole('article',{name:'工具执行记录'}).filter({hasText:'统计资料库'})
  await expect(countTrace).toHaveCount(1)
  await expect(countTrace.getByRole('region',{name:'返回结果'})).toBeHidden()
  await countTrace.locator('summary').click()
  await expect(countTrace.getByRole('region',{name:'返回结果'})).toContainText('结果数量')
  await expect(countTrace.getByRole('region',{name:'调用参数'})).toHaveCount(0)

  await send('查看字幕 不匹配关键词')
  await expect(prompt).toContainText('想处理哪个视频')
  await prompt.getByRole('textbox',{name:'回答智能体'}).fill('对话测试视频')
  await prompt.getByRole('button',{name:'提交回答'}).click()
  await expect.poll(async () => (await detail()).messages.some((item: {details?: {cues?: {text:string}[]}}) =>
    item.details?.cues?.[0]?.text==='Practice makes progress')).toBe(true)

  await send('分析我的最近学习情况')
  await expect.poll(async () => (await detail()).messages.filter((item:{details?:{tool?:string;stage?:string}})=>
    ['STUDY_PROGRESS','STUDY_MATERIALS','PRACTICE_ROUNDS'].includes(item.details?.tool ?? '') && item.details?.stage==='COMPLETE').length).toBe(3)
  await expect(page.locator('.agent-reply').last()).toContainText('笔记')
  await send('请分析')
  await expect.poll(async () => (await detail()).messages.filter((item:{details?:{tool?:string;stage?:string}})=>
    item.details?.tool==='PRACTICE_ROUNDS' && item.details?.stage==='COMPLETE').length).toBe(2)

  const provider = await post('/ai/providers',{name:'聊天视觉样例',apiProtocol:'OPENAI_COMPATIBLE',baseUrl:fixture,providerType:'CUSTOM'})
  const model = await post('/ai/providers/'+provider.id+'/models',{
    modelIdentifier:'workspace-fixture',displayName:'映语测试模型',capabilities:['TEXT','VISION'],enabled:true,
  })
  const switched = await page.request.patch('/api/v1/agent/chats/'+chat,{headers,data:{modelId:model.id}})
  expect(switched.ok(),await switched.text()).toBeTruthy()
  await page.reload()
  await expect(composer.getByRole('button',{name:'思考强度：均衡'})).toContainText('映语测试模型')
  await send('查找视频 对话测试视频，然后新建文件夹「专项复习」，把视频移到里面，添加标签「待巩固」和笔记，保存复习清单')
  await expect(prompt).toContainText('确认以下 5 项修改')
  await expect(prompt).toContainText('跟读一次')
  const oldFolder=(await data('/videos/'+video)).folderId
  await page.reload()
  await expect(prompt).toContainText('专项复习')
  await prompt.getByRole('button',{name:'批准',exact:true}).click()
  await expect(page.locator('.agent-reply').last()).toContainText('已保存 5 项修改')
  expect((await data('/videos/'+video)).folderId).not.toEqual(oldFolder)
  await expect(page.getByRole('link',{name:/复习清单.*打开文档/})).toBeVisible()
  await send('查找视频 对话测试视频，然后收藏')
  await expect(prompt).toContainText('收藏视频')
  await prompt.getByRole('button',{name:'批准',exact:true}).click()
  await expect.poll(async ()=>(await data('/videos/'+video)).favorited).toBe(true)
  await expect(composer.getByRole('textbox',{name:'聊天消息'})).toBeEnabled()
  await send('总结视频 对话测试视频')
  const draft = page.getByRole('article',{name:'正在生成回复'})
  await expect(draft).toContainText('学习要点：持续练习')
  expect((await detail()).chat.busy).toBe(true)
  await page.reload()
  await expect(draft).toContainText('学习要点：持续练习')
  await expect(page.getByText(/持续练习有助于进步/)).toBeVisible()
  await expect(draft).toHaveCount(0)
  const askPolicy=await page.request.patch('/api/v1/agent/chats/'+chat,{headers,data:{approval:'ASK'}})
  expect(askPolicy.ok(),await askPolicy.text()).toBe(true)
  await page.reload()
  await send('查找视频 对话测试视频，然后核对第一句字幕和笔记并给出练习建议')
  for (const confirmation of ['批准查找视频','批准查看字幕','批准读取视频笔记']) {
    await expect(prompt).toContainText(confirmation)
    await prompt.getByRole('button',{name:'批准',exact:true}).click()
  }
  await expect(page.locator('.agent-reply:not(.agent-partial)').last()).toContainText('合上字幕复述')
  const closedRetries=page.locator('.turn-history:not([open])').filter({has:page.locator('.agent-event').filter({hasText:'重试模型请求'})})
  while (await closedRetries.count()) await closedRetries.first().locator(':scope > summary').click()
  await expect(page.getByText('被中断的片段')).toHaveCount(0)
  const retries = page.getByRole('article',{name:'工具执行记录'}).filter({hasText:'重试模型请求'})
  await expect(retries).toHaveCount(4)
  await retries.first().locator('summary').click()
  await expect(retries.first().getByRole('region',{name:'返回结果'})).toContainText('供应商不接受 JSON 模式参数')
  const noteTrace = page.getByRole('article',{name:'工具执行记录'}).filter({hasText:'读取学习笔记'})
  await expect(noteTrace).toHaveCount(1)
  await noteTrace.locator('summary').click()
  await expect(noteTrace.getByRole('region',{name:'调用参数'})).toContainText('资源编号')
  await expect(noteTrace.getByRole('region',{name:'返回结果'})).toContainText('需要复述这一句')
  const restorePolicy=await page.request.patch('/api/v1/agent/chats/'+chat,{headers,data:{approval:'CHANGES'}})
  expect(restorePolicy.ok(),await restorePolicy.text()).toBe(true)
  await page.reload()
  await send('运行终端')
  await expect(page.getByText(/我可以按标题阅读文档/)).toBeVisible()

  const preferences = await page.request.patch('/api/v1/users/me/preferences',{headers,data:{preferences:{
    recognitionModelId:model.id, recognitionSourceLanguage:'en', translationTargetLanguage:'fr',
  }}})
  expect(preferences.ok(),await preferences.text()).toBe(true)
  const removeChatModel = await page.request.patch('/api/v1/agent/chats/'+chat,{headers,data:{modelId:null}})
  expect(removeChatModel.ok(),await removeChatModel.text()).toBe(true)
  await page.reload()
  await send('识别字幕 对话测试视频')
  await expect(prompt).toContainText('批准识别字幕')
  const before = (await detail()).messages
  expect(before.some((item: {details?: {taskId?: string}}) => item.details?.taskId)).toBe(false)
  await prompt.getByRole('button',{name:'批准',exact:true}).click()
  await expect(prompt.getByRole('heading',{name:/^覆盖(?:已有|现有)字幕[？?]$/u})).toBeVisible()
  expect((await detail()).messages.some((item: {details?: {taskId?: string}}) => item.details?.taskId)).toBe(false)
  await prompt.getByRole('button',{name:'批准',exact:true}).click()
  await expect.poll(async () => (await detail()).messages.some((item: {details?: {taskId?: string}}) => item.details?.taskId),
    {timeout:35000}).toBe(true)
  const submit = (await detail()).messages.find((item: {details?: {taskId?: string}}) => item.details?.taskId)
  await expect.poll(async () => (await data('/tasks/'+submit.details.taskId)).status,{timeout:35000}).toBe('SUCCEEDED')
  expect((await data('/tasks/'+submit.details.taskId)).input.request).toMatchObject({
    learningLanguage:'en', nativeLanguage:'en', options:{agentModelId:model.id},
  })
  await page.goto('/tasks?task='+submit.details.taskId)
  const taskDialog = page.getByRole('dialog',{name:'任务详情'})
  const history = taskDialog.getByLabel('字幕识别执行记录')
  await expect(history).toContainText('字幕识别已完成。')
  const stage = history.getByRole('article',{name:'工具执行记录'}).filter({hasText:'整理对白'}).first()
  await expect(stage).toBeHidden()
  await expect.poll(async ()=>{
    const dialog = await taskDialog.boundingBox()
    const footer = await taskDialog.locator('.dialog-footer').boundingBox()
    return dialog && footer ? dialog.y+dialog.height-footer.y-footer.height : Infinity
  }).toBeLessThanOrEqual(24)
  await history.getByText('更多信息',{exact:true}).click()
  await expect(stage.locator('details')).toHaveCSS('border-top-width','0px')
  await stage.locator('summary').click()
  await expect(stage.getByRole('region',{name:'调用参数'})).toContainText('workspace-fixture')
  const restoreChatModel = await page.request.patch('/api/v1/agent/chats/'+chat,{headers,data:{modelId:model.id}})
  expect(restoreChatModel.ok(),await restoreChatModel.text()).toBe(true)
  await page.goto('/agent/'+chat)

  await composer.locator('input[type=file]').setInputFiles({name:'练习.txt',mimeType:'text/plain',buffer:Buffer.from('实践笔记附件')})
  await send('根据附件生成一份学习文档')
  const artifact = page.getByRole('button',{name:'预览文档 练习课学习手册'}).last()
  await expect(artifact).toBeVisible()
  await artifact.click()
  const document = page.getByRole('dialog',{name:'练习课学习手册'})
  await expect(document.getByRole('article',{name:'文档内容'})).toContainText('Practice makes progress.')
  const markdown = await page.request.get((await document.getByRole('link',{name:'Markdown'}).getAttribute('href'))!)
  expect(markdown.ok(), await markdown.text()).toBeTruthy()
  expect(await markdown.text()).toContain('# 练习课学习手册')
  const downloading = page.waitForEvent('download')
  await document.getByRole('link',{name:'Word',exact:true}).click()
  const downloaded = await downloading
  expect(downloaded.suggestedFilename()).toBe('练习课学习手册.docx')
  const exported = info.outputPath('agent-export.docx')
  await downloaded.saveAs(exported)
  await document.getByRole('button',{name:'关闭'}).click()

  await composer.locator('input[type=file]').setInputFiles({name:'导出的手册.docx',
    mimeType:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',buffer:readFileSync(exported)})
  await send('请用刚才导出的 Word 附件再生成学习文档')
  await expect(artifact).toBeVisible()
  const sent = page.getByRole('article',{name:'你的消息'}).getByRole('button',{name:'预览 导出的手册.docx'})
  await sent.click()
  const wordPreview = page.getByRole('dialog',{name:'导出的手册.docx'})
  await expect(wordPreview).toContainText('课堂练习')
  await wordPreview.getByRole('button',{name:'关闭'}).click()
  await expect(page.getByRole('button',{name:'预览文档 练习课学习手册'})).toHaveCount(2)

  const folder = await post('/folders',{name:'赛博朋克'})
  const nested = await post('/folders',{name:'支线',parentId:folder.id})
  const moved = await page.request.patch('/api/v1/videos/'+video,{headers,data:{folderId:folder.id}})
  expect(moved.ok(),await moved.text()).toBe(true)
  const added = []
  for (const [title,destination] of [['第一段待识别.mp4',folder.id],['第二段待识别.mp4',nested.id]]) {
    await page.goto('/library/'+destination)
    await page.getByLabel('上传资源',{exact:true}).setInputFiles({name:title,mimeType:'video/mp4',buffer:readFileSync(media)})
    await page.getByRole('button',{name:'开始上传',exact:true}).click()
    await page.getByRole('dialog',{name:'上传资源'}).getByRole('button',{name:/^关闭（后台上传）$|^关闭进度$/}).click()
    const row=page.getByRole('row').filter({hasText:title})
    await expect(row).toBeVisible({timeout:35000})
    await expect(row.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0,{timeout:35000})
    await row.getByRole('button',{name:title}).click()
    await expect(page).toHaveURL(/\/study\/\d+$/)
    added.push(page.url().split('/').at(-1))
  }
  await page.goto('/agent/'+chat)
  await send('跟赛博朋克的所有未识别字幕的视频智能识别字幕')
  await expect(prompt).toContainText('批准这批字幕识别')
  await prompt.getByText('本批处理的视频（2 个）').click()
  await expect(prompt.getByRole('listitem')).toHaveCount(2)
  await expect(prompt).not.toContainText('对话测试视频.mp4')
  await prompt.getByRole('button',{name:'批准',exact:true}).click()
  const batch = async () => (await detail()).messages.find((item:{role:string;details?:{tasks?:unknown[]}})=>
    item.role==='ASSISTANT' && item.details?.tasks?.length===2)
  await expect.poll(async () => (await batch())?.details.tasks.map((task:{videoId:string})=>task.videoId).sort(),{timeout:35000})
    .toEqual(added.sort())

  await page.getByRole('button',{name:'收藏聊天',exact:true}).click()
  await page.reload()
  await expect(page.getByRole('button',{name:'取消收藏聊天',exact:true})).toBeVisible()
  await expect(page.getByText(/持续练习有助于进步/)).toBeVisible()
})
