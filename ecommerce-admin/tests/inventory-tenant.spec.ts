import { test, expect } from '@playwright/test'

test('merchant inventory page should use merchant inventory endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  const merchantUrls = []
  const platformUrls = []
  const correctedSkuId = '9223372036854775807'
  let rejectCorrection = true

  await page.route('**/api/v1/admin/merchant/inventory*', async (route) => {
    const url = new URL(route.request().url())
    merchantUrls.push(url)
    if (rejectCorrection && url.searchParams.get('skuId') === correctedSkuId) {
      rejectCorrection = false
      return route.fulfill({ status: 503 })
    }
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

  const invalidSkuId = '9223372036854775808'
  await page.goto(`/merchant/inventory?skuId=${invalidSkuId}&page=2&size=20`)
  const skuInput = page.getByPlaceholder('SKU ID')
  const alert = page.getByRole('alert')
  const empty = page.getByText('暂无本店库存记录，可先创建商品或补充 SKU')
  await expect(skuInput).toHaveValue(invalidSkuId)
  await expect(alert).toHaveText('请输入有效的 SKU ID')
  await expect(empty).toHaveCount(0)
  expect(merchantUrls).toHaveLength(1)

  await skuInput.fill(correctedSkuId)
  await skuInput.press('Enter')
  await expect(alert).toHaveText('库存加载失败')
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(empty).toBeVisible()
  await expect(alert).toHaveCount(0)
  const correctedQuery = { skuId: correctedSkuId, page: '1', size: '20' }
  expect(merchantUrls.map(url => Object.fromEntries(url.searchParams))).toEqual([
    { skuId, page: '1', size: '20' }, correctedQuery, correctedQuery,
  ])
  expect(platformUrls).toHaveLength(0)
})
