import { expect, test } from '@playwright/test'
import { skipQuickSetup } from './quickSetup'

test('a numbered academic PDF preserves its figures and editable table when reopened',async({page},info)=>{
  const user='layout'+Date.now()+Math.round(Math.random()*1000)
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(user)
  await page.getByLabel('邮箱',{exact:true}).fill(user+'@example.test')
  await page.locator('[autocomplete=new-password]').fill('reading-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)

  await page.locator('input[aria-label="上传资源"]').setInputFiles('tests/fixtures/reading/academic-layout.pdf')
  const dialog=page.getByRole('dialog',{name:'导入文档'})
  await dialog.getByRole('button',{name:'导入 1 份',exact:true}).click()
  await dialog.getByRole('button',{name:'打开',exact:true}).click()
  const doc=page.locator('article.reading-prose')
  await expect(doc.locator('h1')).toHaveText('Geometry-Aware Academic Import for Long Bilingual Publications')
  await expect(doc.getByText(/^\d+$/)).toHaveText(['51','92'])
  for (const name of ['Figure 1. Embedded raster results.','Figure 2. Original vector chart.']) {
    const figure=doc.getByRole('img',{name,exact:true})
    await expect(figure).toHaveAttribute('src',/^data:image\/(png|jpeg);base64,/)
    await expect.poll(()=>figure.evaluate(img=>(img as HTMLImageElement).naturalWidth)).toBeGreaterThan(300)
  }
  await expect(doc.locator('table tr')).toHaveCount(3)
  await expect(doc.locator('table th')).toHaveText(['Timepoint','Context','Value'])
  await page.screenshot({path:info.outputPath('academic-reader.png')})
  await page.getByRole('link',{name:'返回资料库'}).click()
  await page.locator('[data-resource-kind=document]').getByRole('button',{name:/academic-layout/}).click()
  await expect(doc.locator('img')).toHaveCount(2)
  await expect(doc.locator('table td').last()).toHaveText('92')
})
