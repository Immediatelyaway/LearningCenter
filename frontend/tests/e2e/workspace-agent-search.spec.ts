import { expect, test } from '@playwright/test'
import { skipQuickSetup } from './quickSetup'

test('chat search opens separately, finds message text and supports keyboard navigation', async ({page}) => {
  const username = 'search_'+Date.now()+'_'+Math.floor(Math.random()*9999)
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('邮箱',{exact:true}).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await expect(page.getByRole('heading',{name:'我的资料库'})).toBeVisible()

  const store = { approval:'CHANGES', favorited:false, updatedAt:'2026-12-08T00:00:00Z', busy:false }
  const remoteOnly = {...store,id:'41',title:'课堂片段',groupId:'7'}
  const other = {...store,id:'42',title:'发音练习'}
  await page.route('**/api/v1/agent/**', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/groups')) return route.fulfill({json:[{id:'7',name:'英语短片'}]})
    if (url.pathname.endsWith('/models')) return route.fulfill({json:{items:[]}})
    if (url.pathname.endsWith('/chats/41')) return route.fulfill({json:{chat:remoteOnly,messages:[]}})
    const term = url.searchParams.get('q')
    return route.fulfill({json:!term ? [remoteOnly,other] : term==='特别的字幕句子' ? [remoteOnly] : []})
  })

  await page.getByRole('link',{name:'智能体',exact:true}).click()
  const sidebar = page.getByRole('navigation',{name:'聊天记录'})
  const launch = sidebar.getByRole('button',{name:'搜索聊天'})
  await expect(sidebar.getByRole('searchbox')).toHaveCount(0)
  await launch.click()
  const dialog = page.getByRole('dialog',{name:'搜索聊天'})
  const input = dialog.getByRole('searchbox',{name:'搜索聊天'})
  await expect(input).toBeFocused()
  const response = page.waitForResponse(result => new URL(result.url()).searchParams.get('q')==='特别的字幕句子')
  await input.fill('特别的字幕句子')
  await response
  const result = dialog.getByRole('link',{name:'课堂片段 英语短片'})
  await expect(result).toBeVisible()
  await expect(dialog.getByRole('link',{name:'发音练习'})).toHaveCount(0)
  await input.press('Escape')
  await expect(dialog).toHaveCount(0)
  await expect(launch).toBeFocused()
  await expect(sidebar.getByRole('link',{name:'发音练习'})).toBeVisible()

  await page.keyboard.press('Control+k')
  await expect(input).toHaveValue('')
  await input.press('ArrowDown')
  await expect(result).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/\/agent\/41$/)
  await expect(dialog).toHaveCount(0)
})
