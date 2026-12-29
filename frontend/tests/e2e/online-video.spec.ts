import { expect, test } from '@playwright/test'

test('在线资源按需加载平台，补全短链接并保留同一条学习记录', async ({page}) => {
  const desktop = process.env.TEST_DESKTOP === '1'
  if (!desktop) await page.addInitScript(() => {
    // Exercise the browser's own MediaRecorder with synthetic sound only.
    let attempt = 0
    const tracks:MediaStreamTrack[] = []
    navigator.mediaDevices.getDisplayMedia = async () => {
      if (tracks.some(track=>track.readyState !== 'ended')) throw new Error('Previous stream not released')
      if (++attempt === 1) throw new DOMException('Cancelled','NotAllowedError')
      const canvas = document.createElement('canvas')
      const stream = canvas.captureStream(1)
      const video = stream.getVideoTracks()[0]
      video.getSettings = () => ({displaySurface:attempt === 2 ? 'monitor' : 'browser'})
      tracks.push(video)
      if (attempt !== 3) {
        const ctx = new AudioContext()
        await ctx.resume()
        const tone = ctx.createOscillator(), output = ctx.createMediaStreamDestination()
        tone.connect(output)
        if (attempt !== 4) tone.start()
        const audio = output.stream.getAudioTracks()[0]
        tracks.push(audio)
        stream.addTrack(audio)
      }
      return stream
    }
  })
  if (desktop) await page.addInitScript(() => {
    const events = new EventTarget()
    Object.defineProperty(Reflect.get(window, 'chrome') || window, 'webview', {value:{
      addEventListener: events.addEventListener.bind(events),
      postMessage({id, action}:{ id:string; action:string }) {
        const result = action === 'pick'
          ? [{ key:'00000000-ffff-cf34-1234-000000000001', filename:'demo.mp4', sizeBytes:4000 }]
          : undefined
        events.dispatchEvent(new MessageEvent('message',{data:{id,result}}))
      },
    }})
  })
  const short = 'https://b23.tv/abc123'
  const full = 'https://www.bilibili.com/video/BV1xx411c7mD/?p=2'
  const embedUrl = 'https://player.bilibili.com/player.html?bvid=BV1xx411c7mD&p=2&autoplay=0&danmaku=0'
  const video = {id:'42',title:'示例',name:'示例',type:'video',mediaStatus:'READY',mediaKind:'VIDEO',folderId:'1',
    subtitleStatus:'NONE',tags:[],online:{platform:'哔哩哔哩',url:short,embedUrl:'',startSeconds:0}}
  const responses:Record<string,unknown> = {
    '/users/me':{id:'1',username:'test'}, '/auth/csrf':{headerName:'X-CSRF',token:'test'},
    '/users/me/preferences':{preferences:{quickSetupPending:false}}, '/folders/tree':{rootId:'1',items:[]},
    '/tasks':{items:[],total:0}, '/folders/1/children':{items:[],total:0}, '/videos/42':video, '/videos/42/playback':{},
    '/videos/42/study-progress':{positionMs:0}, '/library/online-videos':{video,created:true},
    '/videos/42/online-link':video, '/videos/42/local-file':video,
    '/ai/recognition-capabilities':{available:true,audioExcerptEnabled:true,agentEnabled:true,whisperEnabled:true,modes:['ASR']},
    '/ai/providers':[{id:'2',name:'Example',enabled:true,apiProtocol:'OPENAI_COMPATIBLE'}],
    '/ai/providers/2/models':[{id:'3',displayName:'Proofreader',enabled:true,capabilities:['TEXT']}],
    '/ai/model-bindings':{},
  }
  const calls:Record<string,unknown> = {}
  let loads = 0
  await page.route('https://player.bilibili.com/**', async r => {
    loads++
    await r.fulfill({body:'Player',contentType:'text/html'})
  })
  await page.route('**/api/v1/**', async r => {
    const request = r.request()
    const path = new URL(request.url()).pathname.slice(7)
    if (path==='/videos/42/recognitions') {
      calls[path] = request.postDataBuffer()?.toString('latin1')
      await r.fulfill({status:400,json:{code:'RETRY',message:'测试提交失败'}})
      return
    }
    if (request.postData()) calls[path] = request.postDataJSON()
    if (path === '/videos/42/online-link') Object.assign(video.online,{url:full,embedUrl})
    if (path === '/videos/42/local-file') Object.assign(video,{localFileKey:request.postDataJSON().key,originalFilename:request.postDataJSON().filename})
    if (path === '/videos/42/study-progress' && request.method() === 'PUT') {
      responses[path] = {...request.postDataJSON(),lastStudiedAt:'2026-01-01T00:00:00Z'}
    }
    await r.fulfill({json:{data:responses[path] ?? []}})
  })
  const button = (name:string) => page.getByRole('button',{name,exact:true})
  await page.goto('/library/1')
  await button('新建或添加').click()
  await button('添加视频链接').click()
  const input = page.getByPlaceholder('粘贴 https:// 视频网址或分享文本')
  await input.fill('【示例】 ' + short)
  await page.getByRole('checkbox',{name:/展开短链接/}).uncheck()
  await button('添加并打开').click()
  await expect(page).toHaveURL(/\/study\/42/)
  expect(calls['/library/online-videos']).toMatchObject({folderId:'1',title:'示例',expandShortLink:false})
  await expect(page.getByRole('link',{name:'原站打开'})).toHaveAttribute('href',short)
  await button('补充完整链接').click()
  await input.fill(full)
  await button('保存链接').click()
  await expect(page.getByRole('link',{name:'原站打开'})).toHaveAttribute('href',full)
  expect(loads).toBe(0)
  await page.getByLabel('学习位置',{exact:true}).fill('01:30')
  await button('定位').click()
  await expect(page.getByRole('link',{name:'原站打开'})).toHaveAttribute('href',full+'&t=90')
  await expect.poll(()=>calls['/videos/42/study-progress']).toMatchObject({positionMs:90000})
  await button('在映语内播放').click()
  const frame = page.locator('iframe[title*="哔哩哔哩"]')
  await expect(frame).toHaveAttribute('src',embedUrl.replace('autoplay=0','autoplay=1')+'&t=90')
  await expect.poll(()=>loads).toBe(1)
  await button('关闭播放器').click()
  await expect(frame).toHaveCount(0)
  await page.reload()
  await expect(page.getByLabel('学习位置',{exact:true})).toHaveValue('01:30')
  expect(loads).toBe(1)
  if (desktop) {
    await button('关联本地视频').click()
    await expect(button('关联本地视频')).toHaveCount(0)
    expect(calls['/videos/42/local-file']).toMatchObject({filename:'demo.mp4',sizeBytes:4000})
  } else {
    await expect(button('关联本地视频')).toHaveCount(0)
    await button('在线识别').click()
    const sharing = page.frameLocator('iframe[title="采集视频标签页声音"]')
    const start = sharing.getByRole('button',{name:'选择标签页并采集'})
    await expect(button('开始识别')).toBeDisabled()
    await start.click()
    await expect(sharing.getByRole('status')).toContainText('已取消')
    for (let i=0;i<2;i++) {
      await start.click()
      await expect(sharing.getByRole('status')).toContainText('没有收到标签页声音')
    }
    await start.click()
    await expect(sharing.locator('#timer')).toHaveText(/0:0[1-9]/)
    await sharing.getByRole('button',{name:'停止采集'}).click()
    await expect(sharing.getByRole('status')).toContainText('未检测到声音')
    await expect(button('开始识别')).toBeDisabled()
    await start.click()
    await expect(sharing.getByRole('status')).toHaveText('正在采集标签页声音')
    await expect(sharing.locator('#timer')).toHaveText(/0:0[2-9]/)
    await sharing.getByRole('button',{name:'停止采集'}).click()
    await sharing.getByRole('button',{name:'将音频交给映语'}).click()
    await expect(page.getByText(/已收到 .* 音频/)).toBeVisible()
    await expect(page.locator('audio[aria-label="试听采集的音频"]')).toBeVisible()
    await page.getByText('校准开头与结尾').click()
    const skip = page.getByLabel('跳过开头',{exact:true})
    await skip.fill('60')
    await expect(button('开始识别')).toBeDisabled()
    await skip.fill('0.35')
    await page.getByLabel('跳过结尾',{exact:true}).fill('0.1')
    await expect(page.getByText(/识别范围 01:30 – /)).toBeVisible()
    expect(calls['/videos/42/recognitions']).toBeUndefined()
    await button('开始识别').click()
    await expect(page.getByText('测试提交失败')).toBeVisible()
    const payload=calls['/videos/42/recognitions']
    for (const part of ['"startMs":90000','"clipTrimMs":"350"','"engine":"AGENT"','"mode":"ASR"','"agentModelId":"3"','audio/webm']) {
      expect(payload).toContain(part)
    }
    await button('取消').click()
    await button('继续编辑').click()
    await expect(button('开始识别')).toBeEnabled()
    await expect(skip).toHaveValue('0.35')
    await button('取消').click()
    await button('丢弃并关闭').click()
    await page.setViewportSize({width:390,height:840})
    await expect(button('在映语内播放')).toBeInViewport()
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  }
})
