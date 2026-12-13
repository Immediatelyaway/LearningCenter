import { expect, test, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { skipQuickSetup } from './quickSetup'

test.use({ hasTouch:true, isMobile:true, viewport:{ width:390,height:844 } })
const click = (page:Page, name:string) => page.getByRole('button',{ name,exact:true }).tap()

async function register(page:Page) {
  const name='apple_'+Date.now().toString(36)+'_'+Math.trunc(Math.random()*10000)
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(name)
  await page.getByLabel('邮箱',{exact:true}).fill(name+'@example.test')
  await page.getByLabel('密码',{exact:true}).fill('local-browser-test-password')
  await click(page,'创建账户')
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  return name
}
async function fits(page:Page) {
  await expect.poll(()=>page.locator('body,.main-view,.workspace,.dialog-card,.library-scroll').evaluateAll(
    elements=>elements.filter(el=>el.scrollWidth>el.clientWidth+2).map(el=>el.className)
  )).toEqual([])
}

test('touch navigation, iPad rotation, multitasking and shared library',async({page,browser,baseURL},info)=>{
  const name=await register(page)
  await click(page,'更多')
  await page.getByRole('link',{name:'任务中心',exact:true}).tap()
  await expect(page).toHaveURL(/\/tasks/)
  await page.getByRole('link',{name:'学习计划',exact:true}).tap()
  await click(page,'新增计划')
  const dialog=page.getByRole('dialog',{name:'新增计划'})
  await dialog.getByLabel('计划名称').fill('通勤练习')
  await fits(page)
  await click(page,'保存计划')
  await expect(dialog).toBeHidden()
  await click(page,'展开侧栏')
  await page.getByRole('link',{name:/通勤练习/}).tap()
  await expect(page.getByRole('dialog',{name:'通勤练习'})).toBeVisible()
  await fits(page)
  await click(page,'关闭')
  await page.getByRole('link',{name:'智能体',exact:true}).tap()
  await page.getByLabel('聊天消息',{exact:true}).fill('保留草稿')
  for (const [width,height] of [[844,390],[834,1194],[1194,834],[375,1024],[320,650]]) {
    await page.setViewportSize({width,height})
    await fits(page)
    await expect(page.getByLabel('聊天消息',{exact:true})).toHaveValue('保留草稿')
  }
  await page.getByRole('link',{name:'映语资料库'}).tap()
  await page.setViewportSize({width:390,height:844})
  await page.locator('input[aria-label=上传资源]').setInputFiles({
    name:'通勤学习.md',mimeType:'text/markdown',buffer:Buffer.from('# Morning\n\nA new test paragraph.')
  })
  await click(page,'导入 1 份')
  const open = page.getByRole('dialog',{name:'导入文档'}).getByRole('button',{name:'打开',exact:true})
  await expect(open.or(page.locator('article.reading-prose'))).toBeVisible()
  if(await open.isVisible()) await open.tap()
  await expect(page.locator('article.reading-prose')).toContainText('Morning')
  await fits(page)
  await click(page,'编辑')
  const editor=page.locator('.ProseMirror[contenteditable=true]').first()
  await expect(editor).toBeVisible()
  await editor.tap()
  await page.keyboard.press('End')
  await page.keyboard.type(' updated')
  await click(page,'阅读')
  await expect(page.locator('article.reading-prose')).toContainText('updated')
  await page.screenshot({path:info.outputPath('phone-reader.png')})
  await page.getByRole('link',{name:'返回资料库'}).tap()
  await expect(page.locator('.library-scroll')).toContainText('通勤学习')
  await fits(page)
  await page.screenshot({path:info.outputPath('phone-library.png')})
  await page.setViewportSize({width:834,height:1194})
  const table = page.getByRole('region',{name:'资料库文件表格'})
  await expect.poll(()=>table.evaluate(el=>el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await expect(table.getByRole('button',{name:'更多操作'}).first()).toBeInViewport()
  const pad=await browser.newPage({baseURL,isMobile:true,hasTouch:true,viewport:{width:1194,height:834}})
  try {
    await pad.goto('/login')
    await pad.locator('input[autocomplete=username]').fill(name)
    await pad.locator('input[autocomplete=current-password]').fill('local-browser-test-password')
    await click(pad,'登录')
    await pad.locator('.library-scroll .table-title').filter({hasText:'通勤学习'}).first().tap()
    await expect(pad.locator('article.reading-prose')).toContainText('updated')
    await fits(pad)
    await pad.screenshot({path:info.outputPath('pad-reader.png')})
  } finally { await pad.close() }
})

test('touch video upload, inline playback and portrait/landscape controls',async({page},info)=>{
  await register(page)
  const file=info.outputPath('touch.mp4')
  execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','testsrc2=size=320x180:rate=24','-t','6','-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',file])
  await page.getByLabel('上传资源',{exact:true}).setInputFiles(file)
  await click(page,'开始上传')
  const progress=page.getByRole('dialog',{name:'上传资源'})
  await progress.getByRole('button',{name:/^关闭（后台上传）$|^关闭进度$/}).tap()
  const row=page.getByRole('row').filter({hasText:'touch.mp4'})
  await expect(row).toBeVisible({timeout:35000})
  await expect(row.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0,{timeout:35000})
  await row.getByRole('button',{name:'touch.mp4'}).tap()
  const player=page.getByLabel('学习视频',{exact:true})
  await expect(player).toHaveAttribute('playsinline','')
  await click(page,'播放')
  await expect.poll(()=>player.evaluate((video:HTMLVideoElement)=>video.currentTime)).toBeGreaterThan(0)
  await click(page,'暂停')
  for (const [width,height] of [[390,844],[844,390],[834,1194],[1194,834]]) {
    await page.setViewportSize({width,height})
    await fits(page)
    await expect(player).toBeVisible()
    await page.screenshot({path:info.outputPath('video-'+width+'.png')})
  }
})

test('a new release is announced without losing an active draft',async({page})=>{
  await register(page)
  test.skip(!await page.locator('meta[name=workspace-release]').count(),'production build only')
  await page.getByRole('link',{name:'智能体',exact:true}).tap()
  const message=page.getByLabel('聊天消息',{exact:true})
  await message.fill('未发出的消息')
  await page.route('**/release.json',r=>r.fulfill({json:{release:'updated-build'}}))
  await page.evaluate(()=>window.dispatchEvent(new Event('pageshow')))
  await expect(page.getByRole('button',{name:'稍后更新'})).toBeVisible()
  await click(page,'稍后更新')
  await expect(message).toHaveValue('未发出的消息')
})

test('the installed entry and the update check use the same release',async({page})=>{
  await page.goto('/login')
  const meta=page.locator('meta[name=workspace-release]')
  test.skip(!await meta.count(),'production build only')
  const version=await page.request.get('/release.json')
  expect(version.headers()['cache-control']).toContain('no-store')
  await expect(meta).toHaveAttribute('content',(await version.json()).release)
  const manifest=await (await page.request.get('/manifest.webmanifest')).json()
  expect(manifest).toMatchObject({display:'standalone',start_url:'/library'})
  for (const path of [...manifest.icons.map((icon:{src:string})=>icon.src),'/apple-touch-icon.png']) {
    expect((await page.request.get(path)).headers()['content-type']).toContain('image/png')
  }
})
