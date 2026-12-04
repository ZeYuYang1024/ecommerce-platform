import { defineConfig } from '@playwright/test'

const demoPortOffset = Number(process.env.DEMO_PORT_OFFSET || 0)
const storefrontPort = 3100 + demoPortOffset
const externalBaseURL = process.env.PLAYWRIGHT_BASE_URL
const baseURL = externalBaseURL || `http://127.0.0.1:${storefrontPort}`

export default defineConfig({
  testDir: './tests',
  timeout: 15000,
  retries: 0,
  webServer: externalBaseURL ? undefined : {
    command: `npx --no-install nuxt dev --host 127.0.0.1 --port ${storefrontPort}`,
    env: {
      DEV_GATEWAY_URL: process.env.DEV_GATEWAY_URL || `http://127.0.0.1:${8080 + demoPortOffset}`,
    },
    url: baseURL,
    reuseExistingServer: false,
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
