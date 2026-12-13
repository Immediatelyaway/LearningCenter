import { expect,test } from '@playwright/test'
import { createHash } from 'node:crypto'

test('login links to verifiable desktop packages and native update endpoint',async({page,request})=>{
  test.skip(!process.env.PLAYWRIGHT_BASE_URL,'需要发布构建')
  await page.goto('/login')
  await page.getByRole('link',{name:'下载桌面版'}).click()
  await expect(page.getByRole('heading',{name:'下载桌面版'})).toBeVisible()
  const version=await request.get('/downloads/version.txt')
  expect(version.headers()['cache-control']).toContain('no-store')
  const tag=(await version.text()).trim()
  expect(tag).toMatch(/^\d+\.\d+\.\d+$/)
  await expect(page.locator('main')).toContainText(tag)
  const checks=await (await request.get('/downloads/SHA256SUMS')).text()
  for(const platform of ['macOS','Windows']) {
    const link=page.getByRole('link',{name:'下载 '+platform+' 版'})
    const url=new URL((await link.getAttribute('href'))!,page.url())
    const response=await request.get(url.href)
    const bytes=await response.body()
    expect(bytes.subarray(0,2).toString()).toBe('PK')
    expect(checks).toContain(createHash('sha256').update(bytes).digest('hex')+'  '+url.pathname.split('/').pop())
  }
  expect((await request.get('/downloads/missing.zip')).status()).toBe(404)
})

import { randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { skipQuickSetup } from './quickSetup'
test('browser associates a local media item without uploading its bytes',async({page})=>{
  const username='relink_'+Date.now()
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('邮箱',{exact:true}).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await page.getByRole('button',{name:'账户菜单'}).click()
  await expect(page.getByRole('link',{name:'下载桌面版'})).toHaveAttribute('href','/downloads/')
  const csrf=(await (await page.request.get('/api/v1/auth/csrf')).json()).data
  const buffer=execFileSync('ffmpeg',['-v','error','-f','lavfi','-i','sine=frequency=440','-t','1','-f','wav','pipe:1'])
  const result=await page.request.post('/api/v1/library/local-files',{headers:{[csrf.headerName]:csrf.token},data:{
    key:randomUUID(),filename:'test.wav',sizeBytes:buffer.length,durationMs:1000,
  }})
  expect(result.ok()).toBeTruthy()
  const uploads:string[]=[]
  page.on('request',r=>{if(r.url().includes('/uploads'))uploads.push(r.url())})
  await page.goto('/study/'+(await result.json()).data.id)
  const input=page.getByLabel('选择本机源文件')
  await input.setInputFiles({name:'other.wav',mimeType:'audio/wav',buffer})
  await expect(page.getByText(/名称或大小不一致/)).toBeVisible()
  await input.setInputFiles({name:'test.wav',mimeType:'audio/wav',buffer})
  const player=page.locator('audio[aria-label=学习音频]')
  await expect(player).toHaveAttribute('src',/^blob:/)
  await expect.poll(()=>player.evaluate(el=>(el as HTMLAudioElement).readyState)).toBeGreaterThan(0)
  expect(uploads).toHaveLength(0)
})
