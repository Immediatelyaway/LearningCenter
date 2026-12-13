import { expect, test, type Page } from '@playwright/test'

const identifier = 'desktop_test_rename'
const guestEmail = identifier + '@desktop.invalid'
const account = { id:'1', username:'learner', nickname:'Learner', email:'learner@example.test', avatarUrl:null }
const guest = { id:'2', username:identifier, nickname:'Local learner', email:guestEmail, avatarUrl:null }

async function mockDesktopAccounts(page: Page) {
  let current: typeof account | undefined
  let savedGuest: typeof guest | undefined
  let expireOnRecent = false
  const attempts: string[] = []
  let registrations = 0
  await page.addInitScript(name => {
    Object.defineProperty(window,'webkit',{value:{messageHandlers:{
      linguaDesktopGuest:{postMessage:async()=>({identifier:name,password:'synthetic-test-password'})},
    }}})
  }, identifier)
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1','')
    const data = (value: unknown) => route.fulfill({ json:{ data:value } })
    const unauthorized = () => route.fulfill({ status:401,json:{code:'INVALID_CREDENTIALS',message:'账户或密码错误'} })
    if (path==='/auth/csrf') return data({ token:'test',headerName:'X-CSRF-TOKEN' })
    if (path==='/auth/capabilities') return data({ accountEmail:false })
    if (path==='/auth/login') {
      const form = request.postDataJSON()
      attempts.push(form.identifier)
      current = [account,savedGuest].find(user=>user && [user.username,user.email].includes(form.identifier))
      return current ? data(current) : unauthorized()
    }
    if (path==='/auth/register') {
      registrations++
      if (savedGuest) return route.fulfill({ status:409,json:{code:'ACCOUNT_EXISTS',message:'用户名或邮箱已被使用'} })
      const { username,email } = request.postDataJSON()
      savedGuest = { ...guest, username,email }
      current = savedGuest
      return data(current)
    }
    if (path==='/auth/logout') {
      current = undefined
      return route.fulfill({ status:204 })
    }
    if (path==='/users/me') {
      if (!current) return unauthorized()
      if (request.method()==='PATCH') Object.assign(current,request.postDataJSON())
      return data(current)
    }
    if (path==='/users/me/preferences') return data({})
    if (path==='/folders/tree') return data({ rootId:'1', items:[] })
    if (path==='/tags') return data([])
    if (path==='/tasks/events') return route.fulfill({ status:204 })
    if (path==='/study/recent' && expireOnRecent) {
      current = undefined
      return unauthorized()
    }
    return data({ items:[],total:0 })
  })
  return { attempts, registrations:()=>registrations, expire:()=>{ expireOnRecent=true } }
}

test('desktop guest can reopen the same workspace after renaming their username', async ({page}) => {
  const mock = await mockDesktopAccounts(page)
  await page.goto('/library')
  await expect(page.getByRole('heading',{name:'我的资料库',exact:true})).toBeVisible()
  await page.getByRole('link',{name:'设置',exact:true}).click()
  await page.getByRole('textbox',{name:'用户名',exact:true}).fill('renamed_guest')
  await page.getByRole('button',{name:'保存资料',exact:true}).click()
  await expect(page.getByText('个人资料已保存')).toBeVisible()
  await page.getByRole('button',{name:'账户菜单',exact:true}).click()
  await page.getByRole('button',{name:'切换登录方式',exact:true}).click()
  await expect(page.getByRole('heading',{name:'登录',exact:true})).toBeVisible()
  await page.getByRole('button',{name:'免登录使用',exact:true}).click()
  await expect(page.getByRole('heading',{name:'我的资料库',exact:true})).toBeVisible()
  expect(mock.attempts.at(-1)).toBe(guestEmail)
  expect(mock.registrations()).toBe(1)
  const current = await page.evaluate(async () => (await (await fetch('/api/v1/users/me')).json()).data)
  expect(current).toMatchObject({id:guest.id,username:'renamed_guest'})
})

test('desktop returns to login when a regular account expires', async ({page}) => {
  const mock = await mockDesktopAccounts(page)
  await page.goto('/login')
  await page.getByLabel('邮箱或用户名',{exact:true}).fill(account.email)
  await page.getByLabel('密码',{exact:true}).fill('synthetic-test-password')
  await page.getByRole('button',{name:'登录',exact:true}).click()
  await expect(page.getByRole('heading',{name:'我的资料库',exact:true})).toBeVisible()
  mock.expire()
  await page.getByRole('link',{name:'最近学习',exact:true}).click()
  await expect(page.getByRole('heading',{name:'登录',exact:true})).toBeVisible()
  expect(new URL(page.url()).searchParams.get('next')).toBe('/recent')
  await page.goto('/recent')
  await expect(page.getByRole('heading',{name:'登录',exact:true})).toBeVisible()
  await expect(page.getByRole('button',{name:'免登录使用',exact:true})).toBeEnabled()
  expect(mock.attempts).toEqual([account.email])
  expect(mock.registrations()).toBe(0)
})

test('provider binding settings wait for saved data and show an unavailable model', async ({page}) => {
  let releaseBindings!: () => void
  const initialFetch = new Promise<void>(resolve => { releaseBindings=resolve })
  const savedBindings = { ASR:'9', TRANSLATION:'22' }
  const writes: Record<string,string>[] = []
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1','')
    const data = (value: unknown) => route.fulfill({ json:{ data:value } })
    if (path==='/users/me') return data(account)
    if (path==='/users/me/preferences' || path==='/auth/capabilities' || path==='/ai/recognition-capabilities') return data({})
    if (path==='/auth/csrf') return data({ token:'test',headerName:'X-CSRF-TOKEN' })
    if (path==='/ai/providers') return data([{ id:'7', name:'Test', providerType:'CUSTOM', apiProtocol:'OPENAI_COMPATIBLE', enabled:true }])
    if (path==='/ai/providers/7/models') return data([
      { id:'9', displayName:'Disabled ASR', modelIdentifier:'asr', enabled:false, capabilities:['ASR'] },
      { id:'22', displayName:'Translation', modelIdentifier:'translate', enabled:true, capabilities:['TEXT'] },
    ])
    if (path==='/ai/model-bindings') {
      if (request.method()==='PUT') {
        writes.push(request.postDataJSON())
        return data(writes.at(-1))
      }
      await initialFetch
      return data(savedBindings)
    }
    if (path==='/folders/tree') return data({rootId:'1',items:[]})
    if (path==='/tags') return data([])
    if (path==='/tasks/events') return route.fulfill({status:204})
    return data({items:[],total:0})
  })

  await page.goto('/settings/ai?view=bindings')
  const save=page.getByRole('button',{name:'保存绑定',exact:true})
  await expect(save).toBeDisabled()
  releaseBindings()
  const asr=page.getByRole('combobox',{name:'供应商语音模型',exact:true})
  await expect(asr).toHaveText('原绑定已不可用')
  await expect(save).toBeDisabled()
  await asr.click()
  await page.getByRole('option',{name:'未配置',exact:true}).click()
  await expect(save).toBeEnabled()
  await save.click()
  await expect.poll(()=>writes).toEqual([{TRANSLATION:'22'}])

  await page.getByRole('button',{name:'识别设置',exact:true}).click()
  await expect(page).toHaveURL(/\/settings\/ai$/)
  await page.goBack()
  await expect(save).toBeVisible()
  await expect(page.getByRole('button',{name:'用途绑定',exact:true})).toHaveAttribute('aria-pressed','true')
})
