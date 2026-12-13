import { expect, test } from '@playwright/test'

test('reading chat keeps document context, supports stop and uses the workspace composer', async ({page},info) => {
  const content='A small source passage about the water cycle.'
  const doc={type:'doc',content:[{type:'paragraph',content:[{type:'text',text:content}]}]}
  const calls:Record<string,string>[]=[]
  let release!:()=>void
  const delayed=new Promise<void>(resolve=>{release=resolve})
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname
    if (path.endsWith('/documents/4321/assist')) {
      calls.push(route.request().postDataJSON())
      if (calls.length===1) await delayed
      return route.fulfill({json:{text:'**Condensation** forms clouds.'}})
    }
    const data=path.endsWith('/users/me') ? {id:100001,username:'reader-test'}
      :path.endsWith('/users/me/preferences') ? {preferences:{quickSetupPending:false}}
      :path.endsWith('/auth/csrf') ? {headerName:'X-Test',token:'token'}
      :path.endsWith('/folders/tree') ? {rootId:'1',items:[]}
      :path.endsWith('/tasks') ? {items:[]}
      :path.endsWith('/agent/models') ? {items:[{id:'5',name:'Demo',provider:'Local'}]}
      :path.endsWith('/documents/4321') ? {title:'Water cycle',revision:1,content:{version:1,doc}}
      :[]
    await route.fulfill({json:{data}})
  })
  await page.goto('/documents/4321')
  const panel=page.getByRole('complementary',{name:'文档学习工具'})
  await panel.getByRole('button',{name:'智能体',exact:true}).click()
  const composer=panel.getByRole('form',{name:'文档对话'})
  const input=composer.getByRole('textbox')
  const divider=page.getByRole('separator',{name:'调整阅读侧栏宽度'})
  await divider.press('Home')
  await expect(composer).toBeInViewport()
  await expect(input).toHaveCSS('resize','none')
  await composer.getByRole('combobox').click()
  await page.getByRole('option',{name:'Local · Demo'}).click()
  await input.fill('Explain clouds.')
  await input.press('Shift+Enter')
  await expect(input).toHaveValue('Explain clouds.\n')
  await input.press('Enter')
  await expect.poll(()=>calls.length).toBe(1)
  await expect(panel.getByRole('article',{name:'你的消息'})).toContainText('Explain clouds.')
  await expect(panel.getByRole('status')).toContainText('正在阅读文档')
  await composer.getByRole('button',{name:'停止等待'}).click()
  await expect(input).toHaveValue('Explain clouds.')
  release()
  await composer.getByRole('button',{name:'发送阅读问题'}).click()
  await expect(panel.getByRole('log').locator('strong')).toHaveText('Condensation')
  expect(calls[1]).toMatchObject({text:content,modelId:'5',action:'ASK',question:'Explain clouds.'})
  await expect(panel.getByRole('article',{name:'你的消息'})).toHaveCount(1)
  const send=composer.getByRole('button',{name:'发送阅读问题'})
  const box=await composer.boundingBox()
  const arrow=await send.boundingBox()
  expect(box!.x+box!.width-(arrow!.x+arrow!.width)).toBeLessThan(20)
  await panel.screenshot({path:info.outputPath('compact-chat.png')})
  await panel.getByRole('button',{name:'将侧栏移到左侧'}).click()
  expect(await composer.evaluate(el=>el.scrollWidth<=el.clientWidth)).toBeTruthy()
  await input.fill('Why?')
  await input.press('Enter')
  await expect.poll(()=>calls.length).toBe(3)
  expect(calls[2].question).toContain('Condensation')
  await panel.getByRole('button',{name:'清空本次对话'}).click()
  await expect(panel.getByRole('article',{name:'你的消息'})).toHaveCount(0)
  await page.goto('/agent')
  const main=page.getByRole('form',{name:'智能体消息'})
  await expect(main.getByRole('button',{name:'发送消息'})).toBeDisabled()
  await page.getByRole('button',{name:'更多任务'}).click()
  await page.getByRole('button',{name:'搜索台词',exact:true}).click()
  const message=main.getByRole('textbox',{name:'聊天消息'})
  await expect(message).toBeFocused()
  expect(await message.evaluate((el:HTMLTextAreaElement)=>el.value.slice(el.selectionStart,el.selectionEnd))).toBe('make progress')
  await expect(main.getByRole('button',{name:'发送消息'})).toBeEnabled()
})
