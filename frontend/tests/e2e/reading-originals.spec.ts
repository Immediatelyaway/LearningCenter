import { expect, test } from '@playwright/test'
import { basename } from 'node:path'
import { skipQuickSetup } from './quickSetup'

const samples=[
  ['READING_SAMPLE_LVCA',{images:10,tables:0}],
  ['READING_SAMPLE_ICME',{images:4,tables:0}],
  ['READING_SAMPLE_MRI_PDF',{images:1,tables:7}],
  ['READING_SAMPLE_MRI_WORD',{images:1,tables:7}],
] as const
type Node={type:string;text?:string;marks?:{type:string}[];content?:Node[]}

test('real document imports preserve structure through the library and never contact a model',async({page})=>{
  test.skip(samples.some(([key])=>!process.env[key]),'Set the four local READING_SAMPLE paths to run the private document regression.')
  test.setTimeout(180_000)
  await page.setViewportSize({width:1440,height:900})
  const account='originals'+Date.now()
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(account)
  await page.getByLabel('邮箱',{exact:true}).fill(account+'@example.test')
  await page.locator('[autocomplete=new-password]').fill('reading-originals-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  let modelCalls=0
  await page.route(/\/api\/v1\/documents\/organize$/,route=>{
    modelCalls++
    return route.fulfill({json:{data:{changes:[]}}})
  })
  await page.route(/\/api\/v1\/documents\/recognize-page$/,route=>route.abort())
  for(const [envKey,expected] of samples){
    const path=process.env[envKey]!
    const title=basename(path).replace(/\.[^.]+$/,'').trim()
    await page.locator('input[aria-label=上传资源]').setInputFiles(path)
    await page.getByRole('button',{name:'智能体整理',exact:true}).click()
    await page.getByRole('button',{name:'整理并预览',exact:true}).click()
    await expect(page.locator('article.check-paper')).toBeVisible({timeout:36_000})
    const written=page.waitForResponse(r=>r.request().method()==='POST' && /\/api\/v1\/documents(?:\?|$)/.test(r.url()))
    await page.getByRole('button',{name:'确认导入',exact:true}).click()
    expect((await written).ok()).toBeTruthy()
    await expect(page).toHaveURL(/\/documents\/\d+$/)
    const saved=(await (await page.request.get('/api/v1'+new URL(page.url()).pathname)).json()).data
    const counts={images:0,tables:0,headings:0,paragraphs:0,marks:0}, strings:string[]=[]
    visit(saved.content.doc as Node)
    function visit(n:Node) {
      if(n.type==='image')counts.images++
      if(n.type==='table')counts.tables++
      if(n.type==='heading')counts.headings++
      if(n.type==='paragraph')counts.paragraphs++
      if(n.marks?.some(m=>m.type==='highlight'))counts.marks++
      if(n.text)strings.push(n.text)
      for(const child of n.content||[])visit(child)
    }
    expect(counts.headings).toBeGreaterThan(2)
    expect(counts.images).toBeGreaterThanOrEqual(expected.images)
    expect(counts.tables).toBeGreaterThanOrEqual(expected.tables)
    expect(strings.join('')).not.toMatch(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\uFFFD]/u)
    if(envKey==='READING_SAMPLE_ICME'){
      const paragraphs=(saved.content.doc.content as Node[]).filter(n=>n.type==='paragraph')
        .map(n=>(n.content||[]).map(t=>t.text||'').join('').replace(/\s+/gu,''))
      expect(paragraphs.some(p=>p.includes('参数和2.01GFLOPs'))).toBeTruthy()
      expect(paragraphs).not.toContain('◦')
    }
    if(envKey==='READING_SAMPLE_MRI_WORD'){
      expect(counts.tables).toBe(7)
      expect(counts.marks).toBeGreaterThanOrEqual(1)
    }
    console.log(envKey,JSON.stringify(counts))
    await page.getByRole('link',{name:'返回资料库'}).click()
    await expect(page.locator('[data-resource-kind=document]').filter({hasText:title}).first()).toBeVisible()
  }
  expect(modelCalls).toBeGreaterThanOrEqual(samples.length)
})
