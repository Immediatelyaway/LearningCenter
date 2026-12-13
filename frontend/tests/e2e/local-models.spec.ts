import { expect, test } from '@playwright/test'

test('configures a recommended Ollama model and saves a custom model', async ({ page }) => {
  const localUrl = 'http://host.docker.internal:11434/v1'
  const models: Array<{ id: string; modelIdentifier: string; displayName: string; capabilities: string[] }> = []
  let provider: Record<string, unknown> | undefined
  const readOnlyResponses: Record<string, unknown> = {
    '/users/me': { id: '1', username: 'learner', nickname: 'Learner', email: 'learner@example.test', avatarUrl: null },
    '/users/me/preferences': {},
    '/ai/model-bindings': {},
    '/ai/recognition-capabilities': { localOllamaUrl: localUrl },
    '/auth/csrf': { headerName: 'X-CSRF-TOKEN', token: 'test' },
    '/auth/capabilities': {},
    '/folders/tree': { rootId: '1', items: [] },
    '/tags': [],
    '/tasks': { items: [], total: 0 },
  }
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.replace('/api/v1', '')
    const method = route.request().method()
    const respond = (data: unknown) => route.fulfill({ json: { data } })
    if (path === '/ai/providers') {
      if (method === 'GET') return respond(provider ? [provider] : [])
      provider = { ...route.request().postDataJSON(), id: '1', revision: 1 }
      return respond(provider)
    }
    if (path === '/ai/providers/1/models') {
      if (method === 'GET') return respond(models)
      const model = { ...route.request().postDataJSON(), id: String(models.length + 1) }
      models.push(model)
      return respond(model)
    }
    if (path === '/ai/providers/1/discover-models') {
      return respond({ items: [{ modelIdentifier: 'imported-lessons:latest', displayName: 'imported-lessons:latest' }] })
    }
    if (path === '/tasks/events') return route.fulfill({ status: 204 })
    if (path in readOnlyResponses) return respond(readOnlyResponses[path])
    return route.fallback()
  })

  await page.goto('/settings/ai?view=local-models')
  await expect(page.getByRole('link', { name: '查看 qwen3-vl:4b-instruct 官方下载页' }))
    .toHaveAttribute('href', 'https://ollama.com/library/qwen3-vl:4b-instruct')
  await page.getByRole('button', { name: '配置 qwen3-vl:4b-instruct' }).click()
  await expect(page.getByLabel('Base URL')).toHaveValue(localUrl)
  await page.getByRole('button', { name: '保存并添加模型' }).click()
  const editor = page.getByRole('dialog', { name: '添加本地模型' })
  await expect(editor.getByLabel('模型 ID')).toHaveValue('qwen3-vl:4b-instruct')
  await expect(editor.getByLabel('视觉', { exact: true })).toBeChecked()
  await editor.getByRole('button', { name: '保存模型' }).click()
  await expect(page.getByText('qwen3-vl:4b-instruct · 文本 · 视觉', { exact: true })).toBeVisible()

  await page.getByRole('button', { name: '添加自定义模型' }).click()
  await expect(editor.getByLabel('模型 ID')).toHaveValue('')
  await expect(editor.getByLabel('视觉', { exact: true })).not.toBeChecked()
  await editor.getByLabel('模型 ID').fill('my-tutor:latest')
  await editor.getByLabel('显示名称').fill('My tutor')
  await editor.getByRole('button', { name: '保存模型' }).click()
  await expect(page.getByText('My tutor', { exact: true })).toBeVisible()

  await page.getByRole('button', { name: '读取已安装模型' }).click()
  await editor.getByRole('combobox', { name: '已读取的模型' }).click()
  await page.getByRole('option', { name: 'imported-lessons:latest' }).click()
  await expect(editor.getByLabel('模型 ID')).toHaveValue('imported-lessons:latest')
  await editor.getByRole('button', { name: '保存模型' }).click()
  await expect(page.getByText('imported-lessons:latest · 文本', { exact: true })).toBeVisible()
  expect(models.map(({ modelIdentifier, capabilities }) => ({ modelIdentifier, capabilities }))).toEqual([
    { modelIdentifier: 'qwen3-vl:4b-instruct', capabilities: ['TEXT', 'VISION'] },
    { modelIdentifier: 'my-tutor:latest', capabilities: ['TEXT'] },
    { modelIdentifier: 'imported-lessons:latest', capabilities: ['TEXT'] },
  ])
})
