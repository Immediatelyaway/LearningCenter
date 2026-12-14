// Run after npm run build:apple. Emulate only file selection and device storage.
import { chromium } from '@playwright/test'
import assert from 'node:assert/strict'
const browser=await chromium.launch({channel:process.env.CHANNEL})
const page=await browser.newPage()
const requests=[],errors=[]
page.on('request',r=>{if(r.url().startsWith('http')) requests.push(r.url())})
page.on('pageerror',e=>errors.push(e.message))
page.setDefaultTimeout(4200)
const button=name=>page.getByRole('button',{name,exact:true})
const go=name=>page.getByRole('navigation',{name:'主导航'}).getByRole('link',{name,exact:true}).click()
try {
  await page.addInitScript(()=>{
    window.webkit={messageHandlers:{lingua:{postMessage:async({method,json})=>{
      if(method==='preview')return null
      if(method==='read')return localStorage.getItem('state')
      if(method==='save'){localStorage.setItem('state',json);return true}
      if(method==='link') localStorage.setItem('picked','1')
      if(method==='list'||method==='link')return {activity:{},warnings:[],cloud:false,
        rows:localStorage.getItem('picked')?[{id:'test',parent:'device',name:'clip.mp4',linked:true,duration:4000,position:2000}]:[]}
      throw Error('Unexpected '+method)
    }}}}
  })
  await page.goto(new URL('../dist-apple/index.html',import.meta.url).href)
  await page.getByText('添加音视频',{exact:true}).click()
  await page.locator('[data-resource-id=test]').waitFor()
  for(const width of [390,820,1280]){
    await page.setViewportSize({width,height:850})
    await page.waitForTimeout(240)
    if(process.env.OUTPUT)await page.screenshot({path:process.env.OUTPUT+'/library'+width+'.png'})
    assert.equal(await page.locator('.rail a').count(),4)
  }
  await go('学习计划')
  await button('新增计划').click()
  await page.getByLabel('计划名称').fill('本地学习计划')
  await button('选择视频').click()
  await page.locator('.video-picker [data-resource-id=device]').click()
  await page.locator('.video-picker [data-resource-id=test]').click()
  await button('确认选择').click()
  await button('保存计划').click()
  await page.getByText('本地学习计划',{exact:true}).first().click()
  await button('编辑计划').waitFor()
  if(process.env.OUTPUT)await page.screenshot({path:process.env.OUTPUT+'/plan.png'})
  await page.keyboard.press('Escape')
  await go('公共词库')
  await page.locator('.dictionary-toolbar input').fill('abandon')
  await page.locator('.dictionary-results .word-star').first().click()
  await page.locator('.dictionary-results .favorite-active').first().waitFor()
  await go('设置')
  await page.locator('.settings label button').first().click()
  await page.getByRole('option',{name:'深色'}).click()
  await page.waitForSelector('html[data-theme=dark]')
  await page.reload()
  await page.waitForSelector('html[data-theme=dark]')
  await go('学习计划')
  await page.getByText('本地学习计划',{exact:true}).first().waitFor()
  await go('公共词库')
  await page.getByText('已收藏 · 1').click()
  await page.locator('.dictionary-results .favorite-active').first().waitFor()
  assert.deepEqual(requests,[])
  assert.deepEqual(errors,[])
  console.log('Offline library, plan, favorite, theme and reopen passed')
} catch(error) {
  console.log(errors,await page.locator('body').innerText().then(t=>t.slice(0,350)))
  throw error
} finally {await browser.close()}
