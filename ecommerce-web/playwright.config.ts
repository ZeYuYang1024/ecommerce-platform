import { defineConfig } from '@playwright/test'

const demoPortOffset = Number(process.env.DEMO_PORT_OFFSET || 0)
const externalBaseURL = process.env.PLAYWRIGHT_BASE_URL
const sharedStorefrontPort = 3000
const useSharedStorefront = externalBaseURL === `http://127.0.0.1:${sharedStorefrontPort}`
const storefrontPort = useSharedStorefront ? sharedStorefrontPort : 3100 + demoPortOffset
const gatewayPort = useSharedStorefront ? 8080 : 8080 + demoPortOffset
const baseURL = externalBaseURL || `http://127.0.0.1:${storefrontPort}`

export default defineConfig({
  testDir: './tests',
  timeout: 15000,
  retries: 0,
  webServer: !externalBaseURL || useSharedStorefront ? {
    command: `npx --no-install nuxt dev --host 127.0.0.1 --port ${storefrontPort}`,
    env: {
      DEV_GATEWAY_URL: process.env.DEV_GATEWAY_URL || `http://127.0.0.1:${gatewayPort}`,
    },
    url: baseURL,
    reuseExistingServer: useSharedStorefront,
    gracefulShutdown: { signal: 'SIGTERM', timeout: 5000 },
  } : undefined,
  use: {
    baseURL,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', use: { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL } },
  ],
})
