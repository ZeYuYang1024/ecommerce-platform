import { test, expect } from '@playwright/test'

test('merchant inventory page should use merchant inventory endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  const merchantUrls = []
  const platformUrls = []

  await page.route('**/api/v1/admin/merchant/inventory*', async (route) => {
    merchantUrls.push(route.request().url())
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } }),
    })
  })

  await page.route('**/api/v1/admin/inventory*', async (route) => {
    platformUrls.push(route.request().url())
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } }),
    })
  })

  const skuId = '9223372036854775806'
  await page.goto(`/merchant/inventory?skuId=${skuId}&skuId=101&stockStatus=&page=-1&size=20`)

  await expect(page.locator('.section-label')).toHaveText('库存管理')
  await expect(page.getByText('暂无本店库存记录，可先创建商品或补充 SKU')).toBeVisible()
  await expect(page.getByPlaceholder('SKU ID')).toHaveValue(skuId)
  await expect.poll(() => merchantUrls.map(url => Object.fromEntries(new URL(url).searchParams))).toEqual([
    { skuId, page: '1', size: '20' },
  ])
  expect(platformUrls).toHaveLength(0)
})
