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

test('本店库存加载失败保留错误，按原筛选重试仅访问商家接口', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('merchantId', '2001')
  })
  const requests: URL[] = []
  await page.route(/\/api\/v1\/admin\/(merchant\/)?inventory\?/, route => {
    requests.push(new URL(route.request().url()))
    if (requests.length === 1) return route.fulfill({ status: 503, json: { message: '本店库存暂不可用' } })
    return route.fulfill({ json: { code: 200, data: {
      records: [{ skuId: '101', skuName: '本店商品', totalStock: 1, availableStock: 1, lockedStock: 0 }], total: 51,
    } } })
  })
  const path = '/merchant/inventory?skuId=101&stockStatus=1&page=2&size=50'
  await page.goto(path)
  const error = page.locator('.el-table').getByRole('alert')
  await expect(error).toHaveText('本店库存暂不可用')
  await expect(page.getByText(/暂无本店库存记录/)).toHaveCount(0)
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByText('本店商品', { exact: true })).toBeVisible()
  await expect(error).toHaveCount(0)
  await expect(page).toHaveURL(path)
  await expect(page.locator('.el-pagination__jump input')).toHaveValue('2')
  expect(requests.map(url => [url.pathname, Object.fromEntries(url.searchParams)])).toEqual(Array(2).fill([
    '/api/v1/admin/merchant/inventory', { skuId: '101', stockStatus: '1', page: '2', size: '50' },
  ]))
})

test('商家库存拒绝小数，按完整 SKU ID 仅向本店提交最大库存', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('merchantId', '2001')
  })
  const skuId = '9223372036854775807'
  const path = '/api/v1/admin/merchant/inventory'
  const requests: string[] = []
  const updates: unknown[] = []
  await page.route(/\/api\/v1\/admin\/(merchant\/)?inventory\b/, route => {
    const request = route.request()
    requests.push(`${request.method()} ${new URL(request.url()).pathname}`)
    if (request.method() === 'POST') {
      updates.push(request.postDataJSON())
      return route.fulfill({ json: { code: 200 } })
    }
    return route.fulfill({ json: { code: 200, data: { records: [{ skuId, totalStock: 10 }], total: 1 } } })
  })

  await page.goto('/merchant/inventory')
  await page.getByRole('button', { name: '更新库存' }).click()
  const stock = page.getByLabel('新总库存')
  const confirm = page.getByRole('button', { name: '确认更新' })
  await stock.fill('2.6')
  await confirm.click()
  await expect(stock).toHaveValue('2.6')
  expect(updates).toHaveLength(0)
  await stock.fill('2147483647')
  await confirm.click()
  await expect(page.getByRole('dialog')).toBeHidden()
  await expect.poll(() => requests).toEqual([`GET ${path}`, `POST ${path}/${skuId}`, `GET ${path}`])
  expect(updates).toEqual([{ totalStock: 2147483647 }])
})
