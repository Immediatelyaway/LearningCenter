import { test, expect, type Page } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { skipQuickSetup } from './quickSetup'

async function openFolder(page: Page) {
  const user = 'paste_'+Date.now()+'_'+Math.floor(Math.random()*10000)
  await page.goto('/register')
  await page.getByLabel('用户名',{exact:true}).fill(user)
  await page.getByLabel('邮箱',{exact:true}).fill(user+'@example.test')
  await page.locator('input[autocomplete=new-password]').fill('local-browser-test-password')
  await page.getByRole('button',{name:'创建账户'}).click()
  await expect(page).toHaveURL(/\/library$/)
  await skipQuickSetup(page)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'新建文件夹'}).click()
  await page.getByLabel('文件夹名称').fill('听力练习')
  await page.getByRole('button',{name:'创建',exact:true}).click()
  await page.getByRole('button',{name:'听力练习',exact:true}).click()
  await expect(page).toHaveURL(/\/library\/\d+$/)
  await expect(page.getByRole('heading',{name:'文件夹为空'})).toBeVisible()
  return new URL(page.url()).pathname.split('/').at(-1)
}

test('library pastes media directly into its folder and appends further file selections', async ({page},testInfo) => {
  const destination = await openFolder(page)
  const file = testInfo.outputPath('silent.wav')
  execFileSync('ffmpeg',['-v','error','-y','-f','lavfi','-i','anullsrc=r=16000:cl=mono','-t','1',file])
  const buffer = readFileSync(file)
  const uploads: string[] = []
  page.on('request',request => {
    if (request.method()==='POST' && request.url().endsWith('/api/v1/uploads')) uploads.push(request.postDataJSON().folderId)
  })
  // Mixed paste, ordinary edit fields, and open dialogs must not lead to unexpected uploads.
  const paste = () => page.evaluate(bytes=>{
    const data = new DataTransfer()
    for (const name of ['一.wav','二.wav','二.wav','附注.txt']) data.items.add(new File([Uint8Array.from(bytes)],name))
    const event = new ClipboardEvent('paste',{clipboardData:data,cancelable:true,bubbles:true})
    return !(document.activeElement || document.body).dispatchEvent(event)
  },[...buffer])
  await page.getByRole('textbox',{name:'资料库搜索'}).focus()
  expect(await paste()).toBe(false)
  await page.getByRole('button',{name:'新建或添加'}).click()
  await page.getByRole('button',{name:'新建文件夹'}).click()
  await page.getByRole('dialog').getByRole('button',{name:'取消'}).focus()
  expect(await paste()).toBe(false)
  await page.getByRole('dialog').getByRole('button',{name:'取消'}).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.getByRole('heading',{name:'文件夹为空'}).click()
  expect(await paste()).toBe(true)
  const documents=page.getByRole('dialog',{name:'导入文档'})
  await expect(documents).toContainText('附注.txt')
  await documents.getByRole('button',{name:'取消'}).click()
  await expect(page.getByText(/2 个文件已加入上传队列/)).toBeVisible()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect(page.getByRole('row').filter({hasText:/[一二]\.wav/})).toHaveCount(2,{timeout:35000})
  expect(uploads).toEqual([destination,destination])

  const pick = (index: number) => ({name:'第'+index+'节.wav',mimeType:'audio/wav',buffer})
  await page.setViewportSize({width:390,height:844})
  const add=page.getByRole('button',{name:'新建或添加'})
  await add.click()
  await expect(page.getByRole('button',{name:'上传资源'})).toBeInViewport()
  await page.keyboard.press('Escape')
  await expect(add).toHaveAttribute('aria-expanded','false')
  await add.click()
  const picker=page.waitForEvent('filechooser')
  await page.getByRole('button',{name:'上传资源'}).click()
  await page.setViewportSize({width:1280,height:800})
  await (await picker).setFiles(Array.from({length:20},(_,i)=>pick(i)))
  const dialog = page.getByRole('dialog',{name:'上传资源'})
  await dialog.getByLabel('添加文件').setInputFiles(pick(20))
  await expect(dialog.getByText(/已选 21 个/)).toBeVisible()
  await dialog.getByRole('button',{name:'移除 第20节.wav'}).click()
  await expect(dialog.getByText(/已选 20 个/)).toBeVisible()
})

test('desktop Finder paste links the whole batch in its original directory without uploading copies',async ({page})=>{
  await page.addInitScript(()=>{
    Object.defineProperty(window,'webkit',{value:{messageHandlers:{
      linguaLocalMedia:{postMessage:async()=>[]},
      linguaLocalFiles:{postMessage:async (request:{action:string;token:string;account:string})=>{
        if (request.action!=='paste' || request.token!=='selection-token' || !request.account) throw new Error('无效选择')
        await new Promise(resolve=>window.addEventListener('release-files',resolve,{once:true}))
        const media = Array.from({length:20},(_,index)=>({
          key:crypto.randomUUID(), filename:'本地文件 '+index+'.mp3', sizeBytes:10000, durationMs:5000, index,
        }))
        return {media,documents:[],skipped:0}
      }},
    }}})
  })
  const folder = await openFolder(page)
  const links: Record<string,unknown>[] = []
  let uploads = 0
  page.on('request',request=>{
    if (request.url().includes('/api/v1/uploads')) uploads++
    if (request.url().endsWith('/api/v1/library/local-files')) links.push(request.postDataJSON())
  })
  const paste = () => page.evaluate(()=>!window.dispatchEvent(new CustomEvent('lingua-desktop-files',{
    detail:{token:'selection-token'},cancelable:true,
  })))
  await page.getByRole('textbox',{name:'资料库搜索'}).focus()
  expect(await paste()).toBe(false)
  await page.getByRole('heading',{name:'文件夹为空'}).click()
  expect(await paste()).toBe(true)
  await page.getByRole('navigation',{name:'目录路径'}).getByRole('link',{name:'资料库',exact:true}).click()
  await expect(page).toHaveURL(/\/library$/)
  await page.evaluate(()=>window.dispatchEvent(new Event('release-files')))
  await expect(page.getByText('已链接 20 个本地文件')).toBeVisible()
  expect(links).toHaveLength(20)
  expect(links.every(link=>link.folderId===folder && !('index' in link))).toBe(true)
  await page.getByRole('button',{name:'听力练习',exact:true}).click()
  await expect(page.getByRole('row').filter({hasText:'本地文件'})).toHaveCount(20)
  expect(uploads).toBe(0)
})
