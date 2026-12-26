import { expect, test } from '@playwright/test'

test('在线资源按需加载平台，补全短链接并保留同一条学习记录', async ({page}) => {
  const desktop = process.env.TEST_DESKTOP === '1'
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
  await expect.poll(()=>calls['/videos/42/study-progress']).toMatchObject({positionMs:90000})
  await button('在映语内播放').click()
  const frame = page.locator('iframe[title*="哔哩哔哩"]')
  await expect(frame).toHaveAttribute('src',embedUrl+'&t=90')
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
    await page.setViewportSize({width:390,height:840})
    await expect(button('在映语内播放')).toBeInViewport()
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  }
})
