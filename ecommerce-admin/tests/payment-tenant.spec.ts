import { test, expect } from '@playwright/test'

test('merchant payments page should use merchant payment endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let merchantEndpointHit = false
  await page.route('**/api/v1/admin/merchant/payment*', async (route) => {
    merchantEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.route('**/api/v1/admin/payment*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.goto('/merchant/payments')

  await expect.poll(() => merchantEndpointHit).toBeTruthy()
  await expect(page.getByText('暂无本店支付记录')).toBeVisible()
})

test('最新支付状态的记录和总数不会被迟到的响应覆盖', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('username', 'admin')
  })

  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  const listUrl = '**/api/v1/admin/payment?*'
  const isUnfiltered = (url: string) => new URL(url).pathname === '/api/v1/admin/payment' && !new URL(url).searchParams.has('status')
  await page.route(listUrl, async route => {
    const refunded = new URL(route.request().url()).searchParams.get('status') === '3'
    if (!refunded) await pending
    return route.fulfill({ json: { code: 200, data: {
      records: [{ paymentNo: refunded ? 'PAY-REFUNDED' : 'PAY-OLD', status: refunded ? 3 : 1 }],
      total: refunded ? 27 : 51
    } } })
  })

  try {
    const initial = page.waitForRequest(request => isUnfiltered(request.url()))
    await page.goto('/payments')
    await initial
    await page.locator('.toolbar-right .el-select').click()
    await page.getByRole('option', { name: '已退款', exact: true }).click()
    await expect(page.getByText('PAY-REFUNDED', { exact: true })).toBeVisible()
    await expect(page.locator('.el-loading-mask')).toBeHidden()

    const completed = page.waitForResponse(response => isUnfiltered(response.url()))
    release()
    await (await completed).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.getByText('PAY-REFUNDED', { exact: true })).toBeVisible()
    await expect(page.getByText('PAY-OLD', { exact: true })).toBeHidden()
    await expect(page.locator('.el-pagination__total')).toContainText('27')
  } finally {
    release()
  }
})
