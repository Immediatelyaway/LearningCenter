import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { unzipSync, strFromU8 } from 'fflate'

test('收藏按搜索范围、类型跨页读取，四种版式可下载并保留练习答案',async({page},info)=>{
  if(process.env.TEST_DESKTOP) await page.addInitScript(()=>{
    const events=new EventTarget()
    Object.defineProperty(window,'chrome',{value:{webview:{
      addEventListener:events.addEventListener.bind(events),
      postMessage:(req:{id:string})=>events.dispatchEvent(new MessageEvent('message',{data:{id:req.id,result:true}})),
    }},configurable:true})
  })
  const entries = [
    ['exhibit','展出，展示','ɪɡˈzɪbɪt'],['steer clear of','避开，远离',''],['adventure','冒险，奇遇','ədˈventʃər'],
    ['at first glance','乍看之下',''],['evidence','证据，迹象','ˈevɪdəns'],['in advance','提前，预先',''],
    ['thoughtful','体贴的，考虑周到的','ˈθɔːtfl'],['make a difference','产生影响，有所作为',''],
  ]
  const words=Array.from({length:101},(_,i)=>{
    const [lemma,definitionNative,phoneticUs]=entries[i%entries.length]
    return {id:String(i+1),lemma:i===100?'lastWord':lemma,entry:{senses:[{definitionNative}],phoneticUs},
      createdAt:'2026-01-12T00:00:00Z',contexts:[{videoTitle:'英语会话 & 阅读',startMs:23100+i*11000}],
      note:i===0?'=1+1':i===2?'自定义 <记录> & 释义':''}
  })
  const lines=['This book is worth reading.','Let us take the scenic route.','Long sentence. '.repeat(200)+'lastSentence'].map((text,i)=>({
    id:String(i+1),createdAt:'2026-01-12T00:00:00Z',snapshot:{learningText:text,nativeText:['这本书值得一读。','我们走风景好的那条路吧。','很长的一句话。'][i],videoTitle:'会话与阅读',startMs:62000},
  }))
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url()), path=url.pathname.slice(7), q=url.searchParams
    const defaults:Record<string,unknown>={'/users/me':{id:'1',username:'export'},'/users/me/preferences':{preferences:{quickSetupPending:false}},'/folders/tree':{rootId:'1',items:[]}}
    let data=defaults[path]??[]
    if(path==='/wordbook'||path==='/favorite-lines/groups') {
      const all=path==='/wordbook' ? (q.get('q') ? words.slice(0,2):words) : [lines.slice(0,2),[lines[2]]]
      const size=Number(q.get('size')),start=(Number(q.get('page'))-1)*size
      data={items:all.slice(start,start+size),total:all.length}
    }
    await route.fulfill({json:{data}})
  })
  const button=(name:string)=>page.getByRole('button',{name,exact:true})
  const dialog=page.getByRole('dialog',{name:'导出收藏'})
  const toggle=(name:string)=>dialog.getByRole('checkbox',{name,exact:true})
  await page.goto('/favorites?tab=words&q=ex')
  await button('导出').click()
  await expect(dialog.getByText('共 2 条')).toBeVisible()
  await toggle('单词').uncheck()
  await expect(dialog.getByText('共 1 条')).toBeVisible()
  await expect(dialog.locator('.paper')).toContainText('steer clear of')
  await toggle('短语').uncheck()
  await expect(button('导出 PDF')).toBeDisabled()
  await toggle('单词').check()
  await toggle('短语').check()
  await dialog.getByRole('checkbox',{name:/仅导出搜索/}).uncheck()
  await expect(dialog.getByText('共 101 条')).toBeVisible()
  await button('取消').click()
  await page.goto('/favorites')
  for(const [k,template] of ['双语清单','双栏词卡','间隔复习','默写练习'].entries()){
    for(const [extension,format] of Object.entries({pdf:'PDF',docx:'Word',xlsx:'Excel'})){
      await button('导出').click()
      await expect(dialog.getByText('共 3 条')).toBeVisible()
      await toggle('单词').check()
      await toggle('短语').check()
      await toggle('个人备注').check()
      await expect(dialog.getByText('共 104 条')).toBeVisible()
      await button(template).click()
      await button(format).click()
      await dialog.getByRole('textbox',{name:'文档标题'}).fill('每周英语 · 会话与阅读')
      if(k===3) {
        await expect(dialog.locator('.paper')).not.toContainText('展出')
        await button('查看答案').click()
        await expect(dialog.locator('.paper')).toContainText('展出')
      }
      if(k===0 && extension==='pdf') {
        await page.setViewportSize({width:390,height:844})
        await expect(button('导出 PDF')).toBeInViewport()
        expect(await dialog.locator('.dialog-body').evaluate(el=>el.scrollWidth-el.clientWidth)).toBeLessThan(2)
        await page.screenshot({path:info.outputPath('phone.png')})
        await page.setViewportSize({width:1280,height:820})
      }
      if(extension==='pdf') await page.screenshot({path:info.outputPath(k+'-preview.png')})
      const saving=page.waitForEvent('download',{timeout:16000})
      await button('导出 '+format).click()
      const file=await saving
      expect(file.suggestedFilename()).toContain('每周英语')
      expect(file.suggestedFilename()).toMatch(new RegExp(extension+'$'))
      await file.saveAs(info.outputPath(k+'.'+extension))
      const bytes=readFileSync(await file.path())
      if(extension==='pdf') expect(bytes.subarray(0,5).toString()).toBe('%PDF-')
      else {
        const parts=unzipSync(bytes)
        const xml=strFromU8(parts[extension==='docx'?'word/document.xml':'xl/worksheets/sheet1.xml'])
        expect(xml).toContain('lastWord')
        expect(xml).toContain('lastSentence')
        expect(xml).not.toContain('<f>')
        if(extension==='xlsx' && k===3) {
          expect(xml).not.toContain('展示')
          expect(strFromU8(parts['xl/worksheets/sheet2.xml'])).toContain('展示')
        } else expect(xml).toContain('展示')
      }
    }
  }
})
