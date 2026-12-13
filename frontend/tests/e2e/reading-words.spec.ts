import { expect, test } from '@playwright/test'
import { skipQuickSetup } from './quickSetup'

test('the word tab shows only favorites found in this document and lookup stays in a popover',async({page})=>{
  await page.setViewportSize({width:1440,height:900})
  const user='docindex'+Date.now()
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(user)
  await page.getByLabel('邮箱',{exact:true}).fill(user+'@example.test')
  await page.locator('[autocomplete=new-password]').fill('reading-test-password')
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  await button('创建账户').click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)

  // Both words were saved outside the reader. Only the inflection of "challenge"
  // appears in the document. "art" must not match the substring in "article".
  const {data:csrf}=await (await page.request.get('/api/v1/auth/csrf')).json()
  const headers={[csrf.headerName]:csrf.token}
  for(const lemma of ['challenge','art']){
    const response=await page.request.post('/api/v1/wordbook',{headers,data:{lemma,language:'en'}})
    expect(response.ok(),await response.text()).toBe(true)
  }
  const source='# Field notes\n\nChallenges in this article.\n\nA single **leaf**.'
  const dialog=page.getByRole('dialog',{name:'导入文档'})
  await page.locator('input[aria-label=上传资源]').setInputFiles({
    name:'Field notes.md',mimeType:'text/markdown',buffer:Buffer.from(source),
  })
  await dialog.getByRole('button',{name:'导入 1 份'}).click()
  const article=page.locator('article.reading-prose')
  const open=dialog.getByRole('button',{name:'打开'})
  await expect(article.or(open)).toBeVisible()
  if(await open.isVisible())await open.click()

  const list=page.locator('.reader-word-list')
  const terms=list.locator('.term strong')
  await button('单词').click()
  await expect(terms).toHaveText(['challenge'])
  await expect(list.getByLabel('查询词典')).toHaveCount(0)

  await button('目录').click()
  await article.locator('.source-block strong [data-char]').filter({hasText:'leaf'}).first().click()
  const popup=page.getByRole('region',{name:'单词详情'})
  const star=popup.locator('.word-star')
  await expect(popup).toBeInViewport()
  await expect(button('目录')).toHaveAttribute('aria-pressed','true')
  await star.click()
  await expect(star).toHaveAttribute('aria-pressed','true')
  await page.keyboard.press('Escape')
  await expect(popup).toHaveCount(0)
  await expect(page.locator('.tools-outline')).toBeVisible()
  await button('单词').click()
  await expect(terms).toHaveText(['challenge','leaf'])

  await list.locator('.term').first().click()
  await expect(star).toHaveAttribute('aria-pressed','true')
  await star.click()
  await expect(terms).toHaveText(['leaf'])
  await button('关闭查词').click()
  await expect(popup).toHaveCount(0)
})
