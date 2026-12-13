import {test,expect} from '@playwright/test'
import {readFileSync} from 'node:fs'

test('revision PDF preserves graphical strikes and can extract tables from comparison images',async({page})=>{
  const path=process.env.READING_COMPARISON_PDF
  test.skip(!path,'Requires the revision PDF and Vite dev server')
  await page.route('**/comparison-test',r=>r.fulfill({contentType:'text/html',body:'<main></main>'}))
  await page.route('**/api/v1/auth/csrf',r=>r.fulfill({json:{data:{token:'t',headerName:'X-CSRF'}}}))
  await page.route('**/api/v1/documents/recognize-page',r=>r.fulfill({json:{data:{markdown:'| Model | Dice |\n|---|---|\n| LVCA | 0.8 |'}}}))
  await page.goto('/comparison-test')
  const output=await page.evaluate(async bytes=>{
    const load=(name:string)=>import(/* @vite-ignore */ '/src/features/reading/import/'+name+'.ts')
    const file=new File([Uint8Array.from(atob(bytes),c=>c.charCodeAt(0))],'sample.pdf')
    const parsed=await (await load('index')).importReadingFile(file)
    const checked=(await load('audit')).checkImport(parsed)
    await (await load('vision')).recognizeFigureTables(checked,'test',new AbortController().signal,()=>{})
    return {strikes:(parsed.html.match(/<s>/g)||[]).length,pictures:(parsed.html.match(/<img /g)||[]).length,
      tables:checked.doc.content.filter((n:{type:string})=>n.type==='table').length}
  },readFileSync(path!,'base64'))
  console.log(output)
  expect(output.strikes).toBeGreaterThan(5)
  expect(output.pictures).toBeGreaterThan(2)
  expect(output.tables).toBeGreaterThan(2)
})

test('editing opens at the paragraph visible in the middle of a long document',async({page})=>{
  const doc={type:'doc',content:Array.from({length:120},(_,i)=>({type:'paragraph',content:[{type:'text',text:'比较段落 '+i+'。'+ '保留当前阅读位置。'.repeat(12)}]}))}
  await page.route('**/api/v1/**',r=>{
    const url=new URL(r.request().url()).pathname
    const data=url.endsWith('/documents/555')?{id:'555',title:'对比',format:'PDF',revision:1,content:{version:1,doc}}:
      url.endsWith('/users/me')?{id:201,username:'reader'}:url.endsWith('/users/me/preferences')?{preferences:{quickSetupPending:false}}:
      url.endsWith('/folders/tree')?{rootId:'1',items:[]}:url.endsWith('/tasks')?{items:[]}:[]
    return r.fulfill({json:{data}})
  })
  await page.goto('/documents/555')
  const stage=page.locator('.reading-stage')
  await stage.locator('section').nth(70).evaluate(e=>e.scrollIntoView({block:'start'}))
  await page.waitForTimeout(300)
  const anchor=await stage.evaluate(s=>Array.from(s.querySelectorAll('section')).find(e=>e.getBoundingClientRect().bottom>s.getBoundingClientRect().top+12)?.textContent?.match(/比较段落 \d+/)?.[0])
  expect(anchor).toBeTruthy()
  await page.getByRole('button',{name:'编辑',exact:true}).click()
  const area=page.locator('.reading-edit-area')
  await expect.poll(()=>area.evaluate((s,key)=>{const r=Array.from(s.querySelectorAll('.ProseMirror > p')).find(e=>e.textContent?.startsWith(key+'。'))!.getBoundingClientRect();return r.bottom>s.getBoundingClientRect().top && r.top<s.getBoundingClientRect().bottom},anchor!)).toBe(true)
})
