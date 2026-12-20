import { expect, test } from '@playwright/test'

test('短语分类支持查词、切换与清除，保留搜索内容', async ({page})=>{
  const categories=[
    {code:'PHRASE_ALL',name:'英语短语'}, {code:'PHRASE_DAILY',name:'日常表达'},
    {code:'PHRASE_VERB',name:'短语动词'}, {code:'PHRASE_GENERAL',name:'常用搭配'},
    {code:'PHRASE_TERM',name:'专业术语'},
  ]
  const item={id:'21',lemma:'run out of',language:'en',categories:[categories[0],categories[2]],
    senses:[{partOfSpeech:'phr.',definitionNative:'用完；耗尽'}]}
  const data:Record<string,unknown>={
    '/users/me':{id:'1',username:'test'},
    '/users/me/preferences':{preferences:{quickSetupPending:false}},
    '/folders/tree':{rootId:'1',items:[]},
    '/dictionary/categories':categories,
  }
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url())
    const path=url.pathname.slice(7)
    const category=url.searchParams.get('category')
    const items=category==='PHRASE_DAILY' ? [] : [item]
    await route.fulfill({json:{data:path==='/dictionary/search' ? {items,total:items.length} : data[path] ?? []}})
  })
  await page.setViewportSize({width:375,height:800})
  await page.goto('/dictionary')
  const bar=page.getByRole('group',{name:'短语与搭配'})
  await expect(bar.getByRole('button',{name:'专业术语'})).toBeInViewport()
  await bar.getByRole('button',{name:'英语短语'}).click()
  await expect(page.getByRole('group',{name:'主要标签'}).locator('.tag')).toHaveText(['英语短语','短语动词'])
  const input=page.getByRole('textbox',{name:'查找英文或中文释义'})
  const search=page.waitForRequest(r=>new URL(r.url()).searchParams.get('q')==='ran out of')
  await input.fill('ran out of')
  await search
  await bar.getByRole('button',{name:'日常表达'}).click()
  await expect(page.getByText('没有找到词条')).toBeVisible()
  await bar.getByRole('button',{name:'短语动词'}).click()
  await expect(page.getByText('run out of',{exact:true})).toBeVisible()
  await bar.getByRole('button',{name:'清除筛选'}).click()
  await expect(input).toHaveValue('ran out of')
  await expect(bar.locator('[aria-pressed=true]')).toHaveCount(0)
  await expect(page.getByRole('button',{name:'收藏 run out of'})).toBeInViewport()
})

test('短语分类在首次导入结束后自动重新查询', async ({page})=>{
  let calls=0
  const data:Record<string,unknown>={
    '/users/me':{id:'1',username:'test'},
    '/users/me/preferences':{preferences:{quickSetupPending:false}},
    '/folders/tree':{rootId:'1',items:[]},
    '/dictionary/categories':[{code:'PHRASE_ALL',name:'英语短语'}],
  }
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname.slice(7)
    if (path==='/dictionary/search') {
      calls++
      const item={id:'33',lemma:'by and large',language:'en',categories:[],senses:[{definitionNative:'总的来说'}]}
      const result=calls===1 ? {items:[],total:0,phraseImport:'IMPORTING'} : {items:[item],total:1,phraseImport:'READY'}
      return route.fulfill({json:{data:result}})
    }
    await route.fulfill({json:{data:data[path] ?? []}})
  })
  await page.goto('/dictionary?q=by%20and%20large')
  await expect(page.getByText(/正在导入英语短语/)).toBeVisible()
  await expect(page.getByText('没有找到词条')).toHaveCount(0)
  await expect(page.getByText('总的来说')).toBeVisible()
  await expect(page.getByText(/正在导入英语短语/)).toHaveCount(0)
  expect(calls).toBe(2)
})
