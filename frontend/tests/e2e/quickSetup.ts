import { expect, type Page } from '@playwright/test'

export async function accountPreferences(page: Page) {
  const response = await page.request.get('/api/v1/users/me/preferences')
  expect(response.ok(), await response.text()).toBe(true)
  return (await response.json()).data as { theme:string; accentColor:string; preferences:Record<string,unknown> }
}

export async function skipQuickSetup(page: Page) {
  if ((await accountPreferences(page)).preferences.quickSetupPending!==true) return
  const dialog = page.getByRole('dialog', { name:'快速设置', exact:true })
  await dialog.getByRole('button', { name:'跳过', exact:true }).click()
  await expect.poll(async()=> (await accountPreferences(page)).preferences.quickSetupPending).toBe(false)
}
