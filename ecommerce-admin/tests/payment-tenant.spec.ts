import type { App } from 'vue'
import type { Page } from '@playwright/test'
import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

test.beforeEach(async ({ context }) => {
  await context.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
})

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

test('商家重试时缓存已换成另一笔退款，只查询原结果且保留新请求', async ({ page }) => {
  const key = 'pending-refund:/api/v1/admin/merchant/payment:2001:ORD-1'
  await page.addInitScript(key => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('merchantId', '2001')
    localStorage.setItem(key, JSON.stringify({ id: 'original', mode: 'refund', amount: '10', reason: '退差价' }))
  }, key)
  const requests: string[] = []
  let resolved = false
  await page.route('**/api/v1/admin/merchant/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [
      { paymentNo: 'PAY-1', orderNo: 'ORD-1', amount: 100, status: 1 },
    ] } },
  }))
  await page.route('**/api/v1/admin/merchant/payment/ORD-1/**', route => {
    const req = route.request()
    requests.push(req.method() + ' ' + new URL(req.url()).pathname.split('/').pop())
    return route.fulfill({ json: { code: 200, data: { status: resolved ? 'SUCCESS' : 'UNKNOWN' } } })
  })
  await page.goto('/merchant/payments')
  await page.getByRole('button', { name: '查看退款' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('status')).toContainText('暂未确认')
  const replacement = JSON.stringify({ id: 'replacement', mode: 'refund', amount: '30', reason: '另一笔退款' })
  await page.evaluate(({ key, replacement }) => localStorage.setItem(key, replacement), { key, replacement })
  await dialog.getByRole('button', { name: '重试原退款' }).click()
  await expect(dialog.getByRole('button', { name: '查询退款结果' })).toBeEnabled()
  expect(requests).toEqual(['GET original', 'GET original'])
  await expect(dialog.getByLabel('退款金额')).toHaveValue('10')
  resolved = true
  await dialog.getByRole('button', { name: '查询退款结果' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款成功')
  expect(requests).toEqual(['GET original', 'GET original', 'GET original'])
  expect(await page.evaluate(key => localStorage.getItem(key), key)).toBe(replacement)
  await expect(page.getByRole('button', { name: '查看退款' })).toBeVisible()
})

test('全额退款成功后锁定弹窗，已退款记录不再提供退款入口', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let refunded = false
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [
      { paymentNo: 'PAY-1', orderNo: 'ORD-1', amount: 100, status: refunded ? 3 : 1, statusText: refunded ? '已退款' : '已支付' },
    ] } },
  }))
  await page.route('**/api/v1/admin/payment/ORD-1/refund', route => {
    refunded = true
    return route.fulfill({ json: { code: 200 } })
  })
  await page.route('**/api/v1/admin/payment/ORD-1/refund-requests/**', route => route.fulfill({
    json: { code: 200, data: { status: 'SUCCESS' } },
  }))
  await page.goto('/payments')
  await page.getByRole('button', { name: '退款', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByPlaceholder('必填').fill('全额退款')
  await dialog.getByRole('button', { name: '确认退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款成功')
  await expect(dialog.getByRole('button', { name: /确认退款|重试原退款/ })).toHaveCount(0)
  await expect(dialog.getByLabel('退款金额')).toBeDisabled()
  await expect(dialog.getByPlaceholder('必填')).toBeDisabled()
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(page.getByRole('cell', { name: '已退款' })).toBeVisible()
  await expect(page.getByRole('button', { name: /退款/ })).toHaveCount(0)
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

test('商家支付查询失败后移除旧退款入口，重试保留状态与页码', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('merchantId', '2001')
    localStorage.setItem('pending-refund:/api/v1/admin/merchant/payment:2001:ORD-SAVED', JSON.stringify({
      id: 'refund-saved', mode: 'refund', reason: '客户退款', amount: '10',
    }))
  })
  const filtered: Record<string, string>[] = []
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/merchant/payment?*', async route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    if (!params.status) return route.fulfill({ json: { code: 200, data: { total: 15, records: [
      { paymentNo: 'PAY-OLD', orderNo: 'ORD-OLD', status: 1 },
      { paymentNo: 'PAY-SAVED', orderNo: 'ORD-SAVED', status: 3 },
    ] } } })
    filtered.push(params)
    if (filtered.length === 1) {
      await delayed
      return route.fulfill({ status: 503, json: { message: '支付筛选暂不可用' } })
    }
    if (filtered.length === 3) return route.fulfill({ json: { code: 503, message: '支付第二页暂不可用' } })
    return route.fulfill({ json: { code: 200, data: { total: 15, records: [
      { paymentNo: `PAY-REFUNDED-${params.page}`, status: 3 },
    ] } } })
  })

  try {
    await page.goto('/merchant/payments')
    const refund = page.getByRole('button', { name: '退款', exact: true })
    const saved = page.getByRole('button', { name: '查看退款', exact: true })
    await expect(refund).toBeVisible()
    await expect(saved).toBeVisible()
    await page.locator('.toolbar-right .el-select').click()
    await page.getByRole('option', { name: '已退款', exact: true }).click()
    await expect(page.locator('.el-loading-mask')).toBeVisible()
    await expect(refund).toHaveCount(0)
    await expect(saved).toHaveCount(0)

    release()
    const error = page.getByRole('alert')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(error).toHaveText('支付筛选暂不可用')
    await expect(page.getByText('PAY-OLD', { exact: true })).toHaveCount(0)
    await expect(page.getByText('暂无本店支付记录')).toHaveCount(0)
    await retry.click()
    await expect(page.getByText('PAY-REFUNDED-1', { exact: true })).toBeVisible()

    await page.locator('.btn-next').click()
    await expect(error).toHaveText('支付第二页暂不可用')
    await expect(page.getByText('PAY-REFUNDED-1', { exact: true })).toHaveCount(0)
    await retry.click()
    await expect(page.getByText('PAY-REFUNDED-2', { exact: true })).toBeVisible()
    await expect(error).toHaveCount(0)
    expect(filtered).toEqual(['1', '1', '2', '2'].map(page => ({ status: '3', page, size: '10' })))
  } finally {
    release()
  }
})

test('支付筛选失败后按同一条件从真实网关重试 @live', async ({ page }) => {
  await signInAdmin(page)
  const refunded = (url: URL) => url.pathname === '/api/v1/admin/payment' && url.searchParams.get('status') === '3'
  await page.route(refunded, route => route.fulfill({
    status: 503, json: { message: '支付筛选暂不可用' },
  }), { times: 1 })

  await page.goto('/payments')
  await page.locator('.toolbar-right .el-select').click()
  await page.getByRole('option', { name: '已退款', exact: true }).click()
  const error = page.getByRole('alert')
  await expect(error).toHaveText('支付筛选暂不可用')
  await expect(page.getByRole('button', { name: '退款', exact: true })).toHaveCount(0)

  const retried = page.waitForResponse(response => refunded(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const response = await retried
  expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual({ status: '3', page: '1', size: '10' })
  const data = await gatewayData<{ records: { paymentNo: string }[]; total: string | number }>(response)
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-loading-mask')).toBeHidden()
  await expect(page.locator('.el-table__body tbody tr td:first-child')).toHaveText(data.records.map(row => row.paymentNo))
  await expect(page.locator('.el-pagination__total')).toContainText(String(data.total))
})

async function switchView(page: Page, path: string) {
  await page.evaluate(async path => {
    const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
    await root.__vue_app__.config.globalProperties.$router.push(path)
  }, path)
}

test('支付路由双向切换重置筛选、分页、记录和退款弹窗', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const requests: [string, Record<string, string>][] = []
  await page.route('**/api/v1/admin/**', route => {
    const { pathname, searchParams } = new URL(route.request().url())
    requests.push([pathname, Object.fromEntries(searchParams)])
    const prefix = pathname.includes('/merchant/') ? 'SHOP' : 'PLATFORM'
    const paymentNo = prefix + '-' + searchParams.get('page')
    return route.fulfill({ json: { code: 200, data: { total: 45, records: [
      { paymentNo, orderNo: 'ORD-1', amount: 100, status: 1 },
    ] } } })
  })
  await page.goto('/payments')
  await expect(page.getByText('PLATFORM-1')).toBeVisible()
  await page.locator('.toolbar .el-select').click()
  await page.getByRole('option', { name: '已支付' }).click()
  await page.locator('.el-pagination__sizes').click()
  await page.getByRole('option', { name: /20/ }).click()
  await page.locator('.btn-next').click()
  await expect(page.getByText('PLATFORM-2')).toBeVisible()
  await page.getByRole('button', { name: '退款', exact: true }).click()
  await page.getByPlaceholder('必填').fill('平台退款')
  await switchView(page, '/merchant/payments')
  await expect(page.getByText('SHOP-1')).toBeVisible()
  await expect(page.getByText('PLATFORM-2')).toHaveCount(0)
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect(page.locator('.toolbar .el-select')).toContainText('支付状态')
  expect(requests.at(-1)).toEqual(['/api/v1/admin/merchant/payment', { page: '1', size: '10' }])
  await page.getByRole('button', { name: '退款', exact: true }).click()
  await expect(page.getByPlaceholder('必填')).toHaveValue('')
  await switchView(page, '/payments')
  await expect(page.getByText('PLATFORM-1')).toBeVisible()
  await expect(page.getByText('SHOP-1')).toHaveCount(0)
  await expect(page.getByRole('dialog')).toHaveCount(0)
  expect(requests.at(-1)).toEqual(['/api/v1/admin/payment', { page: '1', size: '10' }])
})

test('支付路由切换后忽略商家迟到的列表响应', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  const shop = '**/api/v1/admin/merchant/payment?*'
  await page.route(shop, async route => {
    await pending
    await route.fulfill({ json: { code: 200, data: { total: 31, records: [{ paymentNo: 'SHOP-OLD' }] } } })
  })
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [{ paymentNo: 'PLATFORM' }] } },
  }))
  try {
    const requested = page.waitForRequest(shop)
    await page.goto('/merchant/payments')
    await requested
    await switchView(page, '/payments')
    await expect(page.getByText('PLATFORM')).toBeVisible()
    const completed = page.waitForResponse(shop)
    release()
    await (await completed).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.getByText('PLATFORM')).toBeVisible()
    await expect(page.locator('.el-pagination__total')).toHaveText('共 1 条')
  } finally {
    release()
  }
})
