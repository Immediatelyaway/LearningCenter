import { expect, test } from '@playwright/test'

const desktop=process.env.TEST_DESKTOP==='1'
test.beforeEach(async({page})=>{
  if(desktop)await page.addInitScript(()=>{
    const events=new EventTarget()
    Object.defineProperty(Reflect.get(window,'chrome')||window,'webview',{value:{
      addEventListener:events.addEventListener.bind(events),
      postMessage({id,action,key}:{id:string;action:string;key:string}){
        if(action.startsWith('tab'))sessionStorage.setItem(action,key || 'sent')
        events.dispatchEvent(new MessageEvent('message',{data:{id}}))},
    }})
  })
  await page.route('**/api/v1/**',r=>{
    const path=new URL(r.request().url()).pathname.slice(7)
    const data:Record<string,unknown>={
      '/users/me':{id:'1',username:'layout'},
      '/users/me/preferences':{preferences:{quickSetupPending:false}},
      '/folders/tree':{rootId:'1',items:[]},'/tasks':{items:[]},
      '/folders/1/children':{items:[],total:0,page:1,size:30,breadcrumbs:[]},
    }
    return r.fulfill({json:{data:data[path]??[]}})
  })
  await page.goto('/library')
  await expect(page.getByRole('heading',{name:'我的资料库'})).toBeVisible()
})

test('compact navigation fills one row and keeps the account menu reachable',async({page})=>{
  const rail=page.getByRole('navigation',{name:'主导航'})
  for(const [width,height] of [[680,390],[390,680],[320,440]]){
    await page.setViewportSize({width,height})
    const more=rail.getByRole('button',{name:'更多',exact:true})
    await expect(more).toBeInViewport({ratio:1})
    const end=(await more.boundingBox())!
    expect(width-end.x-end.width).toBeLessThan(12)
    expect(await rail.evaluate(el=>el.scrollHeight-el.clientHeight)).toBeLessThanOrEqual(1)
    await more.click()
    const settings=rail.getByRole('link',{name:'设置',exact:true})
    await expect(settings).toBeInViewport()
    if(desktop)await expect(rail.getByRole('button',{name:'刷新'})).toBeInViewport()
    await more.click()
  }
})

test('library filters keep their controls visible in short windows and restore focus after nested dialogs',async({page})=>{
  await page.setViewportSize({width:356,height:420})
  await page.getByRole('button',{name:'筛选',exact:true}).click()
  const filter=page.getByRole('dialog',{name:'筛选资料库'})
  const add=filter.getByRole('button',{name:'新建标签'})
  await expect(add).toBeInViewport({ratio:1})
  await expect(filter.getByRole('button',{name:'完成'})).toBeInViewport({ratio:1})
  await filter.locator('.dialog-body').evaluate(el=>el.scrollTop=el.scrollHeight)
  await add.click()
  await expect(page.getByRole('dialog',{name:'新建标签'})).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(add).toBeFocused()
  await filter.getByRole('button',{name:'完成'}).click()
  await expect(filter).toBeHidden()
})

test('active Windows tab stays visible on resize and its menu never remains off screen',async({page})=>{
  test.skip(!desktop,'Windows bridge only')
  await page.setViewportSize({width:1530,height:840})
  const items=Array.from({length:11},(_,i)=>({id:String(i),title:'阅读与听写 '+i}))
  await page.evaluate(items=>{
    window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:{type:'workspace-tabs',current:'10',active:'10',items}}))
  },items)
  const tab=page.getByRole('tab',{name:'阅读与听写 10'})
  await expect(tab).toBeVisible()
  await tab.click({button:'right'})
  const menu=page.locator('.tab-menu')
  await expect(menu).toBeVisible()
  await page.setViewportSize({width:690,height:470})
  await expect(menu).toBeHidden()
  await expect.poll(()=>tab.evaluate(el=>{
    const parent=el.closest('.tab-strip')!.getBoundingClientRect()
    const rect=el.closest('.page-tab')!.getBoundingClientRect()
    return rect.left>=parent.left-1 && rect.right<=parent.right+1
  })).toBe(true)
})

test('desktop tabs stay interactive above nested dialogs and keep the draft',async({page},info)=>{
  test.skip(!desktop,'Windows bridge only')
  await page.evaluate(()=>window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:{
    type:'workspace-tabs',current:'1',active:'1',items:[{id:'1',title:'资料库'},{id:'2',title:'学习计划'}],
  }})))
  await page.getByRole('button',{name:'筛选',exact:true}).click()
  await page.getByRole('button',{name:'新建标签',exact:true}).click()
  const dialog=page.getByRole('dialog',{name:'新建标签'})
  const draft=dialog.locator('input').first()
  await draft.fill('听力素材')
  const tab=page.getByRole('tab',{name:'学习计划'})
  await tab.click()
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('tabSelect'))).toBe('2')
  await expect(draft).toHaveValue('听力素材')
  await page.getByRole('button',{name:'新建标签页',exact:true}).click()
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('tabOpen'))).toBe('sent')
  await tab.click({button:'right'})
  await expect(page.locator('.tab-menu')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.tab-menu')).toHaveCount(0)
  await expect(draft).toHaveValue('听力素材')
  await page.screenshot({path:info.outputPath('tabs.png'),animations:'disabled'})
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  await expect(page.getByRole('dialog',{name:'筛选资料库'})).toBeVisible()
})
