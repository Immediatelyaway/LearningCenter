import {test,expect} from '@playwright/test'
import {readFileSync} from 'node:fs'

// Load the exact WebView2 resource in an isolated, cross-origin player fixture.
// No upstream page, credentials or third-party media are used in these tests.
for(const [platform,embedUrl] of [
  ['哔哩哔哩','https://player.bilibili.com/player.html?bvid=BV1xx411c7mD&p=2'],
  ['抖音','https://open.douyin.com/player/video?vid=7355012345678901234']
]){
  test(platform+' keeps one player across seeks, saves confirmed progress and resumes',async({page,baseURL},testInfo)=>{
    await page.setViewportSize({width:1440,height:875})
    await page.addInitScript({content:readFileSync('../desktop/windows/StudyPlayer.js','utf8').replace('__WORKSPACE_ORIGIN__',new URL(baseURL!).origin)})
    await page.addInitScript(()=>{
      Object.defineProperty(window.chrome,'webview',{value:{addEventListener(){},postMessage(){}}})
    })
    const online={platform,embedUrl,url:'https://www.bilibili.com/video/BV1xx411c7mD/',startSeconds:8}
    const cues=['What do you want to learn today?', 'Let’s try something different.', 'It’s just around the corner.','Shall we take a walk?'].map((learningText,i)=>({
      learningText,nativeText:['你今天想学点什么？','我们试试不一样的。','就在拐角处。','要不要散散步？'][i],
      id:String(i+1),resourceId:String(i+1),startMs:i*8000,endMs:(i+1)*8000,revision:1,status:'final'
    }))
    const data:Record<string,unknown>={
      '/tasks':{items:[],total:0},'/users/me':{id:'1',username:'test'},'/auth/csrf':{headerName:'X-CSRF',token:'test'},
      '/users/me/preferences':{preferences:{quickSetupPending:false}},'/folders/tree':{rootId:'1',items:[]},
      '/videos/1':{id:'1',title:'日常英语 · A short walk',mediaKind:'VIDEO',mediaStatus:'READY',online},
      '/videos/1/notes':[],'/videos/1/playback':{online},'/videos/1/study-progress':{positionMs:0},
      '/videos/1/subtitle-tracks':[{id:'2',learningLanguage:'en',nativeLanguage:'zh',status:'READY',revision:1}],
      '/subtitle-tracks/2/segments':{items:cues,total:cues.length},
      '/wordbook/highlights':{en:['corner']},'/videos/1/learning-activity':{watchedMs:0,recentFromMs:0,recentRanges:[]}
    }
    let loads=0, watched=0
    await page.route('**/api/v1/**', async route=>{
      const req=route.request(), path=new URL(req.url()).pathname.slice(7)
      if(path.endsWith('study-progress') && req.method()==='PUT') data[path]={...req.postDataJSON(),lastStudiedAt:'2026-11-10'}
      if(path.endsWith('learning-activity') && req.method()==='POST') for(const item of req.postDataJSON().ranges) watched+=item.endMs-item.startMs
      await route.fulfill({json:{data:data[path] ?? []}})
    })
    await page.route(new URL(embedUrl).origin+'/**',async route=>{
      loads++
      await route.fulfill({contentType:'text/html',body:`<meta charset="utf-8"><style>body{background:#17202c;display:grid;place-content:center;height:100vh;margin:0;color:#d1dbe8;font:16px system-ui}video{display:none}</style>播放同步测试 · ${platform}
        <video></video><script>
        const el=document.querySelector('video')
        let at=0,rate=1,paused=false
        const signal=name=>el.dispatchEvent(new Event(name))
        Object.defineProperties(el,{
          readyState:{value:4},duration:{value:78},paused:{get:()=>paused},
          play:{value:()=>{paused=false;signal('playing');return Promise.resolve()}},
          pause:{value:()=>{paused=true;signal('pause')}},
          currentTime:{get:()=>at,set:value=>{at=value;signal('seeked')}},
          playbackRate:{get:()=>rate,set:value=>{rate=value;signal('ratechange')}}
        })
        </script>`})
    })
    await page.goto('/study/1')
    const play=page.getByRole('button',{name:'在映语内播放'})
    await expect(play).toBeVisible()
    expect(loads).toBe(0)
    await play.click()
    const media=page.frameLocator('iframe.online-frame').locator('video')
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBe(8)
    await page.getByRole('button',{name:'跳至 00:16',exact:true}).click()
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBe(16)
    await expect(page.locator('.video-captions')).toContainText('around the corner')
    await page.getByLabel('播放速度',{exact:true}).click()
    await page.getByRole('option',{name:'1.5×',exact:true}).click()
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.playbackRate)).toBe(1.5)
    await page.getByLabel('音量',{exact:true}).fill('0.45')
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.volume)).toBeCloseTo(.45)
    await media.evaluate(async(el:HTMLVideoElement)=>{
      for(let i=0;i<4;i++){await new Promise(r=>setTimeout(r,155));el.currentTime+=0.225}
    })
    await expect(page.locator('.player-time')).toContainText('01:18')
    await page.screenshot({path:testInfo.outputPath('sync.png'),animations:'disabled'})
    await page.evaluate(()=>window.dispatchEvent(new Event('lingua-tab-deactivated')))
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.paused)).toBe(true)
    await expect.poll(()=>data['/videos/1/study-progress']).toMatchObject({positionMs:16900,onlineDurationMs:78000,playbackRate:1.5})
    await expect.poll(()=>watched).toBeGreaterThan(0)
    expect(watched).toBeLessThan(2000)
    expect(loads).toBe(1)
    await page.reload()
    await play.click()
    await expect.poll(()=>media.evaluate((el:HTMLVideoElement)=>el.currentTime)).toBeCloseTo(16.9)
    expect(loads).toBe(2)
  })
}
