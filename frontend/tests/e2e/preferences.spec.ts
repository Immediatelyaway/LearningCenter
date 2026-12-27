import { expect, test, type Page } from '@playwright/test'
import { accountPreferences } from './quickSetup'

const password = 'local-browser-test-password'

async function register(page: Page) {
  const username = 'prefs_' + Date.now().toString(36) + Math.floor(Math.random()*1000)
  await page.goto('/register')
  await page.getByLabel('用户名', { exact:true }).fill(username)
  await page.getByLabel('邮箱', { exact:true }).fill(username+'@example.test')
  await page.getByLabel('密码', { exact:true }).fill(password)
  await page.getByRole('button', { name:'创建账户', exact:true }).click()
  await page.getByRole('button', { name:'快速设置', exact:true }).click()
  await expect(page.getByRole('dialog', { name:'快速设置', exact:true })).toBeVisible()
  return username
}

async function select(page: Page, label: string, value: string) {
  await page.getByRole('combobox', { name:label, exact:true }).click()
  await page.getByRole('option', { name:value, exact:true }).click()
}

test('new accounts can save the quick setup and reuse learning preferences', async ({ page }) => {
  await register(page)
  const modal = page.getByRole('dialog', { name:'快速设置', exact:true })
  expect((await accountPreferences(page)).accentColor).toBe('#000000')
  await expect(modal.getByRole('combobox', { name:'强调色', exact:true })).toHaveText('黑色')
  await select(page,'外观','深色')
  await select(page,'强调色','松绿')
  await select(page,'字幕源语言','日本語')
  await select(page,'翻译目标语言','English')
  await modal.getByRole('checkbox', { name:'六级', exact:true }).check()
  await modal.getByRole('checkbox', { name:'雅思', exact:true }).check()
  await modal.getByRole('button', { name:'保存并继续', exact:true }).click()
  await expect(modal).toHaveCount(0)
  await expect(page.locator('html')).toHaveAttribute('data-theme','dark')
  expect(await accountPreferences(page)).toMatchObject({
    accentColor:'#08785d', theme:'dark',
    preferences:{ quickSetupPending:false, recognitionSourceLanguage:'ja', translationTargetLanguage:'en', studyLevelCodes:['CET6','IELTS'] },
  })
  await page.reload()
  await expect(page.getByRole('heading', { name:'我的资料库' })).toBeVisible()
  await expect(modal).toHaveCount(0)

  await page.route('**/api/v1/agent/models', route=>route.fulfill({ json:{ data:{ items:[
    { id:'31', name:'文本模型', provider:'示例源', label:'文本模型', vision:false },
    { id:'32', name:'视觉模型', provider:'示例源', label:'视觉模型', vision:true },
  ] } } }))
  await page.goto('/settings/general')
  await expect(page.getByRole('combobox',{ name:'字幕源语言', exact:true })).toHaveText('日本語')
  await expect(page.getByRole('combobox',{ name:'翻译目标语言', exact:true })).toHaveText('English')
  await select(page,'智能体对话模型','文本模型')
  await select(page,'字幕识别基座模型','视觉模型')
  await select(page,'音频识别基座模型','文本模型')
  await select(page,'新聊天默认思考强度','精细')
  await page.getByRole('button',{ name:'保存识别与学习默认项', exact:true }).click()
  await expect.poll(async()=> (await accountPreferences(page)).preferences).toMatchObject({ agentModelId:'31', recognitionModelId:'32', audioRecognitionModelId:'31', agentStrength:'PRECISE' })
  await page.reload()
  await expect(page.getByRole('combobox',{ name:'智能体对话模型', exact:true })).toHaveText('文本模型')

  await select(page,'默认播放音量','30%')
  await page.getByRole('checkbox',{name:'从上次位置继续播放',exact:true}).uncheck()
  await page.getByRole('button',{name:'保存学习偏好',exact:true}).click()
  await page.getByRole('spinbutton',{name:'默认题数',exact:true}).fill('18')
  await page.getByRole('button',{name:'保存自测默认设置',exact:true}).click()
  await expect.poll(async()=> (await accountPreferences(page)).preferences).toMatchObject({
    playbackVolume:30, resumePlayback:false, practiceQuestionCount:18,
  })
  await page.getByRole('navigation',{ name:'主导航', exact:true }).getByRole('link',{ name:'自我检测', exact:true }).click()
  await expect(page.getByRole('checkbox',{name:'仅收藏'})).toBeChecked()
  await page.getByRole('checkbox',{name:'仅收藏'}).uncheck()
  await expect(page.getByRole('spinbutton',{name:'题目数量',exact:true})).toBeEnabled()
  await expect(page.getByText('判题方式')).toHaveCount(0)
  await page.getByText('抽题范围',{exact:true}).click()
  await page.getByRole('button',{name:/^选择级别/}).click()
  const levels=page.getByRole('dialog',{name:'选择级别',exact:true})
  await expect(levels.getByRole('checkbox',{name:/六级/})).toBeChecked()
  await expect(levels.getByRole('checkbox',{name:'雅思',exact:true})).toBeChecked()
  await levels.getByRole('button',{name:'关闭',exact:true}).click()
  await page.goto('/settings/appearance')
  await page.getByRole('button',{name:'恢复默认外观和布局',exact:true}).click()
  await expect(page.getByRole('button',{name:'黑色',exact:true})).toHaveAttribute('aria-pressed','true')
  expect((await accountPreferences(page)).preferences).toMatchObject({ studyLevelCodes:['CET6','IELTS'], agentModelId:'31' })
})

test('closing quick setup discards its draft and stays dismissed after sign-in', async ({ page }) => {
  const username = await register(page)
  const modal = page.getByRole('dialog', { name:'快速设置', exact:true })
  await select(page,'字幕源语言','Français')
  await modal.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(modal).toHaveCount(0)
  await expect.poll(async()=> (await accountPreferences(page)).preferences.quickSetupPending).toBe(false)
  expect((await accountPreferences(page)).preferences.recognitionSourceLanguage).toBeUndefined()
  await page.getByRole('button',{name:'账户菜单',exact:true}).click()
  await page.getByRole('button',{name:'退出登录',exact:true}).click()
  await expect(page).toHaveURL(/\/login/)
  await page.getByLabel('邮箱或用户名',{exact:true}).fill(username)
  await page.getByLabel('密码',{exact:true}).fill(password)
  await page.getByRole('button',{name:'登录',exact:true}).click()
  await expect(page.getByRole('heading',{name:'我的资料库'})).toBeVisible()
  await expect(modal).toHaveCount(0)
})

test('interface font defaults to 16px and preserves an explicit size until reset', async ({page})=>{
  await register(page)
  await page.getByRole('dialog',{name:'快速设置'}).getByRole('button',{name:'关闭',exact:true}).click()
  await expect.poll(async()=> (await accountPreferences(page)).preferences.quickSetupPending).toBe(false)
  await page.goto('/settings/appearance')
  const size=page.getByRole('combobox',{name:'界面字号'})
  await expect(size).toHaveText('16 px')
  await expect(page.locator('html')).toHaveCSS('font-size','16px')
  await select(page,'界面字号','14 px')
  await expect.poll(async()=> (await accountPreferences(page)).preferences.fontSize).toBe(14)
  await page.reload()
  await expect(size).toHaveText('14 px')
  await expect(page.locator('html')).toHaveCSS('font-size','14px')
  await page.getByRole('button',{name:'恢复默认外观和布局'}).click()
  await expect(size).toHaveText('16 px')
  await expect(page.locator('html')).toHaveCSS('font-size','16px')
})
