import { expect, test, type Page } from '@playwright/test'

async function study(page:Page) {
  const cue={id:'5',resourceId:'5',startMs:0,endMs:3000,learningText:'My ability to abolish challenges.',nativeText:'',revision:1,status:'final'}
  const levels=[{code:'CET4',name:'大学英语四级'},{code:'CET6',name:'大学英语六级'}]
  const words=['ability','abolish','longunbrokenword'.repeat(5)].map((lemma,i)=>({lemma,occurrences:1,startMs:i*100,tagCodes:['CET4']}))
  await page.route('**/api/v1/**',async r=>{
    const req=r.request()
    const path=new URL(req.url()).pathname.slice(7)
    let data:unknown={items:[],total:0}
    switch(path){
      case '/tags':data=[];break
      case '/wordbook/highlights':data={en:['ability']};break
      case '/users/me':data={id:'1',username:'test'};break
      case '/users/me/preferences':data={preferences:{quickSetupPending:false}};break
      case '/auth/csrf':data={token:'test',headerName:'X-CSRF'};break
      case '/folders/tree':data={rootId:'1',items:[]};break
      case '/videos/1':data={id:'1',title:'Test',mediaKind:'VIDEO',durationMs:6000};break
      case '/videos/1/study-progress':data={positionMs:0};break
      case '/videos/1/notes':case '/agent/groups':case '/ai/providers':data=[];break
      case '/videos/1/subtitle-tracks':data=[{id:'2',revision:2,learningLanguage:'en',nativeLanguage:'zh',status:'READY'}];break
      case '/subtitle-tracks/2/segments':data={items:[cue],total:1};break
      case '/videos/1/vocabulary-distribution':data={status:'READY',language:'en',trackId:'2',totalTokens:3,words,tags:levels.map(l=>({...l,kind:'LEVEL',words:1}))};break
      case '/agent/models':data={items:[{id:'7',name:'teacher'}]};break
    }
    await r.fulfill({json:{data}})
  })
  await page.goto('/study/1')
  await expect(page.getByLabel('字幕筛选')).toBeVisible()
}

test('sidebar selectors and favorite column fit a narrow viewport',async({page})=>{
  await page.setViewportSize({width:360,height:800})
  await study(page)
  for(const label of ['字幕筛选','侧栏字幕语言']) await expect(page.getByLabel(label)).toHaveCSS('border-left-width','0px')
  await page.getByRole('tab',{name:'词汇',exact:true}).click()
  const scroll=page.getByRole('region',{name:'可滚动的视频词汇表'})
  const rows=scroll.getByRole('rowheader')
  await expect(rows).toHaveCount(3)
  await expect(scroll.getByText('大学英语四级').first()).toBeVisible()
  for(const width of [320,390,1024,1600]) {
    await page.setViewportSize({width,height:860})
    await expect.poll(()=>scroll.evaluate(el=>{
      const rect=el.getBoundingClientRect()
      return el.scrollWidth<=el.clientWidth && [...el.querySelectorAll('.word-star')].every(button=>{
        const b=button.getBoundingClientRect()
        return b.right<=Math.min(innerWidth,rect.right) && b.left>=rect.left && b.width>0
      })
    })).toBe(true)
  }
  await page.getByRole('button',{name:'只看已收藏'}).click()
  await expect(rows).toHaveCount(1)
  await expect(rows.first()).toHaveText('ability')
  await page.getByLabel('搜索视频词汇').fill('abolish')
  await expect(rows).toHaveCount(0)
})

test('drag to split, resize, change the main tab and merge without losing the vocabulary filter', async({page})=>{
  await page.setViewportSize({width:1500,height:950})
  await study(page)
  const vocab=page.getByRole('tab',{name:'词汇'})
  await vocab.click()
  const search=page.getByLabel('搜索视频词汇')
  await search.fill('ability')
  const root=page.locator('.study-panels')
  const box=await root.boundingBox()
  await vocab.dragTo(root,{targetPosition:{x:120,y:box!.height-70}})
  const merge=page.getByRole('button',{name:'合并分栏'})
  await expect(merge).toBeVisible()
  await expect(search).toHaveValue('ability')
  await expect(page.getByLabel('字幕筛选')).toBeVisible()
  const divider=page.getByRole('separator',{name:'调整分栏高度'})
  const initial=(await divider.boundingBox())!.y
  await divider.press('ArrowUp')
  await expect.poll(async()=> (await divider.boundingBox())!.y).toBeLessThan(initial)
  await expect(page.getByRole('tab',{name:/听写|文字稿/})).toHaveCount(0)
  await page.getByRole('button',{name:'阅读',exact:true}).click()
  await expect(page.getByLabel('视频文字稿')).toBeVisible()
  await expect(page.getByLabel('字幕筛选')).toHaveCount(0)
  await expect(search).toBeVisible()
  await merge.click()
  await expect(divider).toHaveCount(0)
  await expect(search).toHaveValue('ability')
  await expect(vocab).toHaveAttribute('aria-selected','true')
  await expect(page.getByRole('button',{name:'分离当前标签'})).toHaveCount(0)
  await vocab.dragTo(root,{targetPosition:{x:box!.width-25,y:140}})
  const side=page.getByRole('separator',{name:'调整分栏宽度'})
  await expect(side).toBeVisible()
  await expect(search).toHaveValue('ability')
  const position=(await side.boundingBox())!.x
  await side.press('ArrowLeft')
  await expect.poll(async()=> (await side.boundingBox())!.x).toBeLessThan(position)
  await page.screenshot({path:test.info().outputPath('side.png')})
  await expect(merge).toBeVisible()
  await vocab.dragTo(page.getByRole('tablist',{name:'视频工作台页面'}))
  await expect(merge).toHaveCount(0)
})

test('only the directory scrolls and subsequent videos append once',async({page},info)=>{
  await page.setViewportSize({width:1480,height:860})
  const batches:number[]=[]
  await study(page)
  await page.route('**/api/v1/library/search',r=>{
    const {page,size}=r.request().postDataJSON()
    batches.push(page)
    const items=Array.from({length:37},(_,i)=>({id:String(i+1),title:'Conversation '+(i+1),durationMs:180000}))
    return r.fulfill({json:{data:{total:items.length,items:items.slice((page-1)*size,page*size)}}})
  })
  await page.getByRole('tab',{name:'简介'}).click()
  const scroll=page.locator('.directory-scroll')
  const list=scroll.locator('li')
  await expect(list).toHaveCount(16)
  const title=page.locator('.study-overview-title').first()
  const y=(await title.boundingBox())!.y
  for(const count of [32,37]){
    await scroll.evaluate(el=>el.scrollTop=el.scrollHeight)
    await expect(list).toHaveCount(count)
    expect((await title.boundingBox())!.y).toBe(y)
    expect(await scroll.evaluate(el=>el.scrollTop)).toBeGreaterThan(0)
  }
  expect(batches).toEqual([1,2,3])
  await page.screenshot({path:info.outputPath('directory.png')})
})
