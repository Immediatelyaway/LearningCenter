import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { strFromU8, unzipSync } from 'fflate'

const button=(page:Page,name:string)=>page.getByRole('button',{name,exact:true})
const text=(text:string,marks:object[]=[])=>({type:'text',text,marks})
const para=(value:string)=>({type:'paragraph',content:[text(value)]})

async function fixture(page:Page){
  const src=await page.evaluate(()=>{
    const canvas=document.createElement('canvas')
    canvas.width=480
    canvas.height=112
    const ctx=canvas.getContext('2d')!
    ctx.fillStyle='#184465'
    ctx.fillRect(0,0,480,112)
    ctx.fillStyle='#6be0b2'
    for(let i=0;i<6;i++)ctx.fillRect(26+i*75,85-i*12,52,12+i*12)
    return canvas.toDataURL()
  })
  const row=(values:string[],header=false)=>({type:'tableRow',content:values.map(value=>({
    type:header?'tableHeader':'tableCell',content:[para(value)],
  }))})
  let doc={type:'doc',content:[
    {type:'heading',attrs:{level:2},content:[text('Field notes')]},
    {type:'paragraph',content:[text('Read',[{type:'bold'}]),text('ing helps. Reading matters. Keep reading.')]},
    {type:'paragraph',content:[text('原文与译文  '),text('Example',[{type:'link',attrs:{href:'https://example.org/'}}]),text('  '),{type:'formula',attrs:{latex:'E=mc^2'}}]},
    {type:'paragraph',content:[{type:'image',attrs:{src,alt:'每周进展'}}]},
    {type:'table',content:[row(['Week','本周主题'],true),row(['01','Reading & writing']),row(['02','听力和口语'])]},
    {type:'orderedList',content:['Listen','Repeat'].map(s=>({type:'listItem',content:[para(s)]}))},
    {type:'codeBlock',content:[text('const count = 10\nconsole.log(count)')]},
    ...Array.from({length:28},(_,i)=>para('第 '+(i+1)+' 节　细读原文，把不熟悉的表达记录下来。 A short example for close study.')),
  ]}
  let revision=1
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname
    if(path.endsWith('/documents/4321') && req.method()==='PUT'){
      doc=req.postDataJSON().content.doc
      revision++
    }
    const data=path.endsWith('/users/me')?{id:100001,username:'writer'}
      :path.endsWith('/auth/csrf')?{headerName:'X-CSRF',token:'fixture'}
      :path.endsWith('/users/me/preferences')?{preferences:{quickSetupPending:false}}
      :path.endsWith('/folders/tree')?{rootId:'1',items:[]}
      :path.endsWith('/tasks')?{items:[]}
      :path.endsWith('/documents/4321')?{title:'双语研读笔记.md',revision,content:{version:1,doc,
        notes:[{id:'1',pos:0,body:'留意语境',quote:'Field notes',createdAt:'2026-12-01'}],
        words:[{id:'2',lemma:'study',definition:'学习，研究',quote:'close study',pos:0,language:'en'}],
        translations:[{pos:0,source:'Field notes',text:'实地笔记'},{pos:13,source:'Outdated',text:'过期译文'}],
      }}:[]
    await route.fulfill({json:{data}})
  })
  await page.goto('/documents/4321')
  await expect(button(page,'编辑')).toBeVisible()
}

test('export manuscript in four formats, optional study material, no stale translations',async({page},info)=>{
  await fixture(page)
  for(const [format,ext] of [['Markdown','md'],['纯文本','txt'],['Word','docx'],['PDF','pdf']]){
    await button(page,'导出文档').click()
    await button(page,format).click()
    if(ext!=='txt')for(const label of ['译文','批注','词汇表'])await page.getByRole('checkbox',{name:new RegExp('^'+label)}).check()
    const pending=page.waitForEvent('download')
    await button(page,'导出 '+format).click()
    const download=await pending
    expect(download.suggestedFilename()).toBe('双语研读笔记.'+ext)
    const path=join(process.env.QA_EXPORT_DIR||info.outputDir,'qa.'+ext)
    await download.saveAs(path)
    const data=readFileSync(path)
    if(ext==='pdf'){
      expect(data.subarray(0,5).toString()).toBe('%PDF-')
      expect(data.length).toBeGreaterThan(5000)
      continue
    }
    const zip=ext==='docx'?unzipSync(data):null
    const body=zip?strFromU8(zip['word/document.xml']):data.toString()
    for(const value of ['Field notes','本周主题','E=mc^2','第 28 节','const count'])expect(body).toContain(value)
    expect(body).not.toContain('过期译文')
    for(const value of ['留意语境','实地笔记','学习，研究']){
      if(ext==='txt')expect(body).not.toContain(value)
      else expect(body).toContain(value)
    }
    if(zip){
      expect(body).toContain('<w:tbl>')
      expect(body).toContain('w:hyperlink')
      expect(Object.keys(zip).some(name=>name.startsWith('word/media/'))).toBe(true)
    }
    if(ext==='md')expect(body).toContain('data:image/png;base64,')
  }
})

test('find across marks, replace, undo, save and export just a selected passage',async({page})=>{
  await fixture(page)
  await button(page,'编辑').click()
  const editor=page.locator('.reading-editor .ProseMirror').first()
  await editor.click()
  await page.keyboard.press('Control+h')
  await page.getByLabel('查找内容').fill('Reading')
  await expect(page.getByRole('search').getByText('1 / 4')).toBeVisible()
  await button(page,'区分大小写').click()
  await expect(page.getByRole('search').getByText('1 / 3')).toBeVisible()
  await page.getByLabel('替换内容').fill('Study')
  await button(page,'全部替换').click()
  await expect(editor).toContainText('Study helps. Study matters. Keep reading.')
  await button(page,'关闭查找').click()
  await button(page,'撤销').click()
  await expect(editor).toContainText('Reading helps. Reading matters.')
  await button(page,'重做').click()
  await button(page,'阅读').click()
  await expect(page.locator('.reading-title small button')).toHaveText('已保存')
  await page.reload()
  const line=page.locator('.source-block').filter({hasText:'Study helps.'}).first()
  await expect(line).toBeVisible()
  const strong=line.locator('strong').first()
  await strong.dblclick()
  await button(page,'导出选段').click()
  await expect(page.getByRole('radio',{name:'仅选中内容'})).toBeChecked()
  await button(page,'纯文本').click()
  const pending=page.waitForEvent('download')
  await button(page,'导出 纯文本').click()
  const body=readFileSync((await (await pending).path())!,'utf8')
  expect(body).toContain('Study')
  expect(body).not.toContain('matters')
  expect(body).not.toContain('本周主题')
})

test('focus, width, scrolling, phone and tablet toolbars',async({page})=>{
  await fixture(page)
  await button(page,'专注模式').click()
  await expect(page.locator('.reader-root')).toHaveClass(/focused/)
  const sheet=page.locator('.paper-window')
  const before=(await sheet.boundingBox())!.width
  await button(page,'阅读设置').click()
  await button(page,'宽松').click()
  await button(page,'关闭阅读设置').click()
  expect((await sheet.boundingBox())!.width).toBeGreaterThan(before)
  await page.getByLabel('阅读进度').press('End')
  await expect(page.getByLabel('阅读进度')).toHaveValue('100')
  await page.keyboard.press('Escape')
  await expect(button(page,'专注模式')).toBeVisible()
  for(const width of [820,390,320]){
    await page.setViewportSize({width,height:720})
    await expect.poll(()=>page.locator('.reading-top').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
    await button(page,'导出文档').click()
    await expect(page.locator('.export-fields')).toBeVisible()
    expect(await page.locator('.export-fields').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
    await button(page,'取消').click()
  }
  await button(page,'编辑').click()
  await button(page,'展开编辑工具').click()
  await expect(button(page,'收起编辑工具')).toBeVisible()
  await button(page,'收起编辑工具').click()
  await expect(page.locator('.reading-editor')).toBeVisible()
  expect(await page.locator('.reading-editor').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
})

test('reader dialogs respect motion preferences, available height and keyboard focus',async({page})=>{
  await page.setViewportSize({width:1280,height:820})
  await page.emulateMedia({reducedMotion:'no-preference'})
  await fixture(page)
  const trigger=button(page,'导出文档')
  const modal=page.getByRole('dialog',{name:'导出文档'})
  await trigger.click()
  await expect(modal).toBeVisible()
  expect((await modal.boundingBox())!.width).toBeGreaterThan(720)
  await expect(modal).not.toHaveCSS('animation-name','none')
  await page.keyboard.press('Escape')
  await expect(trigger).toBeFocused()
  await page.emulateMedia({reducedMotion:'reduce'})
  await trigger.press('Enter')
  await expect(modal).toHaveCSS('animation-name','none')
  for(const [width,height] of [[620,276],[320,420],[390,700]]){
    await page.setViewportSize({width,height})
    const area=modal.locator('.dialog-body')
    expect(await area.evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
    await expect(modal.getByRole('button',{name:'关闭',exact:true})).toBeInViewport({ratio:1})
    await expect(button(page,'导出 PDF')).toBeInViewport({ratio:1})
    const footer=modal.locator('.dialog-footer-bar')
    const before=await footer.boundingBox()
    await area.evaluate(el=>el.scrollTop=el.scrollHeight)
    expect(await footer.boundingBox()).toEqual(before)
  }
  await button(page,'取消').click()
  await expect(trigger).toBeFocused()
  await button(page,'阅读设置').click()
  await expect(button(page,'恢复默认排版')).toBeInViewport({ratio:1})
  await button(page,'关闭阅读设置').click()
  await button(page,'翻译与对照').click()
  const translation=page.getByRole('dialog',{name:'翻译与对照'})
  await expect(translation).toBeVisible()
  expect(await translation.locator('.dialog-body').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThanOrEqual(1)
})

test('local edits remain exportable after conflict and failed reload',async({page})=>{
  await fixture(page)
  await page.route('**/api/v1/documents/4321*',route=>route.fulfill({
    status:route.request().method()==='PUT'?409:503,json:{code:'CONFLICT',message:'文档版本已更新'},
  }))
  await button(page,'编辑').click()
  const editor=page.getByRole('textbox',{name:'编辑文档正文'})
  await editor.click()
  await page.keyboard.press('Control+End')
  await page.keyboard.insertText('未同步的文稿 123')
  await page.keyboard.press('Control+s')
  await button(page,'放弃本地更改并重载').click()
  await button(page,'先导出').click()
  await button(page,'纯文本').click()
  const pending=page.waitForEvent('download')
  await button(page,'导出 纯文本').click()
  expect(readFileSync((await (await pending).path())!,'utf8')).toContain('未同步的文稿 123')
  await button(page,'放弃本地更改并重载').click()
  await button(page,'确认重载').click()
  await expect(page.locator('.save-error')).toContainText('已保留本地修改')
  await expect(editor).toContainText('未同步的文稿 123')
})
