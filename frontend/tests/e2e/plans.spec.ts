import { expect, test, type APIResponse, type Page, type TestInfo } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { skipQuickSetup } from './quickSetup'

test.use({ timezoneId:'Asia/Shanghai' })

async function data<T>(response: APIResponse) {
  expect(response.ok(), await response.text()).toBe(true)
  return (await response.json()).data as T
}

async function register(page: Page) {
  const username = 'plans_' + Date.now().toString(36) + Math.floor(Math.random()*1000)
  await page.goto('/register')
  await page.getByLabel('用户名', { exact:true }).fill(username)
  await page.getByLabel('邮箱', { exact:true }).fill(username+'@example.test')
  await page.getByLabel('密码', { exact:true }).fill('local-browser-test-password')
  await page.getByRole('button', { name:'创建账户', exact:true }).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  const csrf = await data<{ token:string; headerName:string }>(await page.request.get('/api/v1/auth/csrf'))
  return { [csrf.headerName]:csrf.token }
}

async function uploadVideo(page: Page, info: TestInfo, title: string, folder?: string) {
  const filename = title+'.mp4'
  const file = info.outputPath(filename)
  execFileSync('ffmpeg', ['-v','error','-y','-f','lavfi','-i','testsrc2=s=160x120:r=20',
    '-t','8','-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',file])
  await page.goto(folder ? '/library/'+folder : '/library')
  if(folder) await expect(page.getByRole('heading',{name:'学习计划素材'})).toBeVisible()
  await page.getByLabel('上传资源', { exact:true }).setInputFiles({ name:filename, mimeType:'video/mp4', buffer:readFileSync(file) })
  await page.getByRole('button',{ name:'开始上传',exact:true }).click()
  await page.getByRole('dialog',{ name:'上传资源',exact:true }).getByRole('button',{ name:/^关闭（后台上传）$|^关闭进度$/ }).click()
  const row = page.getByRole('row').filter({ hasText:filename })
  await expect(row).toBeVisible({ timeout:35000 })
  await expect(row.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0, { timeout:35000 })
  await row.getByRole('button',{ name:filename }).click()
  await expect(page).toHaveURL(/\/study\/\d+$/)
  return { id:page.url().split('/').at(-1)!, filename }
}

const openPlans = (page: Page) => page.getByRole('navigation',{ name:'主导航',exact:true })
  .getByRole('link',{ name:'学习计划',exact:true }).click()
const localDate = (page: Page) => page.evaluate(()=>{
  const date = new Date()
  const month = String(date.getMonth()+1).padStart(2,'0')
  const day = String(date.getDate()).padStart(2,'0')
  return date.getFullYear()+'-'+month+'-'+day
})

test('fits a full width heatmap, calendar and trends without horizontal page overflow', async ({ page }) => {
  const selected = '2026-08-03'
  const plans = ['第一项','第二项','第三项'].map((title,index)=>({
    id:String(index+1),parentId:null,title,notes:'',startDate:selected,dueDate:index===0?'2026-08-30':selected,
    status:'PLANNED',videos:[],createdAt:'2026-08-01T00:00:00Z',updatedAt:'2026-08-01T00:00:00Z',
  }))
  const responses:Record<string,unknown> = {
    'users/me':{id:'1',username:'calendar',nickname:'calendar'},
    'users/me/preferences':{preferences:{},layout:{}},
    'folders/tree':{rootId:'1',items:[]},
    tags:[],
    tasks:{items:[],total:0},
    'learning-plans':plans,
    'learning-activity':{watchedMs:0,videoCount:0,activeDays:0,longestStreak:0,currentStreak:0,days:[]},
  }
  await page.route('**/api/v1/**', route => {
    const key = new URL(route.request().url()).pathname.slice('/api/v1/'.length)
    return route.fulfill({json:{data:responses[key] ?? []}})
  })
  await page.goto('/plans?date='+selected)

  const calendar = page.getByRole('region',{name:'计划日历',exact:true})
  const last = calendar.locator('button[data-plan-date="2026-08-31"]')
  const heatmap = page.getByRole('region',{name:'每日学习活动',exact:true})
  const main = page.locator('main')
  for (const viewport of [{width:1728,height:980},{width:1280,height:720},{width:1024,height:600},{width:390,height:844}]) {
    await page.setViewportSize(viewport)
    await expect(heatmap).toBeVisible()
    await expect.poll(()=>main.evaluate(element=>element.scrollWidth-element.clientWidth)).toBeLessThanOrEqual(1)
    await last.scrollIntoViewIfNeeded()
    await expect(last).toBeInViewport({ratio:.98})
    await expect(page.locator('.trend .bars button')).toHaveCount(7)
    await expect.poll(async()=>{
      const a=(await calendar.boundingBox())!, b=(await page.locator('.trend').boundingBox())!
      return viewport.width>=1280 ? b.x>=a.x+a.width-1 : viewport.width>400 || b.y>a.y
    }).toBeTruthy()
    await expect.poll(()=>calendar.locator('.calendar-body').evaluate(el=>Math.max(el.scrollWidth-el.clientWidth,el.scrollHeight-el.clientHeight))).toBeLessThanOrEqual(1)
  }

  await calendar.getByRole('button',{name:'查看 '+selected+' 的全部 3 项计划',exact:true}).click()
  const dialog = page.getByRole('dialog',{name:/的计划$/})
  await expect(dialog.getByRole('button',{name:/第三项/})).toBeVisible()
  await dialog.getByRole('button',{name:'关闭',exact:true}).click()

  await page.setViewportSize({width:580,height:400})
  const calendarBody = calendar.locator('.calendar-body')
  await expect.poll(()=>calendarBody.evaluate(element=>element.clientHeight)).toBeGreaterThan(34)
  await last.scrollIntoViewIfNeeded()
  await expect(last).toBeInViewport()
  expect(await calendarBody.evaluate(element=>Math.max(element.scrollHeight-element.clientHeight,element.scrollWidth-element.clientWidth))).toBeLessThanOrEqual(1)
})

test('schedules a video and nested plans from the calendar, then completes and deletes them', async ({ page }, info) => {
  const headers = await register(page)
  const folder = await data<{ id:string }>(await page.request.post('/api/v1/folders',{ headers,data:{ name:'学习计划素材' } }))
  const video = await uploadVideo(page,info,'计划听力第一课',folder.id)
  const unrelated = await uploadVideo(page,info,'其他视频')
  const today = await localDate(page)
  const { middle,end,nextMonth } = await page.evaluate(()=>{
    const format = (date: Date) => date.getFullYear()+'-'+String(date.getMonth()+1).padStart(2,'0')+'-'+String(date.getDate()).padStart(2,'0')
    const now=new Date()
    const middle=new Date(now.getFullYear(),now.getMonth(),now.getDate()+1)
    const end=new Date(now.getFullYear(),now.getMonth(),now.getDate()+2)
    const next=new Date(end.getFullYear(),end.getMonth()+1,1)
    return { middle:format(middle),end:format(end),nextMonth:format(next) }
  })

  await openPlans(page)
  await expect(page).toHaveURL(/\/plans$/)
  await expect(page.getByRole('heading',{ name:'学习计划',exact:true })).toBeVisible()
  const calendar = page.getByRole('region',{ name:'计划日历',exact:true })
  await calendar.locator(`button[data-plan-date="${today}"]`).press('PageDown')
  await expect(calendar.locator('button[aria-pressed="true"]')).toBeFocused()
  await expect(page).toHaveURL(/\/plans\?date=/)
  await calendar.getByRole('button',{ name:'今天',exact:true }).click()
  await expect(page).toHaveURL(/\/plans$/)
  await page.getByRole('button',{ name:'新增计划',exact:true }).first().click()
  const create = page.getByRole('dialog',{ name:'新增计划',exact:true })
  await create.getByLabel('计划名称',{ exact:true }).fill('本周完成听力练习')
  await expect(create.getByLabel('开始日期',{ exact:true })).toHaveValue(today)
  await expect(create.getByLabel('截止日期',{ exact:true })).toHaveValue(today)
  await create.getByLabel('截止日期',{ exact:true }).fill(end)
  await create.getByLabel('备注',{ exact:true }).fill('先听原声，再复述。')
  await create.getByRole('button',{ name:'选择视频',exact:true }).click()
  const picker = page.getByRole('dialog',{ name:'选择视频',exact:true })
  await picker.getByRole('button',{ name:'图标视图',exact:true }).click()
  await picker.getByRole('button',{ name:'学习计划素材',exact:true }).click()
  await picker.getByRole('button',{ name:video.filename }).click()
  await picker.getByRole('button',{ name:'详细视图',exact:true }).click()
  await expect(picker.getByRole('button',{ name:new RegExp(video.filename) })).toHaveAttribute('aria-pressed','true')
  await picker.getByRole('button',{ name:'确认选择',exact:true }).click()
  await create.getByRole('button',{ name:'保存计划',exact:true }).click()
  await expect(create).toHaveCount(0)
  const parentTitle='本周完成听力练习'
  const item = (title:string,day:string) => calendar.getByRole('button',{name:title+' · '+day,exact:true})
  const sidebarPlan=page.getByRole('navigation',{name:'近期计划',exact:true}).getByRole('link',{name:new RegExp(parentTitle)})
  await expect(page.getByRole('complementary',{name:'学习统计',exact:true})).toHaveCount(0)
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await sidebarPlan.click()
  const details = page.getByRole('dialog',{name:parentTitle,exact:true})
  const plannedVideo = details.locator('.plan-details').getByRole('link',{ name:new RegExp(video.filename) })
  await expect(plannedVideo).toHaveAttribute('href',new RegExp('^/study/'+video.id+'\\?'))
  const [film]=await Promise.all([page.waitForEvent('popup'),plannedVideo.click()])
  const returnLink = film.getByRole('link',{ name:'返回学习计划',exact:true })
  await expect(returnLink).toHaveAttribute('href',new RegExp('^/plans\\?date='+today+'&plan=\\d+$'))
  await film.close()
  await expect(details).toBeVisible()
  await details.getByRole('button',{name:'关闭',exact:true}).click()
  for (const day of [middle,end]) {
    await page.goto('/plans?date='+day)
    await item(parentTitle,day).click()
    await expect(details).toContainText(today)
    await expect(details).toContainText(end)
    await page.keyboard.press('Escape')
    await expect(details).toHaveCount(0)
    await expect(item(parentTitle,day)).toBeFocused()
  }

  await page.goto('/plans?date='+today)
  await item(parentTitle,today).click()
  async function addChild(title: string, dueDate?: string, includeVideo=false) {
    await details.getByRole('button',{ name:'新增子计划',exact:true }).click()
    const modal = page.getByRole('dialog',{ name:'新增子计划',exact:true })
    await modal.getByLabel('计划名称',{ exact:true }).fill(title)
    if (dueDate) {
      await modal.getByLabel('截止日期',{ exact:true }).fill(dueDate)
      await modal.getByLabel('开始日期',{ exact:true }).fill(dueDate)
    }
    if (includeVideo) {
      await modal.getByRole('button',{name:'选择视频',exact:true}).click()
      const selection=page.getByRole('dialog',{name:'选择视频',exact:true})
      await expect(selection.getByRole('checkbox',{name:unrelated.filename})).toHaveCount(0)
      await selection.getByRole('checkbox',{name:video.filename,exact:true}).check()
      await selection.getByRole('button',{name:'确认选择',exact:true}).click()
      await expect(modal.getByText('已选 1 个视频')).toBeVisible()
    }
    await modal.getByRole('button',{ name:'保存计划',exact:true }).click()
    await expect(details).toBeVisible()
  }
  await addChild('先听一遍原声')
  await addChild('复述关键台词')
  await addChild('下个月复习',nextMonth,true)
  await details.getByRole('button',{name:'查看子计划：下个月复习',exact:true}).click()
  const later=page.getByRole('dialog',{name:'下个月复习',exact:true})
  await expect(later).toBeVisible()
  await expect(later.locator('.plan-details').getByRole('link',{name:new RegExp(video.filename)})).toBeVisible()
  await later.getByRole('button',{name:'编辑计划',exact:true}).click()
  await later.getByRole('button',{name:'选择视频',exact:true}).click()
  const selection=page.getByRole('dialog',{name:'选择视频',exact:true})
  await expect(selection.getByRole('checkbox',{name:video.filename,exact:true})).toBeChecked()
  await expect(selection.getByRole('checkbox',{name:unrelated.filename})).toHaveCount(0)
  await selection.getByRole('button',{name:'取消',exact:true}).click()
  await later.getByRole('button',{name:'取消',exact:true}).click()
  await later.getByRole('button',{name:'查看父计划：'+parentTitle,exact:true}).click()
  await expect(details).toBeVisible()
  await expect(details.getByText('先听原声，再复述。',{exact:true})).toBeVisible()
  const children=details.getByRole('region',{name:'子计划'})
  await expect(children.locator('.branch-row').getByRole('checkbox')).toHaveCount(0)
  await children.getByRole('button',{name:'展开下个月复习'}).click()
  await expect(children.locator('.plan-video-row')).toHaveCount(1)
  await expect(children.getByRole('button',{name:'新增子计划'})).toHaveText('')
  await expect(children.getByText(/已完成\s*\d+\s*\//)).toHaveCount(0)
  const completed=details.getByRole('checkbox',{name:'完成视频：'+video.filename,exact:true})
  await completed.click()
  await expect(completed).toBeChecked()
  await expect(children.getByRole('progressbar',{name:'下个月复习学习进度'})).toHaveAttribute('value','100')
  await expect(details.getByRole('progressbar',{name:'计划学习进度'})).toHaveAttribute('value','100')
  await expect(details.getByText('已完成',{exact:true})).toBeVisible()
  await completed.click()
  await expect(completed).not.toBeChecked()
  await expect(children.getByRole('progressbar',{name:'下个月复习学习进度'})).toHaveAttribute('value','0')

  await details.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(calendar.getByRole('button',{name:/先听一遍原声|复述关键台词/})).toHaveCount(0)
  await expect(page.getByRole('navigation',{name:'近期计划',exact:true}).getByRole('link',{name:/复述关键台词|下个月复习/})).toHaveCount(0)
  await page.goto('/plans?date='+nextMonth)
  await expect(item('下个月复习',nextMonth)).toHaveCount(0)
  await item(parentTitle,nextMonth).click()
  await expect(details.getByRole('button',{name:/标为完成|标为未完成/})).toHaveCount(0)
  const editAction=details.getByRole('button',{name:'编辑计划',exact:true})
  const dateBounds=(await details.locator('.plan-overview-meta').boundingBox())!
  const actionBounds=(await editAction.boundingBox())!
  expect(actionBounds.x).toBeGreaterThan(dateBounds.x+dateBounds.width)
  expect(Math.abs(actionBounds.y+actionBounds.height/2-dateBounds.y-dateBounds.height/2)).toBeLessThan(2)
  await expect(details.getByRole('button',{name:'编辑计划',exact:true})).toHaveText('')
  await expect(details.getByRole('button',{name:'删除计划',exact:true})).toHaveText('')
  await details.getByRole('button',{ name:'删除计划',exact:true }).click()
  const deletion = page.getByRole('dialog',{ name:'删除计划',exact:true })
  await expect(deletion).toContainText('及其所有子计划')
  await deletion.getByRole('button',{ name:'保留计划',exact:true }).click()
  await expect(details).toBeVisible()
  await details.getByRole('button',{ name:'删除计划',exact:true }).click()
  const removed = page.waitForResponse(response=>response.request().method()==='DELETE' && response.url().includes('/learning-plans/'))
  await deletion.getByRole('button',{ name:'确认删除',exact:true }).click()
  expect((await removed).status()).toBe(204)
  await expect(deletion).toHaveCount(0)
  await expect(item(parentTitle,today)).toHaveCount(0)
  await expect(sidebarPlan).toHaveCount(0)
  const list = await page.request.get('/api/v1/learning-plans',{ params:{ from:today,to:nextMonth } })
    .then(data<{ id:string }[]>)
  expect(list).toHaveLength(0)
  expect((await page.request.get('/api/v1/videos/'+video.id)).ok()).toBe(true)
  await page.reload()
  await expect(item(parentTitle,today)).toHaveCount(0)
  await page.setViewportSize({ width:390,height:844 })
  await expect(calendar).toBeVisible()
  expect(await page.locator('main').evaluate(element=>element.scrollWidth<=element.clientWidth)).toBe(true)
})

test('plan tree syncs partial playback, automatic completion and manual unchecking across levels', async ({page},info)=>{
  const headers=await register(page)
  const video=await uploadVideo(page,info,'听力第一课')
  const create=async(title:string,parentId?:string)=>{
    return data<{id:string}>(await page.request.post('/api/v1/learning-plans',{headers,data:{
      title,parentId,startDate:'2026-12-10',dueDate:'2026-12-31',videoIds:[video.id],
    }}))
  }
  const root=await create('双语学习 · 十二月精听与口语练习')
  const child=await create('第一单元',root.id)
  await create('跟读练习',child.id)
  await create('重点复习',root.id)
  const progress='/api/v1/videos/'+video.id+'/study-progress'
  const player=page.getByLabel('学习视频',{exact:true})
  await expect.poll(()=>player.evaluate(el=>(el as HTMLVideoElement).readyState)).toBeGreaterThanOrEqual(2)
  await player.evaluate(el=>new Promise<void>(resolve=>{
    const media=el as HTMLVideoElement
    media.addEventListener('seeked',()=>resolve(),{once:true})
    media.currentTime=4
  }))
  const saved=page.waitForResponse(r=>r.url().endsWith(progress) && r.request().method()==='PUT' && r.request().postDataJSON().positionMs===4000)
  await openPlans(page)
  expect((await saved).ok()).toBe(true)
  await page.goto('/plans?date=2026-12-11')
  const grid=page.locator('.month-calendar')
  const day=grid.locator('[data-plan-date="2026-12-11"]')
  await expect(day).toHaveCSS('box-shadow','none')
  await expect(day).toHaveCSS('background-color','rgba(0, 0, 0, 0)')
  const entry=grid.locator('[data-plan-id="'+root.id+'"]').first()
  await expect(entry).toBeVisible()
  await grid.screenshot({path:info.outputPath('month.png')})
  await grid.getByRole('button',{name:/双语学习.* · 2026-12-11/}).click()
  const dialog=page.getByRole('dialog')
  const overall=dialog.getByRole('progressbar',{name:'计划学习进度',exact:true})
  const childBar=dialog.getByRole('progressbar',{name:'第一单元学习进度'})
  const checkboxes=dialog.getByRole('checkbox',{name:'完成视频：'+video.filename})
  const checkbox=checkboxes.first()
  const nested=dialog.getByRole('button',{name:'查看子计划：跟读练习'})
  await expect(overall).toHaveAttribute('value','50')
  await expect(childBar).toHaveAttribute('value','50')
  for(const name of ['第一单元','跟读练习','重点复习']) await dialog.getByRole('button',{name:'展开'+name}).click()
  await expect(dialog.getByText('00:04 / 00:08')).toHaveCount(2)
  await expect(dialog.locator('.card progress[value="50"]')).toHaveCount(2)
  await expect(checkbox).not.toBeChecked()
  await expect(nested).toBeVisible()
  await dialog.screenshot({path:info.outputPath('tree.png')})
  const toggle=dialog.getByRole('button',{name:'子计划',exact:true})
  await toggle.click()
  await expect(nested).toBeHidden()
  await toggle.click()
  await expect(nested).toBeVisible()
  await dialog.getByRole('button',{name:'收起第一单元'}).click()
  await expect(nested).toHaveCount(0)
  await dialog.getByRole('button',{name:'展开第一单元'}).click()
  await nested.click()
  await expect(dialog.getByRole('heading',{name:'跟读练习'})).toBeVisible()
  const [film]=await Promise.all([page.waitForEvent('popup'),dialog.locator('.plan-details').getByRole('link',{name:new RegExp(video.filename)}).click()])
  const playback=film.getByLabel('学习视频',{exact:true})
  await expect.poll(()=>playback.evaluate(el=>(el as HTMLVideoElement).readyState)).toBeGreaterThanOrEqual(2)
  const ended=film.waitForResponse(r=>r.url().endsWith(progress) && r.request().method()==='PUT' && r.request().postDataJSON().completed)
  await playback.evaluate(async el=>{ const media=el as HTMLVideoElement;media.currentTime=7.5;await media.play() })
  expect((await ended).ok()).toBe(true)
  await film.close()
  await page.evaluate(()=>window.dispatchEvent(new Event('lingua-tab-activated')))
  await expect(dialog.getByRole('heading',{name:'跟读练习'})).toBeVisible()
  await expect(checkbox).toBeChecked()
  await expect(overall).toHaveAttribute('value','100')
  await checkbox.click()
  await expect(checkbox).not.toBeChecked()
  await page.reload()
  await expect(checkbox).not.toBeChecked()
  await expect(dialog.getByRole('progressbar',{name:video.filename+'播放进度'})).toHaveAttribute('value','100')
  await dialog.getByRole('button',{name:'查看父计划：第一单元'}).click()
  await dialog.getByRole('button',{name:/查看父计划：双语学习/}).click()
  for(const name of ['第一单元','跟读练习','重点复习']) await dialog.getByRole('button',{name:'展开'+name}).click()
  await expect(childBar).toHaveAttribute('value','0')
  await expect(overall).toHaveAttribute('value','0')
  await expect(checkbox).not.toBeChecked()
  await checkbox.click()
  await expect(childBar).toHaveAttribute('value','100')
  await expect(overall).toHaveAttribute('value','100')
  await expect(checkboxes.last()).toBeChecked()
  await expect(entry).toHaveAttribute('data-status','COMPLETED')
  await page.setViewportSize({width:390,height:844})
  await expect.poll(()=>dialog.evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
  await dialog.screenshot({path:info.outputPath('tree-phone.png')})
})

test('shows live and saved video learning time on playback and on the study calendar', async ({ page }, info) => {
  const headers = await register(page)
  const resource = await uploadVideo(page,info,'活动统计播放样例')
  const today = await localDate(page)
  const stats = () => page.request.get('/api/v1/learning-activity',{ params:{ year:today.slice(0,4),timeZone:'Asia/Shanghai' } })
    .then(data<{ days:{date:string;watchedMs:number;videoCount:number}[]; watchedMs:number; videoCount:number; activeDays:number }>)
  const activityUrl = '/api/v1/videos/'+resource.id+'/learning-activity'
  const savedVideoMs = async () => (await page.request.get(activityUrl).then(data<{watchedMs:number}>)).watchedMs
  const counter = page.getByRole('group',{name:'学习时长',exact:true})
  const totalTime = counter.locator('[data-study-total]')
  const player = page.locator('video[aria-label="学习视频"]')
  await expect(totalTime).toHaveText('0')
  await expect(counter).toContainText('分钟')
  await expect(counter.getByText(/本次学习/)).toHaveCount(0)
  await expect.poll(()=>player.evaluate((video: HTMLVideoElement)=>video.readyState)).toBeGreaterThanOrEqual(1)
  await player.evaluate((video: HTMLVideoElement)=>{ video.currentTime=2 })
  await expect.poll(()=>player.evaluate((video: HTMLVideoElement)=>({ paused:video.paused,seeking:video.seeking })))
    .toEqual({ paused:true,seeking:false })
  expect((await stats()).watchedMs).toBe(0)
  expect(await savedVideoMs()).toBe(0)

  await page.getByRole('button',{ name:'播放',exact:true }).click()
  await expect.poll(()=>player.evaluate((video: HTMLVideoElement)=>video.currentTime)).toBeGreaterThan(3.4)
  await expect(totalTime).toHaveText('0')
  await page.getByRole('button',{ name:'暂停',exact:true }).click()
  await expect.poll(async()=> (await stats()).watchedMs).toBeGreaterThan(700)
  const recorded = await stats()
  expect(await savedVideoMs()).toBe(recorded.watchedMs)
  await player.evaluate((video: HTMLVideoElement)=>{ video.currentTime=.5 })
  await expect.poll(()=>player.evaluate((video: HTMLVideoElement)=>video.seeking)).toBe(false)
  expect(await savedVideoMs()).toBe(recorded.watchedMs)
  expect(recorded.watchedMs).toBeLessThan(6000)
  expect(recorded.videoCount).toBe(1)
  expect(recorded.activeDays).toBe(1)
  expect(recorded.days).toEqual([{ date:today,watchedMs:recorded.watchedMs,videoCount:1 }])
  const endMs = Date.now()-200
  const ranges = [0,1,2].map(i=>({startMs:endMs-(i+1)*25000,endMs:endMs-i*25000}))
  const retry = () => page.request.post(activityUrl,{ headers,data:{ ranges } })
  expect((await retry()).status()).toBe(204)
  const after = await stats()
  expect((await retry()).status()).toBe(204)
  expect(await stats()).toEqual(after)
  expect(await savedVideoMs()).toBe(after.watchedMs)
  await page.reload()
  expect(after.watchedMs).toBeGreaterThanOrEqual(75_000)
  await expect(totalTime).toHaveText('1')

  await openPlans(page)
  const heatmap = page.getByRole('region',{ name:'每日学习活动',exact:true })
  await expect(heatmap).toBeVisible()
  await expect(heatmap.locator(`button[data-activity-date="${today}"]`)).toHaveAttribute('aria-label',/学习.+观看 1 个视频/)
  await expect(page.getByRole('complementary',{name:'学习统计',exact:true})).toHaveCount(0)
})

test('edits prerequisite links, rejects cycles and reveals newly available videos',async({page})=>{
  const videos=['入门','练习：一段非常长的需要完整显示的课程名称和相关信息.mp4','讨论'].map((title,i)=>({id:String(i+1),title,available:true,completed:i===0,positionMs:0,durationMs:10000}))
  let edges:{from:string;to:string}[]=[]
  const plan=()=>({id:'8',title:'路线测试',startDate:'2026-12-12',dueDate:'2026-12-20',status:'PLANNED',notes:'',parentId:null,videos,progressPercent:33,dependencies:edges})
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname
    if(path.endsWith('/8') && route.request().method()==='PATCH')edges=route.request().postDataJSON().dependencies
    const data=path.endsWith('/users/me')?{id:'1',username:'test'}:path.endsWith('/preferences')?{preferences:{quickSetupPending:false}}:
      path.endsWith('/csrf')?{token:'test',headerName:'X-CSRF'}:path.endsWith('/8')?{plan:plan(),branches:{},children:[],canAddChild:true}:
      path.endsWith('/learning-plans')?[plan()]:path.endsWith('/learning-activity')?{days:[]}:path.endsWith('/tree')?{rootId:'1',items:[]}: {items:[]}
    await route.fulfill({json:{data:route.request().method()==='PATCH'?plan():data}})
  })
  await page.goto('/plans?date=2026-12-12&plan=8')
  await page.getByRole('button',{name:'编辑计划'}).click()
  await page.getByLabel('计划名称').fill('临时草稿')
  await page.getByRole('button',{name:'取消',exact:true}).click()
  await expect(page.getByRole('dialog',{name:'路线测试'})).toBeVisible()
  await page.getByRole('button',{name:'编辑计划'}).click()
  await expect(page.getByLabel('计划名称')).toHaveValue('路线测试')
  const map=page.locator('.route-work')
  await expect(page.locator('.plan-split input[maxlength="160"]')).toBeVisible()
  await map.getByRole('button',{name:'编辑连线'}).click()
  for(const name of ['入门',videos[1].title,videos[1].title,'讨论','讨论','入门'])await map.locator('.card').filter({hasText:name}).click()
  await expect(map.getByRole('status')).toContainText('循环')
  await page.getByRole('button',{name:'保存计划'}).click()
  await expect(page.locator('.route-work').getByRole('button',{name:/练习.*下一步可学/})).toBeVisible()
  await expect(page.locator('.route-work').getByRole('button',{name:/讨论.*等待前置/})).toBeVisible()
  const node=page.locator('#route-8-1')
  await page.route('**/api/v1/videos/1',route=>route.fulfill({json:{data:{note:'本课简介',tags:[]}}}))
  await node.click()
  const summary=page.getByRole('dialog',{name:'视频简介'})
  await expect(summary.getByText('本课简介')).toBeVisible()
  await expect(summary.getByRole('link',{name:'前往详情'})).toHaveAttribute('target','_blank')
  await expect(summary.getByRole('link',{name:'前往详情'})).toHaveAttribute('href',/study\/1/)
  await page.keyboard.press('Escape')
  await expect(summary).toHaveCount(0)
  const box=(await node.boundingBox())!
  await page.mouse.move(box.x+30,box.y+20)
  await page.mouse.down()
  await page.mouse.move(box.x+65,box.y+55,{steps:5})
  await page.mouse.up()
  await expect(node).toHaveCSS('left','53px')
  await page.reload()
  await expect(node).toHaveCSS('left','53px')
  const view=page.locator('.viewport')
  await expect(page.locator('.route-work aside, .route-work header, .card small')).toHaveCount(0)
  await expect(view.locator('.card progress')).toHaveCount(3)
  await expect(node.locator('progress')).toHaveAttribute('value','100')
  const start=(await node.boundingBox())!
  const rect=(await view.boundingBox())!
  await page.getByRole('button',{name:'平移画布'}).click()
  await page.mouse.move(rect.x+70,rect.y+190)
  await page.mouse.down()
  await page.mouse.move(rect.x+110,rect.y+210,{steps:4})
  await page.mouse.up()
  await expect.poll(async()=>Math.round((await node.boundingBox())!.x-start.x)).toBe(40)
  const reset=page.getByRole('button',{name:'重置路线视图'})
  await page.getByRole('button',{name:'缩小路线'}).click()
  await expect(reset).toHaveText('83%')
  await page.getByRole('button',{name:'放大路线'}).click()
  await expect(reset).toHaveText('100%')
  await page.mouse.move(start.x+40,start.y+20)
  await page.mouse.wheel(0,-100)
  await expect.poll(async()=>(await node.boundingBox())!.width).toBeGreaterThan(start.width)
  const source=page.locator('.plan-video-row').filter({hasText:'讨论'})
  const anchor=(await node.boundingBox())!
  const z=anchor.width/145
  const src=(await source.boundingBox())!
  await page.mouse.move(src.x+40,src.y+15)
  await page.mouse.down()
  await page.mouse.move(anchor.x+(195+72)*z,anchor.y+24*z,{steps:12})
  const preview=view.locator('.snap-preview')
  await expect(preview).toHaveCSS('opacity','0.5')
  expect(edges).toHaveLength(2)
  await page.mouse.move(anchor.x+225*z,anchor.y+100*z)
  await expect(preview).toHaveCount(0)
  await page.mouse.move(anchor.x+(195+72)*z,anchor.y+24*z)
  await expect(preview).toHaveCSS('opacity','0.5')
  await page.mouse.up()
  await expect.poll(()=>edges.some(e=>e.from==='1'&&e.to==='3')).toBe(true)
  expect(edges).toHaveLength(3)
  await expect(preview).toHaveCount(0)
  await expect(view.locator('.wire')).toHaveCount(3)
  await reset.click()
  await expect(reset).toHaveText('100%')
  await expect(page.locator('#route-8-3')).toHaveCSS('left','248px')
  const long=page.locator('#route-8-2')
  await long.hover()
  await expect(page.getByRole('tooltip')).toHaveText(videos[1].title)
  await node.hover()
  await expect(page.getByRole('tooltip')).toHaveCount(0)
  const grip=(await long.locator('.resize').boundingBox())!
  const oldPath=await view.locator('.wire').first().getAttribute('d')
  await page.mouse.move(grip.x+9,grip.y+9)
  await page.mouse.down()
  await page.mouse.move(grip.x+89,grip.y+59,{steps:5})
  await page.mouse.up()
  await expect(long).toHaveCSS('width','225px')
  await expect(long).toHaveCSS('height','98px')
  await expect(view.locator('.wire').first()).not.toHaveAttribute('d',oldPath!)
  await page.getByRole('button',{name:'添加文本标注'}).click()
  const note=page.getByLabel('路线标注')
  await expect(page.locator('.route-note')).toHaveCSS('background-color','rgba(0, 0, 0, 0)')
  await expect(page.locator('.route-note')).toHaveCSS('border-width','0px')
  await note.fill('重点复习')
  const handle=(await page.locator('.route-note header').boundingBox())!
  await page.mouse.move(handle.x+55,handle.y+10)
  await page.mouse.down()
  await page.mouse.move(handle.x+100,handle.y+60,{steps:4})
  await page.mouse.up()
  await page.reload()
  await expect(note).toHaveValue('重点复习')
  await expect(long).toHaveCSS('height','98px')
  expect(Math.round((await page.locator('.route-note header').boundingBox())!.x-handle.x)).toBe(45)
  await note.focus()
  await page.getByRole('button',{name:'删除标注'}).click()
  await expect(note).toHaveCount(0)
  await view.dblclick({position:{x:80,y:300}})
  await expect(note).toBeFocused()
  await page.getByRole('button',{name:'添加便利贴'}).click()
  await expect(page.getByLabel('路线便利贴')).toBeFocused()
  await expect(page.locator('.route-note:not(.plain)')).not.toHaveCSS('background-color','rgba(0, 0, 0, 0)')
})

test.describe('route links',()=>{
  test.use({hasTouch:true})
  test('selects before unlinking, preserves videos, and keeps draft changes local',async({page})=>{
    const videos=['开场','旅途','后记'].map((title,i)=>({id:String(i+1),title,available:true,completed:false,positionMs:0,durationMs:10000}))
    const plan={id:'8',title:'听力',startDate:'2026-12-12',dueDate:'2026-12-20',status:'PLANNED',notes:'',parentId:null,videos,progressPercent:0,
      dependencies:[{from:'1',to:'2'},{from:'2',to:'3'}]}
    const writes:unknown[]=[]
    await page.route('**/api/v1/**',async route=>{
      const req=route.request(),path=new URL(req.url()).pathname
      if(req.method()==='PATCH') {
        writes.push(req.postDataJSON())
        if(writes.length===1) return route.fulfill({status:409,json:{message:'未能保存连线'}})
        plan.dependencies=req.postDataJSON().dependencies
        return route.fulfill({json:{data:plan}})
      }
      const data=path.endsWith('/users/me')?{id:'1',username:'test'}:path.endsWith('/preferences')?{preferences:{quickSetupPending:false}}:
        path.endsWith('/csrf')?{token:'test',headerName:'X-CSRF'}:path.endsWith('/8')?{plan,branches:{},children:[],canAddChild:true}:
        path.endsWith('/learning-plans')?[plan]:path.endsWith('/learning-activity')?{days:[]}:path.endsWith('/tree')?{rootId:'1',items:[]}: {items:[]}
      await route.fulfill({json:{data}})
    })
    await page.goto('/plans?date=2026-12-12&plan=8')
    const view=page.getByRole('region',{name:'学习路线'})
    const first=view.getByRole('button',{name:'选择连线：开场 → 旅途'})
    const remove=page.getByRole('button',{name:'删除连线：开场 → 旅途'})
    await page.getByRole('button',{name:'编辑计划'}).click()
    await first.press('Enter')
    await expect(remove).toBeVisible()
    await page.keyboard.press('Delete')
    await expect(view.locator('.wire')).toHaveCount(1)
    await page.getByRole('button',{name:'取消',exact:true}).click()
    await expect(view.locator('.wire')).toHaveCount(2)
    await page.getByRole('button',{name:'框选节点'}).click()
    const rect=(await view.boundingBox())!
    await page.mouse.move(rect.x+5,rect.y+5)
    await page.mouse.down()
    await page.mouse.move(rect.x+390,rect.y+110,{steps:6})
    const alpha=await page.locator('.marquee').evaluate(el=>{
      const ctx=document.createElement('canvas').getContext('2d')!
      ctx.fillStyle=getComputedStyle(el).backgroundColor
      ctx.fillRect(0,0,1,1)
      return ctx.getImageData(0,0,1,1).data[3]
    })
    expect(alpha).toBeGreaterThan(0)
    expect(alpha).toBeLessThan(26)
    await page.mouse.up()
    await expect(view.locator('.card.selected')).toHaveCount(2)
    const anchor=(await page.locator('#route-8-1').boundingBox())!
    const x=anchor.x+anchor.width+25,y=anchor.y+anchor.height/2+6
    await page.mouse.click(x,y)
    await expect(remove).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(remove).toHaveCount(0)
    await expect(view).toBeVisible()
    expect(writes).toHaveLength(0)
    await page.touchscreen.tap(x,y)
    await remove.tap()
    await expect(page.getByText('未能保存连线')).toBeVisible()
    await expect(view.locator('.wire')).toHaveCount(2)
    await remove.click()
    await expect(first).toHaveCount(0)
    await expect(view.getByRole('button',{name:'选择连线：旅途 → 后记'})).toHaveCount(1)
    expect(writes).toEqual(Array(2).fill({dependencies:[{from:'2',to:'3'}]}))
    await page.reload()
    await expect(view.locator('.wire')).toHaveCount(1)
    await expect(view.locator('.card')).toHaveCount(3)
    await expect(page.locator('#route-8-2')).toHaveCSS('left','213px')
    await expect(page.locator('#route-8-2')).toHaveAttribute('aria-label',/下一步可学/)
  })
})

test.describe('touch route map',()=>{
  test.use({hasTouch:true,isMobile:true,viewport:{width:390,height:844}})
  test('touch route map supports nested videos, pinch and child-level drops',async({page,browserName})=>{
    const videos=['开场','旅途','后记'].map((title,i)=>({id:String(i+1),title,available:true,completed:false,positionMs:3000,durationMs:10000}))
    const plan={id:'8',title:'通勤计划',startDate:'2026-12-12',dueDate:'2026-12-20',status:'PLANNED',notes:'',parentId:null,videos,progressPercent:30,dependencies:[]}
    const child={...plan,id:'9',title:'入门篇',parentId:'8',videos:videos.slice(0,2),dependencies:[] as {from:string;to:string}[]}
    let saved=''
    await page.route('**/api/v1/**',async route=>{
      const path=new URL(route.request().url()).pathname
      if(route.request().method()==='PATCH') {
        saved=path
        child.dependencies=route.request().postDataJSON().dependencies
      }
      const data=path.endsWith('/users/me')?{id:'1',username:'test'}:path.endsWith('/preferences')?{preferences:{quickSetupPending:false}}:
        path.endsWith('/csrf')?{token:'test',headerName:'X-CSRF'}:path.endsWith('/8')?{plan,branches:{},children:[child],canAddChild:true}:
        path.endsWith('/learning-plans')?[plan]:path.endsWith('/learning-activity')?{days:[]}:path.endsWith('/tree')?{rootId:'1',items:[]}: {items:[]}
      await route.fulfill({json:{data}})
    })
    await page.goto('/plans?date=2026-12-12&plan=8')
    const view=page.locator('.viewport')
    await expect(view.locator('.card')).toHaveCount(3)
    await expect(page.locator('.plan-tree .plan-video-row')).toHaveCount(0)
    await page.getByRole('button',{name:'展开入门篇'}).tap()
    await expect(page.locator('.plan-tree .plan-video-row')).toHaveCount(2)
    await expect(page.locator('.ungrouped')).toHaveText('未分组 · 1')
    const reset=page.getByRole('button',{name:'重置路线视图'})
    await page.getByRole('button',{name:'放大路线'}).tap()
    await expect(reset).toHaveText('120%')
    await reset.tap()
    await expect(reset).toHaveText('100%')
    await page.setViewportSize({width:834,height:1194})
    const rect=(await view.boundingBox())!
    if(browserName==='chromium') {
      const client=await page.context().newCDPSession(page)
      const touch=async(type:'touchStart'|'touchMove'|'touchEnd',points:{x:number;y:number}[])=>
        client.send('Input.dispatchTouchEvent',{type,touchPoints:points.map((p,id)=>({...p,id}))})
      const fingers=(gap:number)=>[180-gap,180+gap].map(x=>({x:rect.x+x,y:rect.y+300}))
      await touch('touchStart',fingers(45))
      await touch('touchMove',fingers(90))
      await touch('touchEnd',[])
      await expect(reset).toHaveText('200%')
      await reset.tap()
      const grip=(await page.locator('.plan-tree .drag-grip').last().boundingBox())!
      const anchor=(await page.locator('#route-9-1').boundingBox())!
      await touch('touchStart',[{x:grip.x+grip.width/2,y:grip.y+grip.height/2}])
      await touch('touchMove',[{x:anchor.x+268,y:anchor.y+24}])
      await expect(view.locator('.snap-preview')).toHaveCount(1)
      await touch('touchEnd',[])
      await expect.poll(()=>saved).toBe('/api/v1/learning-plans/9')
      await expect(view.locator('.wire-hit')).toHaveCount(1)
      saved=''
      await page.touchscreen.tap(anchor.x+anchor.width+25,anchor.y+anchor.height/2)
      await page.getByRole('button',{name:'删除连线：开场 → 旅途'}).tap()
      await expect(view.locator('.wire')).toHaveCount(0)
      expect(saved).toBe('/api/v1/learning-plans/9')
      expect(child.dependencies).toEqual([])
    }
    await expect(page.getByRole('button',{name:'编辑计划'})).toBeEnabled()
    await page.getByRole('button',{name:'收起入门篇'}).tap()
    await expect(page.locator('.plan-video-row')).toHaveCount(1)
    await expect(view.locator('.card')).toHaveCount(3)
  })
})

test('box selection moves cards together and ungrouped videos drop on a collapsed child',async({page},info)=>{
  const headers=await register(page)
  const videos=[]
  for(const title of ['开篇','练习','复习']) videos.push(await uploadVideo(page,info,title))
  const ids=videos.map(v=>v.id)
  const create=async(title:string,videoIds:string[],parentId?:string)=>data<{id:string}>(
    await page.request.post('/api/v1/learning-plans',{headers,data:{title,parentId,videoIds,startDate:'2026-12-11',dueDate:'2026-12-20'}}))
  const root=await create('总计划',ids)
  const child=await create('单元一',ids.slice(2),root.id)
  await page.goto('/plans?date=2026-12-11&plan='+root.id)
  const view=page.locator('.viewport')
  await expect(view.locator('.lane>b')).toHaveCount(1)
  await expect(view.locator('.lane>b')).toContainText('单元一')
  const first=view.locator('.card').first()
  const b=(await first.boundingBox())!
  const drag=async(x:number,y:number,toX:number,toY:number)=>{
    await page.mouse.move(x,y)
    await page.mouse.down()
    await page.mouse.move(toX,toY,{steps:10})
    await page.mouse.up()
  }
  await drag(b.x-6,b.y-6,b.x+310,b.y+52)
  await expect(view.locator('.selected')).toHaveCount(2)
  await drag(b.x+12,b.y+12,b.x+42,b.y+22)
  await expect(first).toHaveCSS('left','48px')
  await expect(view.locator('.card').nth(1)).toHaveCSS('left','243px')
  await page.mouse.click(b.x,b.y-10)
  await expect(view.locator('.selected')).toHaveCount(0)
  const row=page.locator('.plan-video-row').first()
  const target=page.locator('.branch-row').first()
  const start=(await row.boundingBox())!,end=(await target.boundingBox())!
  await drag(start.x+40,start.y+15,end.x+80,end.y+20)
  await expect(page.locator('.ungrouped')).toHaveText('未分组 · 1')
  await page.reload()
  await expect(page.getByRole('button',{name:'展开单元一'})).toHaveAttribute('aria-expanded','false')
  await expect(page.locator('.plan-video-row')).toHaveCount(1)
  await page.getByRole('button',{name:'展开单元一'}).click()
  await expect(page.locator('.plan-tree .plan-video-row')).toHaveCount(2)
  await expect(page.locator('#route-'+child.id+'-'+ids[0])).toBeVisible()
})
