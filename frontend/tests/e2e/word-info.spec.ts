import { expect, test } from '@playwright/test'

test('词条标签始终可见，词条来源无边框且可以单独展开', async ({page})=>{
  const categories=[
    {code:'CET4',name:'大学英语四级'},{code:'CET6',name:'大学英语六级'},
    {code:'IELTS',name:'雅思'},{code:'TOEFL',name:'托福'},
  ]
  const entry={
    id:'1',lemma:'exhibit',categories,senses:[{definitionNative:'展示，展现'}],
    source:{name:'测试词库',version:'1.0',url:'https://example.org/'},
  }
  const related={
    ...entry,id:'2',lemma:'exhibition',senses:[{definitionNative:'展览'}],
    categories:[...categories,{code:'CEFR_B2',name:'B2'},categories[0]],
  }
  const responses:Record<string,unknown>={
    '/users/me':{id:'1',username:'test'},
    '/users/me/preferences':{preferences:{quickSetupPending:false}},
    '/folders/tree':{rootId:'1',items:[]},
    '/dictionary/categories':[],
    '/dictionary/search':{items:[entry,related],total:2},
    '/wordbook/favorites':[],
  }
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname.slice(7)
    await route.fulfill({json:{data:responses[path] ?? []}})
  })
  await page.goto('/dictionary?q=exhibit')
  await page.getByRole('button',{name:'exhibit',exact:true}).click()
  const dialog=page.getByRole('dialog',{name:'词条详情'})
  const tags=dialog.getByRole('group',{name:'词条标签'})
  await expect(tags.locator('.tag')).toHaveText(['大学英语四级','大学英语六级','雅思','托福'])
  await expect(dialog.locator('summary')).toHaveText(['词条来源'])
  const source=dialog.getByRole('link',{name:'测试词库'})
  await expect(source).toBeHidden()
  await expect(dialog.locator('details')).toHaveCSS('border-top-width','0px')
  await dialog.getByText('词条来源').click()
  await expect(source).toBeVisible()
  await expect(dialog.locator('details')).toHaveCSS('border-top-width','0px')
  await dialog.getByRole('button',{name:'关闭'}).click()
  await page.getByRole('button',{name:'exhibition',exact:true}).click()
  await page.setViewportSize({width:375,height:800})
  await expect(tags.locator('.tag')).toHaveText(['CEFR B2','大学英语四级','大学英语六级','雅思','托福'])
  await expect(tags.getByText('托福')).toBeInViewport()
})
