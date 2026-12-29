import { expect, test } from '@playwright/test'

test('online favorite clips use cue boundaries without touching the main playback position', async ({page})=>{
  const line={
    id:'5',playable:true,videoAvailable:true,mediaKind:'VIDEO',
    snapshot:{videoId:'8',videoTitle:'Listening',learningText:'I can hear you.',startMs:12500,endMs:14300},
  }
  const playback={title:'Listening',online:{platform:'Vimeo',url:'https://vimeo.com/1234',
    embedUrl:'https://player.vimeo.com/video/1234',startSeconds:45}}
  const responses:Record<string,unknown>={
    '/users/me':{id:'1',username:'test'},'/auth/csrf':{headerName:'X-CSRF',token:'test'},
    '/users/me/preferences':{preferences:{quickSetupPending:false}},'/folders/tree':{rootId:'1',items:[]},
    '/favorite-lines/groups':{items:[[line]],total:1},'/videos/8/playback':playback,
  }
  let loads=0, writes=0, localAttempts=0
  await page.route('**/fixture/absent.mp4',async route=>{
    localAttempts++
    await route.fulfill({status:404,body:''})
  })
  await page.route('https://player.vimeo.com/**',async route=>{
    loads++
    await route.fulfill({contentType:'text/html',body:`<script>
      window.addEventListener('message', event=>{
        if(event.data.method==='ping')parent.postMessage({event:'ready'},event.origin)
        if(event.data.method==='setCurrentTime') document.querySelector('button').disabled=false
      })
      function time(seconds){parent.postMessage({event:'timeupdate',data:{seconds}},'*')}
      </script><button disabled onclick="time(12.5)">play</button><button onclick="time(14.4)">finish</button>`})
  })
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname.slice(7)
    if(path.endsWith('/study-progress') && route.request().method()!=='GET')writes++
    await route.fulfill({json:{data:responses[path] ?? []}})
  })
  await page.goto('/favorites')
  const row=page.getByRole('listitem').filter({hasText:line.snapshot.learningText})
  await row.getByRole('button',{name:line.snapshot.learningText}).click()
  const dialog=page.getByRole('dialog',{name:'台词详情'})
  await expect(dialog.getByRole('link',{name:'原站打开'})).toHaveAttribute('href','https://vimeo.com/1234#t=12s')
  expect(loads).toBe(0)
  await dialog.getByRole('button',{name:'听原声'}).click()
  await expect(dialog.locator('iframe')).toHaveAttribute('src',/#t=12s$/)
  const frame=dialog.frameLocator('iframe')
  await frame.getByText('play').click()
  await expect(dialog.getByText(/手动控制片段/)).toHaveCount(0)
  await frame.getByText('finish').click()
  await expect(dialog.locator('iframe')).toHaveCount(0)
  await expect(dialog.getByRole('button',{name:'听原声'})).toBeVisible()
  await page.keyboard.press('Escape')
  // A local file takes priority. A failed open can still use the linked platform.
  responses['/videos/8/playback']={...playback,url:'/fixture/absent.mp4'}
  await row.getByRole('button',{name:'听原声'}).click()
  await expect(row.locator('iframe')).toBeVisible()
  expect(localAttempts).toBeGreaterThan(0)
  await page.evaluate(()=>window.dispatchEvent(new Event('lingua-tab-deactivated')))
  await expect(row.locator('iframe')).toHaveCount(0)
  expect(writes).toBe(0)

  // A short or restricted link has no embed. Keep a usable route to the original.
  responses['/videos/8/playback']=playback
  playback.online={platform:'抖音',url:'https://v.douyin.com/demo/',embedUrl:'',startSeconds:0}
  await row.getByRole('button',{name:line.snapshot.learningText}).click()
  await expect(dialog.getByRole('link',{name:'原站打开'})).toHaveAttribute('href',playback.online.url)
  await expect(dialog.getByRole('button',{name:'听原声'})).toHaveCount(0)
  expect(loads).toBe(2)
})
