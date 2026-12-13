import { defineConfig, devices } from '@playwright/test'

const device = {
  chromium: 'Desktop Chrome',
  firefox: 'Desktop Firefox',
  webkit: 'Desktop Safari',
  edge: 'Desktop Edge',
} as const
const browser = (process.env.PLAYWRIGHT_BROWSER || 'chromium') as keyof typeof device
if (!(browser in device)) throw new Error('PLAYWRIGHT_BROWSER must be chromium, firefox, webkit, or edge.')

const deployedUrl = process.env.PLAYWRIGHT_BASE_URL

export default defineConfig({
  testDir: './tests/e2e',
  timeout: 90000,
  expect: { timeout: 15000 },
  use: {
    ...devices[device[browser]],
    channel: browser === 'edge' ? 'msedge' : undefined,
    baseURL: deployedUrl ?? 'http://127.0.0.1:4173',
    trace: 'retain-on-failure',
    actionTimeout: 12000,
    launchOptions: { executablePath: process.env.PLAYWRIGHT_EXECUTABLE || process.env.PLAYWRIGHT_CHROME_EXECUTABLE },
  },
  webServer: deployedUrl ? undefined : {
    command: 'npm run dev -- --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: !process.env.CI,
    env: { API_PROXY_TARGET: process.env.API_PROXY_TARGET ?? 'http://127.0.0.1:8080' },
  },
})
