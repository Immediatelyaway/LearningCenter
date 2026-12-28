import {test,expect} from '@playwright/test'

test('Windows path is handled by the native bridge and the chat only gets an authorized ID',async({page})=>{
  test.skip(!process.env.TEST_DESKTOP,'Requires packaged full edition')
  const chat={id:'8',title:'test',approval:'CHANGES',strength:'BALANCED',modelId:'7',busy:false}
  const media={key:'ad89808d-2a03-468f-ab7e-7a3757f1cd0a',filename:'Test video.mp4',sizeBytes:2500,durationMs:10000}
  await page.addInitScript(file=>{
    const events=new EventTarget()
    Object.defineProperty(window,'chrome',{value:{webview:{
      addEventListener:events.addEventListener.bind(events),
      postMessage:(req:{id:string;action:string;filename?:string})=>{
        sessionStorage.setItem(req.action,JSON.stringify(req))
        events.dispatchEvent(new MessageEvent('message',{data:{id:req.id,result:req.action==='linkPath' ? file : true}}))
      },
    }},configurable:true})
  },media)
  let sent:Record<string,unknown>|undefined
  await page.route('**/api/v1/**',async r=>{
    const req=r.request(),path=new URL(req.url()).pathname.slice(7)
    let data:unknown=[]
    switch(path){
      case '/users/me':data={id:'1',username:'test'};break
      case '/users/me/preferences':data={preferences:{quickSetupPending:false,agentModelId:'7'}};break
      case '/auth/csrf':data={token:'test',headerName:'X-CSRF'};break
      case '/folders/tree':data={rootId:'1',items:[]};break
      case '/agent/models':data={items:[{id:'7',name:'mock'}]};break
      case '/agent/chats':data=req.method()==='POST'?chat:[];break
      case '/library/local-files':data={...media,id:'4',title:media.filename,localFileKey:media.key};break
      case '/agent/chats/8/turns':sent=req.postDataJSON();data={chat,messages:[]};break
      case '/agent/chats/8':data={chat,messages:[]};break
    }
    await r.fulfill({json:{data}})
  })
  await page.goto('/agent')
  await page.locator('.chat-strength-trigger').click()
  await page.getByText('模型参数',{exact:true}).click()
  await page.getByLabel('温度',{exact:true}).fill('0.3')
  await page.getByRole('button',{name:'保存参数'}).click()
  await expect(page.getByText('已保存，下次提问生效')).toBeVisible()
  await page.keyboard.press('Escape')
  await page.locator('.agent-composer textarea').fill('D:\\Videos\\Test video.mp4，帮我生成字幕')
  await page.locator('.composer-send').click()
  await expect.poll(()=>sent,{timeout:6000}).toMatchObject({text:'帮我生成字幕',contextVideoId:'4',scene:{id:'4'}})
  expect(sent).toMatchObject({options:{temperature:0.3}})
  expect(JSON.stringify(sent)).not.toContain('Videos')
  const requests=await page.evaluate(()=>[sessionStorage.linkPath,sessionStorage.authorizeRecognition])
  expect(JSON.parse(requests[0]).filename).toBe('D:\\Videos\\Test video.mp4')
  expect(JSON.parse(requests[1]).key).toBe(media.key)
})

test('selected phrase and neighboring lines reach the embedded agent',async({page})=>{
  const chat={id:'3',title:'test',modelId:'7',busy:false,approval:'CHANGES',strength:'BALANCED'}
  let sent:Record<string,unknown>|undefined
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
      case '/videos/1/notes':case '/agent/groups':case '/ai/providers':data=[];break
      case '/videos/1/subtitle-tracks':data=[{id:'2',learningLanguage:'en',nativeLanguage:'zh'}];break
      case '/subtitle-tracks/2/segments':data={items:[line,{...line,id:'6',resourceId:'6',startMs:5200,endMs:6000,learningText:'Thank you.'}],total:2};break
      case '/agent/models':data={items:[{id:'7',name:'mock'}]};break
      case '/agent/chats':data=req.method()==='POST'?chat:[];break
      case '/agent/chats/3/turns':sent=req.postDataJSON();data={chat,messages:[]};break
      case '/agent/chats/3':data={chat,messages:[]};break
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
  await page.getByRole('tab',{name:'智能体'}).click()
  await page.locator('.agent-composer textarea').fill('这句话是什么意思')
  await page.locator('.composer-send').click()
  await expect.poll(()=>sent,{timeout:5000}).toMatchObject({contextVideoId:'1',scene:{
    caption:line.learningText+'\n'+line.nativeText,selection:'steer clear of',after:'Thank you.',
  }})
})

test('desktop chat has a left inset below tabs and links both practice rounds',async({page})=>{
  test.skip(!process.env.TEST_DESKTOP,'Requires packaged full edition')
  await page.addInitScript(()=>{
    const events=new EventTarget()
    Object.defineProperty(window,'chrome',{value:{webview:{
      addEventListener:events.addEventListener.bind(events),
      postMessage:(req:{id:string;action:string;url:string})=>{
        if(req.action==='tabOpen')sessionStorage.setItem('opened-tab',req.url)
        events.dispatchEvent(new MessageEvent('message',{data:{id:req.id,result:true}}))
      },
    }},configurable:true})
  })
  const chat={id:'8',title:'创建两套题',approval:'CHANGES',strength:'BALANCED',modelId:'7',busy:false}
  const collected:string[]=[]
  const practices=['第一课','第二课'].map((title,i)=>({title,questionCount:2,practiceRoundId:String(i+1)}))
  await page.route('**/api/v1/**',async r=>{
    const path=new URL(r.request().url()).pathname.slice(7)
    let data:unknown=[]
    switch(path){
      case '/users/me':data={id:'1',username:'test'};break
      case '/users/me/preferences':data={preferences:{quickSetupPending:false}};break
      case '/auth/csrf':data={token:'test',headerName:'X-CSRF'};break
      case '/folders/tree':data={rootId:'1',items:[]};break
      case '/agent/models':data={items:[{id:'7',label:'mock'}]};break
      case '/documents/favorites':{
        const text=r.request().postDataJSON().text
        if(text) collected.push(text)
        data={id:'10',title:'收藏文档'}
        break
      }
      case '/agent/chats/8':data={chat,messages:[
        {role:'USER',id:'1',text:chat.title,createdAt:'2026-01-01T00:00:00Z'},
        {role:'ASSISTANT',id:'2',text:'已创建两套自测',createdAt:'2026-01-01T00:00:01Z',details:{tool:'CREATE_PRACTICE',practices}},
      ]};break
    }
    await r.fulfill({json:{data}})
  })
  await page.goto('/agent/8')
  const heading=page.locator('.agent-page-heading h1')
  await expect(heading).toHaveText(chat.title)
  await page.evaluate(()=>window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:{active:'1',current:'1',items:[{id:'1',title:'test'}]}})))
  await expect(page.locator('.desktop-tabs')).toBeVisible()
  const inset=await heading.evaluate(el=>el.getBoundingClientRect().left-el.closest('header')!.getBoundingClientRect().left)
  expect(inset).toBeGreaterThanOrEqual(16)
  const reply=page.locator('.agent-reply .agent-markdown p').first()
  await reply.evaluate(el=>{
    const range=document.createRange()
    const node=document.createTreeWalker(el,NodeFilter.SHOW_TEXT,{acceptNode:n=>n.textContent?.includes("两套自测")?NodeFilter.FILTER_ACCEPT:NodeFilter.FILTER_SKIP}).nextNode()!
    range.setStart(node,3)
    range.setEnd(node,7)
    window.getSelection()!.removeAllRanges()
    window.getSelection()!.addRange(range)
    el.dispatchEvent(new MouseEvent('mouseup',{bubbles:true}))
  })
  await page.getByRole('button',{name:'收藏选段'}).click()
  await expect.poll(()=>collected).toEqual(['两套自测'])
  await expect(page.getByRole('link',{name:'收藏文档',exact:true})).toHaveAttribute('target','_blank')
  const links=page.locator('a.agent-reference')
  await expect(links).toHaveCount(2)
  for (const [index,title] of ['第一课','第二课'].entries()) {
    await expect(links.nth(index)).toContainText(title)
    await expect(links.nth(index)).toHaveAttribute('target','_blank')
    await expect(links.nth(index)).toHaveAttribute('href','/practice?round='+(index+1))
    await links.nth(index).click()
    await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('opened-tab'))).toBe(new URL('/practice?round='+(index+1),page.url()).href)
    await expect(page).toHaveURL(/\/agent\/8$/)
  }
})

test('Windows offers a directory after a cancelled path confirmation and returns a matching receipt',async({page})=>{
  test.skip(!process.env.TEST_DESKTOP)
  await page.addInitScript(()=>{
    const events=new EventTarget()
    Object.defineProperty(window,'chrome',{value:{webview:{
      addEventListener:events.addEventListener.bind(events),
      postMessage:(req:{id:string;action:string;directory:string})=>{
        if(req.action==='relinkFolder')sessionStorage.setItem('folder',req.directory)
        const result=req.action==='relinkFolder' && req.directory===''?{linked:1,skipped:[1]}:null
        events.dispatchEvent(new MessageEvent('message',{data:{id:req.id,result}}))
      }
    }},configurable:true})
  })
  const chat={id:'8',title:'重新链接',approval:'CHANGES',strength:'BALANCED',busy:false}
  const messages=[{role:'USER',id:'1',text:'D:\\Media\\英语视频。帮我重新链接资源库中已有的资源',createdAt:'2026-01-01T00:00:00Z'}]
  let decision=''
  await page.route('**/api/v1/**',async r=>{
    const path=new URL(r.request().url()).pathname.slice(7)
    let data:unknown=[]
    switch(path){
      case '/users/me':data={id:'1',username:'test'};break
      case '/users/me/preferences':data={preferences:{quickSetupPending:false}};break
      case '/auth/csrf':data={token:'test',headerName:'X-CSRF'};break
      case '/folders/tree':data={rootId:'1',items:[]};break
      case '/agent/models':data={items:[]};break
      case '/agent/chats/8':data={chat,messages,pending:{id:'12',kind:'QUESTION',title:'匹配目录',tool:'RELINK_FOLDER',
        data:{files:[1,2].map(i=>({key:String(i),filename:i+'.mp4',sizeBytes:4000}))}}};break
      case '/agent/chats/8/resolve':decision=r.request().postDataJSON().decision;data={chat,messages};break
    }
    await r.fulfill({json:{data}})
  })
  await page.goto('/agent/8')
  await expect.poll(()=>page.evaluate(()=>sessionStorage.getItem('folder'))).toEqual('D:\\Media\\英语视频')
  await page.getByRole('button',{name:'选择目录并匹配'}).click()
  await expect.poll(()=>decision).toBe('1,1')
  expect(await page.evaluate(()=>sessionStorage.getItem('folder'))).toBe('')
})
