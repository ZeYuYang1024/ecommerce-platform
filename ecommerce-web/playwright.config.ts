import { defineConfig } from '@playwright/test'

const demoPortOffset = process.env.DEMO_PORT_OFFSET
const externalBaseURL = process.env.PLAYWRIGHT_BASE_URL
  || (demoPortOffset ? `http://127.0.0.1:${3000 + Number(demoPortOffset)}` : undefined)
const baseURL = externalBaseURL || 'http://127.0.0.1:3310'

export default defineConfig({
  testDir: './tests',
  timeout: 15000,
  retries: 0,
  webServer: externalBaseURL ? undefined : {
    command: 'npm run dev -- --host 127.0.0.1 --port 3310',
    url: baseURL,
    gracefulShutdown: { signal: 'SIGTERM', timeout: 5000 },
  },
  use: {
    baseURL,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', use: { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL } },
  ],
})
