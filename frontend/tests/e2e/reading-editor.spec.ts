import { expect, test } from '@playwright/test'

test('reader image width survives drag, precise sizing, undo, and reopening',async({page})=>{
  await page.setViewportSize({width:1440,height:900})
  const src=await page.evaluate(()=>{
    const canvas=document.createElement('canvas')
    canvas.width=480
    canvas.height=240
    canvas.getContext('2d')!.fillRect(0,0,480,240)
    return canvas.toDataURL()
  })
  let doc={type:'doc',content:[
    {type:'paragraph',content:[{type:'text',text:'Field notes'}]},
    {type:'paragraph',content:[{type:'image',attrs:{src,alt:'Map'}}]},
    {type:'paragraph',content:[{type:'text',text:'Scale 1:100'}]},
  ]}
  let revision=1
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname
    if(path.endsWith('/documents/4321') && req.method()==='PUT'){
      doc=req.postDataJSON().content.doc
      revision++
    }
    const data=path.endsWith('/users/me')?{id:100001,username:'image-editor'}
      :path.endsWith('/auth/csrf')?{headerName:'X-CSRF',token:'fixture'}
      :path.endsWith('/users/me/preferences')?{preferences:{quickSetupPending:false}}
      :path.endsWith('/folders/tree')?{rootId:'1',items:[]}
      :path.endsWith('/tasks')?{items:[]}
      :path.endsWith('/documents/4321')?{title:'Images',revision,content:{version:1,doc}}
      :[]
    await route.fulfill({json:{data}})
  })
  await page.goto('/documents/4321')
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  const image=page.getByRole('img',{name:'Map',exact:true})
  await button('编辑').click()
  await image.click()
  const field=page.getByRole('spinbutton',{name:'图片宽度'})
  await expect(field).toHaveValue('480')
  const handle=page.locator('[data-resize-handle=right]')
  const box=(await handle.boundingBox())!
  await page.mouse.move(box.x+box.width/2,box.y+box.height/2)
  await page.mouse.down()
  await page.mouse.move(box.x+box.width/2-40,box.y+box.height/2,{steps:5})
  await page.mouse.up()
  await expect.poll(async()=>Number(await field.inputValue())).toBeLessThan(480)
  await button('撤销').click()
  await expect(image).toHaveCSS('width','480px')
  await image.click()
  await field.fill('320')
  await field.press('Enter')
  await expect(image).toHaveCSS('width','320px')
  await expect(image).toHaveCSS('height','160px')
  await button('右对齐').click()
  await expect(image.locator('xpath=ancestor::p')).toHaveCSS('text-align','right')
  await button('阅读').click()
  await expect(page.locator('.source-block img')).toHaveAttribute('width','320')
  await expect(page.locator('.reading-title small button')).toHaveText('已保存')
  await page.reload()
  await expect(image).toHaveCSS('width','320px')
  await expect(image.locator('xpath=ancestor::p')).toHaveCSS('text-align','right')
  await button('编辑').click()
  await image.click()
  await button('恢复图片原始大小').click()
  await expect(image).toHaveCSS('width','480px')
  const editor=page.getByRole('textbox',{name:'编辑文档正文'})
  await editor.getByText('Field notes',{exact:true}).dblclick()
  await page.getByRole('combobox',{name:'文字字号'}).click()
  await page.getByRole('option',{name:'22 px'}).click()
  await expect(editor.locator('span[style*="font-size"]')).toHaveCSS('font-size','22px')
  await editor.getByText('Scale 1:100',{exact:true}).click()
  const picked=page.waitForEvent('filechooser')
  await button('插入图片').click()
  await (await picked).setFiles({name:'sketch.png',mimeType:'image/png',buffer:Buffer.from(src.split(',')[1],'base64')})
  await expect(page.getByRole('img',{name:'sketch.png'})).toBeVisible()
  await editor.getByText('Field notes',{exact:true}).click()
  await button('插入表格').click()
  const table=page.locator('.editor-container table')
  await expect(table.locator('tr')).toHaveCount(3)
  await table.locator('td').first().click()
  await page.getByRole('combobox',{name:'表格操作'}).click()
  await page.getByRole('option',{name:'在下方插入行'}).click()
  await expect(table.locator('tr')).toHaveCount(4)
  await page.getByRole('combobox',{name:'表格操作'}).click()
  await page.getByRole('option',{name:'在下方插入行'}).click()
  await expect(table.locator('tr')).toHaveCount(5)
})

test('block moves keep annotations attached, merged text and slash headings survive reopening',async({page})=>{
  await page.setViewportSize({width:1320,height:850})
  const paragraph=(text:string)=>({type:'paragraph',content:[{type:'text',text}]})
  let content={version:1,doc:{type:'doc',content:['Keep','reading','Final'].map(paragraph)},
    notes:[{id:'n1',quote:'reading',body:'annotation',pos:6,from:7,to:14,createdAt:new Date().toISOString()}],
    translations:[{pos:6,text:'阅读',source:'reading'}],words:[]}
  let revision=1
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname
    if(path.endsWith('/documents/7654') && req.method()==='PUT'){
      content=req.postDataJSON().content
      revision++
    }
    const data=path.endsWith('/users/me')?{id:201,username:'reader-editor'}
      :path.endsWith('/auth/csrf')?{headerName:'X-CSRF',token:'fixture'}
      :path.endsWith('/users/me/preferences')?{preferences:{quickSetupPending:false}}
      :path.endsWith('/folders/tree')?{rootId:'1',items:[]}
      :path.endsWith('/tasks')?{items:[]}
      :path.endsWith('/documents/7654')?{id:'7654',format:'MD',title:'Field notes',revision,content}:[]
    await route.fulfill({json:{data}})
  })
  await page.goto('/documents/7654')
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  const editor=page.getByRole('textbox',{name:'编辑文档正文'})
  const action=async(name:string)=>{
    await button('段落操作').click()
    await page.getByRole('menuitem',{name,exact:true}).click()
  }
  await button('编辑').click()
  await editor.getByText('reading',{exact:true}).click()
  await action('上移一块')
  await expect(editor.locator('p').first()).toHaveText('reading')
  await expect.poll(()=>content.notes[0].from).toBe(1)
  expect(content.notes[0].to).toBe(8)
  expect(content.translations[0].pos).toBe(0)
  await button('撤销').click()
  await expect.poll(()=>content.notes[0].from).toBe(7)
  expect(content.translations[0].pos).toBe(6)
  await editor.getByText('reading',{exact:true}).click()
  await action('与上一段合并')
  await expect(editor.locator('p').first()).toHaveText('Keep reading')
  await editor.evaluate(root=>{
    const parts=root.querySelectorAll('p')
    const range=document.createRange()
    range.setStart(parts[0].firstChild!,0)
    range.setEnd(parts[1].firstChild!,parts[1].textContent!.length)
    const selection=window.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
  })
  await button('合并所选段落').click()
  await expect(editor.locator('p')).toHaveText('Keep reading Final')
  await button('撤销').click()
  await expect(editor.locator('p')).toHaveText(['Keep reading','Final'])
  await editor.getByText('Final',{exact:true}).dblclick()
  await button('选区加粗').click()
  await expect(editor.locator('strong')).toHaveText('Final')
  await action('在下方插入段落')
  await page.keyboard.type('/h2')
  await expect(page.getByRole('option',{name:'二级标题'})).toBeVisible()
  await page.keyboard.press('Enter')
  await page.keyboard.type('Results')
  await expect(editor.locator('h2')).toHaveText('Results')
  await button('阅读').click()
  await expect(page.locator('.reading-title small button')).toHaveText('已保存')
  await page.reload()
  await expect(page.locator('.source-block h2')).toHaveText('Results')
  await expect(page.locator('.source-block strong')).toHaveText('Final')
  expect(content.notes[0]).toMatchObject({pos:0,from:6,to:13})
})
