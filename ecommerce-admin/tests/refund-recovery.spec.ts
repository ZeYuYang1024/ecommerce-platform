import type { App } from 'vue'
import { expect, test } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

test.beforeEach(async ({ context }) => {
  // Cover both tabs when a second page recovers a pending refund.
  await context.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
})

test('退款响应丢失后重开弹窗仍查询并重试原请求', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const submissions: unknown[] = []
  let resolved = false
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [{
      id: '1', paymentNo: 'PAY-1', orderNo: 'ORD-1', amount: 100, status: 1, statusText: '已支付'
    }] } }
  }))
  await page.route('**/api/v1/admin/payment/ORD-1/refund', route => {
    submissions.push(route.request().postDataJSON())
    if (submissions.length === 1) return route.abort()
    resolved = true
    return route.fulfill({ json: { code: 200 } })
  })
  await page.route('**/api/v1/admin/payment/ORD-1/refund-requests/**', route => route.fulfill({
    json: { code: 200, data: resolved ? { status: 'SUCCESS', refundNo: 'REF-1' } : { status: 'UNKNOWN' } }
  }))

  await page.goto('/payments')
  await page.getByRole('button', { name: '退款', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '退款确认' })
  await dialog.getByLabel('退款金额').fill('20')
  await dialog.getByPlaceholder('必填').fill('退差价')
  await dialog.getByRole('button', { name: '确认退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款结果暂无法确认')
  await page.reload()
  await page.getByRole('button', { name: '查看退款' }).click()
  await expect(dialog.getByLabel('退款金额')).toBeDisabled()
  await dialog.getByRole('button', { name: '重试原退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款成功，退款单号 REF-1')
  expect(submissions).toHaveLength(2)
  expect(submissions[1]).toEqual(submissions[0])
})

test('另一标签页已确认部分退款后，重试只核对原请求，重新打开才能继续退款', async ({ page, context }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const submissions: { clientRequestId: string }[] = []
  const checks: string[] = []
  let resolved = false
  await context.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [
      { paymentNo: 'PAY-1', orderNo: 'ORD-1', amount: 100, status: 1, statusText: '已支付' },
    ] } },
  }))
  await context.route('**/api/v1/admin/payment/ORD-1/refund', route => {
    submissions.push(route.request().postDataJSON())
    return route.abort()
  })
  await context.route('**/api/v1/admin/payment/ORD-1/refund-requests/**', route => {
    checks.push(new URL(route.request().url()).pathname.split('/').pop()!)
    return route.fulfill({ json: { code: 200, data: { status: resolved ? 'SUCCESS' : 'UNKNOWN' } } })
  })
  await page.goto('/payments')
  await page.getByRole('button', { name: '退款', exact: true }).click()
  const first = page.getByRole('dialog')
  await first.getByLabel('退款金额').fill('20')
  await first.getByPlaceholder('必填').fill('退差价')
  await first.getByRole('button', { name: '确认退款' }).click()
  await expect(first.getByRole('status')).toContainText('暂无法确认')

  const other = await context.newPage()
  await other.goto('/payments')
  await other.getByRole('button', { name: '查看退款' }).click()
  const dialog = other.getByRole('dialog')
  await expect(dialog.getByRole('status')).toContainText('暂未确认')
  resolved = true
  await first.getByRole('button', { name: '查询退款结果' }).click()
  await expect(first.getByRole('status')).toContainText('退款成功')
  await expect(page.evaluate(() => localStorage.getItem('pending-refund:/api/v1/admin/payment::ORD-1'))).resolves.toBeNull()
  await dialog.getByRole('button', { name: '重试原退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款成功')
  expect(submissions).toHaveLength(1)
  expect(checks).toEqual(Array(3).fill(submissions[0].clientRequestId))
  await expect(dialog.getByRole('button', { name: /确认退款|重试原退款/ })).toHaveCount(0)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await other.getByRole('button', { name: '退款', exact: true }).click()
  await expect(dialog.getByLabel('退款金额')).toBeEditable()
  await expect(dialog.getByLabel('退款金额')).toHaveValue('')
  await expect(dialog.getByRole('button', { name: '确认退款' })).toBeEnabled()
})

test('重新查询时服务端明确拒绝的退款可以编辑金额', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('pending-refund:/api/v1/admin/payment::ORD-2', JSON.stringify({
      id: 'refund-rejected', amount: '101', reason: '误填金额', mode: 'refund'
    }))
  })
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [
      { id: '2', paymentNo: 'PAY-2', orderNo: 'ORD-2', amount: 100, status: 1, statusText: '已支付' }
    ] } }
  }))
  await page.route('**/api/v1/admin/payment/ORD-2/refund-requests/refund-rejected?*', route => route.fulfill({
    json: { code: 200, data: { status: 'REJECTED', failureReason: '当前订单状态或剩余可退金额不支持此次退款' } }
  }))
  await page.goto('/payments')
  await page.getByRole('button', { name: '查看退款' }).click()
  const dialog = page.getByRole('dialog', { name: '退款确认' })
  await expect(dialog.getByRole('status')).toContainText('剩余可退金额')
  await expect(dialog.getByLabel('退款金额')).toBeEditable()
  await expect(dialog.getByRole('button', { name: '确认退款' })).toBeEnabled()
})

for (const merchant of [false, true]) {
  test(`${merchant ? '商家' : '平台'}售后审核按本次申请金额确认退款`, async ({ page }) => {
    await page.addInitScript(merchant => {
      localStorage.setItem('token', 'mock-token')
      if (merchant) localStorage.setItem('type', 'merchant')
    }, merchant)
    const path = merchant ? '/merchant/orders' : '/orders'
    const orders = `**/api/v1/admin${path}`
    const orderNo = 'ORD-PARTIAL'
    await page.route(`${orders}?*`, route => route.fulfill({ json: { code: 200, data: {
      records: [{ id: '1', orderNo, payAmount: 100 }], total: 1,
    } } }))
    await page.route(`${orders}/after-sales?*`, route => route.fulfill({ json: { code: 200, data: {
      records: [{ id: '2', orderNo, amount: '78.50', status: 'PENDING' }], total: 1,
    } } }))

    await page.goto(path)
    await page.getByRole('button', { name: '售后申请' }).click()
    const dialog = page.getByRole('dialog', { name: '售后申请' })
    await dialog.getByRole('button', { name: '同意', exact: true }).click()
    const confirmation = page.getByRole('dialog', { name: '同意退款' })
    await expect(confirmation).toContainText(orderNo)
    await expect(confirmation).toContainText('本次申请金额 ¥78.50')
    await expect(confirmation).not.toContainText('全额退款')
    await confirmation.getByRole('button', { name: '取消' }).click()
  })

  test(`${merchant ? '商家' : '平台'}订单显示中文状态和独立的退款、履约状态`, async ({ page }) => {
    await page.addInitScript(merchant => {
      localStorage.setItem('token', 'mock-token')
      if (merchant) localStorage.setItem('type', 'merchant')
    }, merchant)
    const path = merchant ? '/merchant/orders' : '/orders'
    const records = [
      { id: '1', orderNo: 'ORD-PENDING', status: 0, statusText: 'PENDING' },
      { id: '2', orderNo: 'ORD-PAID', status: '1', statusText: 'PAID' },
      { id: '3', orderNo: 'ORD-SHIPPED', status: 2, statusText: 'SHIPPED' },
      { id: '4', orderNo: 'ORD-COMPLETED', status: 3, statusText: 'COMPLETED' },
      { id: '5', orderNo: 'ORD-CANCELLED', status: 4, statusText: 'CANCELLED' },
      { id: '6', orderNo: 'ORD-REFUNDED', status: '5', statusText: 'REFUNDED' },
      { id: '7', orderNo: 'ORD-COMPENSATION', status: 4, statusText: 'CANCELLED', compensationRefundPending: true },
      { id: '8', orderNo: 'ORD-OUTBOUND', status: 1, statusText: 'PAID', fulfillmentStatus: 'PENDING_OUTBOUND' },
      { id: '9', orderNo: 'ORD-OTHER', status: 6, statusText: '部分退款' },
    ]
    await page.route(`**/api/v1/admin${path}?*`, route => route.fulfill({ json: { code: 200, data: {
      records, total: records.length,
    } } }))

    await page.goto(path)
    const row = (orderNo: string) => page.getByRole('row').filter({ has: page.getByRole('cell', { name: orderNo, exact: true }) })
    const labels = ['待支付', '已支付', '已发货', '已完成', '已取消', '已退款', '退款中', '待出库', '部分退款']
    for (const [index, { orderNo }] of records.entries()) {
      await expect(row(orderNo).getByRole('cell', { name: labels[index], exact: true })).toBeVisible()
    }
    if (!merchant) await expect(row('ORD-COMPENSATION').getByRole('button', { name: '重试补偿退款' })).toBeEnabled()
  })
}

test('切换售后状态后旧响应不会覆盖记录、总数或加载状态', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/orders?*', route => route.fulfill({
    json: { code: 200, data: { total: 0, records: [] } }
  }))
  const release = new Map<string, () => void>()
  const lists = new Map(['PENDING', 'REFUNDED', 'FAILED'].map(status => [status, new Promise<void>(resolve => {
    release.set(status, resolve)
  })]))
  await page.route('**/api/v1/admin/orders/after-sales?*', async route => {
    const status = new URL(route.request().url()).searchParams.get('status')!
    await lists.get(status)
    if (status === 'REFUNDED') {
      return route.fulfill({ status: 503, json: { message: '旧筛选查询暂不可用' } })
    }
    await route.fulfill({ json: { code: 200, data: {
      records: [{ id: status, orderNo: `ORD-${status}`, status }], total: status === 'FAILED' ? 1 : 25,
    } } })
  })

  await page.goto('/orders')
  const dialog = page.getByRole('dialog', { name: '售后申请' })
  const filter = dialog.locator('.el-select__wrapper')
  const loading = dialog.locator('.el-loading-mask')
  const nextPage = dialog.locator('.btn-next')
  const listUrl = (status: string) => `**/api/v1/admin/orders/after-sales?*status=${status}`

  async function completeList(status: string) {
    const response = page.waitForResponse(listUrl(status))
    release.get(status)!()
    await (await response).finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  }

  try {
    const pending = page.waitForRequest(listUrl('PENDING'))
    await page.getByRole('button', { name: '售后申请' }).click()
    await pending

    const refunded = page.waitForRequest(listUrl('REFUNDED'))
    await filter.click()
    await page.getByRole('option', { name: '已退款' }).click()
    await refunded

    const failed = page.waitForRequest(listUrl('FAILED'))
    await filter.click()
    await page.getByRole('option', { name: '退款失败' }).click()
    await failed
    await expect(loading).toBeVisible()

    await completeList('REFUNDED')
    await expect(loading).toBeVisible()
    await expect(loading).not.toHaveClass(/el-loading-fade-leave-active/)
    await expect(dialog.getByRole('alert')).toHaveCount(0)
    await expect(nextPage).toBeHidden()

    await completeList('FAILED')
    await expect(dialog.getByText('ORD-FAILED')).toBeVisible()
    await expect(loading).toBeHidden()

    await completeList('PENDING')
    await expect(dialog.getByText('ORD-FAILED')).toBeVisible()
    await expect(dialog.getByText('ORD-PENDING')).toHaveCount(0)
    await expect(nextPage).toBeDisabled()
  } finally {
    for (const finish of release.values()) finish()
  }
})

test('商家售后查询失败时移除旧审核操作，重试保留状态与页码', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('merchantId', '2001')
  })
  await page.route('**/api/v1/admin/merchant/orders?*', route => route.fulfill({
    json: { code: 200, data: { records: [], total: 0 } },
  }))
  const queries: Record<string, string>[] = []
  let releaseFilter!: () => void
  const filtered = new Promise<void>(resolve => { releaseFilter = resolve })
  await page.route('**/api/v1/admin/merchant/orders/after-sales?*', async route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    if (params.status === 'PENDING') {
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: '1', orderNo: 'ORD-PENDING', status: 'PENDING', amount: 20 }], total: 25,
      } } })
    }
    queries.push(params)
    if (queries.length === 1) {
      await filtered
      return route.fulfill({ status: 503, json: { message: '售后列表暂不可用' } })
    }
    if (queries.length === 3) {
      return route.fulfill({ json: { code: 503, message: '售后第二页暂不可用' } })
    }
    return route.fulfill({ json: { code: 200, data: {
      records: [{ id: '2', orderNo: `ORD-FAILED-${params.page}`, status: 'FAILED' }], total: 11,
    } } })
  })

  await page.goto('/merchant/orders')
  await page.getByRole('button', { name: '售后申请' }).click()
  const dialog = page.getByRole('dialog', { name: '售后申请' })
  const approve = dialog.getByRole('button', { name: '同意', exact: true })
  const reject = dialog.getByRole('button', { name: '拒绝', exact: true })
  const nextPage = dialog.locator('.btn-next')
  const error = dialog.getByRole('alert')
  const retry = dialog.getByRole('button', { name: '重试', exact: true })
  await expect(dialog.getByText('ORD-PENDING')).toBeVisible()
  await expect(reject).toBeEnabled()
  await approve.click()
  const confirmation = page.getByRole('dialog', { name: '同意退款' })
  await expect(confirmation).toContainText('ORD-PENDING')
  await confirmation.getByRole('button', { name: '取消', exact: true }).click()
  await expect(nextPage).toBeEnabled()

  try {
    await dialog.locator('.el-select__wrapper').click()
    await page.getByRole('option', { name: '退款失败' }).click()
    await expect(dialog.locator('.el-loading-mask')).toBeVisible()
    await expect(dialog.getByText('ORD-PENDING')).toHaveCount(0)
    await expect(approve).toHaveCount(0)
    await expect(reject).toHaveCount(0)
    await expect(nextPage).toBeHidden()

    releaseFilter()
    await expect(error).toHaveText('售后列表暂不可用')
    await expect(approve).toHaveCount(0)
    await expect(reject).toHaveCount(0)
    await expect(nextPage).toBeHidden()
    await expect(dialog.getByText('暂无售后申请')).toHaveCount(0)
    await retry.click()
    await expect(dialog.getByText('ORD-FAILED-1')).toBeVisible()
    await expect(error).toHaveCount(0)
    await expect(dialog.getByRole('button', { name: '重试退款' })).toHaveCount(0)

    await nextPage.click()
    await expect(error).toHaveText('售后第二页暂不可用')
    await expect(dialog.getByText('ORD-FAILED-1')).toHaveCount(0)
    await retry.click()
    await expect(dialog.getByText('ORD-FAILED-2')).toBeVisible()
    await expect(error).toHaveCount(0)
    expect(queries).toEqual(['1', '1', '2', '2'].map(page => ({ status: 'FAILED', page, size: '10' })))
  } finally {
    releaseFilter()
  }
})

test('售后筛选查询失败后重试从真实网关恢复 @live-admin-after-sales-retry', async ({ page }) => {
  await signInAdmin(page)
  const listUrl = (url: URL) => url.pathname === '/api/v1/admin/orders/after-sales'
  const failedList = (url: URL) => listUrl(url) && url.searchParams.get('status') === 'FAILED'
  await page.route(failedList, route => route.fulfill({
    status: 503, json: { message: '售后列表暂不可用' },
  }), { times: 1 })

  await page.goto('/orders')
  const pending = page.waitForResponse(response => listUrl(new URL(response.url())))
  await page.getByRole('button', { name: '售后申请' }).click()
  await gatewayData(await pending)
  const dialog = page.getByRole('dialog', { name: '售后申请' })
  await dialog.locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: '退款失败' }).click()
  const error = dialog.getByRole('alert')
  await expect(error).toHaveText('售后列表暂不可用')
  await expect(dialog.getByRole('button', { name: '同意', exact: true })).toHaveCount(0)

  const response = page.waitForResponse(response => failedList(new URL(response.url())))
  await dialog.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(Object.fromEntries(new URL(listing.url()).searchParams)).toEqual({ page: '1', size: '10', status: 'FAILED' })
  const data = await gatewayData<{ records: { orderNo: string }[] }>(listing)
  await expect(error).toHaveCount(0)
  await expect(dialog.locator('.el-loading-mask')).toBeHidden()
  await expect(dialog.locator('.el-table__body tr td:first-child')).toHaveText(data.records.map(row => row.orderNo))
})

test('退款提交中切换商家支付页，重复点击只提交一次且原请求可恢复', async ({ page }) => {
  const key = 'pending-refund:/api/v1/admin/payment::ORD-1'
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  const refunds: string[] = []
  const post = '**/api/v1/admin/payment/ORD-1/refund'
  await page.route('**/api/v1/admin/**', async route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/payment')) {
      const paymentNo = pathname.includes('/merchant/') ? 'SHOP' : 'PLATFORM'
      return route.fulfill({ json: { code: 200, data: { total: 1, records: [
        { paymentNo, orderNo: 'ORD-1', amount: 100, status: 1 },
      ] } } })
    }
    refunds.push(pathname)
    if (request.method() === 'POST') await pending
    return route.fulfill({ json: { code: 200, data: { status: 'SUCCESS' } } })
  })
  const navigate = (path: string) => page.evaluate(async path => {
    const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
    await root.__vue_app__.config.globalProperties.$router.push(path)
  }, path)
  try {
    await page.goto('/payments')
    const refund = page.getByRole('button', { name: '退款', exact: true })
    await refund.click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('必填').fill('平台申请')
    const request = page.waitForRequest(post)
    await dialog.getByRole('button', { name: '确认退款' }).evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    const { clientRequestId } = (await request).postDataJSON()
    await navigate('/merchant/payments')
    await expect(page.getByText('SHOP')).toBeVisible()
    await refund.click()
    await dialog.getByPlaceholder('必填').fill('本店申请')
    const completed = page.waitForResponse(post)
    release()
    await (await completed).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(dialog.getByPlaceholder('必填')).toHaveValue('本店申请')
    await expect(dialog.getByRole('button', { name: '确认退款' })).toBeEnabled()
    expect(refunds).toEqual(['/api/v1/admin/payment/ORD-1/refund'])
    expect(JSON.parse((await page.evaluate(key => localStorage.getItem(key), key))!)).toMatchObject({ id: clientRequestId })
    await navigate('/payments')
    await page.getByRole('button', { name: '查看退款' }).click()
    await expect(dialog.getByRole('status')).toContainText('退款成功')
    expect(refunds).toEqual(['/api/v1/admin/payment/ORD-1/refund', '/api/v1/admin/payment/ORD-1/refund-requests/' + clientRequestId])
    expect(await page.evaluate(key => localStorage.getItem(key), key)).toBeNull()
  } finally {
    release()
  }
})

test('商家重试前核对结果时切换账号，不用新会话提交原退款', async ({ page }) => {
  const key = 'pending-refund:/api/v1/admin/merchant/payment:2001:ORD-1'
  const attempt = { id: 'original', mode: 'refund', amount: '10', reason: '退差价' }
  await page.addInitScript(({ key, attempt }) => {
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('token', 'old-token')
    localStorage.setItem('merchantId', '2001')
    localStorage.setItem(key, JSON.stringify(attempt))
  }, { key, attempt })
  await page.route('**/api/v1/admin/merchant/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [{ paymentNo: 'PAY-1', orderNo: 'ORD-1', status: 1 }] } },
  }))
  const calls: string[] = []
  await page.route('**/api/v1/admin/merchant/payment/ORD-1/**', async route => {
    calls.push(route.request().method())
    if (calls.length === 2) {
      await page.evaluate(() => {
        localStorage.setItem('token', 'new-token')
        localStorage.setItem('merchantId', '2002')
      })
    }
    await route.fulfill({ json: { code: 200, data: { status: 'UNKNOWN' } } })
  })
  await page.goto('/merchant/payments')
  await page.getByRole('button', { name: '查看退款' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('status')).toContainText('暂未确认')
  await dialog.getByRole('button', { name: '重试原退款' }).click()
  await expect(page.getByRole('alert')).toContainText('请刷新')
  await expect(dialog).toHaveCount(0)
  await expect(page.getByText('PAY-1')).toHaveCount(0)
  expect(calls).toEqual(['GET', 'GET'])
  expect(JSON.parse((await page.evaluate(key => localStorage.getItem(key), key))!)).toEqual(attempt)
  expect(await page.evaluate(key => localStorage.getItem(key), key.replace(':2001:', ':2002:'))).toBeNull()
})
