import {test,expect} from '@playwright/test'

test('select, explain, save and reopen a subtitle lesson',async({page})=>{
  const items:unknown[]=[]
  let count=0
  const line={id:'5',resourceId:'5',startMs:2300,endMs:5200,learningText:'Please steer clear of trouble.',nativeText:'请远离麻烦。'}
  await page.route('**/api/v1/**',async r=>{
    const req=r.request()
    const path=new URL(req.url()).pathname.slice(7)
    let data:unknown={items:[],total:0}
    switch(path){
      case '/wordbook/highlights':data={en:['STEER   clear of']};break
      case '/users/me':data={id:'1',username:'test'};break
      case '/users/me/preferences':data={preferences:{quickSetupPending:false}};break
      case '/auth/csrf':data={token:'test',headerName:'X-CSRF'};break
      case '/folders/tree':data={rootId:'1',items:[]};break
      case '/videos/1':data={id:'1',title:'Test',mediaKind:'VIDEO',durationMs:6000};break
      case '/videos/1/study-progress':data={positionMs:0};break
      case '/videos/1/notes':case '/agent/groups':case '/agent/chats':case '/ai/providers':data=[];break
      case '/videos/1/subtitle-tracks':data=[{id:'2',learningLanguage:'en',nativeLanguage:'zh'}];break
      case '/subtitle-tracks/2/segments':data={items:[line],total:1};break
      case '/agent/models':data={items:[{id:'7',name:'mock'}]};break
      case '/agent/subtitle-lessons/explain':{
        const request=req.postDataJSON()
        expect(request.line.focus).toBe('steer clear of')
        expect(request.line.learningText).toBe(line.learningText)
        expect(new URL(req.url()).searchParams.get('stream')).toBe('true')
        if (!count++) {
          await new Promise(resolve=>setTimeout(resolve,1300))
          await r.fulfill({json:{data:{answer:'这段过期讲解不应出现'}}})
          return
        }
        const result={id:'lesson',title:'Test',line:request.line,question:request.question,answer:'## 举一反三\n远离危险。'}
        await r.fulfill({contentType:'application/x-ndjson',body:[{waiting:true},{delta:'## 举一反三'},{result}].map(v=>JSON.stringify(v)+'\n').join('')})
        return
      }
      case '/agent/subtitle-lessons':
        if(req.method()==='POST')items.push({lesson:req.postDataJSON(),available:true,createdAt:new Date().toISOString()})
        data=items
    }
    await r.fulfill({json:{data}})
  })
  await page.goto('/study/1')
  const row=page.locator('.study-word-line:visible').first()
  await expect(row).toContainText('steer clear of')
  await expect(row.locator('.saved-token')).toHaveText(['steer','clear','of'])
  await expect(row.locator('.saved-token').first()).toHaveCSS('font-weight','750')
  await row.evaluate(el=>{
    const tokens=el.querySelectorAll('.word-token')
    const range=document.createRange()
    range.setStartBefore(tokens[1])
    range.setEndAfter(tokens[3])
    window.getSelection()!.removeAllRanges()
    window.getSelection()!.addRange(range)
    el.dispatchEvent(new MouseEvent('mouseup',{bubbles:true}))
  })
  await page.getByRole('button',{name:'问问 AI'}).click()
  await page.getByRole('button',{name:'停止讲解'}).click()
  await expect(page.getByText('已停止讲解。')).toBeVisible()
  await page.getByRole('button',{name:'重试讲解'}).click()
  await expect(page.getByText('远离危险。')).toBeVisible()
  await page.getByRole('button',{name:'保存到智能体'}).click()
  await page.getByText('查看记录').click()
  await page.getByRole('button',{name:/steer clear of/}).click()
  await expect(page.getByText('远离危险。')).toBeVisible()
  await expect(page.getByRole('dialog').getByRole('link')).toHaveAttribute('href',/study\/1\?at=2300/)
})
