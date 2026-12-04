import { defineConfig } from '@playwright/test'

const port = 4173
const externalBaseURL = process.env.PLAYWRIGHT_BASE_URL
const baseURL = externalBaseURL || `http://127.0.0.1:${port}`

export default defineConfig({
  testDir: './tests',
  timeout: 15000,
  retries: 0,
  use: {
    baseURL,
    screenshot: 'only-on-failure',
    trace: 'on-first-retry',
  },
  webServer: externalBaseURL ? undefined : {
    command: `npx --no-install vite --mode test --configLoader runner --host 127.0.0.1 --port ${port} --strictPort`,
    url: baseURL,
    reuseExistingServer: false,
    timeout: 30000,
  },
  projects: [
    {
      name: 'chrome',
      use: { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL || 'chrome' },
    },
  ],
})
