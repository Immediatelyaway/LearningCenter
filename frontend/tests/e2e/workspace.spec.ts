import { test, expect, type Locator, type Page, type TestInfo } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { parseTimecode } from '../../src/features/study/timecode'
import { skipQuickSetup } from './quickSetup'

async function openLinkedTab(page:Page,link:Locator){
  const [opened]=await Promise.all([page.waitForEvent('popup'),link.click()])
  await opened.waitForLoadState('domcontentloaded')
  return opened
}

async function choose(page: Page, control: string, option: string | RegExp) {
  await page.getByRole('combobox', { name: control, exact: true }).click()
  await page.getByRole('option', { name: option, exact: typeof option==='string' }).click()
}
const selectedValue = (page: Page, control: string) => page.getByRole('combobox', { name: control, exact: true })

function makeVideo(testInfo: TestInfo) {
  const fixture = testInfo.outputPath('learning-sample.mp4')
  execFileSync('ffmpeg', ['-v','error','-y','-f','lavfi','-i','testsrc2=size=320x180:rate=24','-f','lavfi','-i','sine=frequency=300:sample_rate=44100','-t','7','-c:v','libx264','-pix_fmt','yuv420p','-c:a','aac','-movflags','+faststart',fixture])
  return readFileSync(fixture)
}

async function register(page: Page) {
  const username = 'pwt_' + Date.now() + '_' + Math.floor(Math.random() * 1000)
  const email = username + '@example.test'
  await page.goto('/register')
  await page.getByLabel('用户名', { exact: true }).fill(username)
  await page.getByLabel('邮箱', { exact: true }).fill(email)
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button', { name: '创建账户' }).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await expect(page.getByRole('heading', { name: '我的资料库' })).toBeVisible()
}

async function uploadMedia(page: Page, file: Buffer, filename = 'learning-sample.mp4', mimeType = 'video/mp4') {
  await page.getByLabel('上传资源', { exact: true }).setInputFiles({ name:filename, mimeType, buffer: file })
  await page.getByRole('button', { name: '开始上传' }).click()
  const progress = page.getByRole('dialog', { name:'上传资源' })
  await progress.getByRole('button',{name:/^关闭（后台上传）$|^关闭进度$/}).click()
  await expect(progress).toHaveCount(0)
  const videoRow = page.getByRole('row').filter({ hasText:filename })
  await expect(videoRow).toBeVisible({ timeout: 35000 })
  await expect(videoRow.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0, { timeout: 35000 })
  await videoRow.getByRole('button', { name:filename }).click()
  await expect(page).toHaveURL(/\/study\/\d+$/)
}

test('home resumes the latest unfinished resource after a more recent one was completed',async({page},info)=>{
  await register(page)
  const video=makeVideo(info)
  const {headerName,token}=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  async function study(filename:string,completed:boolean) {
    await uploadMedia(page,video,filename)
    const id=page.url().split('/').pop()
    await page.goto('/library')
    const saved=await page.request.put('/api/v1/videos/'+id+'/study-progress',{
      data:{positionMs:completed?7000:3200,completed},headers:{[headerName]:token},
    })
    expect(saved.ok()).toBeTruthy()
    return id
  }
  const id=await study('A new habit.mp4',false)
  await study('A short walk.mp4',true)
  await page.reload()
  const resume=page.locator('.library-today .resume')
  await expect(resume).toContainText('A new habit.mp4')
  await expect(resume).toContainText('00:03')
  const recent=await page.request.get('/api/v1/study/recent')
  expect((await recent.json()).data.total).toBe(2)
  await page.screenshot({path:info.outputPath('home-resume.png'),animations:'disabled'})
  await resume.click()
  await expect(page).toHaveURL(new RegExp('/study/'+id+'[?]'))
  await expect.poll(()=>page.getByLabel('学习视频',{exact:true}).evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(3.2,1)
})

test('library list gives unused space to long titles and keeps timestamps readable', async ({page}) => {
  const filename = '【英语中字】' + 'Listening practice '.repeat(5) + '01.mkv'
  await page.setViewportSize({width:1530,height:850})
  await page.addInitScript(name => {
    Object.defineProperty(window, 'webkit', {value:{messageHandlers:{
      linguaLocalMedia:{postMessage:async () => [{key:crypto.randomUUID(),filename:name,sizeBytes:12000}]},
    }}})
  },filename)
  await register(page)
  await page.getByRole('button',{name:'列表视图'}).click()
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'添加资源',exact:true}).click()
  const row = page.getByRole('row').filter({hasText:filename})
  await expect(row.locator('td')).toHaveCount(5)
  await expect(row.locator('time')).toBeVisible()
  const metrics = await row.evaluate(tr => {
    const stamp = tr.lastElementChild!
    return [tr.firstElementChild!.clientWidth / tr.clientWidth, stamp.scrollWidth-stamp.clientWidth,
      tr.querySelector('.list-thumbnail')!.clientWidth]
  })
  expect(metrics[0]).toBeGreaterThan(.45)
  expect(metrics[1]).toBe(0)
  expect(metrics[2]).toBeLessThan(48)
  await page.setViewportSize({width:390,height:780})
  await expect(row.getByRole('button',{name:'更多操作'})).toBeInViewport()
  await expect(row.locator('time')).toBeHidden()
})

test('library table fills the workspace and sorts and resizes from the header', async ({page}) => {
  await register(page)
  for (const name of ['Zebra lessons','Apple lessons','Lesson 10','Lesson 2']) {
    await page.getByRole('button',{name:'新建或添加'}).click()
    await page.getByRole('button',{name:'新建文件夹'}).click()
    await page.getByLabel('文件夹名称').fill(name)
    await page.getByRole('button',{name:'创建',exact:true}).click()
    await page.getByRole('dialog',{name:'新建文件夹'}).waitFor({state:'hidden'})
  }
  const table=page.getByRole('region',{name:'资料库文件表格'})
  const header=table.getByRole('columnheader',{name:/名称/})
  const rows=table.getByRole('row')
  await expect(rows).toHaveCount(5)
  const path=page.getByRole('navigation',{name:'目录路径'})
  const tableBox=(await table.boundingBox())!
  expect((await path.boundingBox())!.y - tableBox.y - tableBox.height).toBeLessThan(24)
  await header.getByRole('button',{name:'名称'}).click()
  await expect(header).toHaveAttribute('aria-sort','ascending')
  await expect(rows.nth(1)).toContainText('Apple lessons')
  await expect(rows.nth(2)).toContainText('Lesson 2')
  await expect(rows.nth(3)).toContainText('Lesson 10')
  await header.getByRole('button',{name:'名称'}).click()
  await expect(header).toHaveAttribute('aria-sort','descending')
  await expect(rows.nth(1)).toContainText('Zebra lessons')
  await expect(rows.nth(2)).toContainText('Lesson 10')
  await expect(rows.nth(3)).toContainText('Lesson 2')

  const grip=header.getByRole('separator',{name:'调整名称列宽'})
  const initialWidth=(await header.boundingBox())!.width
  const drag=(await grip.boundingBox())!
  await page.mouse.move(drag.x+drag.width/2,drag.y+drag.height/2)
  await page.mouse.down()
  await page.mouse.move(drag.x+drag.width/2+90,drag.y+drag.height/2,{steps:5})
  const saved=page.waitForResponse(response=>response.url().endsWith('/users/me/preferences') && response.request().method()==='PATCH')
  await page.mouse.up()
  expect((await saved).ok()).toBe(true)
  expect((await header.boundingBox())!.width).toBeGreaterThan(initialWidth+35)
  await expect(header).toHaveAttribute('aria-sort','descending')
  await page.reload()
  await expect(header).toHaveAttribute('aria-sort','descending')
  expect((await header.boundingBox())!.width).toBeGreaterThan(initialWidth+35)
})

test('trash confirmation keeps the selection count clear of the footer', async ({ page }) => {
  await register(page)
  const folder = 'Dialog layout test'
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button', { name: '新建文件夹', exact: true }).click()
  await page.getByLabel('文件夹名称').fill(folder)
  await page.getByRole('button', { name: '创建', exact: true }).click()
  const row = page.getByRole('row').filter({ hasText: folder })
  await expect(row.getByRole('button',{name:'更多操作'})).toBeHidden()
  await row.locator('.table-title').press('Shift+F10')
  await expect(page.locator('.context-menu button').first()).toBeFocused()
  await expect(page.locator('.context-menu')).toHaveCSS('background-color',/^rgb\(/)
  await page.keyboard.press('Escape')
  await expect(row.locator('.table-title')).toBeFocused()
  await row.click({button:'right'})
  await page.getByRole('button', { name: '移入回收站', exact: true }).click()

  const dialog = page.getByRole('dialog', { name: '移入回收站', exact: true })
  const count = dialog.getByText('已选择 1 项', { exact: true })
  const footer = dialog.locator('.dialog-footer')
  const confirm = dialog.getByRole('button', { name: '移入回收站', exact: true })
  for (const viewport of [{ width: 1280, height: 800 }, { width: 390, height: 360 }]) {
    await page.setViewportSize(viewport)
    await expect(count).toBeInViewport()
    await expect(confirm).toBeInViewport()
    const countBounds = (await count.boundingBox())!
    const footerBounds = (await footer.boundingBox())!
    const buttonBounds = (await confirm.boundingBox())!
    const dialogBounds = (await dialog.boundingBox())!
    expect(countBounds.y + countBounds.height).toBeLessThan(footerBounds.y)
    expect(dialogBounds.y + dialogBounds.height - buttonBounds.y - buttonBounds.height).toBeLessThanOrEqual(24)
  }
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(row).toBeVisible()
})

test('register, upload a video, import bilingual subtitles, seek and collect a word', async ({ page }, testInfo) => {
  await register(page)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button', { name: '新建文件夹' }).click()
  await page.getByLabel('文件夹名称').fill('英语公开课')
  await page.getByRole('button', { name: '创建', exact: true }).click()
  await page.getByRole('button', { name: '英语公开课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '英语公开课' })).toBeVisible()
  await uploadMedia(page, makeVideo(testInfo))
  const media = page.locator('video')
  await expect.poll(() => media.evaluate(el => el.readyState)).toBeGreaterThan(0)
  await page.getByRole('button', { name: '导入字幕' }).first().click()
  const importing = page.getByRole('dialog', { name:'导入字幕' })
  const initialImportHeight = (await importing.boundingBox())!.height
  await page.getByLabel('选择字幕文件', { exact: true }).setInputFiles({ name: 'bilingual.srt', mimeType: 'application/x-subrip',
    buffer: Buffer.from('1\n00:00:00,000 --> 00:00:01,700\nHello.\n你好。\n\n2\n00:00:02,100 --> 00:00:04,000\nA significant challenge.\n一个重要的挑战。\n') })
  await expect(importing.getByRole('region', {name:'文件原文'})).toContainText('00:00:02,100')
  expect(Math.abs((await importing.boundingBox())!.height-initialImportHeight)).toBeLessThan(3)
  const guide = await page.request.get(await importing.getByRole('link',{name:'导入说明'}).getAttribute('href') || '')
  expect(await guide.text()).toContain('schemaVersion')
  await choose(page,'译文语言','繁體中文')
  await expect(importing.getByRole('combobox',{name:'译文语言'})).toContainText('繁體中文')
  await choose(page,'译文语言','简体中文')
  await expect(page.getByRole('region', { name:'导入效果' })).toContainText('2 条')
  await page.getByRole('button', { name: '确认导入' }).click()
  await page.getByRole('button', { name: '跳至 00:02' }).click()
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(2.1, 1)
  await expect(page.locator('.caption-row.active')).toContainText('一个重要的挑战。')
  const inactive = page.locator('.caption-row.collapsed').first()
  await expect(inactive.locator('.native-line')).toHaveCSS('white-space','nowrap')
  const english = await inactive.locator('.learning-line').boundingBox()
  const translation = await inactive.locator('.native-line').boundingBox()
  expect(translation!.y).toBeGreaterThan(english!.y)
  await expect(page.getByText('工作台布局', { exact: true })).toHaveCount(0)
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(2.1, 1)
  await page.getByRole('button', { name: '播放', exact: true }).click()
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeGreaterThan(2.2)
  await page.getByRole('button', { name: '暂停', exact: true }).click()
  await page.getByRole('button', { name: '跳至 00:02' }).click()
  await choose(page, '字幕显示语言', '盲听')
  await expect(page.locator('.video-captions')).toHaveCount(0)
  await expect(page.locator('.caption-row.active .learning-line')).toContainText('significant')
  await choose(page,'侧栏字幕语言','译文')
  await expect(page.locator('.caption-row.active .learning-line')).toHaveCount(0)
  await expect(page.locator('.caption-row.active .native-line')).toContainText('一个重要的挑战。')
  await choose(page, '字幕显示语言', '双语')
  await expect(page.locator('.video-captions')).toContainText('significant')
  await expect(page.locator('.caption-row.active .learning-line')).toHaveCount(0)
  await choose(page,'侧栏字幕语言','双语')
  await media.evaluate(el => { el.currentTime = 1.9 })
  await expect(page.locator('.caption-row.active')).toContainText('Hello.')
  await expect(page.locator('.video-captions')).toHaveCount(0)
  await page.locator('.caption-list').evaluate(el => { el.style.flex = 'none'; el.style.height = '70px' })
  await media.evaluate(el => { el.currentTime = 2.2 })
  await expect.poll(() => page.locator('.caption-list').evaluate(el =>
    Math.abs(el.querySelector('.caption-row.active')!.getBoundingClientRect().top - el.getBoundingClientRect().top))).toBeLessThanOrEqual(1)
  await page.locator('.caption-list').evaluate(el => { el.style.flex = ''; el.style.height = '' })
  await page.getByRole('button', { name: '跳至 00:02' }).click()
  await page.getByRole('button', { name: 'significant', exact: true }).click()
  await expect(page.getByRole('region', { name: '划词结果' })).toContainText('significant')
  await page.getByRole('region', { name: '划词结果' }).getByRole('button', { name: '收藏单词' }).click()
  const manual = page.getByRole('dialog', { name: '添加个人词条' })
  if (await manual.isVisible()) await manual.getByRole('button', { name: '收藏单词' }).click()
  await expect(page.getByText('已收藏单词', { exact: true })).toBeVisible()
  const star = page.getByRole('region', { name: '划词结果' }).getByRole('button', { name: '取消收藏单词', exact: true })
  await expect(star).toHaveClass(/favorite-active/)
  await expect(star).toHaveAttribute('aria-pressed', 'true')
  await expect(star).toBeEnabled()
  await expect(star).toHaveCSS('border-top-width','0px')
  await page.evaluate(() => {
    window.speechSynthesis.speak = utterance => {
      window.setTimeout(() => utterance.dispatchEvent(new Event('end')), 900)
    }
  })
  const popup = page.getByRole('region', { name: '划词结果' })
  await popup.getByRole('button', { name: '发音', exact: true }).click()
  await expect(popup.getByRole('button', { name: '正在发音' })).toBeDisabled()
  await expect(popup.getByRole('button', { name: '发音', exact: true })).toBeEnabled()
  await popup.getByRole('button', { name: '关闭查词' }).click()
  await page.getByRole('tab', { name:'文字稿',exact:true }).click()
  const transcript = page.getByRole('region', { name:'视频文字稿' })
  await expect(transcript.getByRole('button',{name:/收藏台词|跳至/})).toHaveCount(0)
  await transcript.getByRole('group',{name:'定位到 00:00'}).click({ position:{x:3,y:3} })
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(0,1)
  const paragraph = transcript.getByRole('group',{name:'定位到 00:02'})
  const token = paragraph.getByRole('button',{name:'significant',exact:true})
  await expect(token).toHaveClass(/saved-token/)
  await token.click()
  await expect(popup).toBeVisible()
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(0,1)
  await popup.getByRole('button',{name:'取消收藏单词',exact:true}).click()
  await expect(token).not.toHaveClass(/saved-token/)
  await popup.getByRole('button',{name:'详情',exact:true}).click()
  const wordDetails = page.getByRole('dialog',{name:'单词详情'})
  await expect(wordDetails.getByRole('heading',{name:'significant',exact:true})).toBeVisible()
  await expect(wordDetails.getByRole('link',{name:'在资料库字幕中查找'})).toHaveCSS('border-top-width','0px')
  await wordDetails.getByRole('button',{name:'收藏单词',exact:true}).click()
  await expect(wordDetails.getByRole('button',{name:'取消收藏单词',exact:true})).toBeEnabled()
  await wordDetails.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(token).toHaveClass(/saved-token/)
  await paragraph.press('Enter')
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(2.1,1)
  await transcript.getByRole('button',{name:'导出',exact:true}).click()
  const exportDialog = page.getByRole('dialog',{name:'导出文字稿或字幕'})
  await expect(exportDialog.getByRole('link',{name:'下载文件'})).toHaveAttribute('href',/format=TXT/)
  await exportDialog.getByRole('button',{name:'关闭',exact:true}).click()
  await page.getByRole('tab',{name:/^字幕/}).click()
  await page.locator('.caption-row.active').getByRole('button',{name:'收藏台词',exact:true}).click()
  await choose(page,'字幕筛选','已收藏')
  await expect(page.locator('.caption-row')).toHaveCount(1)
  await choose(page,'字幕筛选','全部条目')
  await page.locator('.caption-row').filter({hasText:'Hello.'}).getByRole('button',{name:'收藏台词',exact:true}).click()
  await choose(page,'字幕筛选','已收藏')
  await expect(page.locator('.favorite-cue-group .caption-row')).toHaveCount(2)
  await choose(page,'字幕筛选','全部条目')
  await page.getByRole('button', { name: '新增字幕' }).click()
  const edit = page.getByRole('dialog', { name: '新增字幕' })
  await edit.getByLabel('开始时间').fill('00:04.25')
  await edit.getByLabel('结束时间').fill('4')
  await edit.getByRole('button', { name: '保存字幕' }).click()
  await expect(edit.getByRole('alert')).toContainText('结束时间须晚于开始时间')
  await edit.getByLabel('结束时间').fill('5.5')
  await edit.getByLabel('外语原文').fill('Practice another line.')
  await edit.getByRole('button', { name: '保存字幕' }).click()
  await expect(page.locator('.caption-row').filter({ hasText: 'Practice another line.' })).toBeVisible()
  await expect(page.getByRole('combobox',{name:'字幕来源',exact:true})).toHaveCount(0)
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(2.1, 1)
  await page.getByRole('tab', { name: '词汇', exact: true }).click()
  const analysis = page.getByRole('region', { name: '视频词汇分布' })
  const wordTable = analysis.getByRole('table', { name: '视频词汇表' })
  await expect(wordTable.getByRole('rowheader', { name: 'significant', exact: true })).toBeVisible()
  await expect(analysis.getByText('未评估', { exact: true })).toHaveCount(0)
  await analysis.getByRole('button', {name:'筛选',exact:true}).click()
  const filters = page.getByRole('dialog',{name:'筛选'})
  await filters.getByRole('checkbox',{name:/六级/}).check()
  await filters.getByRole('checkbox',{name:/大学英语四级|^四级$/}).check()
  await filters.getByRole('button',{name:/应用筛选/}).click()
  await expect(wordTable.getByRole('columnheader',{name:'频次'})).toHaveCount(0)
  await analysis.getByRole('searchbox', { name: '搜索视频词汇' }).fill('signifi')
  await expect(wordTable.getByRole('rowheader')).toHaveCount(1)
  await wordTable.getByRole('button',{name:'取消收藏 significant',exact:true}).click()
  await wordTable.getByRole('button',{name:'收藏 significant',exact:true}).click()
  await expect(wordTable.getByRole('button',{name:'取消收藏 significant',exact:true})).toBeEnabled()
  await wordTable.getByRole('button',{name:'significant',exact:true}).click()
  const dictionary = page.getByRole('dialog', { name: '单词详情' })
  await expect(dictionary.getByRole('heading', { name: 'significant', exact: true })).toBeVisible()
  await expect(dictionary.getByRole('button', { name: '取消收藏单词', exact: true })).toBeEnabled()
  await dictionary.getByRole('button',{name:'将本句关联到收藏'}).click()
  await expect(dictionary.getByRole('button',{name:'已关联本句'})).toBeDisabled()
  await dictionary.getByRole('button', { name: '关闭', exact: true }).click()
  await wordTable.getByRole('button', { name: '跳转到 significant 首次出现的字幕' }).click()
  await expect.poll(() => media.evaluate(el => el.currentTime)).toBeCloseTo(2.1, 1)
  await page.goto('/favorites?tab=words')
  await page.getByRole('button', { name: 'significant', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '收藏单词' }).getByRole('button', { name: '取消收藏单词', exact: true })).toHaveClass(/favorite-active/)
  const contextCover = page.locator('.word-context img').first()
  await expect.poll(() => contextCover.evaluate(el => (el as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
  const savedDetail = page.getByRole('dialog', {name:'收藏单词'})
  await savedDetail.getByLabel('备注',{exact:true}).fill('考试里经常出现')
  await savedDetail.getByRole('button',{name:'保存',exact:true}).click()
  await page.getByRole('button',{name:'significant',exact:true}).click()
  await expect(savedDetail.getByLabel('备注',{exact:true})).toHaveValue('考试里经常出现')
  await expect(page.getByRole('link', { name: /learning-sample.*00:02/ })).toBeVisible()
  const search=await openLinkedTab(page,savedDetail.getByRole('link',{name:'在资料库字幕中查找'}))
  await expect(search.getByRole('textbox',{name:'资料库搜索'})).toHaveValue('significant')
  await expect(search.getByRole('combobox',{name:'搜索范围'})).toHaveAttribute('data-value','subtitle')
  const film=await openLinkedTab(search,search.getByRole('link',{name:/A significant challenge\./}))
  await expect.poll(()=>film.getByLabel('学习视频',{exact:true}).evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(2.1,1)
  await film.close()
  await expect(search.getByRole('textbox',{name:'资料库搜索'})).toHaveValue('significant')
  await search.close()
  await expect(savedDetail.getByLabel('备注',{exact:true})).toHaveValue('考试里经常出现')
  await page.goto('/recent')
  const trigger=page.locator('.test-link').first()
  await trigger.click()
  const quiz=page.getByRole('dialog',{name:'自测',exact:true})
  await expect(quiz.locator('.progress-line')).toContainText('已完成 0%')
  await expect(page).toHaveURL(/\/recent$/)
  await page.locator('.catalog summary').click()
  await page.locator('.catalog').getByRole('button',{name:/单词 significant/}).click()
  await page.locator('.catalog summary').click()
  await page.getByRole('button',{name:'查看答案',exact:true}).click()
  await expect(page.locator('.source')).toContainText('A significant challenge.')
  await expect(page.locator('.source')).toContainText('一个重要的挑战。')
  await expect(page.locator('.source a').first()).toContainText('00:02')
  await expect(page.locator('.source a')).toHaveCount(1)
  await page.screenshot({path:testInfo.outputPath('word-context.png'),animations:'disabled'})
  await quiz.getByRole('button',{name:/单词详情/}).click()
  const detail=page.getByRole('dialog',{name:'单词详情'})
  await expect(detail).toContainText('significant')
  await expect(detail).toContainText('考试里经常出现')
  await page.screenshot({path:testInfo.outputPath('word-detail.png'),animations:'disabled'})
  await page.keyboard.press('Escape')
  await expect(detail).toHaveCount(0)
  await expect(quiz.locator('.source')).toContainText('A significant challenge.')
  await quiz.locator('.source').getByRole('button',{name:'查看片段'}).first().click()
  await expect(page.getByRole('dialog',{name:'台词片段'}).locator('video')).toBeVisible()
  await page.keyboard.press('Escape')
  await page.getByRole('button',{name:'跟读原句'}).first().click()
  await expect(page.getByRole('dialog',{name:'台词跟读'})).toContainText('A significant challenge.')
  await page.keyboard.press('Escape')
  const replay=await openLinkedTab(page,quiz.locator('.source a').first())
  await expect.poll(()=>replay.getByLabel('学习视频',{exact:true}).evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(2.1,1)
  await replay.close()
  await expect(quiz.locator('.source')).toContainText('A significant challenge.')
  await page.keyboard.press('Escape')
  await expect(quiz).toHaveCount(0)
  await expect(trigger).toBeFocused()
  await expect(page).toHaveURL(/\/recent$/)
})

test('shadow a line with an artificial stream, review the transcript and release the microphone', async ({page},info)=>{
  const sample=process.env.LINGUA_TEST_SPEECH_WAV
  // No real microphone. An optional synthetic fixture exercises a configured local ASR service.
  await page.addInitScript(base64=>{
    const tracks:MediaStreamTrack[]=[]
    Object.assign(window,{voiceTracks:tracks})
    const original=window.fetch
    window.fetch=async(input,init)=>{
      if (String(input).endsWith('/speaking/assess') && init?.body instanceof Blob) {
        Object.assign(window,{wavHeader:Array.from(new Uint8Array(await init.body.slice(0,44).arrayBuffer())),wavSize:init.body.size})
      }
      return original(input,init)
    }
    Object.defineProperty(navigator.mediaDevices,'getUserMedia',{value:async()=>{
      const ctx=new AudioContext()
      const destination=ctx.createMediaStreamDestination()
      const track=destination.stream.getAudioTracks()[0]
      tracks.push(track)
      const stop=track.stop.bind(track)
      track.stop=()=>{stop();void ctx.close().catch(()=>{})}
      await ctx.resume()
      if(base64){
        const source=ctx.createBufferSource()
        source.buffer=await ctx.decodeAudioData(Uint8Array.from(atob(base64),c=>c.charCodeAt(0)).buffer)
        source.connect(destination)
        source.start(ctx.currentTime+.12)
      } else {
        const source=ctx.createOscillator()
        source.connect(destination)
        source.start()
      }
      return destination.stream
    }})
  },sample ? readFileSync(sample).toString('base64') : '')
  let assessments=0
  page.on('request',req=>{if(req.url().endsWith('/speaking/assess')) assessments++})
  if (!sample) {
    await page.route('**/speaking/capabilities',route=>route.fulfill({json:{available:true,onDevice:false}}))
    await page.route('**/speaking/assess',route=>route.fulfill({json:{text:'I will call tomorrow evening.'}}))
  }
  await register(page)
  await uploadMedia(page,makeVideo(info),'跟读.mp4')
  const video=page.getByLabel('学习视频',{exact:true})
  await page.getByRole('button',{name:'导入字幕'}).first().click()
  await page.getByLabel('选择字幕文件',{exact:true}).setInputFiles({
    name:'speech.srt',mimeType:'text/plain',
    buffer:Buffer.from('1\n00:00:01,000 --> 00:00:04,200\nI will call you tomorrow morning.\n我明天早上打电话给你。\n'),
  })
  await page.getByRole('button',{name:'确认导入',exact:true}).click()
  const microphone=page.getByRole('button',{name:'跟读 00:01 的台词'})
  await microphone.click()
  const dialog=page.getByRole('dialog',{name:'台词跟读'})
  const devices=()=>page.evaluate(()=>(window as Window & {voiceTracks?:MediaStreamTrack[]}).voiceTracks?.map(x=>x.readyState))
  await expect(dialog).toContainText('我明天早上打电话给你。')
  expect(await devices()).toEqual([])
  const clip=dialog.locator('video')
  await expect(clip).toBeVisible()
  await expect.poll(()=>clip.evaluate(el=>el.readyState)).toBeGreaterThanOrEqual(2)
  await expect.poll(()=>clip.evaluate(el=>el.currentTime)).toBeCloseTo(1,1)
  await expect(dialog).not.toContainText('原句 3.2 秒')
  await page.screenshot({path:info.outputPath('shadow.png'),animations:'disabled'})
  await dialog.getByRole('button',{name:'听原声'}).click()
  await expect.poll(()=>clip.evaluate((el:HTMLVideoElement)=>!el.paused && el.currentTime>1)).toBeTruthy()
  await page.evaluate(()=>window.dispatchEvent(new Event('lingua-tab-deactivated')))
  await expect.poll(()=>clip.evaluate(el=>el.paused)).toBeTruthy()
  await dialog.getByRole('button',{name:'听原声'}).click()
  await expect.poll(()=>clip.evaluate(el=>!el.paused)).toBeTruthy()
  await dialog.getByRole('button',{name:'开始录音'}).click()
  const stop=dialog.getByRole('button',{name:/停止录音/})
  await expect(stop).toBeVisible()
  expect(await video.evaluate((el:HTMLVideoElement)=>el.paused)).toBeTruthy()
  expect(await clip.evaluate(el=>el.paused)).toBeTruthy()
  expect(await devices()).toEqual(['live'])
  await page.waitForTimeout(sample?3500:850)
  await stop.click()
  await expect(dialog.getByLabel('我的跟读录音')).toBeVisible()
  expect(await devices()).toEqual(['ended'])
  expect(assessments).toBe(0)
  const req=page.waitForRequest('**/speaking/assess')
  await dialog.getByRole('button',{name:'对照台词'}).click()
  expect((await req).headers()['content-type']).toContain('audio/wav')
  const sent=await page.evaluate(()=>{
    const {wavHeader,wavSize}=window as unknown as {wavHeader:number[];wavSize:number}
    return {wavHeader,wavSize}
  })
  const voice=Buffer.from(sent.wavHeader)
  expect(voice.toString('ascii',0,4)).toBe('RIFF')
  expect(voice.readUint32LE(24)).toBe(16000)
  expect(voice.readUInt32LE(40)).toBe(sent.wavSize-44)
  await expect(dialog.getByText(/对上 \d+ \/ 6 个词/)).toBeVisible({timeout:25000})
  if(sample) await expect(dialog.locator('.comparison p')).toContainText(/call you tomorrow morning/i)
  else await expect(dialog).toContainText('可能漏读 · you')
  expect(assessments).toBe(1)
  await page.setViewportSize({width:320,height:600})
  await expect.poll(()=>dialog.evaluate(el=>Array.from(el.querySelectorAll('.dialog-body,.recorder,.actions,.recorded'))
    .every(node=>node.scrollWidth<=node.clientWidth+1))).toBeTruthy()
  await page.screenshot({path:info.outputPath('shadow-320.png')})
  await dialog.getByRole('button',{name:'清除录音'}).click()
  await expect(dialog.getByLabel('我的跟读录音')).toHaveCount(0)
  await dialog.getByRole('button',{name:'开始录音'}).click()
  await expect(stop).toBeVisible()
  await page.evaluate(()=>window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:{current:'study',active:'another'}})))
  await expect(dialog.getByLabel('我的跟读录音')).toBeVisible()
  expect(await devices()).toEqual(['ended','ended'])
  await page.evaluate(()=>window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:{current:'study',active:'study'}})))
  await dialog.getByRole('button',{name:'重新录音'}).click()
  await expect(stop).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  expect(await devices()).toEqual(['ended','ended','ended'])
  await expect.poll(()=>video.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeLessThan(.1)
  expect(assessments).toBe(1)
})

test('player can retry a refused media request without leaving the lesson',async({page},info)=>{
  await register(page)
  let deny=true
  await page.route('**/api/v1/media/*/content',route=>{
    const request=route.request()
    if (deny && (request.resourceType()==='media' || request.headers().range)) {
      return route.fulfill({status:401,json:{message:'测试播放器未携带登录状态'}})
    }
    return route.continue()
  })
  await uploadMedia(page,makeVideo(info),'playback-retry.mp4')
  const warning=page.locator('.media-warning')
  await expect(warning).toBeVisible()
  const lesson=page.url()
  await expect(page.getByRole('button',{name:'导入字幕'}).first()).toBeEnabled()
  deny=false
  await warning.getByRole('button',{name:'重试播放'}).click()
  await expect(warning).toHaveCount(0)
  await expect.poll(()=>page.getByLabel('学习视频',{exact:true}).evaluate((v:HTMLVideoElement)=>v.currentTime)).toBeGreaterThan(0)
  expect(page.url()).toBe(lesson)
})

test('search bilingual cues, replay and shadow a favorite in a persistent video test',async({page},info)=>{
  await register(page)
  await uploadMedia(page,makeVideo(info),'A new habit.mp4')
  await page.getByRole('button',{name:'导入字幕'}).first().click()
  await page.getByLabel('选择字幕文件',{exact:true}).setInputFiles({
    name:'practice.srt',mimeType:'text/plain',
    buffer:Buffer.from('1\n00:00:01,000 --> 00:00:03,000\nMake room for a new habit.\n给新习惯腾出时间。\n\n2\n00:00:03,500 --> 00:00:05,000\nWe can make room for a walk.\n可以腾出时间去散步。\n')
  })
  await page.getByRole('button',{name:'确认导入',exact:true}).click()
  const row=page.locator('.caption-row').first()
  await row.getByRole('button',{name:'收藏台词',exact:true}).click()
  await expect(row.getByRole('button',{name:'取消收藏台词',exact:true})).toBeVisible()
  await page.goto('/library?search=subtitle&q=make%20room%20for')
  await expect(page.locator('.result-text mark')).toHaveText(['Make room for','make room for'])
  await page.goto('/library?search=subtitle&q='+encodeURIComponent('新习惯'))
  await expect(page.locator('.result-text mark')).toHaveText(['新习惯'])
  await page.getByRole('button',{name:'查看片段'}).click()
  const hit=page.getByRole('dialog',{name:'台词片段'})
  await expect(hit.locator('video')).toBeVisible()
  await expect.poll(()=>hit.locator('video').evaluate(v=>v.currentTime)).toBeCloseTo(1,1)
  await page.keyboard.press('Escape')
  const results=page
  page=await openLinkedTab(results,results.locator('.subtitle-result'))
  const quiz=page.getByRole('dialog',{name:'自测',exact:true})
  await expect.poll(()=>page.getByLabel('学习视频',{exact:true}).evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(1,1)
  await page.getByRole('button',{name:'自测',exact:true}).click()
  await page.getByRole('button',{name:'查看答案',exact:true}).click()
  await expect(page.locator('.source')).toContainText('A new habit.mp4')
  await page.getByRole('button',{name:'跟读',exact:true}).click()
  const dialog=page.getByRole('dialog',{name:'台词跟读'})
  await expect(dialog.locator('video')).toBeVisible()
  await expect(dialog).not.toContainText('原句 2.0 秒')
  await dialog.getByRole('button',{name:'听原声'}).click()
  await expect.poll(()=>dialog.locator('video').evaluate(el=>el.currentTime>=.95&&!el.paused)).toBeTruthy()
  await expect.poll(()=>dialog.locator('video').evaluate(el=>el.paused && el.currentTime>=2.9 && el.currentTime<3.18)).toBeTruthy()
  await page.keyboard.press('3')
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  const attempts:string[]=[]
  await page.route('**/practice/videos/*/answers',async route=>{
    attempts.push(route.request().postDataJSON().attempt)
    if(attempts.length===1){
      const response=await route.fetch()
      expect(response.ok()).toBeTruthy()
      await route.fulfill({status:502,json:{message:'连接中断'}})
    } else await route.continue()
  })
  await page.getByRole('button',{name:'认识',exact:true}).click()
  await page.getByRole('button',{name:'重试本次作答'}).click()
  await expect(page.locator('.question small').first()).toContainText('本次认识')
  expect(attempts).toEqual([attempts[0],attempts[0]])
  await expect(quiz.locator('.progress-line')).toContainText('已完成 100%')
  await page.reload()
  await page.getByRole('button',{name:'自测',exact:true}).click()
  await expect(page.locator('.question small').first()).toContainText('上次认识')
  await page.keyboard.press('Escape')
  await expect(quiz).toHaveCount(0)
  await expect.poll(()=>page.getByLabel('学习视频',{exact:true}).evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(1,1)
  await page.locator('.caption-row').first().getByRole('button',{name:'取消收藏台词',exact:true}).click()
  await expect(page.locator('.caption-row').first().getByRole('button',{name:'收藏台词',exact:true})).toBeVisible()
  await page.getByRole('button',{name:'自测',exact:true}).click()
  await expect(page.getByText('本片还没有收藏')).toBeVisible()
})

test('video dictation mirrors keyboard fill-ins, grades each word and loops the selected cue', async ({page}, info) => {
  await register(page)
  await uploadMedia(page,makeVideo(info),'听写测试.mp4')
  const player=page.getByLabel('学习视频',{exact:true})
  const tab=page.getByRole('tab',{name:'听写',exact:true})
  const editor=page.getByRole('region',{name:'单句听写',exact:true})
  const sidebar=page.getByRole('region',{name:'听写句子',exact:true})
  await expect(page.getByRole('heading',{name:'视频',exact:true})).toHaveCount(0)
  await tab.click()
  await expect(page.getByText('暂无可听写的句子',{exact:true})).toBeVisible()
  await page.getByRole('button',{name:'导入字幕',exact:true}).first().click()
  await page.getByLabel('选择字幕文件',{exact:true}).setInputFiles({
    name:'listening.srt',mimeType:'text/plain',
    buffer:Buffer.from('1\n00:00:00,700 --> 00:00:02,000\nWe carefully observe the challenge.\n我们仔细观察这个挑战。\n\n2\n00:00:02,500 --> 00:00:04,200\nA challenge.\n一个挑战。\n'),
  })
  await page.getByRole('button',{name:'确认导入',exact:true}).click()
  await tab.click()
  await expect(editor).toHaveCount(0)
  await page.getByRole('button',{name:'生成听写'}).click()
  const firstRow=sidebar.getByRole('button',{name:/^第 1 句/})
  await expect(firstRow).toHaveAttribute('aria-current','true')
  await expect(editor).toContainText('We carefully')
  await expect(editor.getByRole('textbox')).toHaveCount(2)
  expect((await editor.boundingBox())!.y).toBeGreaterThan((await player.boundingBox())!.y)
  expect((await sidebar.boundingBox())!.x).toBeGreaterThan((await editor.boundingBox())!.x)
  await expect(sidebar).not.toContainText('challenge')
  await expect(page.locator('.video-captions')).toHaveCount(0)
  await editor.getByRole('button',{name:'播放本句',exact:true}).click()
  await expect(editor.getByRole('button',{name:'暂停本句',exact:true})).toBeVisible()
  await expect.poll(()=>player.evaluate((el:HTMLVideoElement)=>({afterFirst:el.currentTime>=1.95,paused:el.paused})))
    .toEqual({afterFirst:true,paused:true})
  expect(await player.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeLessThan(2.45)
  let seekCount=0
  await page.exposeFunction('recordListeningSeek',()=>{ seekCount++ })
  await player.evaluate((el:HTMLVideoElement)=>el.addEventListener('seeked',()=> {
    void (window as unknown as { recordListeningSeek: () => Promise<void> }).recordListeningSeek()
  }))
  const loop=page.getByRole('button',{name:'循环当前字幕',exact:true})
  await loop.click()
  await expect(loop).toHaveAttribute('aria-pressed','true')
  await expect.poll(()=>seekCount).toBeGreaterThanOrEqual(2)
  await editor.getByRole('button',{name:'暂停本句',exact:true}).click()
  await expect.poll(()=>player.evaluate((el:HTMLVideoElement)=>el.paused)).toBe(true)
  await loop.click()
  const first=editor.getByRole('textbox',{name:'填空 1',exact:true})
  const second=editor.getByRole('textbox',{name:'填空 2',exact:true})
  await first.pressSequentially('obs')
  await expect(firstRow).toContainText('obs')
  await first.press('Space')
  await expect(second).toBeFocused()
  await second.pressSequentially('challeng')
  await second.press('ArrowLeft')
  await expect(first).toBeFocused()
  await first.fill('OBSERVE')
  await first.press('ArrowRight')
  await expect(second).toBeFocused()
  await editor.getByRole('button',{name:'确定',exact:true}).click()
  await expect(editor.getByRole('status')).toHaveText('1 / 2 正确')
  await expect(editor.locator('.dictation-result.correct')).toContainText('observe')
  await expect(editor.locator('.dictation-result.incorrect')).toContainText('challenge')
  await expect(firstRow.locator('[data-correct="false"]')).toHaveText('challeng')
  await editor.getByRole('button',{name:'重新听写',exact:true}).click()
  await expect(first).toBeFocused()
  await expect(firstRow).not.toContainText('challeng')
  await first.fill('observe')
  await second.fill('challenge!')
  await editor.getByRole('button',{name:'确定',exact:true}).click()
  await expect(editor.getByRole('status')).toHaveText('全部正确')
  await expect(firstRow).toHaveAccessibleName(/全部正确/)
  await editor.getByRole('button',{name:'下一练习句',exact:true}).click()
  await expect(sidebar.getByRole('button',{name:/^第 2 句/})).toHaveAttribute('aria-current','true')
  await expect(editor.getByRole('textbox')).toHaveCount(1)
  await editor.getByRole('button',{name:'上一练习句',exact:true}).click()
  await expect(editor.getByRole('status')).toHaveText('全部正确')
  await page.setViewportSize({width:390,height:844})
  await expect(editor.getByRole('button',{name:'重新听写',exact:true})).toBeVisible()
  expect(await editor.evaluate(element=>element.getBoundingClientRect().right<=window.innerWidth)).toBe(true)
  await page.getByRole('tab',{name:/^字幕/}).click()
  await expect.poll(()=>player.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeLessThan(0.1)
})

async function expectWaveform(page: Page) {
  await expect.poll(()=>page.locator('.waveform-peaks').evaluate((canvas:HTMLCanvasElement)=>{
    const ctx=canvas.getContext('2d')!
    const pixels=ctx.getImageData(0,0,canvas.width,Math.floor(canvas.height/2)-3).data
    return pixels.some((byte,index)=>index%4===3 && byte>0)
  })).toBe(true)
}

async function configureAudioAgent(page: Page, missingEndpoint=false) {
  await register(page)
  const csrf = (await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers = { [csrf.headerName]: csrf.token }
  async function post(path:string, data:unknown) {
    const response = await page.request.post('/api/v1'+path, {headers,data})
    expect(response.ok(),await response.text()).toBe(true)
    return (await response.json()).data
  }
  const provider = await post('/ai/providers',{
    name:'本机校对', providerType:'OLLAMA', apiProtocol:'OPENAI_COMPATIBLE',
    baseUrl:process.env.AGENT_VISION_FIXTURE_URL, timeoutMs:30000,
  })
  const model = await post('/ai/providers/'+provider.id+'/models',{
    modelIdentifier:'fixture-audio-text', displayName:'文本基座', capabilities:missingEndpoint ? ['TEXT','ASR'] : ['TEXT'], enabled:true,
  })
  const saved = await page.request.patch('/api/v1/users/me/preferences',{headers,data:{preferences:{
    audioRecognitionModelId:model.id, recognitionSourceLanguage:'en', translationTargetLanguage:'zh-CN',
  }}})
  expect(saved.ok(),await saved.text()).toBe(true)
  return post
}

async function submitAudioAgent(page: Page) {
  await page.getByRole('checkbox',{name:'翻译字幕'}).check()
  const accepted = page.waitForResponse(r=>r.url().endsWith('/recognitions') && r.request().method()==='POST')
  await page.getByRole('button',{name:'开始识别',exact:true}).click()
  const response = await accepted
  expect(response.status(),await response.text()).toBe(202)
  const {taskId,trackId} = (await response.json()).data
  await expect.poll(async()=>{
    const task = (await (await page.request.get('/api/v1/tasks/'+taskId)).json()).data
    return ['FAILED','CANCELLED'].includes(task.status) ? task : task.status
  },{timeout:45000}).toBe('SUCCEEDED')
  const track = (await (await page.request.get('/api/v1/subtitle-tracks/'+trackId+'/segments')).json()).data
  expect(track.items.length).toBeGreaterThan(0)
  expect(track.items[0].nativeText).toBe('音频转写测试')
  expect(track.items[0].evidenceRefs.map((item:{kind:string})=>item.kind)).toEqual(['ASR'])
  return {taskId, request:response.request(), items:track.items}
}

for (const mkv of [false,true]) test((mkv ? 'MKV' : 'audio')+' agent sends only a linked excerpt and preserves absolute times from chat', async ({page},info)=>{
  test.skip(!process.env.AGENT_VISION_FIXTURE_URL || !process.env.TIMED_ASR_FIXTURE_URL,'Requires isolated text and speech fixtures.')
  const key='ff56cc19-5043-4f9b-9097-a3ab9354b29f'
  const clip='10f49183-37bc-46c2-8051-bf896209f1cb'
  await page.context().addInitScript(({key,clip})=>{
    Object.defineProperty(window,'webkit',{value:{messageHandlers:{
      linguaLocalMedia:{postMessage: async (request:{action:string;key:string})=>
        request.action==='playback' && request.key===key ? new URL('/'+key,location.origin).href : null},
      linguaLocalAudio:{postMessage: async (request:{action:string})=>{
        sessionStorage.setItem(request.action,JSON.stringify(request))
        return request.action==='extractAudio' ? new URL('/'+clip,location.origin).href : null
      }},
    }}})
  },{key,clip})
  const post = await configureAudioAgent(page)
  const provider = await post('/ai/providers',{
    name:'语音测试', providerType:'CUSTOM', apiProtocol:'OPENAI_COMPATIBLE',
    apiKey:'audio-fixture-only', baseUrl:process.env.TIMED_ASR_FIXTURE_URL,
  })
  await post('/ai/providers/'+provider.id+'/models',{
    modelIdentifier:'timed-audio-model',displayName:'转写',capabilities:['ASR'],enabled:true,
  })
  const file = info.outputPath('full.wav')
  const excerpt = info.outputPath('excerpt.m4a')
  execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','anoisesrc=r=16000:d=7:a=0.2',file,
    '-ss','2','-t','2','-c:a','aac','-b:a','32000',excerpt])
  const wav = readFileSync(file)
  const audio = readFileSync(excerpt)
  const playback = info.outputPath('compatible.webm')
  if (mkv) execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','color=size=160x90:d=7', '-i',file,'-c:v','libvpx','-c:a','libopus',playback])
  await page.context().route('**/'+key,route=>route.fulfill(mkv ? {contentType:'video/webm',body:readFileSync(playback)} : {contentType:'audio/wav',body:wav}))
  await page.context().route('**/'+clip,route=>route.fulfill({contentType:'audio/mp4',body:audio}))
  const resource=await post('/library/local-files',{key,filename:mkv ? '英语访谈.mkv' : '英语访谈.wav',sizeBytes:wav.length,durationMs:mkv ? null : 7000})
  await page.reload() // Reload preferences saved through the API before opening the chat.
  await page.getByRole('navigation',{name:'主导航'}).getByRole('link',{name:'智能体',exact:true}).click()
  await page.getByRole('textbox',{name:'聊天消息'}).fill(mkv ? '识别字幕 英语访谈' : '转写音频：英语访谈')
  await page.getByRole('button',{name:'发送消息',exact:true}).click()
  const link=page.getByRole('link',{name:/打开音频识别设置/})
  await expect(link).toHaveAttribute('href',new RegExp('/study/'+resource.id+'[?].*recognize=audio'))
  page=await openLinkedTab(page,link)
  if (!mkv) await expectWaveform(page)
  await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
  await page.getByRole('button',{name:'模型、语言与识别范围'}).click()
  await choose(page,'语音转写','语音测试 · 转写')
  await choose(page,'识别范围','指定时间范围')
  await page.getByLabel('开始时间',{exact:true}).fill('00:02')
  await page.getByLabel('结束时间',{exact:true}).fill('00:04')
  expect(await page.evaluate(()=>sessionStorage.getItem('extractAudio'))).toBeNull()
  const {taskId,request,items}=await submitAudioAgent(page)
  expect(request.headers()['content-type']).toContain('multipart/form-data')
  expect(request.postDataBuffer()!.includes(audio)).toBe(true)
  expect(request.postDataBuffer()!.includes(wav)).toBe(false)
  expect(await page.evaluate(()=>JSON.parse(sessionStorage.getItem('extractAudio')!))).toMatchObject({key,startMs:2000,endMs:4000})
  expect(await page.evaluate(()=>sessionStorage.getItem('releaseAudio'))).toContain(clip)
  expect(items).toHaveLength(1)
  expect(items[0]).toMatchObject({learningText:'Timed model fixture caption.',startMs:2250,endMs:3500})

  if (mkv) return
  // Reopen a historical desktop failure after its temporary clip has expired.
  await page.route('**/api/v1/tasks/'+taskId,async route=>{
    const response=await route.fetch()
    const json=await response.json()
    Object.assign(json.data,{status:'FAILED',stage:'AGENT_EVIDENCE',errorMessage:'供应商返回 HTTP 404',
      segmentCount:0,processedDurationMs:0,name:'智能体识别 · 2025年6月大学英语四级模拟题 听力音频 (1).mp3'})
    await route.fulfill({response,json})
  })
  await page.route('**/api/v1/tasks/'+taskId+'/events?view=trace',route=>route.fulfill({status:204}))
  await page.goto('/tasks?task='+taskId)
  const dialog=page.getByRole('dialog',{name:'任务详情'})
  await expect(dialog.getByText(/HTTP 404/)).toHaveCount(1)
  await expect(dialog).toContainText('选择本地 Whisper')
  await expect(dialog.getByText('失败',{exact:true})).toBeVisible()
  expect((await dialog.boundingBox())!.height).toBeLessThan(510)
  await dialog.screenshot({path:info.outputPath('retry.png')})
  page=await openLinkedTab(page,dialog.getByRole('link',{name:'重新设置识别'}))
  await expect(dialog).toBeVisible()
  await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
  await page.getByRole('button',{name:'模型、语言与识别范围'}).click()
  await expect(selectedValue(page,'语音转写')).toHaveAttribute('data-value','whisper')
  await expect(page.getByRole('button',{name:'开始识别',exact:true})).toBeEnabled()
})

for (const missingEndpoint of [false,true]) {
  test(missingEndpoint ? 'audio agent switches once to Whisper on transcription 404 and retains text proofreading'
    : 'audio agent transcribes uploaded speech using Whisper and a text-only model', async ({page},info)=>{
    test.skip(!process.env.AGENT_VISION_FIXTURE_URL || !process.env.REAL_AUDIO_SPEECH,'Requires local Whisper, a speech sample and the text fixture.')
    await configureAudioAgent(page,missingEndpoint)
    const file=info.outputPath('speech.mp3')
    execFileSync('ffmpeg',['-v','error','-y','-i',process.env.REAL_AUDIO_SPEECH!,
      '-af','apad=whole_dur=60,aloop=loop=1:size=2147483647','-t','70','-c:a','libmp3lame',file])
    await page.goto('/library')
    await uploadMedia(page,readFileSync(file),'口语练习.mp3','audio/mpeg')
    await expectWaveform(page)
    await page.locator('.audio-waveform').screenshot({path:info.outputPath('audio-waveform.png')})
    await page.getByRole('button',{name:'字幕识别',exact:true}).click()
    await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
    await page.getByRole('button',{name:'模型、语言与识别范围'}).click()
  await expect(selectedValue(page,'语音转写')).toHaveAttribute('data-value','whisper')
    if (missingEndpoint) await choose(page,'语音转写','本机校对 · 文本基座')
    const {taskId,request,items}=await submitAudioAgent(page)
    expect(request.postDataJSON()).toMatchObject({mode:'ASR',options:{engine:'AGENT'}})
    expect(items[0].learningText.length).toBeGreaterThan(3)
    expect(items.at(-1).endMs).toBeGreaterThan(60_000)
    if (missingEndpoint) {
      await page.goto('/tasks?task='+taskId)
      const dialog=page.getByRole('dialog',{name:'任务详情'})
      await expect(dialog).toContainText('100%')
      await expect(dialog.getByRole('link',{name:'打开音频'})).toBeVisible()
      expect((await dialog.boundingBox())!.height).toBeLessThan(520)
      await dialog.screenshot({path:info.outputPath('fallback.png')})
      await expect(dialog.locator('.recognition-details')).toHaveCount(0)
    }
  })
}

test('audio resources have a real waveform and a stacked subtitle workspace', async ({page}, info) => {
  await register(page)
  const filename='音频练习.mp3'
  const fixture=info.outputPath(filename)
  execFileSync('ffmpeg', [
    '-v','error','-y','-f','lavfi','-i','sine=frequency=330:duration=4',
    '-f','lavfi','-i','sine=frequency=440:duration=4','-f','lavfi','-i','anullsrc=r=44100:cl=mono:d=4',
    '-filter_complex','[0:a]volume=0.2[quiet];[1:a]volume=2[loud];[quiet][loud][2:a]concat=n=3:v=0:a=1[a]',
    '-map','[a]','-c:a','libmp3lame',fixture,
  ])
  await uploadMedia(page,readFileSync(fixture),filename,'audio/mpeg')
  const id=page.url().split('/').at(-1)
  const playback=(await (await page.request.get('/api/v1/videos/'+id+'/playback')).json()).data
  expect(playback.mediaKind).toBe('AUDIO')
  expect(playback.durationMs).toBeGreaterThan(11500)
  const peaks=playback.waveform as number[]
  expect(peaks.length).toBeGreaterThan(20)
  expect(peaks.every(value=>value>=0 && value<=1)).toBe(true)
  expect(Math.max(...peaks.slice(Math.round(peaks.length*.40),Math.round(peaks.length*.60))))
    .toBeGreaterThan(3*Math.max(...peaks.slice(0,Math.round(peaks.length*.20))))
  expect(Math.max(...peaks.slice(Math.round(peaks.length*.85)))).toBeLessThan(.04)

  const audio=page.locator('audio[aria-label="学习音频"]')
  await expect.poll(()=>audio.evaluate(el=>(el as HTMLMediaElement).readyState)).toBeGreaterThanOrEqual(1)
  await expect(page.locator('video')).toHaveCount(0)
  await expect(page.getByRole('button',{name:'更改布局',exact:true})).toHaveCount(0)
  const waveform=page.getByRole('region',{name:'音频波形',exact:true})
  const tabs=page.getByRole('tablist',{name:'音频工作台页面'})
  await expect(waveform).toBeVisible()
  await expect(page.getByRole('heading',{name:/^音频(波形)?$/})).toHaveCount(0)
  await expect(waveform.locator('.waveform-viewport')).toHaveCSS('border-radius','0px')
  await expectWaveform(page)
  const [waveBounds, tabsBounds]=await Promise.all([waveform.boundingBox(),tabs.boundingBox()])
  expect(waveBounds!.y+waveBounds!.height).toBeLessThan(tabsBounds!.y)
  const slider=waveform.getByRole('slider',{name:'音频播放位置'})
  await slider.press('ArrowRight')
  await expect.poll(()=>audio.evaluate(el=>(el as HTMLMediaElement).currentTime)).toBeCloseTo(1,1)
  const bounds=(await slider.boundingBox())!
  await page.mouse.move(bounds.x+bounds.width*.18,bounds.y+bounds.height*.6)
  await page.mouse.down()
  await page.mouse.move(bounds.x+bounds.width*.43,bounds.y+bounds.height*.6,{steps:5})
  await page.mouse.up()
  await expect.poll(()=>audio.evaluate(el=>(el as HTMLMediaElement).currentTime)).toBeGreaterThan(4)
  await page.getByRole('button',{name:'播放',exact:true}).click()
  await expect.poll(()=>audio.evaluate(el=>(el as HTMLMediaElement).currentTime)).toBeGreaterThan(5.5)
  await page.getByRole('button',{name:'暂停',exact:true}).click()

  await tabs.getByRole('tab',{name:'音频详情',exact:true}).click()
  const details=page.getByRole('region',{name:'音频详情',exact:true})
  await expect(details.getByText('原文件',{exact:true})).toBeVisible()
  await expect(details.getByText(/44[,.]?100 Hz/)).toBeVisible()
  await expect(details.getByRole('link',{name:'下载原文件'})).toBeVisible()

  await tabs.getByRole('tab',{name:'字幕',exact:true}).click()
  await page.getByRole('button',{name:'创建空字幕轨道',exact:true}).click()
  const create=page.getByRole('dialog',{name:'创建空字幕轨道',exact:true})
  await expect(create.getByRole('combobox',{name:'外语',exact:true})).toBeVisible()
  await choose(page,'外语','English')
  await choose(page,'主语言','日本語')
  await expect(create.getByRole('combobox',{name:'主语言',exact:true})).toHaveAttribute('data-value','ja')
  await create.getByRole('button',{name:'创建轨道',exact:true}).click()
  await expect(create).toHaveCount(0)
  const tracks=(await (await page.request.get('/api/v1/videos/'+id+'/subtitle-tracks')).json()).data
  expect(tracks[0]).toMatchObject({learningLanguage:'en',nativeLanguage:'ja'})

  await page.getByRole('button',{name:'导入字幕',exact:true}).click()
  const importer=page.getByRole('dialog',{name:'导入字幕',exact:true})
  await importer.getByLabel('选择字幕文件',{exact:true}).setInputFiles({
    name:'audio-lesson.srt',mimeType:'application/x-subrip',
    buffer:Buffer.from('1\n00:00:01,000 --> 00:00:02,500\nListen carefully.\n注意して聞こう。\n'),
  })
  await importer.getByRole('button',{name:'确认导入',exact:true}).click()
  await expect(page.locator('.caption-row')).toContainText('Listen carefully.')
  await page.getByRole('button',{name:'跟读 00:01 的台词'}).click()
  const demo=page.getByRole('dialog',{name:'台词跟读'})
  await demo.getByRole('button',{name:'听原声'}).click()
  await expect.poll(()=>demo.locator('video').evaluate(el=>!el.paused && el.currentTime>=1)).toBeTruthy()
  await expect(demo.locator('video')).toBeHidden()
  await page.keyboard.press('Escape')
  await tabs.getByRole('tab',{name:'文字稿',exact:true}).click()
  await expect(tabs).toBeVisible()
  const transcript=page.getByRole('tabpanel',{name:'文字稿',exact:true})
  await expect(transcript.getByText('Listen carefully.',{exact:true})).toBeVisible()
  await page.setViewportSize({width:390,height:844})
  await expect(waveform).toBeVisible()
  expect(await page.locator('main').evaluate(element=>element.scrollWidth<=element.clientWidth)).toBe(true)
})

test('background recognition streams, survives leaving the page and keeps three unique subtitles', async ({ page }, testInfo) => {
  await register(page)
  const capabilities = await page.request.get('/api/v1/ai/recognition-capabilities')
  expect(capabilities.ok()).toBe(true)
  const { data: engines } = await capabilities.json()
  test.skip(!engines.testEngineEnabled, 'Requires AI_TEST_ENGINE=true for the local API.')
  await uploadMedia(page, makeVideo(testInfo))
  const studyUrl = page.url()
  await page.getByRole('button', { name: '字幕识别' }).click()
  await choose(page, '识别方式', '测试引擎')
  await expect(page.getByText('测试引擎会生成固定样例字幕。')).toBeVisible()
  const accepted = page.waitForResponse(response => response.url().endsWith('/recognitions') && response.status() === 202)
  await page.getByRole('button', { name: '启动测试识别' }).click()
  const submission = (await (await accepted).json()).data
  await expect(page.getByText('识别任务已提交')).toBeVisible()
  const progress = page.getByRole('dialog',{name:'字幕识别进度'})
  await expect(progress.locator('.dialog-recognition-status')).toHaveText(/正在识别中，已完成 \d+%/)
  await progress.getByRole('button',{name:'关闭窗口'}).click()
  const status = page.getByRole('region', { name:'字幕面板' }).locator('.recognition-progress')
  await expect(status).toHaveText(/正在识别中，已完成 \d+%/)
  await expect(status.getByRole('progressbar')).toHaveCount(0)
  await expect(status).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
  await expect(status).toHaveCSS('border-top-width', '0px')
  await expect(status.locator('span')).toHaveCSS('background-clip', 'text')
  await expect(status.locator('span')).toHaveCSS('animation-name', 'recognition-sweep')
  await page.getByRole('link', { name: '任务中心', exact:true }).click()
  await expect(page.getByRole('heading', { name: '任务中心' })).toBeVisible()
  await page.reload()
  const task = page.getByRole('row').filter({ hasText: '测试识别' })
  await expect(task.getByText('已完成', { exact: true })).toBeVisible({ timeout: 35000 })
  await task.getByRole('button',{name:'任务详情',exact:true}).click()
  const detail=page.getByRole('dialog',{name:'任务详情',exact:true})
  await expect(detail).toContainText('100%')
  await expect(detail.locator('.recognition-details')).toHaveCount(0)
  await detail.getByRole('button',{name:'关闭',exact:true}).click()
  const persisted = await page.request.get('/api/v1/tasks/' + submission.taskId)
  expect((await persisted.json()).data.segmentCount).toBe(3)
  await page.goto(studyUrl)
  await expect(page.locator('.caption-row')).toHaveCount(3)
  await expect(page.locator('.caption-row').filter({ hasText: /significant/ })).toHaveCount(1)
})

test('theme and provider settings survive refresh and the saved secret stays masked', async ({ page }) => {
  await register(page)
  await page.getByRole('link', { name: '设置', exact: true }).click()
  await page.getByRole('complementary').getByRole('link', { name: '外观', exact: true }).click()
  await page.getByRole('button', { name: '深色', exact: true }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.reload()
  await expect(page.getByRole('button', { name: '深色', exact: true })).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('complementary').getByRole('link', { name: 'AI 供应商', exact: true }).click()
  await page.getByRole('button', { name: '添加供应商', exact: true }).first().click()
  await page.getByLabel('供应商名称').fill('本地测试提供方')
  await page.getByLabel('API Key', { exact: true }).fill('e2e-synthetic-secret')
  await page.getByLabel('Base URL').fill('https://api.example.test/v1')
  await page.getByRole('button', { name: '保存配置' }).click()
  await expect(page.getByRole('button', { name: '本地测试提供方' })).toBeVisible()
  await page.getByRole('button', { name: '手动添加' }).click()
  await page.getByLabel('模型 ID').fill('model-test')
  await page.getByRole('button', { name: '保存模型' }).click()
  await page.getByRole('button', { name: '用途绑定' }).click()
  await choose(page, '字幕翻译', '本地测试提供方 · model-test')
  await page.getByRole('button', { name: '保存绑定' }).click()
  await expect(page.getByText('用途绑定已保存')).toBeVisible()
  await page.reload()
  await page.getByRole('button', { name: '本地测试提供方', exact: true }).click()
  await expect(page.getByLabel('API Key', { exact: true })).toHaveValue('')
  await expect(page.getByLabel('API Key', { exact: true })).not.toHaveAttribute('placeholder', 'e2e-synthetic-secret')
  const result = await page.request.get('/api/v1/ai/providers')
  expect(await result.text()).not.toContain('e2e-synthetic-secret')
})

test('recognition stops only after confirming in the same dialog', async ({ page }, info) => {
  await register(page)
  const caps = (await (await page.request.get('/api/v1/ai/recognition-capabilities')).json()).data
  test.skip(!caps.testEngineEnabled,'Requires the local recognition fixture.')
  await uploadMedia(page,makeVideo(info))
  await page.getByRole('button',{name:'字幕识别',exact:true}).click()
  await choose(page,'识别方式','测试引擎')
  await choose(page,'识别来源','语音与画面融合')
  const accepted = page.waitForResponse(response=>response.url().endsWith('/recognitions') && response.status()===202)
  await page.getByRole('button',{name:'启动测试识别'}).click()
  const { taskId } = (await (await accepted).json()).data
  const progress = page.getByRole('dialog',{name:'字幕识别进度'})
  await progress.getByRole('button',{name:'停止识别'}).click()
  const confirmation = page.getByRole('dialog',{name:'停止字幕识别？'})
  await expect(page.getByRole('dialog')).toHaveCount(1)
  await expect(confirmation.getByRole('button',{name:'继续识别'})).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(progress.getByRole('button',{name:'停止识别'})).toBeFocused()
  await progress.getByRole('button',{name:'停止识别'}).click()
  const sent = page.waitForResponse(response=>response.url().endsWith('/tasks/' + taskId + '/cancel') && response.ok())
  await confirmation.getByRole('button',{name:'确认停止'}).click()
  await sent
  await expect.poll(async ()=>(await (await page.request.get('/api/v1/tasks/' + taskId)).json()).data.status).toBe('CANCELLED')
  await expect(page.getByRole('dialog')).toHaveCount(0)
})

test('Whisper transcribes the audio track of an actual video', async ({ page }) => {
  const fixture = process.env.REAL_ASR_E2E_VIDEO
  const expected = process.env.REAL_ASR_E2E_EXPECT
  test.skip(!fixture || !expected, 'Supply a short speech MP4 and its expected spoken phrase.')
  await register(page)
  await uploadMedia(page, readFileSync(fixture!))
  await page.getByRole('button', { name: '字幕识别' }).click()
  await choose(page,'识别方式','本地语音识别（Whisper）')
  await expect(selectedValue(page, '源语言')).toHaveAttribute('data-value','en')
  await expect(page.getByRole('checkbox',{name:'翻译字幕'})).not.toBeChecked()
  await expect(selectedValue(page, '目标语言')).toHaveCount(0)
  const accepted = page.waitForResponse(response => response.url().endsWith('/recognitions') && response.status() === 202)
  await page.getByRole('button', { name: '开始识别', exact: true }).click()
  const task = (await (await accepted).json()).data
  await expect.poll(async () => {
    const snapshot = await page.request.get('/api/v1/tasks/' + task.taskId)
    return (await snapshot.json()).data.status
  }, { timeout: 65000 }).toBe('SUCCEEDED')
  const track = await page.request.get('/api/v1/subtitle-tracks/' + task.trackId + '/segments')
  const items = (await track.json()).data.items as { learningText: string; nativeText: string; startMs: number; endMs: number }[]
  expect(items.map(item => item.learningText).join(' ').toLowerCase()).toContain(expected!.toLowerCase())
  expect(items.every(item => item.startMs >= 0 && item.endMs > item.startMs && !item.nativeText)).toBe(true)
  await expect(page.locator('.caption-row').first()).toBeVisible()
})

test('favorites subtitle lines and words, switches views and keeps undo available until a refresh', async ({ page }, testInfo) => {
  await register(page)
  await uploadMedia(page, makeVideo(testInfo))
  const videoId = page.url().split('/').at(-1)!
  await page.getByRole('button', { name: '导入字幕' }).first().click()
  await page.getByLabel('选择字幕文件', { exact: true }).setInputFiles({ name: 'favorites.srt', mimeType: 'application/x-subrip',
    buffer: Buffer.from('1\n00:00:00,800 --> 00:00:02,800\nListening improves pronunciation.\n聆听可以改善发音。\n\n2\n00:00:03,000 --> 00:00:04,700\nListening requires practice.\n聆听需要练习。\n') })
  await expect(page.getByRole('region', { name:'导入效果' })).toContainText('2 条')
  await page.getByRole('button', { name: '确认导入' }).click()
  await page.getByRole('tab', { name:/^字幕/ }).click()
  const first = page.locator('.caption-row').filter({ hasText: 'Listening improves pronunciation.' })
  const second = page.locator('.caption-row').filter({ hasText: 'Listening requires practice.' })
  await first.getByRole('button', { name: '收藏台词', exact: true }).click()
  await expect(first.getByRole('button', { name: '取消收藏台词', exact: true })).toBeVisible()
  await second.getByRole('button', { name: '收藏台词', exact: true }).click()
  await expect(second.getByRole('button', { name: '取消收藏台词', exact: true })).toBeVisible()

  await page.goto('/favorites')
  const firstFavorite = page.getByRole('listitem').filter({ hasText:'Listening improves pronunciation.' })
  const secondFavorite = page.getByRole('listitem').filter({ hasText:'Listening requires practice.' })
  const firstLine = firstFavorite.locator('.favorite-group-line').filter({hasText:'Listening improves pronunciation.'})
  const view = (name: string) => page.getByRole('button',{name,exact:true})
  const desktopViewport = page.viewportSize()!
  async function expectNoHorizontalScroll(panel: string) {
    const fits = (element: HTMLElement) => element.scrollWidth <= element.clientWidth
    await expect.poll(() => page.getByRole('tabpanel',{name:panel,exact:true}).evaluate(fits)).toBe(true)
    await expect.poll(() => page.locator('main').evaluate(fits)).toBe(true)
  }
  await expect(firstFavorite).toContainText('聆听可以改善发音。')
  await expect(firstFavorite).toContainText('Listening requires practice.')
  await expect(page.getByRole('list',{name:'收藏的台词'}).getByRole('listitem')).toHaveCount(1)
  await expect.poll(() => firstFavorite.locator('img').evaluate(el => (el as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
  await expect(secondFavorite).toContainText('聆听需要练习。')
  await page.getByRole('button',{name:'精简视图',exact:true}).click()
  await expect(firstFavorite).not.toContainText('聆听可以改善发音。')
  await firstFavorite.getByRole('button',{name:'Listening improves pronunciation.',exact:true}).click()
  const lineDetails = page.getByRole('dialog',{name:'台词详情',exact:true})
  await expect(lineDetails).toContainText('聆听可以改善发音。')
  await expect(lineDetails.locator('video')).toBeVisible()
  await expect.poll(()=>lineDetails.locator('video').evaluate(el=>el.currentTime)).toBeCloseTo(.8,1)
  await lineDetails.getByRole('button',{name:'听原声'}).click()
  await expect.poll(()=>lineDetails.locator('video').evaluate(el=>el.currentTime)).toBeGreaterThan(.9)
  await page.screenshot({path:testInfo.outputPath('detail.png'),animations:'disabled'})
  await lineDetails.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(page.locator('video')).toHaveCount(0)

  await page.setViewportSize({width:390,height:844})
  await view('卡片视图').click()
  await expect(view('卡片视图')).toHaveAttribute('aria-pressed','true')
  const firstTranslation = firstLine.getByText('聆听可以改善发音。',{exact:true})
  await expect(firstTranslation).toBeVisible()
  await expectNoHorizontalScroll('台词')

  await view('复习视图').click()
  const showTranslation = firstLine.getByRole('button',{name:'显示译文',exact:true})
  await expect(showTranslation).toHaveAttribute('aria-expanded','false')
  await expect(firstTranslation).toBeHidden()
  await showTranslation.click()
  const hideTranslation = firstLine.getByRole('button',{name:'隐藏译文',exact:true})
  await expect(hideTranslation).toHaveAttribute('aria-expanded','true')
  await expect(firstTranslation).toBeVisible()
  await expect(secondFavorite.getByText('聆听需要练习。',{exact:true})).toBeHidden()
  await expectNoHorizontalScroll('台词')
  await hideTranslation.click()
  await expect(firstTranslation).toBeHidden()
  await page.setViewportSize(desktopViewport)
  await view('列表视图').click()
  const clip = firstFavorite.locator('video')
  await firstFavorite.getByRole('button', { name:'听原声', exact:true }).click()
  await expect.poll(async () => await clip.count()
    ? await clip.evaluate(el => !el.paused && el.currentTime >= .8 && el.currentTime < 2.8) : false).toBe(true)
  await expect(clip).toHaveCount(0)

  await page.getByRole('textbox', { name:'搜索收藏' }).fill('改善发音')
  await expect(secondFavorite).toHaveCount(0)
  await expect(firstFavorite).toBeVisible()
  const csrf = (await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers = { [csrf.headerName]: csrf.token }
  const removed = await page.request.delete('/api/v1/videos/' + videoId, { headers })
  expect(removed.ok()).toBe(true)
  await page.reload()
  await expect(firstFavorite).toContainText('视频不可用')
  await expect(firstFavorite).toContainText('聆听可以改善发音。')
  await expect(firstFavorite.getByRole('button', { name:'听原声' })).toHaveCount(0)
  const removeLine = async () => {
    await firstLine.getByRole('button', { name:'取消收藏台词', exact:true }).click()
    await page.getByRole('dialog', { name:'取消收藏台词' }).getByRole('button', { name:'取消收藏', exact:true }).click()
  }
  await removeLine()
  const restoreLine = firstLine.getByRole('button',{name:'重新收藏台词',exact:true})
  await expect(restoreLine).toHaveAttribute('aria-pressed','false')
  await expect(firstFavorite).toBeVisible()
  await restoreLine.click()
  await expect(firstLine.getByRole('button',{name:'取消收藏台词',exact:true})).toBeEnabled()
  await removeLine()
  await expect(restoreLine).toBeVisible()
  await page.getByRole('textbox', { name:'搜索收藏' }).fill('聆听')
  await expect(secondFavorite).toBeVisible()
  await expect(firstFavorite).toHaveCount(0)
  await page.getByRole('textbox', { name:'搜索收藏' }).fill('')
  const savedWord = await page.request.post('/api/v1/wordbook', {
    headers, data:{ lemma:'favorite fixture word', language:'en', customDefinition:'用于验证收藏夹单词标签。' },
  })
  expect(savedWord.ok()).toBe(true)
  await view('卡片视图').click()
  await page.getByRole('tab',{name:'单词',exact:true}).click()
  await expect(page).toHaveURL(/\/favorites\?tab=words$/)
  const wordList = page.getByRole('list',{name:'收藏的单词'})
  const definition = wordList.getByText('用于验证收藏夹单词标签。',{exact:true})
  await expect(view('列表视图')).toHaveAttribute('aria-pressed','true')

  await page.setViewportSize({width:390,height:844})
  await view('卡片视图').click()
  await expect(definition).toBeVisible()
  await expectNoHorizontalScroll('单词')
  await view('复习视图').click()
  await expect(definition).toBeHidden()
  await wordList.getByRole('button',{name:'显示释义',exact:true}).click()
  const hideDefinition = wordList.getByRole('button',{name:'隐藏释义',exact:true})
  await expect(hideDefinition).toHaveAttribute('aria-expanded','true')
  await expect(definition).toBeVisible()
  await expectNoHorizontalScroll('单词')
  await hideDefinition.click()
  await expect(definition).toBeHidden()
  await page.setViewportSize(desktopViewport)

  await page.reload()
  await expect(view('复习视图')).toHaveAttribute('aria-pressed','true')
  await page.getByRole('tab',{name:'台词',exact:true}).click()
  await expect(view('卡片视图')).toHaveAttribute('aria-pressed','true')
  await expect(secondFavorite.getByText('聆听需要练习。',{exact:true})).toBeVisible()
  await page.getByRole('tab',{name:'单词',exact:true}).click()
  await expect(view('复习视图')).toHaveAttribute('aria-pressed','true')
  await view('精简视图').click()
  await expect(wordList).not.toContainText('用于验证收藏夹单词标签。')
  await wordList.getByRole('button',{name:'favorite fixture word',exact:true}).click()
  const wordDetails = page.getByRole('dialog',{name:'收藏单词'})
  await expect(wordDetails.getByLabel('备注')).toHaveValue('用于验证收藏夹单词标签。')
  await wordDetails.getByRole('button',{name:'取消收藏单词',exact:true}).click()
  await expect(wordDetails.getByRole('button',{name:'收藏单词',exact:true})).toHaveAttribute('aria-pressed','false')
  await wordDetails.getByRole('button',{name:'关闭',exact:true}).click()
  const restoreWord = wordList.getByRole('button',{name:'收藏 favorite fixture word',exact:true})
  await expect(restoreWord).toBeVisible()
  await restoreWord.click()
  await page.getByRole('button',{name:'列表视图',exact:true}).click()
  await expect(wordList).toContainText('用于验证收藏夹单词标签。')
  await wordList.getByRole('button',{name:'取消收藏 favorite fixture word',exact:true}).click()
  await expect(restoreWord).toBeVisible()
  await page.getByRole('tab',{name:'台词',exact:true}).click()
  await page.getByRole('tab',{name:'单词',exact:true}).click()
  await expect(page.getByText('还没有收藏单词',{exact:true})).toBeVisible()

  for (let index=0;index<12;index++) {
    const added = await page.request.post('/api/v1/wordbook',{
      headers, data:{ lemma:`favorite scroll word ${index}`,language:'en',customDefinition:'用于验证列表在可用窗口内滚动。' },
    })
    expect(added.ok()).toBe(true)
  }
  await page.setViewportSize({ width:390,height:640 })
  await page.reload()
  await expect(wordList.getByRole('listitem')).toHaveCount(12)
  const scrollingPanel=page.locator('.favorite-panel').filter({has:wordList})
  expect(await scrollingPanel.evaluate(element=>{
    element.scrollTop=element.scrollHeight
    return element.scrollTop>0 && element.scrollWidth<=element.clientWidth
  })).toBe(true)
  expect(await page.locator('main').evaluate(element=>element.scrollHeight<=element.clientHeight)).toBe(true)
})

test('uploaded video uses its first frame until the user chooses a different cover', async ({ page }, info) => {
  const fixture = info.outputPath('first-frame.mp4')
  // Only frame zero is red. Any time-based seek into the clip gives a blue frame.
  execFileSync('ffmpeg', ['-v','error','-y','-f','lavfi','-i','color=c=blue:s=320x180:r=20:d=4',
    '-vf',"drawbox=color=red:t=fill:enable='eq(n,0)'",'-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',fixture])
  await register(page)
  await uploadMedia(page, readFileSync(fixture), 'first-frame.mp4')
  const video = page.locator('video')
  await expect.poll(() => video.evaluate(el => el.readyState)).toBeGreaterThanOrEqual(2)
  const coverColor = async () => {
    const playback = await page.request.get('/api/v1/videos/' + page.url().split('/').at(-1) + '/playback')
    const { data } = await playback.json()
    expect(data.coverUrl).toBeTruthy()
    const image = await page.request.get(data.coverUrl)
    expect(image.ok()).toBe(true)
    const [red,,blue] = execFileSync('ffmpeg', ['-v','error','-i','pipe:0','-vf','scale=1:1','-pix_fmt','rgb24','-f','rawvideo','pipe:1'], { input: await image.body() })
    return red > 200 && blue < 50 ? 'red' : blue > 200 && red < 50 ? 'blue' : 'other'
  }
  expect(await coverColor()).toBe('red')
  await video.evaluate(el => new Promise<void>(resolve => {
    el.addEventListener('seeked', () => resolve(), { once: true })
    el.currentTime = 1
  }))
  await page.getByRole('button', { name:'将当前画面设为封面' }).click()
  await expect(page.getByText('已将当前画面设为封面')).toBeVisible()
  await page.reload()
  expect(await coverColor()).toBe('blue')
})

test('desktop first frame stays local and yields to a saved cover', async ({ page }) => {
  const jpeg = (color: string) => execFileSync('ffmpeg', ['-v','error','-f','lavfi','-i','color=c='+color+':s=160x90',
    '-frames:v','1','-c:v','mjpeg','-f','image2pipe','pipe:1'])
  await page.addInitScript(firstFrame => {
    const key = 'a66dabf4-ca0b-40fe-91eb-d972496b64bc'
    Object.defineProperty(window, 'webkit', { value: { messageHandlers: {
      linguaLocalMedia: { postMessage: async () => [{key, filename:'Local.mp4', sizeBytes:12000, durationMs:4000}] },
      linguaLocalCover: { postMessage: async (request: { action:string; key:string; sizeBytes:number }) => {
        if (request.action !== 'firstFrame' || request.key !== key || request.sizeBytes !== 12000) return null
        return firstFrame
      } },
    } } })
  }, jpeg('red').toString('base64'))
  await register(page)
  const writes: string[] = []
  page.on('request', req => {
    if (req.method() !== 'GET' && /\/cover$|\/uploads\b/.test(req.url())) writes.push(req.url())
  })
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button', { name:'添加资源', exact:true }).click()
  const row = page.getByRole('row').filter({ hasText:'Local.mp4' })
  const preview = row.locator('.list-thumbnail img')
  await expect(preview).toHaveAttribute('src', /^data:image\/jpeg;base64,/)
  await row.click({button:'right'})
  await page.getByRole('button', { name:'编辑视频详情' }).click()
  await expect(page.getByAltText('视频封面预览')).toHaveAttribute('src', /^data:image\/jpeg;base64,/)
  expect(writes).toEqual([])
  await page.getByLabel('选择封面图片').setInputFiles({ name:'manual.jpg', mimeType:'image/jpeg', buffer:jpeg('blue') })
  await page.getByRole('dialog').getByRole('button', { name:'保存', exact:true }).click()
  await expect(preview).toHaveAttribute('src', /^\/api\/v1\/media\//)
  await page.reload()
  await expect(preview).toHaveAttribute('src', /^\/api\/v1\/media\//)
  expect(writes).toHaveLength(1)
})

test('media glyphs have transparent backgrounds for audio and missing local video', async ({ page }, info) => {
  await register(page)
  for (const filename of ['1. 本地视频.mp4', '2. 听力录音.mp3']) {
    const { data: csrf } = await (await page.request.get('/api/v1/auth/csrf')).json()
    const response = await page.request.post('/api/v1/library/local-files', {
      headers: { [csrf.headerName]: csrf.token },
      data: { key: crypto.randomUUID(), filename, sizeBytes: 12345, durationMs: 4000 },
    })
    expect(response.ok()).toBe(true)
  }
  await page.reload()
  const checkGlyphs = async (selector: string) => {
    for (const kind of ['video', 'audio']) {
      const glyph = page.locator(selector + ' .media-glyph[data-kind="' + kind + '"]')
      await expect(glyph).toBeVisible()
      await expect(glyph).toHaveAttribute('fill', 'currentColor')
      await expect(glyph.locator('..')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
    }
  }
  await checkGlyphs('.list-thumbnail')
  await page.getByRole('button', { name: '详细视图' }).click()
  await checkGlyphs('.item-glyph')
  await page.locator('.detail-table tbody').screenshot({ path: info.outputPath('glyphs.png') })
  await page.getByRole('button', { name: '图标视图' }).click()
  await checkGlyphs('.file-card')
})

test('cover cards stay readable and drag selections across sidebar and breadcrumbs', async ({ page }, testInfo) => {
  await register(page)
  const createFolder = async (name: string) => {
    await page.getByRole('button',{name:'新建或添加'}).click()
    await page.getByRole('button', { name: '新建文件夹', exact: true }).click()
    await page.getByLabel('文件夹名称').fill(name)
    await page.getByRole('button', { name: '创建', exact: true }).click()
    await expect(page.getByRole('button', { name, exact: true })).toBeVisible()
  }
  await createFolder('投放目录')
  await createFolder('当前目录')
  await page.getByRole('button', { name: '当前目录', exact: true }).click()
  await createFolder('待移动文件夹')
  await uploadMedia(page, makeVideo(testInfo))
  await expect.poll(() => page.locator('video').evaluate(video => video.readyState)).toBeGreaterThanOrEqual(2)
  const updated = page.waitForResponse(response => response.url().endsWith('/cover') && response.request().method() === 'PUT')
  await page.getByRole('button', { name: '将当前画面设为封面' }).click()
  expect((await updated).ok()).toBe(true)
  await expect(page.getByText('已将当前画面设为封面')).toBeVisible()
  await page.getByRole('link', { name: '返回资料库' }).click()
  const listPreview = page.getByRole('row').filter({hasText:'learning-sample.mp4'}).locator('.list-thumbnail img')
  await expect.poll(() => listPreview.evaluate(image => (image as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
  await expect(page.getByRole('row').filter({hasText:'learning-sample.mp4'})).toContainText('00:00 / 00:07')
  const path = page.getByRole('navigation', { name: '目录路径' })
  await expect(path.getByRole('link', {name:'当前目录',exact:true})).toHaveAttribute('aria-current','location')
  const bottomGap = () => path.evaluate(element => window.innerHeight - element.getBoundingClientRect().bottom)
  expect(await bottomGap()).toBeLessThan(18)
  await page.getByRole('button', { name: '详细视图' }).click()
  await expect(page.getByRole('columnheader', { name: '更新时间' })).toBeVisible()
  expect(await bottomGap()).toBeLessThan(18)
  await page.getByRole('button', { name: '图标视图' }).click()
  expect(await bottomGap()).toBeLessThan(18)

  const videoCard = page.getByRole('button', { name: 'learning-sample.mp4', exact: true })
  await expect(videoCard.locator('img')).toBeVisible()
  await expect.poll(() => videoCard.locator('img').evaluate(image => image.naturalWidth)).toBeGreaterThan(0)
  const [cover, label] = await Promise.all([
    videoCard.locator('.file-thumbnail').boundingBox(),
    videoCard.locator('.file-card-label').boundingBox(),
  ])
  expect(cover!.width).toBeGreaterThanOrEqual(225)
  expect(cover!.y + cover!.height).toBeLessThanOrEqual(label!.y + 1)

  await page.getByRole('button', { name: '选择', exact: true }).click()
  const folderCard = page.getByRole('button', { name: '待移动文件夹', exact: true })
  await folderCard.click()
  await videoCard.click()
  await expect(page.getByText('已选择 2 项')).toBeVisible()
  await folderCard.dragTo(page.getByRole('complementary', { name: '资源导航' }).getByRole('link', { name: '投放目录', exact: true }))
  await expect(page.getByText('已移动', { exact: true })).toBeVisible()
  await expect(videoCard).toHaveCount(0)
  await page.getByRole('complementary', { name: '资源导航' }).getByRole('link', { name: '投放目录', exact: true }).click()
  await expect(folderCard).toBeVisible()
  await expect(videoCard).toBeVisible()
  await folderCard.dragTo(page.getByRole('navigation', { name: '目录路径' }).getByRole('link', { name: '资料库', exact: true }))
  await expect(folderCard).toHaveCount(0)
  await expect(videoCard).toBeVisible()
  await videoCard.click()
  await expect(page).toHaveURL(/\/study\/\d+$/)
  await expect(page.getByRole('heading', { name: 'learning-sample.mp4' })).toBeVisible()
  await page.getByRole('button', { name: '播放', exact: true }).click()
  await expect.poll(() => page.locator('video').evaluate(video => video.currentTime)).toBeGreaterThan(.1)
  const saved = page.waitForResponse(response => response.url().endsWith('/study-progress') && response.request().method() === 'PUT')
  await page.getByRole('button', { name: '暂停', exact: true }).click()
  expect((await saved).ok()).toBe(true)
  await page.goto('/recent')
  const recent = page.getByRole('link', { name: /learning-sample.mp4/ })
  await expect(recent.locator('strong')).toBeVisible()
  await expect.poll(() => recent.locator('img').evaluate(image => image.naturalWidth)).toBeGreaterThan(0)
  const [recentCover, recentTitle] = await Promise.all([
    recent.locator('.file-thumbnail').boundingBox(), recent.locator('strong').boundingBox(),
  ])
  expect(recentCover!.y + recentCover!.height).toBeLessThan(recentTitle!.y)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect.poll(() => page.locator('main').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
})

test('linked video retry renews desktop access before requeueing a draft', async ({ page }) => {
  await register(page)
  await page.addInitScript(() => {
    let attempts = 0
    Object.defineProperty(window, 'webkit', {value:{messageHandlers:{
      linguaLocalMedia: {postMessage:async () => []},
      linguaLocalAudio: {postMessage:async (r:{action:string;account:string;key:string;sizeBytes:number}) =>
        !!r.account && r.action === 'authorizeRecognition' && r.key === 'existing-link' && r.sizeBytes === 25000 && ++attempts > 1},
    }}})
  })
  const failed = {id:'9000012',videoId:'992',name:'待恢复的链接',type:'AI_RECOGNITION',status:'FAILED',
    progress:null,input:{linkedVideo:true},errorCode:'TASK_FAILED',errorMessage:'字幕模型或凭据已变更，请重新发起识别'}
  let retries = 0
  const data = () => retries ? {...failed,status:'QUEUED',progress:4,errorMessage:undefined} : failed
  await page.route('**/api/v1/tasks/'+failed.id, route => route.fulfill({json:{data:data()}}))
  await page.route('**/api/v1/tasks/'+failed.id+'/retry', route => {
    retries++
    return route.fulfill({json:{data:data()}})
  })
  await page.route('**/api/v1/videos/'+failed.videoId, route => route.fulfill({json:{data:{localFileKey:'existing-link',sizeBytes:25000}}}))
  await page.goto('/tasks?task='+failed.id)
  const dialog = page.getByRole('dialog',{name:'任务详情'})
  await expect(dialog.getByText(/重新核对配置/)).toBeVisible()
  const retry = dialog.getByRole('button',{name:'重试'})
  await retry.click()
  await expect(page.getByText('请重新关联本地视频后再识别。')).toBeVisible()
  expect(retries).toBe(0)
  await retry.click()
  await expect(dialog.getByText(/4%/)).toBeVisible()
  expect(retries).toBe(1)
})

test('subtitle recognition no longer advertises a standalone picture reader', async ({ page }) => {
  await register(page)
  const caps = (await (await page.request.get('/api/v1/ai/recognition-capabilities')).json()).data
  expect(caps.modes).not.toContain('OCR')
  expect(caps.ocrEnabled).toBeFalsy()
  await page.goto('/settings/ai?view=local')
  await expect(page.getByRole('button', { name:'保存识别偏好' })).toBeVisible()
  await expect(page.getByText(/Tesseract|默认 OCR 模型/)).toHaveCount(0)
})

test('agent model options and responsive recognition preview', async ({ page }, testInfo) => {
  await register(page)
  await uploadMedia(page, makeVideo(testInfo))
  let configured = false
  await page.route('**/api/v1/ai/recognition-capabilities', async route => {
    const response = await route.fetch()
    const envelope = await response.json()
    await route.fulfill({ response, json:{...envelope,data:{...envelope.data,available:true,agentEnabled:true,whisperEnabled:true}} })
  })
  await page.route('**/api/v1/ai/providers', route => route.fulfill({json:{data:configured ? [
    {id:'101',name:'本地服务',enabled:true,apiProtocol:'OPENAI_COMPATIBLE'},
    {id:'102',name:'在线服务',enabled:true,apiProtocol:'OPENAI_COMPATIBLE'},
  ] : []}}))
  await page.route('**/api/v1/ai/model-bindings', route=>route.fulfill({json:{data:configured ? {AGENT:'201'} : {}}}))
  await page.route('**/api/v1/ai/providers/101/models', route=>route.fulfill({json:{data:[
    {id:'201',displayName:'本地视觉模型',enabled:true,capabilities:['TEXT','VISION']},
    {id:'202',displayName:'仅文本模型',enabled:true,capabilities:['TEXT']},
  ]}}))
  await page.route('**/api/v1/ai/providers/102/models', route=>route.fulfill({json:{data:[
    {id:'203',displayName:'在线视觉模型',enabled:true,capabilities:['TEXT','VISION']},
    {id:'204',displayName:'已停用模型',enabled:false,capabilities:['TEXT','VISION']},
  ]}}))
  const tools = page.locator('.caption-follow-actions')
  const open = tools.getByRole('button',{name:'字幕识别',exact:true})
  await expect(tools.getByRole('button',{name:'导入字幕'})).toHaveText('')
  await expect(open).toHaveText('')
  await expect(page.getByRole('button',{name:'更改布局'})).toHaveText('')
  const form = page.getByRole('dialog',{name:'字幕识别'})
  await open.click()
  await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
  await expect(form.getByRole('link',{name:'配置基座模型'})).toHaveAttribute('href','/settings/ai?view=provider')
  await expect(form.getByRole('button',{name:'开始识别'})).toBeDisabled()
  await form.getByRole('button',{name:'关闭',exact:true}).click()

  configured = true
  await open.click()
  await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
  await expect(form.getByText('智能体识别（推荐）').first()).toBeVisible()
  await expect(form.getByRole('button',{name:'开始识别'})).toBeDisabled()
  await choose(page,'基座模型','在线视觉模型 · 在线服务')
  await expect(form.getByRole('radio')).toHaveCount(4)
  await expect(form.getByRole('radio',{name:'中',exact:true})).toBeChecked()
  for (const name of ['低','极高','中','高']) {
    await form.getByRole('radio',{name,exact:true}).check()
    await expect(form.getByRole('radio',{name,exact:true})).toBeChecked()
  }
  await form.getByRole('checkbox',{name:'翻译字幕'}).check()
  await choose(page,'目标语言','简体中文')
  await expect(selectedValue(page,'翻译源')).toHaveCount(0)

  await choose(page,'识别范围','指定时间范围')
  const preview = form.getByRole('region',{name:'识别片段预览'})
  const method = selectedValue(page,'识别方式')
  await expect.poll(async () => (await preview.boundingBox())!.x).toBeGreaterThan((await method.boundingBox())!.x)
  await page.setViewportSize({width:390,height:790})
  await expect.poll(async () => (await preview.boundingBox())!.y).toBeGreaterThan((await method.boundingBox())!.y)
  await page.setViewportSize({width:1280,height:800})
  await form.getByLabel('开始时间').fill('1')
  await form.getByLabel('结束时间').fill('3')
  await page.route('**/api/v1/videos/*/recognitions',route=>route.fulfill({status:400,json:{message:'请求已捕获'}}))
  const submitted = page.waitForRequest(request=>request.url().endsWith('/recognitions') && request.method()==='POST')
  await form.getByRole('button',{name:'开始识别'}).click()
  const body = (await submitted).postDataJSON()
  expect(body).toMatchObject({mode:'ASR_OCR',nativeLanguage:'zh-CN',startMs:1000,endMs:3000,translationModelId:null,
    options:{engine:'AGENT',agentModelId:'203',agentStrength:'PRECISE',agentTranslate:'true'}})
  expect(body.options).not.toHaveProperty('translationSource')

  const csrf = (await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const saved = await page.request.patch('/api/v1/users/me/preferences', {
    headers:{[csrf.headerName]:csrf.token}, data:{preferences:{recognitionSourceLanguage:'ja',translationTargetLanguage:'fr',recognitionModelId:'201'}},
  })
  expect(saved.ok()).toBe(true)
  await page.reload()
  await open.click()
  await expect(selectedValue(page,'识别方式')).toHaveAttribute('data-value','AGENT')
  await expect(form.getByRole('combobox',{name:'基座模型'})).toBeHidden()
  await form.getByRole('button',{name:'模型、语言与识别范围'}).click()
  await expect(selectedValue(page,'源语言')).toHaveAttribute('data-value','ja')
  await expect(form.getByRole('checkbox',{name:'翻译字幕'})).not.toBeChecked()
  await expect(form.locator('.agent-disclosure')).toContainText('本地视觉模型')
  await form.getByRole('checkbox',{name:'翻译字幕'}).check()
  await expect(selectedValue(page,'目标语言')).toHaveAttribute('data-value','fr')
})

test('drag both subtitle preview handles, play the excerpt, and move a single timeline clip', async ({ page }, testInfo) => {
  await register(page)
  await uploadMedia(page, makeVideo(testInfo))
  await page.getByRole('button', { name: '导入字幕' }).first().click()
  await page.getByLabel('选择字幕文件', { exact: true }).setInputFiles({ name: 'cut.srt', mimeType: 'application/x-subrip',
    buffer: Buffer.from('1\n00:00:01,000 --> 00:00:02,500\nFirst timed caption.\n第一句。\n\n2\n00:00:04,000 --> 00:00:05,800\nSecond timed caption.\n第二句。\n') })
  await page.getByRole('button', { name: '确认导入' }).click()
  await page.getByRole('button', { name: '编辑 00:01 的字幕' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑字幕' })
  const preview = dialog.getByLabel('字幕片段视频', { exact: true })
  await expect.poll(() => preview.evaluate(el => (el as HTMLVideoElement).readyState)).toBeGreaterThan(0)
  const tracks = dialog.getByRole('group', { name: '字幕时间范围' })
  const zoomTrack = tracks.locator('.timeline-track')
  const zoomArea = (await zoomTrack.boundingBox())!
  await zoomTrack.dispatchEvent('wheel',{ deltaY:-140,ctrlKey:true,clientX:zoomArea.x+zoomArea.width/2,cancelable:true })
  await expect(tracks.getByRole('button',{name:'缩小时间轴'})).toBeEnabled()
  await tracks.getByRole('button',{name:'全片',exact:true}).click()
  const trackBox = (await tracks.locator('.timeline-track').boundingBox())!
  await expect(dialog.getByRole('button', { name: '用预览位置设起点' })).toHaveCount(0)
  const drag = async (box: { x: number; y: number; width: number; height: number }, delta: number) => {
    const x = box.x + box.width / 2
    const y = box.y + box.height / 2
    await page.mouse.move(x, y)
    await page.mouse.down()
    await page.mouse.move(x + delta, y, { steps: 5 })
    await page.mouse.up()
  }
  await drag((await tracks.getByRole('slider', { name: '截取起点' }).boundingBox())!, trackBox.width * .06)
  await drag((await tracks.getByRole('slider', { name: '截取终点' }).boundingBox())!, trackBox.width * .08)
  const start = parseTimecode(await dialog.getByLabel('开始时间', { exact: true }).inputValue())!
  const end = parseTimecode(await dialog.getByLabel('结束时间', { exact: true }).inputValue())!
  expect(start).toBeGreaterThan(1350)
  expect(end).toBeGreaterThan(3000)
  await dialog.getByRole('button', { name: '播放选中片段' }).click()
  await expect(dialog.getByRole('button', { name: '暂停片段' })).toBeVisible()
  await expect(dialog.getByText('First timed caption.', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '播放选中片段' })).toBeVisible({ timeout: 5000 })
  await expect.poll(() => preview.evaluate(el => (el as HTMLVideoElement).currentTime * 1000)).toBeCloseTo(end, 0)
  await dialog.getByRole('button', { name: '保存字幕' }).click()
  await expect(dialog).toHaveCount(0)
  await page.getByRole('button', { name: '字幕时间轴', exact: true }).click()
  const timelineDialog = page.getByRole('dialog',{name:'字幕时间轴'})
  const timelineVideo = timelineDialog.getByLabel('时间轴视频预览')
  await expect.poll(() => timelineVideo.evaluate(el => (el as HTMLVideoElement).readyState)).toBeGreaterThan(0)
  const mainTrack = timelineDialog.getByRole('group', { name: '单轨字幕时间轴' })
  await mainTrack.getByRole('button', { name: /定位字幕.*First timed caption/ }).click()
  const move = mainTrack.getByRole('button', { name: '移动选定区间' })
  const mainBox = (await mainTrack.locator('.timeline-track').boundingBox())!
  await drag((await move.boundingBox())!, mainBox.width * .1)
  await expect(page.getByText('时间调整尚未保存')).toBeVisible()
  await page.getByRole('button', { name: '取消调整' }).click()
  await expect(mainTrack.getByRole('slider', { name: '截取起点' })).toHaveAttribute('aria-valuenow', String(start))
  await drag((await move.boundingBox())!, mainBox.width * .1)
  const changedStart = Number(await mainTrack.getByRole('slider', { name: '截取起点' }).getAttribute('aria-valuenow'))
  const changedEnd = Number(await mainTrack.getByRole('slider', { name: '截取终点' }).getAttribute('aria-valuenow'))
  expect(changedStart).toBeGreaterThan(start)
  expect(changedEnd - changedStart).toBe(end - start)
  const saved = page.waitForResponse(response => response.url().includes('/subtitle-segments/') && response.request().method() === 'PATCH')
  await page.getByRole('button', { name: '保存时间' }).click()
  const result = (await (await saved).json()).data
  expect(result).toMatchObject({ startMs: changedStart, endMs: changedEnd, learningText: 'First timed caption.' })
  await timelineDialog.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(timelineDialog).toHaveCount(0)
  await page.reload()
  await expect(page.locator('.caption-row').filter({ hasText: 'First timed caption.' })).toContainText('00:02')
})

test('the accent applies to the dark library navigation, view, folder cover and primary action', async ({ page }) => {
  await register(page)
  await page.goto('/settings/appearance')
  await page.getByRole('button', { name: '深色', exact: true }).click()
  await page.getByRole('button', { name: '松绿', exact: true }).click()
  await expect(page.getByRole('button', { name: '松绿' })).toHaveAttribute('aria-pressed','true')
  await page.goto('/library')
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button', { name: '新建文件夹', exact: true }).click()
  await page.getByLabel('文件夹名称').fill('主题样本')
  await page.getByRole('button', { name: '创建', exact: true }).click()
  await page.getByRole('button', { name: '图标视图' }).click()
  await expect(page.getByRole('button', { name: '主题样本', exact: true })).toBeVisible()
  // Read the selected colors after the view switch has finished transitioning.
  await page.locator('.side-tree-item.active, .segmented .selected').evaluateAll(async elements => {
    await Promise.all(elements.flatMap(element => element.getAnimations().map(animation => animation.finished)))
  })
  const colors = await page.evaluate(() => {
    const read = (selector: string, property: 'color' | 'backgroundColor') =>
      getComputedStyle(document.querySelector(selector)!)[property]
    const root = getComputedStyle(document.documentElement)
    return {
      accent:root.getPropertyValue('--selected-accent').trim(),
      color:root.getPropertyValue('--accent-ink').trim(),
      sidebar:read('.side-tree-item.active','color'),
      view:read('.segmented .selected','color'),
      folder:read('.folder-thumbnail .folder-glyph','color'),
      folderBackground:read('.folder-thumbnail','backgroundColor'),
      action:read('.library-toolbar .add-trigger','backgroundColor'),
      fill:root.getPropertyValue('--accent-fill').trim(),
    }
  })
  expect(colors.accent).toBe('#08785d')
  const rgb = (value: string) => value.match(/\d+/g)?.slice(0,3).map(Number)
  for (const target of [colors.sidebar, colors.view, colors.folder]) expect(rgb(target)).toEqual(rgb(colors.color))
  expect(colors.folderBackground).toBe('rgba(0, 0, 0, 0)')
  expect(rgb(colors.action)).toEqual(rgb(colors.fill))
})

test('a bound supplier audio model is used by the video recognition task', async ({ page }, testInfo) => {
  const endpoint = process.env.TIMED_ASR_FIXTURE_URL
  test.skip(!endpoint, 'Requires the isolated timed audio provider fixture.')
  await register(page)
  await page.goto('/settings/ai')
  await page.getByRole('button', { name: '添加供应商', exact: true }).first().click()
  await page.getByLabel('供应商名称').fill('音轨测试服务')
  await page.getByLabel('Base URL').fill(endpoint!)
  await page.getByLabel('API Key', { exact: true }).fill('audio-fixture-only')
  await page.getByRole('button', { name: '保存配置' }).click()
  await page.getByRole('button', { name: '手动添加' }).click()
  await page.getByLabel('模型 ID').fill('timed-audio-model')
  await page.getByLabel('文本', { exact: true }).uncheck()
  await page.getByLabel('语音识别', { exact: true }).check()
  await page.getByRole('button', { name: '保存模型' }).click()
  await choose(page, '连接测试目标', 'timed-audio-model · 带时间戳音频')
  await page.getByRole('button', { name: '测试连接' }).click()
  await expect(page.getByText('语音模型已通过带时间戳接口测试')).toBeVisible()
  await page.getByRole('button', { name: '用途绑定' }).click()
  await choose(page, '供应商语音模型', '音轨测试服务 · timed-audio-model')
  await page.getByRole('button', { name: '保存绑定' }).click()
  await expect(page.getByText('用途绑定已保存')).toBeVisible()
  await page.getByRole('button', { name: '识别设置' }).click()
  await choose(page, '首选语音引擎', '供应商语音模型')
  await page.getByRole('button', { name: '保存识别偏好' }).click()
  await expect(page.getByText('识别偏好已保存')).toBeVisible()
  await page.goto('/library')
  await uploadMedia(page, makeVideo(testInfo))
  await page.getByRole('button', { name: '字幕识别', exact: true }).click()
  await choose(page,'识别方式','供应商语音识别')
  await expect(selectedValue(page, '语音模型')).not.toHaveAttribute('data-value','')
  await choose(page, '识别范围', '指定时间范围')
  await page.getByLabel('开始时间').fill('1')
  await page.getByLabel('结束时间').fill('3')
  const accepted = page.waitForResponse(response => response.url().endsWith('/recognitions') && response.status() === 202)
  await page.getByRole('button', { name: '开始识别', exact: true }).click()
  const task = (await (await accepted).json()).data
  await expect(page.locator('.caption-row').filter({ hasText:'Timed model fixture caption.' })).toBeVisible()
  const track = await page.request.get('/api/v1/subtitle-tracks/' + task.trackId + '/segments')
  expect((await track.json()).data.items[0]).toMatchObject({ startMs:1250, endMs:2500, sources:['ASR'] })
})

test('recognition overwrites a single track, including manual cues, and keeps detached notes', async ({ page }, info) => {
  await register(page)
  await uploadMedia(page, makeVideo(info))
  const videoId = page.url().split('/').at(-1)!
  const run = async (replace = false) => {
    await page.getByRole('button', {name:'字幕识别',exact:true}).click()
    await choose(page,'识别方式','测试引擎')
    const accepted = page.waitForResponse(response => response.url().endsWith('/recognitions') && response.status()===202)
    await page.getByRole('button',{name:'启动测试识别'}).click()
    if (replace) {
      const confirm = page.getByRole('dialog',{name:'覆盖现有字幕？'})
      await expect(confirm).toBeVisible()
      expect((await confirm.boundingBox())!.height).toBeLessThan(260)
      await confirm.screenshot({path:info.outputPath('compact.png')})
      await expect(page.locator('.dialog-card')).toHaveCount(1)
      const cancel = confirm.getByRole('button',{name:'取消',exact:true})
      await expect(cancel).toBeFocused()
      await cancel.click()
      await expect(confirm).toHaveCount(0)
      const form = page.getByRole('dialog',{name:'字幕识别',exact:true})
      await expect(form.getByRole('combobox',{name:'识别方式'})).toHaveAttribute('data-value','TEST')
      const start = form.getByRole('button',{name:'启动测试识别'})
      await expect(start).toBeFocused()
      await start.click()
      await confirm.getByRole('button',{name:'覆盖并识别'}).click()
    }
    const task = (await (await accepted).json()).data
    await expect.poll(async () => (await (await page.request.get('/api/v1/tasks/'+task.taskId)).json()).data.status).toBe('SUCCEEDED')
    await expect(page.locator('.caption-row')).toHaveCount(3)
    await expect(page.getByRole('button',{name:'识别记录',exact:true})).toHaveCount(0)
    return task.trackId
  }
  const csrf=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers={ [csrf.headerName]:csrf.token }
  const manual=await page.request.post('/api/v1/videos/'+videoId+'/subtitle-tracks',{headers,data:{
    title:'初始手动字幕',learningLanguage:'en',nativeLanguage:'zh-CN',
  }})
  expect(manual.ok()).toBe(true)
  const initial=(await manual.json()).data.id
  const inserted=await page.request.post('/api/v1/subtitle-tracks/'+initial+'/segments',{headers,data:{
    startMs:700,endMs:1600,learningText:'First manual cue.',nativeText:'初始手动台词。',
  }})
  expect(inserted.ok()).toBe(true)
  await page.reload()
  await expect(page.locator('.caption-row')).toContainText('First manual cue.')
  const auto = await run(true)
  expect(auto).toBe(initial)
  await expect(page.locator('.caption-row').filter({hasText:'First manual cue.'})).toHaveCount(0)
  const panel = page.getByRole('region',{name:'字幕面板'})
  const cue = panel.locator('.caption-row').first()
  await expect(cue.getByRole('checkbox')).toHaveCount(0)
  await cue.getByRole('button',{name:/编辑.*字幕/}).click()
  const note = page.getByRole('dialog',{name:'编辑字幕'})
  await note.getByRole('tab',{name:'笔记备注'}).click()
  await note.getByLabel('笔记内容').fill('逐句听写')
  await note.getByRole('button',{name:'保存笔记'}).click()
  await expect(page.getByText('笔记已保存',{exact:true})).toBeVisible()
  await note.getByRole('tab',{name:'编辑字幕'}).click()
  await expect(note.getByLabel('外语原文')).toBeVisible()
  await note.getByRole('tab',{name:'笔记备注'}).click()
  await note.getByLabel('笔记内容').fill('逐句听写更新')
  await note.getByRole('button',{name:'保存笔记'}).click()
  await expect(page.getByText('笔记已保存',{exact:true})).toBeVisible()
  await note.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(cue.getByText('逐句听写更新')).toBeVisible()
  await choose(page,'字幕筛选','有笔记')
  await expect(panel.locator('.caption-row')).toHaveCount(1)
  await choose(page,'字幕筛选','全部条目')
  await expect(panel.getByText('时间偏移',{exact:true})).toHaveCount(0)
  const notes = (await (await page.request.get('/api/v1/videos/'+videoId+'/notes')).json()).data
  expect(notes).toHaveLength(1)
  expect(notes[0].segmentId).toBeTruthy()
  await panel.getByRole('button',{name:'选择',exact:true}).click()
  await expect(cue.getByRole('checkbox')).toBeVisible()
  await expect(cue.getByRole('button',{name:/编辑.*字幕/})).toHaveCount(0)
  await panel.getByRole('button',{name:'完成选择'}).click()
  await panel.getByRole('button',{name:'新增字幕'}).click()
  const add = page.getByRole('dialog',{name:'新增字幕'})
  await add.getByLabel('外语原文').fill('My manual subtitle.')
  await add.getByRole('button',{name:'保存字幕'}).click()
  await expect(panel.getByText(/My manual subtitle/)).toBeVisible()
  expect(await run(true)).toBe(auto)
  await page.getByRole('tab',{name:'简介',exact:true}).click()
  await page.getByText('学习笔记 · 1',{exact:true}).click()
  await expect(page.locator('.note-row').filter({hasText:'逐句听写更新'})).toBeVisible()
  await page.getByRole('tab',{name:/^字幕/}).click()
  await expect(panel.locator('.caption-row')).toHaveCount(3)
  const tracks = (await (await page.request.get('/api/v1/videos/'+videoId+'/subtitle-tracks')).json()).data
  expect(tracks).toHaveLength(1)
  expect(tracks[0]).toMatchObject({ id:auto,source:'AI',status:'READY' })
  await expect(panel.getByText(/My manual subtitle/)).toHaveCount(0)
  await expect(panel.getByRole('combobox',{name:'字幕来源',exact:true})).toHaveCount(0)
  await page.getByRole('button',{name:'导入字幕',exact:true}).click()
  const imported=page.getByRole('dialog',{name:'导入字幕',exact:true})
  await expect(imported).toContainText('新字幕会替换当前轨道的内容')
  await imported.getByLabel('选择字幕文件',{exact:true}).setInputFiles({
    name:'replacement.srt',mimeType:'application/x-subrip',
    buffer:Buffer.from('1\n00:00:01,000 --> 00:00:02,000\nImported replacement.\n导入的替换字幕。\n'),
  })
  await imported.getByRole('button',{name:'确认导入',exact:true}).click()
  await expect(panel.locator('.caption-row')).toHaveCount(1)
  await expect(panel.locator('.caption-row')).toContainText('Imported replacement.')
  const afterImport=(await (await page.request.get('/api/v1/videos/'+videoId+'/subtitle-tracks')).json()).data
  expect(afterImport).toHaveLength(1)
  expect(afterImport[0]).toMatchObject({ id:auto,source:'IMPORT',status:'READY' })
})

test('saved words support manual addition, detail editing, undo and export in favorites', async ({ page }) => {
  await register(page)
  await page.goto('/favorites?tab=words')
  const add = page.getByRole('button', { name:'添加词条', exact:true })
  await add.click()
  const create = page.getByRole('dialog', { name:'添加个人词条' })
  await create.getByLabel('单词或短语').fill('dialog fixture')
  await create.getByRole('button',{name:'收藏单词',exact:true}).click()
  await expect(create).toHaveCount(0)
  await expect(add).toBeFocused()

  const word = page.getByRole('button', { name:'dialog fixture', exact:true })
  await word.click()
  const detail = page.getByRole('dialog',{name:'收藏单词',exact:true})
  await detail.getByLabel('备注',{exact:true}).fill('保留当前编辑')
  await detail.getByRole('combobox',{name:'掌握状态'}).click()
  await page.getByRole('option',{name:'已掌握',exact:true}).click()
  await detail.getByRole('button',{name:'保存',exact:true}).click()
  await expect(word).toBeFocused()
  await word.click()
  await expect(detail.getByLabel('备注',{exact:true})).toHaveValue('保留当前编辑')
  await expect(detail.getByRole('combobox',{name:'掌握状态'})).toHaveAttribute('data-value','MASTERED')
  await detail.getByRole('button',{name:'关闭',exact:true}).click()

  const remove=page.getByRole('button',{name:'取消收藏 dialog fixture',exact:true})
  const restore=page.getByRole('button',{name:'收藏 dialog fixture',exact:true})
  await remove.click()
  await expect(restore).toBeEnabled()
  await restore.click()
  await expect(remove).toBeEnabled()
  await page.getByRole('button',{name:'导出',exact:true}).click()
  const csv=page.getByRole('link',{name:'下载 CSV',exact:true})
  await expect(csv).toBeVisible()
  const href=await csv.getAttribute('href')
  const exported=await page.request.get(href!)
  expect(exported.ok()).toBe(true)
  expect(await exported.text()).toContain('dialog fixture')
})

test('task center combines uploads and background tasks and preserves the active upload folder', async ({ page }, testInfo) => {
  await register(page)
  await expect(page.locator('.workspace-main').getByRole('banner')).toHaveCount(0)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button', {name:'新建文件夹',exact:true}).click()
  await page.getByLabel('文件夹名称').fill('侧栏上传目录')
  await page.getByRole('button', {name:'创建',exact:true}).click()
  await page.getByRole('button', {name:'侧栏上传目录',exact:true}).click()
  const sidebar = page.getByRole('complementary', {name:'资源导航'})
  const rail = page.getByRole('navigation', {name:'主导航'})
  await expect(rail.getByRole('link', {name:'任务中心',exact:true})).toHaveCount(1)
  await expect(sidebar.getByRole('link', {name:'任务中心',exact:true})).toHaveCount(0)
  const folderURL = page.url()
  await rail.getByRole('link', {name:'任务中心',exact:true}).click()
  await page.getByRole('link', {name:'上传资源',exact:true}).click()
  const upload = page.getByRole('dialog', {name:'上传资源'})
  await expect(upload).toContainText('侧栏上传目录')
  await expect(page.getByRole('dialog')).toHaveCount(1)
  await upload.getByLabel('添加文件').setInputFiles({ name:'task-sample.mp4', mimeType:'video/mp4', buffer:makeVideo(testInfo) })
  await upload.getByRole('button', {name:'开始上传',exact:true}).click()
  await upload.getByRole('button',{name:/^关闭（后台上传）$|^关闭进度$/}).click()
  await expect(upload).toHaveCount(0)
  await rail.getByRole('link', {name:'任务中心',exact:true}).click()
  await expect(page.getByRole('heading', {name:'任务中心',exact:true})).toBeVisible()
  await choose(page, '按类别筛选', '文件上传')
  await expect(page.getByRole('region', {name:'文件上传'})).toContainText('已提交媒体处理')
  await choose(page, '按类别筛选', '字幕识别')
  await expect(page.getByRole('heading', {name:'没有任务'})).toBeVisible()
  await choose(page, '按类别筛选', '媒体处理')
  await expect(page.getByRole('row').filter({hasText:'task-sample.mp4'})).toBeVisible()
  const sorted = page.waitForResponse(response=>response.url().includes('/api/v1/tasks?') && new URL(response.url()).searchParams.get('sort')==='name,asc')
  await page.getByRole('columnheader',{name:/任务/}).getByRole('button',{name:'任务',exact:true}).click()
  expect((await sorted).ok()).toBe(true)
  await page.goto(folderURL)
  const row = page.getByRole('row').filter({hasText:'task-sample.mp4'})
  await row.click({button:'right'})
  await page.getByRole('button',{name:'编辑视频详情'}).click()
  const details = page.getByRole('dialog',{name:'视频详情'})
  await details.getByLabel('备注').fill('来自资料库的备注')
  await details.getByRole('button',{name:'保存',exact:true}).click()
  await expect(details).toHaveCount(0)
  await row.click({button:'right'})
  await page.getByRole('button',{name:'编辑视频详情'}).click()
  await expect(details.getByLabel('备注')).toHaveValue('来自资料库的备注')
  await details.getByRole('button',{name:'关闭'}).click()

  const taskId = '9000001'
  const running = { id:taskId, name:'确认停止测试', type:'AI_RECOGNITION', status:'RUNNING', progress:40, stage:'TRANSCRIBING', attempt:1, segmentCount:1 }
  let cancelled = false
  await page.route('**/api/v1/tasks/'+taskId, route => route.fulfill({json:{data:{...running,status:cancelled ? 'CANCELLED' : 'RUNNING'}}}))
  await page.route('**/api/v1/tasks/'+taskId+'/cancel', route => {
    cancelled = true
    return route.fulfill({json:{data:{...running,status:'CANCELLED'}}})
  })
  await page.goto('/tasks?task='+taskId)
  const taskDetails = page.getByRole('dialog',{name:'任务详情'})
  await taskDetails.getByRole('button',{name:'停止识别'}).click()
  const confirm = page.getByRole('dialog',{name:'停止字幕识别？'})
  await expect(confirm.getByRole('button',{name:'返回'})).toBeFocused()
  await expect(page.getByRole('dialog')).toHaveCount(1)
  await page.keyboard.press('Escape')
  await expect(taskDetails.getByRole('button',{name:'停止识别'})).toBeFocused()
  expect(cancelled).toBe(false)
  await taskDetails.getByRole('button',{name:'停止识别'}).click()
  await confirm.getByRole('button',{name:'确认停止'}).click()
  await expect(taskDetails.getByText('已取消',{exact:true})).toBeVisible()
  expect(cancelled).toBe(true)

  await page.goto('/library')
  const rootPath = page.getByRole('navigation', {name:'目录路径'})
  await expect(rootPath.getByRole('link', {name:'资料库',exact:true})).toHaveAttribute('aria-current','location')
  expect(await rootPath.evaluate(element => window.innerHeight - element.getBoundingClientRect().bottom)).toBeLessThan(18)
  await page.setViewportSize({width:390,height:844})
  await expect(page.locator('.workspace-main').getByRole('button', {name:'展开侧栏'})).toBeVisible()
  await rail.getByRole('link', {name:'任务中心',exact:true}).click()
  await page.getByRole('link', {name:'上传资源',exact:true}).click()
  await expect(upload).toContainText('目标目录 · 我的资料库')
})

test('quick access persists folder shortcuts without moving them and the rail stays available', async ({ page }) => {
  await register(page)
  const sidebar = page.getByRole('complementary',{name:'资源导航'})
  const rail = page.getByRole('navigation',{name:'主导航'})
  const quick = sidebar.getByRole('region',{name:'快捷访问'})
  for (const name of ['最近学习','收藏夹','搜索字幕','公共词库']) {
    await sidebar.getByRole('link',{name,exact:true}).click({button:'right'})
    await expect(page.locator('.actions-popup')).toHaveCount(0)
  }
  const toggle = sidebar.getByRole('button',{name:'收起侧栏'})
  await expect(toggle).toBeVisible()
  await expect(rail.getByRole('link',{name:'任务中心',exact:true})).toBeVisible()
  await expect(sidebar.getByRole('link',{name:'任务中心',exact:true})).toHaveCount(0)

  const createFolder = async (name: string) => {
    await page.getByRole('button',{name:'新建或添加'}).click()
    await page.getByRole('button',{name:'新建文件夹',exact:true}).click()
    await page.getByLabel('文件夹名称').fill(name)
    await page.getByRole('button',{name:'创建',exact:true}).click()
    await expect(page.getByRole('button',{name,exact:true})).toBeVisible()
  }
  await createFolder('固定自菜单')
  await createFolder('固定自列表')
  await createFolder('固定自侧栏')

  await page.getByRole('button',{name:'固定自菜单',exact:true}).click({button:'right'})
  await page.getByRole('button',{name:'添加到快捷访问',exact:true}).click()
  await expect(quick.getByRole('link',{name:'固定自菜单'})).toBeVisible()
  await page.getByRole('button',{name:'固定自列表',exact:true}).dragTo(quick)
  await expect(quick.getByRole('link',{name:'固定自列表'})).toBeVisible()
  await sidebar.getByRole('link',{name:'固定自侧栏',exact:true}).dragTo(quick)
  await expect(quick.getByRole('link',{name:'固定自侧栏'})).toBeVisible()

  await page.reload()
  for (const name of ['固定自菜单','固定自列表','固定自侧栏']) {
    await expect(quick.getByRole('link',{name})).toBeVisible()
    await expect(page.getByRole('button',{name,exact:true})).toBeVisible()
  }
  const shortcut = quick.getByRole('link',{name:'固定自列表'})
  await shortcut.click({button:'right'})
  await expect(page.locator('.sidebar-folder-menu')).toHaveCSS('background-color',/^rgb\(/)
  await page.getByRole('menuitem',{name:'从快捷访问移除'}).click()
  await expect(shortcut).toHaveCount(0)
  await expect(page.getByRole('button',{name:'固定自列表',exact:true})).toBeVisible()

  await toggle.click()
  const reopen = page.locator('.workspace-main').getByRole('button',{name:'展开侧栏'})
  await expect(reopen).toBeFocused()
  await expect(sidebar).toHaveCount(0)
  await expect(rail.getByRole('link',{name:'任务中心',exact:true})).toBeVisible()
  await reopen.click()
  await expect(toggle).toBeFocused()

  await page.emulateMedia({ reducedMotion:'reduce' })
  await expect(sidebar).toHaveCSS('transition-duration','0s')
  await page.setViewportSize({width:390,height:844})
  await expect(reopen).toBeVisible()
  await reopen.click()
  await expect(toggle).toBeVisible()
  await toggle.click()
  await expect(sidebar).toHaveCount(0)
  await rail.getByRole('button',{name:'更多',exact:true}).click()
  await page.getByRole('link',{name:'任务中心',exact:true}).click()
  await expect(page.getByRole('heading',{name:'任务中心',exact:true})).toBeVisible()
  await expect(reopen).toBeVisible()
})

test('dictionary finds word forms and Chinese definitions, filters a word list and saves a result', async ({ page }) => {
  await register(page)
  await page.getByRole('link', { name:'词典', exact:true }).first().click()
  await expect(page).toHaveURL(/\/dictionary$/)
  const search=page.getByRole('textbox',{name:'查找英文或中文释义'})
  const results=page.getByRole('table',{name:'词库搜索结果'})
  await search.fill('encountered')
  await search.press('Enter')
  await expect(results.getByRole('button',{name:/^encounter\b/}).first()).toBeVisible()
  const heights = await page.getByRole('search',{name:'公共词库搜索'}).locator('.search-bar, .primary, .select-trigger, .dictionary-controls .ui-button')
    .evaluateAll(elements=>elements.map(element=>element.getBoundingClientRect().height))
  expect(heights).toEqual([40,40,40,40])
  await expect(page.getByRole('region',{name:'词典结果表格'})).toBeVisible()
  expect(await page.locator('main').evaluate(element=>element.scrollHeight)).toBe(await page.locator('main').evaluate(element=>element.clientHeight))
  await page.getByRole('button',{name:'词表筛选',exact:true}).click()
  const categories=page.getByRole('dialog',{name:'词表筛选'})
  await categories.getByRole('searchbox',{name:'搜索词表'}).fill('雅思')
  await categories.getByRole('checkbox',{name:'雅思',exact:true}).check()
  await categories.getByRole('searchbox',{name:'搜索词表'}).fill('六级')
  await categories.getByRole('checkbox',{name:/六级/}).check()
  const filtered=page.waitForResponse(response=>new URL(response.url()).searchParams.get('category')?.split(',').length===2)
  await categories.getByRole('button',{name:/应用筛选/}).click()
  expect((await filtered).ok()).toBe(true)
  await expect(categories).toHaveCount(0)
  await search.fill('证实或否定观点')
  await expect(results).toContainText('证实或否定观点')
  await results.getByRole('button',{name:/^evidence\b/}).click()
  const detail=page.getByRole('dialog',{name:'词条详情'})
  await expect(detail.getByRole('heading',{name:'evidence',exact:true})).toBeVisible()
  await detail.getByRole('button',{name:'收藏单词',exact:true}).click()
  await expect(detail.getByRole('button',{name:'取消收藏单词',exact:true})).toBeEnabled()
  await detail.getByRole('button',{name:'关闭',exact:true}).click()
  await results.getByRole('button',{name:'取消收藏 evidence',exact:true}).click()
  await expect(results.getByRole('button',{name:'收藏 evidence',exact:true})).toBeEnabled()
  await results.getByRole('button',{name:'收藏 evidence',exact:true}).click()
  await expect(results.getByRole('button',{name:'取消收藏 evidence',exact:true})).toBeEnabled()
  await page.getByRole('link',{name:'映语资料库',exact:true}).click()
  const sidebar=page.getByRole('complementary',{name:'资源导航',exact:true})
  await sidebar.getByRole('link',{name:'收藏夹',exact:true}).click()
  await page.getByRole('tab',{name:'单词',exact:true}).click()
  const saved=page.getByRole('button',{name:'evidence',exact:true})
  await expect(saved).toBeVisible()
  const personalSearch=page.getByRole('textbox',{name:'搜索收藏'})
  await personalSearch.fill('not in the test wordbook')
  await expect(page.getByRole('heading',{name:'没有匹配的单词'})).toBeVisible()
  await personalSearch.fill('evidence')
  await expect(saved).toBeVisible()
})

test('study overview exposes favorite, download and directory navigation and layout applies without resetting playback', async ({page}, info) => {
  await register(page)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'新建文件夹'}).click()
  await page.getByLabel('文件夹名称').fill('另一目录')
  await page.getByRole('button',{name:'创建',exact:true}).click()
  const file = makeVideo(info)
  await uploadMedia(page,file)
  const firstVideo = page.url()
  const video = page.getByLabel('学习视频',{exact:true})
  await expect.poll(() => video.evaluate(el => (el as HTMLVideoElement).readyState)).toBeGreaterThan(0)
  await page.getByRole('button',{name:'前进 5 秒'}).click()
  await page.getByRole('tab',{name:'简介',exact:true}).click()
  const favorite = page.getByRole('button',{name:'收藏视频',exact:true})
  const downloadLink = page.getByRole('link',{name:'下载原文件'})
  await expect(downloadLink).toHaveAttribute('href',/download=true/)
  const pendingDownload = page.waitForEvent('download')
  await downloadLink.click()
  const downloaded = await pendingDownload
  expect(downloaded.suggestedFilename()).toBe('learning-sample.mp4')
  expect(await downloaded.failure()).toBeNull()
  await page.getByText('更多信息',{exact:true}).click()
  await expect(page.getByText('文件大小',{exact:true})).toBeVisible()
  await page.getByRole('button',{name:'编辑视频备注'}).click()
  await page.getByRole('textbox',{name:'视频备注'}).fill('工作台视频备注')
  await page.getByRole('button',{name:'保存备注'}).click()
  await expect(page.getByText('工作台视频备注',{exact:true})).toBeVisible()
  await expect(page.getByRole('link',{name:/learning-sample/})).toHaveAttribute('aria-current','page')
  await favorite.click()
  await expect(favorite).toHaveAttribute('aria-pressed','true')
  await choose(page,'查看目录视频','另一目录')
  await expect(page.getByRole('region',{name:'目录中的视频'})).toContainText('这个目录暂无可播放资源。')
  const folderPath = page.getByRole('navigation',{name:'目录视频路径'})
  await expect(folderPath.getByRole('combobox',{name:'查看目录视频'})).toHaveText('另一目录')
  await folderPath.getByRole('button',{name:'我的资料库',exact:true}).click()
  await expect(page.getByRole('link',{name:/learning-sample/})).toHaveAttribute('aria-current','page')
  await expect.poll(() => video.evaluate(el => (el as HTMLVideoElement).currentTime)).toBeCloseTo(5,1)
  await page.getByRole('button',{name:'更改布局'}).click()
  const layout = page.getByRole('dialog',{name:'更改布局'})
  await layout.getByRole('button',{name:'侧栏放在左侧'}).click()
  await layout.getByRole('button',{name:'取消',exact:true}).click()
  await expect(page.locator('.study-board')).not.toHaveClass(/captions-left/)
  await page.getByRole('button',{name:'更改布局'}).click()
  await layout.getByRole('button',{name:'侧栏放在左侧'}).click()
  await layout.getByRole('button',{name:'应用布局'}).click()
  await expect(page.locator('.study-board')).toHaveClass(/captions-left/)
  await expect.poll(() => video.evaluate(el => (el as HTMLVideoElement).currentTime)).toBeCloseTo(5,1)
  await page.getByRole('button',{name:'工作台全屏',exact:true}).click()
  await expect(page.locator('.study-page')).toHaveClass(/is-study-fullscreen/)
  await expect(page.getByRole('navigation',{name:'主导航'})).toBeHidden()
  await page.keyboard.press('Escape')
  await expect(page.locator('.study-page')).not.toHaveClass(/is-study-fullscreen/)
  await expect.poll(() => video.evaluate(el => (el as HTMLVideoElement).currentTime)).toBeCloseTo(5,1)
  await page.reload()
  await expect(page.locator('.study-board')).toHaveClass(/captions-left/)
  await page.getByRole('tab',{name:'简介',exact:true}).click()
  await expect(favorite).toHaveAttribute('aria-pressed','true')
  await expect(page.getByText('工作台视频备注',{exact:true})).toBeVisible()
  await page.goto('/library')
  await page.getByRole('button',{name:'另一目录',exact:true}).click()
  await uploadMedia(page,file,'related-lesson.mp4')
  const nextVideo = page.url()
  expect(nextVideo).not.toBe(firstVideo)
  await page.goto(firstVideo)
  await page.getByRole('tab',{name:'简介',exact:true}).click()
  await choose(page,'查看目录视频','另一目录')
  await page.getByRole('region',{name:'目录中的视频'}).getByRole('link',{name:/related-lesson/}).click()
  await expect(page).toHaveURL(nextVideo)
  await expect.poll(() => video.evaluate(el => (el as HTMLVideoElement).currentTime)).toBe(0)
  await page.getByRole('button',{name:'导入字幕',exact:true}).first().click()
  await expect(page.getByRole('dialog',{name:'导入字幕',exact:true})).toBeVisible()
  await page.goBack()
  await expect(page).toHaveURL(firstVideo)
  await expect(page.getByRole('dialog',{name:'导入字幕',exact:true})).toHaveCount(0)
  await expect(page.getByRole('heading',{name:'learning-sample.mp4',exact:true})).toBeVisible()
  await page.goForward()
  await expect(page).toHaveURL(nextVideo)
  await page.setViewportSize({width:390,height:844})
  const sidebar = page.getByRole('tablist',{name:'视频工作台页面'})
  await expect(sidebar).toBeVisible()
  expect((await sidebar.boundingBox())!.y).toBeGreaterThan((await video.boundingBox())!.y)
})

for (const format of ['mp4','mkv']) test(format+' agent recognition validates real frame requests, persists evidence and counts provider tokens', async ({ page }, testInfo) => {
  const fixture = process.env.AGENT_VISION_FIXTURE_URL
  test.skip(!fixture, 'Requires the isolated multimodal provider fixture.')
  await register(page)
  const csrf = (await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers = { [csrf.headerName]: csrf.token }
  async function post(path: string, data: unknown, extra: Record<string,string> = {}) {
    const result = await page.request.post('/api/v1'+path,{headers:{...headers,...extra},data})
    expect(result.ok(),await result.text()).toBe(true)
    return (await result.json()).data
  }

  const provider = await post('/ai/providers',{
    name:'本机视觉短测',providerType:'OLLAMA',apiProtocol:'OPENAI_COMPATIBLE',baseUrl:fixture,timeoutMs:30000,
  })
  const model = await post('/ai/providers/'+provider.id+'/models',{
    modelIdentifier:'fixture-vision',displayName:'视觉模型',capabilities:['TEXT','VISION'],enabled:true,
  })
  const shortTest = await post('/ai/providers/'+provider.id+'/test',{modelId:model.id,purpose:'AGENT'})
  expect(shortTest.message).toContain('已通过图片')

  const file = testInfo.outputPath('agent-sample.'+format)
  execFileSync('ffmpeg', ['-v','error','-y','-f','lavfi','-i','color=c=0x263a4d:size=640x360:rate=20',
    '-vf','drawtext=text=Practice makes progress:fontsize=32:fontcolor=white:x=(w-tw)/2:y=h*0.8',
    '-t','6','-c:v','libx264','-pix_fmt','yuv420p','-movflags','+faststart',file])
  await uploadMedia(page,readFileSync(file),'agent-sample.'+format,format==='mkv' ? 'video/x-matroska' : 'video/mp4')
  const video = page.url().split('/').at(-1)
  const created = await post('/videos/'+video+'/recognitions',{
    mode:'ASR_OCR',learningLanguage:'en',nativeLanguage:'zh-CN',startMs:1000,endMs:5000,
    options:{engine:'AGENT',agentStrength:'PRECISE',agentModelId:model.id,agentTranslate:'true'},
  },{'Idempotency-Key':'agent-recognition-e2e'})
  const taskDetail = async (id: string) => (await (await page.request.get('/api/v1/tasks/' + id)).json()).data
  await expect.poll(async () => (await taskDetail(created.taskId)).status,{timeout:45000}).toBe('SUCCEEDED')
  const track = (await (await page.request.get('/api/v1/subtitle-tracks/'+created.trackId+'/segments')).json()).data
  expect(track.items).toHaveLength(1)
  expect(track.items[0]).toMatchObject({
    learningText:'Practice makes progress',nativeText:'熟能生巧',speaker:'身份未明',
    metadata:{agent:{profile:'PRECISE'}},
  })
  expect(track.items[0].evidenceRefs).not.toHaveLength(0)
  expect(track.items[0].startMs).toBeGreaterThanOrEqual(1000)
  expect(track.items[0].endMs).toBeLessThanOrEqual(5000)
  await page.reload()
  await expect(page.getByText('待核实',{exact:true})).toHaveCount(0)
  await page.goto('/settings/ai?view=usage')
  const usage = page.getByRole('row',{name:/fixture-vision/})
  await expect(usage).toBeVisible()
  const stats = (await (await page.request.get('/api/v1/ai/model-usage?days=7')).json()).data
  expect(stats.requests).toBeGreaterThanOrEqual(3)
  expect(stats.measuredRequests).toBe(stats.requests)
  expect(stats.totalTokens).toBe(stats.requests*150)

  const slowModel = await post('/ai/providers/'+provider.id+'/models',{
    modelIdentifier:'fixture-vision-slow',displayName:'慢速基座',capabilities:['TEXT','VISION'],enabled:true,
  })
  const tracks = (await (await page.request.get('/api/v1/videos/'+video+'/subtitle-tracks')).json()).data
  const previous = tracks.find((item: {id:string}) => item.id===created.trackId)
  await page.goto('/study/'+video)
  const slow = await post('/videos/'+video+'/recognitions',{
    mode:'ASR_OCR',learningLanguage:'en',nativeLanguage:'en',startMs:1000,endMs:5000,
    options:{engine:'AGENT',agentStrength:'FAST',agentModelId:slowModel.id,replaceTrackId:previous.id,replaceRevision:String(previous.revision)},
  },{'Idempotency-Key':'agent-recognition-e2e-stop'})
  await page.reload()
  await expect.poll(async () => (await taskDetail(slow.taskId)).stage).toBe('AGENT_RECOGNITION')
  await page.getByRole('button',{name:'识别进度',exact:true}).click()
  const progress = page.getByRole('dialog',{name:'字幕识别进度'})
  await expect(progress).toContainText('正在整理字幕与人物对白')
  await progress.getByRole('button',{name:'停止识别'}).click()
  await page.getByRole('dialog',{name:'停止字幕识别？'}).getByRole('button',{name:'确认停止'}).click()
  await expect.poll(async () => (await taskDetail(slow.taskId)).status,{timeout:5000}).toBe('CANCELLED')
  await expect(page.getByRole('dialog')).toHaveCount(0)
})


test('folder appearance persists across views and can be reset', async ({page}) => {
  await register(page)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'新建文件夹',exact:true}).click()
  const create = page.getByRole('dialog',{name:'新建文件夹'})
  await create.getByLabel('文件夹名称').fill('自定义资料')
  await create.getByRole('button',{name:'影片',exact:true}).click()
  await create.getByRole('button',{name:'松绿',exact:true}).click()
  await create.getByRole('button',{name:'创建',exact:true}).click()

  await page.getByRole('button',{name:'详细视图'}).click()
  const row = page.getByRole('row').filter({hasText:'自定义资料'})
  await expect(row.locator('.folder-glyph')).toHaveAttribute('data-icon','film')
  await expect(row.locator('.folder-glyph')).toHaveCSS('background-color','rgba(0, 0, 0, 0)')
  await expect(row.locator('.folder-glyph > svg').first()).toHaveCSS('fill','rgb(25, 134, 117)')
  await row.locator('.table-title').click({button:'right'})
  await page.getByRole('button',{name:'自定义外观…'}).click()
  const appearance = page.getByRole('dialog',{name:'自定义文件夹'})
  await appearance.getByRole('button',{name:'自定义符号'}).click()
  await appearance.getByLabel('输入一个符号或表情').fill('🎬')
  await appearance.getByLabel('自选颜色',{exact:true}).fill('#4a35dc')
  await appearance.getByRole('button',{name:'保存',exact:true}).click()
  await expect(row.locator('.folder-glyph')).toHaveAttribute('data-icon','symbol:🎬')
  await page.reload()
  await expect(row.locator('.folder-glyph')).toHaveAttribute('data-color','#4A35DC')
  const sidebar = page.getByRole('link',{name:'自定义资料',exact:true})
  await expect(sidebar.locator('.folder-glyph')).toHaveAttribute('data-icon','symbol:🎬')
  await page.getByRole('button',{name:'图标视图'}).click()
  const card = page.getByRole('button',{name:'自定义资料',exact:true})
  await expect(card.locator('.folder-thumbnail')).toHaveCSS('background-color','rgba(0, 0, 0, 0)')
  await expect(card.locator('.folder-glyph')).toHaveAttribute('data-color','#4A35DC')
  await card.click({button:'right'})
  await page.getByRole('button',{name:'自定义外观…'}).click()
  await appearance.getByRole('button',{name:'恢复默认'}).click()
  await appearance.getByRole('button',{name:'保存',exact:true}).click()
  await expect(card.locator('.folder-glyph')).toHaveAttribute('data-icon','folder')
  await expect(card.locator('.folder-glyph')).not.toHaveAttribute('data-color','#4A35DC')
})


test('a scrolling file list stays above the entire upload footer', async ({page}) => {
  await register(page)
  await page.setViewportSize({width:1070,height:515})
  await page.getByLabel('上传资源',{exact:true}).setInputFiles(Array.from({length:25},(_,i)=>({
    name:'lesson-'+i+'.mp4',mimeType:'video/mp4',buffer:Buffer.from('fixture'),
  })))
  const dialog=page.getByRole('dialog',{name:'上传资源'})
  const footer=dialog.locator('.dialog-footer-bar')
  await expect(footer).toBeVisible()
  const initial=await footer.boundingBox()
  const body=dialog.locator('.dialog-body')
  expect(await body.evaluate(el=>{ el.scrollTop=330; return el.scrollTop })).toBeGreaterThan(0)
  expect(await footer.boundingBox()).toEqual(initial)
  expect(await dialog.evaluate(element=>{
    const bar=element.querySelector('.dialog-footer-bar')!
    const rect=bar.getBoundingClientRect()
    return element.querySelector('.dialog-body')!.getBoundingClientRect().bottom<=rect.top+1 &&
      Math.abs(rect.bottom-element.getBoundingClientRect().bottom)<=2 &&
      [rect.left+4,rect.right-4].every(x=>bar.contains(document.elementFromPoint(x,rect.bottom-6)))
  })).toBe(true)
  await dialog.getByRole('button',{name:'取消'}).click()
})

test('upload dialog follows its batch, continues in the background and releases stopped reservations', async ({page}, testInfo) => {
  await register(page)
  const file = makeVideo(testInfo)
  const dialog = page.getByRole('dialog',{name:'上传资源'})
  const backgroundGate = Promise.withResolvers<void>()
  const stoppingGate = Promise.withResolvers<void>()
  const firstChunk = Promise.withResolvers<void>()
  const reservation = Promise.withResolvers<string>()
  const requested = new Set<string>()
  let firstUploadId = ''

  await page.route('**/api/v1/uploads/limits',async route => {
    const response = await route.fetch()
    const body = await response.json()
    await route.fulfill({response,json:{...body,data:{...body.data,fileConcurrency:2}}})
  })
  await page.route('**/api/v1/uploads',async route => {
    if (route.request().method() !== 'POST') return route.continue()
    const name = route.request().postDataJSON().filename
    requested.add(name)
    const response = await route.fetch()
    const {data} = await response.json()
    if (name === 'background.mp4') firstUploadId = data.uploadId
    if (name === 'stop-active.mp4') {
      reservation.resolve(data.uploadId)
      await stoppingGate.promise
    }
    await route.fulfill({response})
  })
  await page.route('**/api/v1/uploads/*/parts/*',async route => {
    if (route.request().url().includes('/uploads/'+firstUploadId+'/parts/')) {
      firstChunk.resolve()
      await backgroundGate.promise
    }
    await route.continue()
  })

  async function start(names: string[]) {
    await page.getByLabel('上传资源',{exact:true}).setInputFiles(names.map(name => ({name,mimeType:'video/mp4',buffer:file})))
    await dialog.getByRole('button',{name:'开始上传',exact:true}).click()
  }

  try {
    await start(['background.mp4'])
    await firstChunk.promise
    await expect(dialog.locator('.dialog-footer-bar').getByRole('button',{name:'关闭（后台上传）'})).toBeVisible()
    await expect(dialog.getByRole('progressbar',{name:'本次上传进度'})).toHaveAttribute('value','0')
    await dialog.getByRole('button',{name:'关闭（后台上传）'}).click()
    await expect(dialog).toHaveCount(0)

    await start(['stop-active.mp4','stop-waiting.mp4'])
    const stoppedId = await reservation.promise
    const stopped = page.waitForResponse(response => response.request().method()==='DELETE' && response.url().endsWith('/uploads/'+stoppedId))
    await expect(dialog.getByText('background.mp4',{exact:true})).toHaveCount(0)
    await expect(dialog.getByText(/等待上传/)).toBeVisible()
    await dialog.getByRole('button',{name:'停止上传'}).click()
    await expect(dialog.getByRole('status')).toHaveText('正在停止上传…')
    stoppingGate.resolve()
    expect((await stopped).status()).toBe(204)
    await expect(dialog.getByRole('status')).toHaveText('上传已停止')
    await expect(dialog.getByText(/已取消/)).toHaveCount(2)
    expect(requested.has('stop-waiting.mp4')).toBe(false)
    await dialog.getByRole('button',{name:'关闭进度'}).click()
    await expect(dialog).toHaveCount(0)

    backgroundGate.resolve()
    const video = page.getByRole('row').filter({hasText:'background.mp4'})
    await expect(video).toBeVisible({timeout:35000})
    await expect(video.getByText(/等待处理|处理中|处理失败/)).toHaveCount(0,{timeout:35000})
  } finally {
    stoppingGate.resolve()
    backgroundGate.resolve()
  }
})

test('persistent video quiz groups favorites by origin, syncs edits, handles retries and feeds plans',async({page,browser},info)=>{
  await page.setViewportSize({width:1360,height:820})
  const media=makeVideo(info)
  await register(page)
  const {headerName, token}=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const headers={[headerName]:token}
  async function study(title:string) {
    await uploadMedia(page,media,title)
    const id=page.url().split('/').pop()!
    await page.goto('/library')
    const saved=await page.request.put('/api/v1/videos/'+id+'/study-progress',{headers,data:{positionMs:3000,completed:false}})
    expect(saved.ok()).toBeTruthy()
    return id
  }
  const first=await study('01 · Along the coast.mp4')
  const second=await study('02 · At the harbor.mp4')
  const save=async(videoId:string,lemma:string,customDefinition:string,learningText:string,nativeText:string,startMs=1000)=>{
    const r=await page.request.post('/api/v1/wordbook',{headers,data:{
      lemma,language:'en',customDefinition,context:{videoId,startMs,learningText,nativeText}
    }})
    expect(r.ok(),await r.text()).toBeTruthy()
    return (await r.json()).data
  }
  await save(first,'coast','海岸','Follow the coast.','沿着海岸走。')
  await save(first,'coast','海岸','The coast is clear.','周围没有人。',4000)
  await save(second,'coast','海岸','We can see the coast.','能看见海岸了。')
  await save(first,'set out','出发','We set out at noon.','我们中午出发。')
  const harbor=await save(first,'harbor','港口','There is a harbor.','这里有一个港口。')
  const path='/api/v1/practice/videos/'+first
  const read=async()=> (await (await page.request.get(path)).json()).data.items
  const other=await browser.newPage()
  try{
    await register(other)
    expect((await other.request.get(path)).status()).toBe(404)
  }finally{await other.close()}
  const items=await read()
  expect(items).toHaveLength(3)
  const coast=items.find((i:any)=>i.prompt==='coast')
  expect(coast.examples.map((e:any)=>e.learningText).sort()).toEqual(['Follow the coast.','The coast is clear.'])
  await page.goto('/recent')
  const link=page.locator('article').filter({hasText:'Along the coast'}).locator('.test-link')
  await expect(link).toContainText('3')
  await expect(page.locator('article').filter({hasText:'At the harbor'}).locator('.test-link')).toContainText('1')
  await expect(page.locator('.recent-page h2')).toHaveText('今天')
  await page.screenshot({path:info.outputPath('recent-grid.png'),animations:'disabled'})
  await page.getByRole('button',{name:'列表',exact:true}).click()
  await page.reload()
  await expect(page.locator('.rows article')).toHaveCount(2)
  await page.screenshot({path:info.outputPath('recent-list.png'),animations:'disabled'})
  await link.click()
  await page.getByRole('button',{name:'短语',exact:true}).click()
  await expect(page.locator('.question h2')).toHaveText('set out')
  await page.getByRole('button',{name:'单词',exact:true}).click()
  await page.getByRole('button',{name:'单选题',exact:true}).click()
  await page.locator('.catalog summary').click()
  await page.locator('.catalog button').filter({hasText:'coast'}).click()
  await expect(page.locator('.choices button')).toHaveCount(2)
  await page.locator('.choices button').filter({hasText:'港口'}).click()
  await expect(page.locator('.question small').first()).toContainText('本次答错')
  await expect(page.locator('.source')).toContainText('沿着海岸走。')
  await expect(page.locator('.source')).not.toContainText('能看见海岸了。')
  await expect(page.locator('.video-test .progress-line')).toContainText('已完成 50%')
  await page.screenshot({path:info.outputPath('choice.png'),animations:'disabled'})
  for(const viewport of [{width:320,height:700},{width:740,height:375},{width:850,height:1000}]){
    await page.setViewportSize(viewport)
    await expect.poll(()=>page.locator('main').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
    await expect.poll(()=>page.locator('.video-test').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
    await expect(page.getByRole('button',{name:'下一题',exact:true})).toBeEnabled()
    if (viewport.width===320) await page.screenshot({path:info.outputPath('compact-quiz.png'),animations:'disabled'})
  }
  await page.setViewportSize({width:1360,height:820})
  const data={key:coast.key,previous:(await read()).find((i:any)=>i.key===coast.key).progress.id,attempt:'a'.repeat(32),response:'known'}
  const post=(data:object)=>page.request.post(path+'/answers',{headers,data})
  const answer=await post(data)
  expect(answer.ok(),await answer.text()).toBeTruthy()
  expect((await (await post(data)).json()).data.id).toBe((await answer.json()).data.id)
  expect((await post({...data,attempt:'b'.repeat(32)})).status()).toBe(409)
  expect((await page.request.delete('/api/v1/wordbook/'+harbor.id,{headers})).ok()).toBeTruthy()
  const stale=await post({key:'w:'+harbor.id,attempt:'c'.repeat(32),response:'known'})
  expect([404,409]).toContain(stale.status())
  await page.getByRole('button',{name:'刷新收藏'}).click()
  await expect(page.getByRole('button',{name:'全部 2'})).toBeVisible()
  await page.goto('/plans')
  await expect(page.locator('.trend')).toBeVisible()
  await expect(page.locator('.more table tbody tr').first()).toContainText('1 / 1')
  await expect(page.locator('.more table tbody tr').first()).toContainText('0 / 1')
  await page.getByRole('button',{name:'自测次数'}).click()
  await expect(page.locator('.trend .summary strong')).toHaveText('2 次')
  await page.getByRole('button',{name:'30 天',exact:true}).click()
  await expect(page.locator('.bars button')).toHaveCount(30)
  await page.getByRole('button',{name:'图表设置'}).click()
  await page.getByLabel('按星期看学习时长').check()
  await page.keyboard.press('Escape')
  await page.setViewportSize({width:1536,height:1150})
  await expect(page.locator('.weekday')).toHaveCount(7)
  await page.screenshot({path:info.outputPath('plans.png'),animations:'disabled'})

  // A manually composed paper also needs the exact selected origin, even after a reload.
  const draw=await page.request.post('/api/v1/practice/rounds/draw',{headers,data:{
    title:'海岸词汇',judgeMode:'AFTER_SUBMIT',requested:1,settings:{
      sources:['FAVORITE_WORDS'],videoIds:[second],topicCodes:[],levelCodes:[],favoritesOnly:true,
      modes:['self'],quotas:{self:1}
    }
  }})
  expect(draw.ok(),await draw.text()).toBeTruthy()
  const round=(await draw.json()).data
  expect(round.questions[0].item.origin).toMatchObject({videoId:second,learningText:'We can see the coast.',nativeText:'能看见海岸了。'})
  await page.goto('/practice?round='+round.summary.id)
  await expect(page.locator('.progress-line')).toContainText('已完成 0%')
  await page.getByRole('button',{name:'单词详情',exact:true}).first().click()
  await expect(page.getByRole('dialog',{name:'单词详情'})).toContainText(/coast/i)
  await page.keyboard.press('Escape')
  await page.getByRole('button',{name:'认识',exact:true}).first().click()
  await expect(page.locator('.progress-line')).toContainText('已完成 100%')
  await page.screenshot({path:info.outputPath('paper.png'),animations:'disabled'})
  const origin=page.locator('.practice-answer .contexts').first()
  await expect(origin).toContainText('能看见海岸了。')
  await origin.locator('summary').click()
  await expect(origin).toContainText('Follow the coast.')
  await expect(origin).toContainText('The coast is clear.')
})

test('recent groups are disjoint and remain usable in compact and dark layouts',async({page},info)=>{
  const offsets=[0,0,1,2,4,12,32]
  const titles=['A day by the sea','A short walk','Shadowing · Finding time','An afternoon in town','The English corner','Long-distance travel','A quiet evening']
  const colors=['#275671','#406852','#835643','#544477','#605335','#303958','#343434']
  const items=offsets.map((offset,i)=>{
    const date=new Date()
    date.setDate(date.getDate()-offset)
    date.setHours(19-i,20,0)
    const cover='<svg xmlns="http://www.w3.org/2000/svg" width="420" height="236"><rect width="420" height="236" fill="'+colors[i]+'"/><text x="30" y="63" fill="white" font-family="Arial" font-size="16">ENGLISH  /  0'+(i+1)+'</text><text x="30" y="137" fill="white" font-family="Georgia" font-style="italic" font-size="28">'+titles[i].split(' · ').pop()+'</text></svg>'
    return {title:titles[i]+'.mp4',videoId:String(i+1),mediaKind:'VIDEO',durationMs:i?1200000:0,
      positionMs:(i+1)*118000,practiceCount:i*3+2,coverUrl:'data:image/svg+xml,'+encodeURIComponent(cover),lastStudiedAt:date.toISOString()}
  })
  const data:Record<string,unknown>={
    'users/me':{id:'1',username:'practice',nickname:'practice'},'users/me/preferences':{preferences:{},layout:{}},
    'folders/tree':{rootId:'1',items:[]},'study/recent':{items,total:items.length},tasks:{items:[],total:0}
  }
  await page.route('**/api/v1/**',route=>route.fulfill({json:{data:data[new URL(route.request().url()).pathname.slice(8)]??[]}}))
  await page.setViewportSize({width:1310,height:930})
  await page.goto('/recent')
  const root=page.locator('.recent-page')
  await expect(root.locator('h2')).toHaveText(['今天','昨天','三天内','七天内','30 天内','更早'])
  await expect(root.locator('article')).toHaveCount(items.length)
  await expect(root.locator('article').first().locator('progress')).toHaveCount(0)
  await page.screenshot({path:info.outputPath('calendar-grid.png'),animations:'disabled'})
  await root.getByRole('button',{name:'列表',exact:true}).click()
  await page.screenshot({path:info.outputPath('calendar-list.png'),animations:'disabled'})
  await page.emulateMedia({colorScheme:'dark'})
  for(const viewport of [{width:320,height:665},{width:736,height:368},{width:820,height:1180}]){
    await page.setViewportSize(viewport)
    for(const name of ['列表','卡片']){
      await root.getByRole('button',{name,exact:true}).click()
      await expect.poll(()=>root.evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
      await expect(root.locator('.test-link').last()).toHaveAttribute('aria-haspopup','dialog')
    }
  }
})
