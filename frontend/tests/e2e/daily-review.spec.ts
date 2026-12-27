import { test, expect, type Page, type APIRequestContext } from '@playwright/test'
import { skipQuickSetup } from './quickSetup'

async function account(page: Page) {
  const username = 'daily_' + Date.now() + '_' + Math.floor(Math.random()*1000)
  await page.goto('/register')
  await page.getByLabel('用户名', { exact:true }).fill(username)
  await page.getByLabel('邮箱', { exact:true }).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button', { name:'创建账户' }).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  return client(page.request)
}

async function client(request: APIRequestContext) {
  const { headerName,token } = (await (await request.get('/api/v1/auth/csrf')).json()).data
  return async function call(path:string, data?:unknown, method=data?'POST':'GET', key?:string, status?:number) {
    const result = await request.fetch('/api/v1'+path, { method,data,
      headers:{[headerName]:token,...(key?{'Idempotency-Key':key}:{})} })
    if (status) expect(result.status(), await result.text()).toBe(status)
    else expect(result.ok(), path+' '+await result.text()).toBeTruthy()
    return (await result.json()).data
  }
}

test('daily queue isolates accounts, ratings, retries, pauses and learning days', async ({page,browser}) => {
  const api = await account(page)
  const other = await browser.newPage()
  try {
    const second = await account(other)
    const word = await api('/wordbook',{ lemma:'lighthouse',language:'en',customDefinition:'灯塔' })
    const phrase = await api('/wordbook',{ lemma:'steer clear of',language:'en',customDefinition:'避开' })
    expect((await api('/review/favorites?kind=PHRASE&q=clear')).items).toMatchObject([{id:phrase.id}])
    expect((await api('/review/favorites?kind=PHRASE&q='+encodeURIComponent('避开'))).items).toMatchObject([{id:phrase.id,detail:'避开'}])
    expect((await api('/review/favorites?kind=WORD')).total).toBe(1)
    expect((await api('/review/favorites?kind=LINE')).total).toBe(0)
    const pick = {kind:'WORD', ids:[word.id,word.id,phrase.id]}
    expect((await second('/review/favorites',pick)).added).toBe(0)
    expect((await api('/review/favorites',pick)).added).toBe(1)
    expect((await api('/review/favorites',pick)).added).toBe(0)
    expect((await api('/review/favorites?kind=WORD')).total).toBe(0)
    const card = (await api('/review/due')).items[0]
    expect(card).toMatchObject({revision:1,snapshot:{prompt:'lighthouse',definition:'灯塔'},intervals:{AGAIN:10,HARD:360,GOOD:1440,EASY:4320}})
    const endpoint = '/review/items/'+card.id
    const answer = {revision:1,rating:'GOOD'}
    await second(endpoint+'/answer',answer,'POST','other',404)
    const first = await api(endpoint+'/answer',answer,'POST','attempt1')
    const replay = await api(endpoint+'/answer',answer,'POST','attempt1')
    expect(replay.id).toEqual(first.id)
    expect(Date.parse(first.nextDueAt)-Date.parse(first.reviewedAt)).toBe(86400000)
    await api(endpoint+'/answer',answer,'POST','stale',409)
    await api(endpoint+'/answer',{...answer,rating:'HARD'},'POST','attempt1',409)
    expect((await api('/review/items?status=ACTIVE')).total).toBe(1)
    await api(endpoint,{revision:2,status:'PAUSED'},'PATCH')
    expect((await api('/review/items?status=PAUSED')).total).toBe(1)
    expect(await api('/review/overview')).toMatchObject({due:0,answered:1,distinctCards:1,paused:1,nextDueAt:null})
    await api(endpoint,{revision:3,status:'ACTIVE'},'PATCH')
    const report = await api('/review/progress?timeZone=Asia%2FShanghai')
    expect(report.days).toHaveLength(30)
    expect(report.days[29]).toMatchObject({good:1,again:0,hard:0,easy:0})
    expect(report.upcoming[1].count).toBe(1)
    expect(report.overview.nextDueAt).toBe(first.nextDueAt)
    const dayHistory='/review/history?timeZone=Asia%2FShanghai&day='+report.overview.date
    expect((await api(dayHistory+'&rating=GOOD&q=LIGHT')).items).toMatchObject([{id:first.id}])
    expect((await api(dayHistory+'&rating=AGAIN')).total).toBe(0)
    expect((await api('/review/history?day='+report.days[27].date+'&timeZone=Asia%2FShanghai')).total).toBe(0)
    expect((await second(dayHistory+'&rating=GOOD')).total).toBe(0)
    expect((await api('/review/items?q='+encodeURIComponent('灯塔'))).total).toBe(1)
    expect((await api('/review/items?q='+encodeURIComponent('%_'))).total).toBe(0)
    await api('/review/history?q='+'a'.repeat(201),undefined,'GET',undefined,400)
    expect(await second('/review/overview')).toMatchObject({due:0,active:0,answered:0})
    await api('/review/overview?timeZone=bogus',undefined,'GET',undefined,400)
  } finally { await other.close() }
})

test('an empty library offers an optional phrase lesson without creating implicit data', async ({page},info)=>{
  const api=await account(page)
  await page.addInitScript(()=>{
    if (navigator.mediaDevices) Object.defineProperty(navigator.mediaDevices,'getUserMedia',{
      value:async()=>{throw new DOMException('Testing denial','NotAllowedError')}
    })
  })
  await page.reload()
  const sample=page.getByRole('region',{name:'开始学习',exact:true})
  await expect(sample).toBeVisible()
  await page.setViewportSize({width:320,height:690})
  await sample.getByRole('button',{name:/试学一句/}).click()
  await expect(sample.getByText(/腾个位置/)).toHaveCount(0)
  await sample.getByRole('button',{name:/看释义/}).click()
  await expect(sample.getByText(/腾个位置/)).toBeVisible()
  await expect.poll(()=>sample.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBeTruthy()
  await page.screenshot({path:info.outputPath('trial-320.png')})
  await sample.getByRole('button',{name:'试跟读'}).click()
  const practice=page.getByRole('dialog',{name:'台词跟读'})
  if (await page.evaluate(()=>!!navigator.mediaDevices?.getUserMedia && typeof MediaRecorder!=='undefined')) {
    await practice.getByRole('button',{name:'开始录音'}).click()
    await expect(practice.getByRole('alert')).toContainText('麦克风权限')
  } else {
    await expect(practice.getByRole('status')).toContainText('此环境无法录音')
    await expect(practice.getByRole('button',{name:'朗读示范'})).toBeEnabled()
    await expect(practice.getByRole('button',{name:'开始录音'})).toHaveCount(0)
  }
  await page.keyboard.press('Escape')
  await expect(practice).toHaveCount(0)
  expect((await api('/review/favorites?kind=PHRASE')).total).toBe(0)
  expect((await api('/review/overview')).due).toBe(0)
  await page.setViewportSize({width:1280,height:800})
  await sample.getByRole('button',{name:'收藏短语'}).click()
  await expect(sample.getByRole('button',{name:/试学一句/})).toBeVisible()
  expect((await api('/review/favorites?kind=PHRASE')).total).toBe(1)
  expect((await api('/review/overview')).due).toBe(0)
  await page.goto('/review')
  await expect(page).toHaveURL(/\/recent$/)
  await expect(page.getByRole('heading',{name:'最近学习'})).toBeVisible()
  await expect(page.getByRole('link',{name:'今日复习'})).toHaveCount(0)
})

test('trying the starter phrase preserves the learner’s own definition', async ({page})=>{
  const api=await account(page)
  const word=await api('/wordbook',{lemma:'make room for',language:'en',customDefinition:'给朋友让出一个位置'})
  await page.getByRole('button',{name:/试学一句/}).click()
  await page.getByRole('button',{name:/看释义/}).click()
  await page.getByRole('button',{name:'收藏短语'}).click()
  await expect(page.getByRole('button',{name:/试学一句/})).toBeVisible()
  expect((await api('/wordbook/'+word.id)).customDefinition).toBe('给朋友让出一个位置')
})

test('pick across categories once, preserve existing schedules and reject invalid batches',async({page})=>{
  const api=await account(page)
  const phrase=await api('/wordbook',{lemma:'give it a try',language:'en',customDefinition:'试一试'})
  const word=await api('/wordbook',{lemma:'telescope',language:'en',customDefinition:'望远镜'})
  const groups=[{kind:'WORD',ids:[word.id]},{kind:'PHRASE',ids:[phrase.id]}]
  await api('/review/favorites/batch',[groups[0],groups[0]],'POST',undefined,400)
  await api('/review/favorites/batch',[groups[0],{kind:'LINE',ids:[0]}],'POST',undefined,400)
  await api('/review/favorites/batch',[groups[0],{kind:'PHRASE',ids:Array(50).fill(phrase.id)}],'POST',undefined,400)
  expect((await api('/review/overview')).active).toBe(0)
  expect((await api('/review/favorites/batch',groups)).added).toBe(2)
  expect((await api('/review/favorites/batch',groups)).added).toBe(0)
  expect((await api('/review/overview')).active).toBe(2)
})

test('legacy plan API still honors the chosen duration without AI',async({page})=>{
  const api=await account(page)
  const pick={minutes:5,focus:'BALANCED',timeZone:'Asia/Shanghai'}
  await api('/review/daily-plan',{...pick,minutes:100},'POST',undefined,400)
  const auto=await api('/review/daily-plan',pick)
  expect(auto.steps.reduce((n:number,s:{minutes:number})=>n+s.minutes,0)).toBe(5)
  expect(auto.ai).toBe(false)
})
