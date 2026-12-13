import { expect, test } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { skipQuickSetup } from './quickSetup'

for (const direct of [false, true]) {
test(`agent matches local videos with ${direct ? 'the submitted path' : 'the folder picker'} and reports partial success`, async ({page}) => {
  const keys=[randomUUID(),randomUUID()]
  await page.addInitScript((direct: boolean) => {
    const match = (message: unknown) => {
      sessionStorage.setItem('relink-request',JSON.stringify(message))
      return {linked:1,skipped:[1]}
    }
    Object.defineProperty(window,'webkit',{configurable:true,value:{messageHandlers:{
      linguaRelinkFolder:{postMessage:async (message:unknown)=>{
        if (direct) throw Error('Unexpected picker')
        return match(message)
      }},
      ...(direct ? {linguaDirectFolder:{postMessage:match}} : {}),
    }}})
  },direct)
  const username='relink_'+Date.now()
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('邮箱',{exact:true}).fill(username+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  const api='/api/v1'
  const csrf=(await (await page.request.get(api+'/auth/csrf')).json()).data
  async function post(path:string,data:unknown) {
    const response=await page.request.post(api+path,{data,headers:{[csrf.headerName]:csrf.token}})
    expect(response.ok(),await response.text()).toBeTruthy()
    return (await response.json()).data
  }
  const folder=await post('/folders',{name:'赛博朋克'})
  const link=(key:string,filename:string,folderId?:string)=>post('/library/local-files',{key,filename,folderId,sizeBytes:1234})
  const video=await link(keys[0],'公司狗.mp4',folder.id)
  await link(keys[1],'救人.mp4',folder.id)
  await link(randomUUID(),'旁白.mp3',folder.id)
  await link(randomUUID(),'其他目录.mp4')
  await page.goto('/agent')
  const composer=page.getByRole('form',{name:'智能体消息'})
  const send=async (text:string)=>{
    await composer.getByRole('textbox',{name:'聊天消息'}).fill(text)
    await composer.getByRole('button',{name:'发送消息'}).click()
  }
  await send("请重新链接赛博朋克文件夹中的视频为'/Volumes/Study Drive/赛博朋克双语视频'")
  const prompt=page.getByRole('region',{name:'待你处理'})
  if (!direct) {
    await expect(prompt).toContainText('2 个本地视频')
    await prompt.getByRole('button',{name:'选择目录并匹配'}).click()
  }
  await expect(page.locator('.agent-reply').last()).toContainText('已重新链接 1 个视频，1 个未匹配')
  const request=await page.evaluate(()=>JSON.parse(sessionStorage.getItem('relink-request')!))
  expect(request.directory).toBe('/Volumes/Study Drive/赛博朋克双语视频')
  expect(request.files.map((item:{key:string})=>item.key).sort()).toEqual(keys.sort())
  for (const [command,expected] of [['收藏视频：公司狗',true],['取消收藏视频：公司狗',false]] as const) {
    await send(command)
    await prompt.getByRole('button',{name:'批准',exact:true}).click()
    await expect.poll(async ()=>(await (await page.request.get(api+'/videos/'+video.id)).json()).data.favorited).toBe(expected)
  }
})
}
