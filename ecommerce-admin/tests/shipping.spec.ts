import { expect, test, type Page } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

test('管理端真实网关分页可从商品列表切换到第二页', async ({ page }) => {
  await signInAdmin(page)
  const productPage = (pageNumber: string) => page.waitForResponse(response => {
    const url = new URL(response.url())
    return url.pathname === '/api/v1/admin/products'
      && url.searchParams.get('page') === pageNumber && response.request().method() === 'GET'
  })
  type ProductPage = { total: string; size: string; records: { id: string }[] }
  const firstResponse = productPage('1')
  await page.goto('/products')
  const first = await gatewayData<ProductPage>(await firstResponse)
  expect(Number(first.total)).toBeGreaterThan(Number(first.size))
  const rows = page.locator('.el-table__body tbody tr')
  await expect(rows).toHaveCount(first.records.length)
  await expect(rows.first().getByRole('cell').first()).toHaveText(first.records[0].id)

  const secondResponse = productPage('2')
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  const second = await gatewayData<ProductPage>(await secondResponse)
  expect(second.records[0]?.id).not.toBe(first.records[0].id)
  await expect(rows).toHaveCount(second.records.length)
  await expect(rows.first().getByRole('cell').first()).toHaveText(second.records[0].id)
})

test('发货单查询被拒绝时提示权限问题并可重试', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let attempts = 0
  await page.route('**/api/v1/admin/logistics/shipping?*', route => {
    if (++attempts === 1) return route.fulfill({ status: 403 })
    if (attempts === 2) return route.fulfill({ json: { code: 503, message: '发货单查询暂不可用' } })
    return route.fulfill({ json: { code: 200, data: { records: [{ orderNo: 'ORD-RETRY' }], total: '1' } } })
  })
  await page.goto('/logistics/shipping')
  await expect(page.getByRole('alert')).toHaveText('当前账号没有查看发货单的权限')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('alert')).toHaveText('发货单查询暂不可用')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('cell', { name: 'ORD-RETRY' })).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
})

test('发货单翻页、重试和取消后刷新均使用已提交筛选', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const listUrl = '**/api/v1/admin/logistics/shipping?*'
  const listQueries: Record<string, string>[] = []
  const pageTwoQueries: Record<string, string>[] = []
  let cancelled = false
  await page.route(listUrl, route => {
    const params = new URL(route.request().url()).searchParams
    const query = Object.fromEntries(params)
    listQueries.push(query)
    const pageNumber = params.get('page')
    const orderNo = params.get('orderNo')
    if (pageNumber === '2') {
      pageTwoQueries.push(query)
      if (pageTwoQueries.length === 1) {
        return route.fulfill({ json: { code: 503, message: '发货单查询暂不可用' } })
      }
    }
    const records = orderNo && !(pageNumber === '2' && cancelled)
      ? [{ id: pageNumber, shippingNo: `SH-${orderNo}-${pageNumber}`, shippingStatus: 0, warehouseId: '1' }]
      : []
    const total = !orderNo ? '0' : orderNo === 'ORD-SUBMITTED' && cancelled ? '20' : '21'
    return route.fulfill({ json: { code: 200, data: { records, total } } })
  })
  await page.route('**/api/v1/admin/logistics/shipping/2/cancel-outbound', route => {
    cancelled = true
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/logistics/shipping')
  const order = page.getByPlaceholder('订单号')
  const status = page.getByRole('combobox', { name: '状态' })
  const search = page.getByRole('button', { name: '查询', exact: true })
  await order.fill('ORD-SUBMITTED')
  await status.press('Enter')
  await page.getByRole('option', { name: '待出库' }).click()
  await search.click()
  const firstRow = page.getByRole('cell', { name: 'SH-ORD-SUBMITTED-1' })
  await expect(firstRow).toBeVisible()

  await order.fill('ORD-DRAFT')
  await status.press('Enter')
  await page.getByRole('option', { name: '已交运' }).click()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('发货单查询暂不可用')
  await expect(firstRow).toHaveCount(0)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const secondRow = page.getByRole('row').filter({ hasText: 'SH-ORD-SUBMITTED-2' })
  await expect(secondRow).toBeVisible()

  await secondRow.getByRole('button', { name: '取消出库' }).click()
  await page.getByRole('dialog', { name: '取消出库' }).getByRole('button', { name: '确定' }).click()
  await expect(firstRow).toBeVisible()
  await expect(secondRow).toHaveCount(0)
  await expect(page.locator('.el-pagination')).toHaveCount(0)
  const expectedQuery = { page: '2', size: '20', orderNo: 'ORD-SUBMITTED', shippingStatus: '0' }
  expect(pageTwoQueries).toEqual([expectedQuery, expectedQuery, expectedQuery])
  expect(listQueries.slice(-2)).toEqual([expectedQuery, { ...expectedQuery, page: '1' }])

  const submitted = page.waitForRequest(listUrl)
  await search.click()
  expect(Object.fromEntries(new URL((await submitted).url()).searchParams)).toEqual({
    page: '1', size: '20', orderNo: 'ORD-DRAFT', shippingStatus: '1',
  })
  await expect(page.getByRole('cell', { name: 'SH-ORD-DRAFT-1' })).toBeVisible()
})

test('迟到的越界页响应不会覆盖新筛选的空结果', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const listUrl = '**/api/v1/admin/logistics/shipping?*'
  const queries: { page: string | null; orderNo: string | null }[] = []
  let releaseOldPage!: () => void
  const pendingOldPage = new Promise<void>(resolve => { releaseOldPage = resolve })
  await page.route(listUrl, async route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = params.get('page')
    const orderNo = params.get('orderNo')
    queries.push({ page: pageNumber, orderNo })
    if (pageNumber === '2') {
      await pendingOldPage
      return route.fulfill({ json: { code: 200, data: { records: [], total: '20' } } })
    }
    const data = orderNo ? { records: [], total: '0' } : { records: [{ shippingNo: 'SH-OLD' }], total: '21' }
    return route.fulfill({ json: { code: 200, data } })
  })

  try {
    await page.goto('/logistics/shipping')
    await expect(page.getByRole('cell', { name: 'SH-OLD' })).toBeVisible()
    const oldPageUrl = (url: URL) => url.pathname.endsWith('/logistics/shipping') && url.searchParams.get('page') === '2'
    const oldRequest = page.waitForRequest(request => oldPageUrl(new URL(request.url())))
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    await oldRequest

    await page.getByPlaceholder('订单号').fill('ORD-NOT-FOUND')
    await page.getByRole('button', { name: '查询', exact: true }).click()
    const empty = page.getByText('暂无数据', { exact: true })
    await expect(empty).toBeVisible()

    const oldResponse = page.waitForResponse(response => oldPageUrl(new URL(response.url())))
    releaseOldPage()
    await (await oldResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(empty).toBeVisible()
    await expect(page.locator('.el-pagination')).toHaveCount(0)
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(queries).toEqual([
      { page: '1', orderNo: '' },
      { page: '2', orderNo: '' },
      { page: '1', orderNo: 'ORD-NOT-FOUND' },
    ])
  } finally {
    releaseOldPage()
  }
})

test('发货单重试已提交订单号并从真实网关加载 @live', async ({ page }) => {
  const headers = await signInAdmin(page)
  const permission = await page.request.get('/api/v1/admin/logistics/shipping?size=1', { headers })
  test.skip(permission.status() === 403, '当前网关测试账号缺少发货单权限')
  const orderNo = `playwright-${Date.now()}`
  const listUrl = (url: URL) => url.pathname === '/api/v1/admin/logistics/shipping'
    && url.searchParams.get('orderNo') === orderNo
  await page.route(listUrl, route => route.fulfill({ json: { code: 503, message: '发货单查询暂不可用' } }), { times: 1 })
  await page.goto('/logistics/shipping')
  const order = page.getByPlaceholder('订单号')
  await order.fill(orderNo)
  await page.getByRole('button', { name: '查询', exact: true }).click()
  const error = page.getByRole('alert')
  await expect(error).toHaveText('发货单查询暂不可用')

  await order.fill('ORD-UNSUBMITTED')
  const response = page.waitForResponse(response => listUrl(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(new URL(listing.url()).searchParams.get('page')).toBe('1')
  const data = await gatewayData<{ records: unknown[] }>(listing)
  expect(data.records).toEqual([])
  await expect(error).toHaveCount(0)
  await expect(page.getByText('暂无数据', { exact: true })).toBeVisible()
})

test('切换订单状态查询失败时隐藏旧订单，重试原筛选并显示真实空结果', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const listUrl = '**/api/v1/admin/orders?*'
  const queries: { status: string; page: string | null; size: string | null }[] = []
  await page.route(listUrl, route => {
    const params = new URL(route.request().url()).searchParams
    const status = params.get('status')
    if (status === '4') {
      queries.push({ status, page: params.get('page'), size: params.get('size') })
      if (queries.length === 1) {
        return route.fulfill({ status: 503, json: { message: '订单查询暂不可用' } })
      }
    }
    const records = status === '1'
      ? [{ id: '101', orderNo: 'ORD-PAID', status: 1, statusText: '已支付', inventoryReserved: true }]
      : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })

  await page.goto('/orders')
  const status = page.locator('.toolbar').getByRole('combobox')
  await status.press('Enter')
  await page.getByRole('option', { name: '已支付' }).click()
  await expect(page.getByRole('cell', { name: 'ORD-PAID' })).toBeVisible()
  const ship = page.getByRole('button', { name: '发货', exact: true })
  await expect(ship).toBeEnabled()

  await status.press('Enter')
  await page.getByRole('option', { name: '已取消' }).click()
  await expect(page.getByRole('alert')).toHaveText('订单查询暂不可用')
  await expect(page.getByRole('cell', { name: 'ORD-PAID' })).toHaveCount(0)
  await expect(ship).toHaveCount(0)
  await expect(page.getByText('暂无数据', { exact: true })).toHaveCount(0)

  const retryResponse = page.waitForResponse(response =>
    response.ok() && new URL(response.url()).searchParams.get('status') === '4')
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await retryResponse
  await expect(page.locator('.table-card .el-loading-mask')).toBeHidden()
  await expect(page.getByText('暂无数据', { exact: true })).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
  expect(queries).toEqual([
    { status: '4', page: '1', size: '10' },
    { status: '4', page: '1', size: '10' },
  ])
})

test('迟到的订单列表成功响应不会覆盖当前筛选的加载错误', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const listUrl = '**/api/v1/admin/orders?*'
  let releaseFirst!: () => void
  const delayed = new Promise<void>(resolve => { releaseFirst = resolve })
  await page.route(listUrl, async route => {
    const status = new URL(route.request().url()).searchParams.get('status')
    if (status === '4') return route.fulfill({ json: { code: 503, message: '已取消订单暂不可用' } })
    if (status === '1') await delayed
    const records = status === '1' ? [{ id: '101', orderNo: 'ORD-LATE', status: 1 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })

  try {
    await page.goto('/orders')
    const status = page.locator('.toolbar').getByRole('combobox')
    await status.press('Enter')
    const firstRequest = page.waitForRequest(request => new URL(request.url()).searchParams.get('status') === '1')
    await page.getByRole('option', { name: '已支付' }).click()
    await firstRequest
    await status.press('Enter')
    await page.getByRole('option', { name: '已取消' }).click()
    await expect(page.getByRole('alert')).toHaveText('已取消订单暂不可用')

    const firstResponse = page.waitForResponse(response => new URL(response.url()).searchParams.get('status') === '1')
    releaseFirst()
    await (await firstResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.getByRole('alert')).toHaveText('已取消订单暂不可用')
    await expect(page.getByRole('cell', { name: 'ORD-LATE' })).toHaveCount(0)
  } finally {
    releaseFirst()
  }
})

test('迟到的仓库响应不会切换发货订单或清空运单号', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const orders = [101, 102].map(id => ({ id, orderNo: `ORD-${id}`, status: 1, inventoryReserved: true, items: [] }))
  await page.route('**/api/v1/admin/orders?*', route => route.fulfill({ json: { code: 200, data: { records: orders, total: 2 } } }))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({ json: { code: 200, data: [] } }))
  let releaseFirst!: () => void
  const delayed = new Promise<void>(resolve => { releaseFirst = resolve })
  let warehouseLookups = 0
  await page.route('**/api/v1/admin/warehouses?*', async route => {
    if (++warehouseLookups === 1) await delayed
    return route.fulfill({ json: { code: 200, data: { records: [] } } })
  })

  try {
    await page.goto('/orders')
    const firstRequest = page.waitForRequest('**/api/v1/admin/warehouses?*')
    await page.getByRole('row').filter({ hasText: 'ORD-101' }).getByRole('button', { name: '发货', exact: true }).click()
    await firstRequest
    await page.getByRole('row').filter({ hasText: 'ORD-102' }).getByRole('button', { name: '发货', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '订单发货' })
    await expect(dialog.getByText('ORD-102')).toBeVisible()
    await dialog.getByPlaceholder('输入运单号').fill('TRACK-102')
    const firstResponse = page.waitForResponse('**/api/v1/admin/warehouses?*')
    releaseFirst()
    await (await firstResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(dialog.getByText('ORD-102')).toBeVisible()
    await expect(dialog.getByPlaceholder('输入运单号')).toHaveValue('TRACK-102')
  } finally {
    releaseFirst()
  }
})

type Shipment = {
  orderId: string; providerId: string; warehouseId: string | null
  trackingNo: string; packageWeight: number; clientRequestId: string
}

function receipt({ orderId, providerId, warehouseId, trackingNo }: Shipment) {
  return { id: '21', orderId, providerId, warehouseId, trackingNo, shippingStatus: warehouseId ? 0 : 1 }
}

async function mockOrder(page: Page) {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const order = {
    id: '101', orderNo: 'ORD-101', status: 1, inventoryReserved: true,
    items: [{ id: '77', skuId: '88', quantity: 2 }],
  }
  await page.route('**/api/v1/admin/orders?*', route => {
    const records = new URL(route.request().url()).searchParams.get('status') === '4' ? [] : [order]
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
}

test('切换订单筛选后迟到的仓库响应不会打开原订单发货弹窗', async ({ page }) => {
  await mockOrder(page)
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  const warehouses = '**/api/v1/admin/warehouses?*'
  await page.route(warehouses, async route => {
    await delayed
    return route.fulfill({ json: { code: 200, data: { records: [] } } })
  })
  try {
    await page.goto('/orders')
    const lookup = page.waitForRequest(warehouses)
    await page.getByRole('button', { name: '发货', exact: true }).click()
    await lookup
    await page.locator('.toolbar').getByRole('combobox').press('Enter')
    const filtered = page.waitForResponse(response => new URL(response.url()).searchParams.get('status') === '4')
    await page.getByRole('option', { name: '已取消' }).click()
    await filtered
    const response = page.waitForResponse(warehouses)
    release()
    await (await response).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.getByRole('dialog', { name: '订单发货' })).toHaveCount(0)
  } finally {
    release()
  }
})

test('发货校验运单号和重量，并保留表单及幂等键供失败重试', async ({ page }) => {
  await mockOrder(page)
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  const requests: Shipment[] = []
  await page.route('**/api/v1/admin/logistics/shipping', route => {
    requests.push(route.request().postDataJSON())
    return requests.length === 1
      ? route.fulfill({ status: 409, json: { code: 409, message: '运单服务暂不可用' } })
      : route.fulfill({ json: { code: 200, data: receipt(requests[1]) } })
  })

  await page.goto('/orders')
  await page.getByRole('button', { name: '发货', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '订单发货' })
  await dialog.getByText('选择托管仓或自行发货', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await dialog.getByText('选择物流公司', { exact: true }).click()
  await page.getByRole('option', { name: '测试快递' }).click()
  const tracking = dialog.getByPlaceholder('输入运单号')
  const confirm = dialog.getByRole('button', { name: '确认发货' })
  await tracking.fill('   ')
  await confirm.click()
  await expect(page.getByText('请选择发货方式和物流公司，并填写运单号')).toBeVisible()
  expect(requests).toHaveLength(0)

  const weight = dialog.getByRole('spinbutton')
  await tracking.fill('  TRACK-101  ')
  await weight.fill('0.5')
  await confirm.click()
  await expect(page.getByText(/包裹重量.*整数/)).toBeVisible()
  expect(requests).toHaveLength(0)

  await weight.fill('150')
  await confirm.click()
  await expect(page.getByText('运单服务暂不可用')).toBeVisible()
  await expect(tracking).toHaveValue('TRACK-101')
  await expect(tracking).toBeEditable()
  await confirm.click()
  await expect(dialog).toBeHidden()
  expect(requests).toHaveLength(2)
  expect(requests[0]).toMatchObject({
    clientRequestId: expect.any(String), orderId: '101', warehouseId: null, providerId: '5',
    trackingNo: 'TRACK-101', packageWeight: 150, items: [{ orderItemId: '77', skuId: '88', quantity: 2 }],
  })
  expect(requests[1]).toEqual(requests[0])
})

test('单笔发货断网后重开仍锁定原请求，运单不符时不得报成功或重复提交', async ({ page }) => {
  await mockOrder(page)
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  const requests: Shipment[] = []
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/logistics/shipping', async route => {
    requests.push(route.request().postDataJSON())
    if (requests.length === 1) {
      await delayed
      return route.abort('connectionreset')
    }
    const data = receipt(requests[0])
    if (requests.length === 2) data.trackingNo = 'OTHER'
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/orders')
  const open = page.getByRole('button', { name: '发货', exact: true })
  await open.click()
  const dialog = page.getByRole('dialog', { name: '订单发货' })
  await dialog.getByText('选择托管仓或自行发货', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await dialog.getByText('选择物流公司', { exact: true }).click()
  await page.getByRole('option', { name: '测试快递' }).click()
  const tracking = dialog.getByPlaceholder('输入运单号')
  await tracking.fill('TRACK-101')
  const confirm = dialog.getByRole('button', { name: '确认发货' })
  try {
    await confirm.dblclick()
    await expect.poll(() => requests.length).toBe(1)
    await expect(tracking).toBeDisabled()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeVisible()
  } finally {
    release()
  }
  await expect(dialog.getByRole('alert')).toContainText('发货结果未知')
  await expect(tracking).toBeDisabled()
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
  await open.click()
  await expect(tracking).toHaveValue('TRACK-101')
  await expect(tracking).toBeDisabled()
  await expect(dialog.getByRole('spinbutton')).toBeDisabled()
  const retry = dialog.getByRole('button', { name: '重试原发货请求' })
  await retry.click()
  await expect(dialog.getByRole('alert')).toContainText('运单与提交信息不一致')
  await expect(tracking).toBeDisabled()
  await retry.click()
  await expect(dialog).toBeHidden()
  await expect(open).toBeDisabled()
  expect(requests).toEqual([requests[0], requests[0], requests[0]])
})

async function openManagedShipment(page: Page) {
  await mockOrder(page)
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '8', warehouseName: '测试仓', stockMode: 1, status: 1 }] } },
  }))
  await page.goto('/orders')
  await page.getByRole('button', { name: '发货', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '订单发货' })
  await dialog.getByText('选择托管仓或自行发货', { exact: true }).click()
  await page.getByRole('option', { name: '测试仓（托管仓）' }).click()
  await dialog.getByText('选择物流公司', { exact: true }).click()
  await page.getByRole('option', { name: '测试快递' }).click()
  await dialog.getByPlaceholder('输入运单号').fill('TRACK-101')
  await dialog.getByRole('button', { name: '确认发货' }).click()
  return dialog
}

test('单笔发货断网后原请求明确被拒，修改运单号后使用新幂等键', async ({ page }) => {
  const requests: Shipment[] = []
  await page.route('**/api/v1/admin/logistics/shipping', route => {
    requests.push(route.request().postDataJSON())
    if (requests.length === 1) return route.abort('connectionreset')
    if (requests.length === 2) return route.fulfill({ json: { code: 50020004, message: '运单号重复' } })
    return route.fulfill({ json: { code: 200, data: receipt(requests[2]) } })
  })
  const dialog = await openManagedShipment(page)
  const tracking = dialog.getByPlaceholder('输入运单号')
  await expect(dialog.getByRole('alert')).toContainText('发货结果未知')
  await dialog.getByRole('button', { name: '重试原发货请求' }).click()
  await expect(page.getByText('运单号重复')).toBeVisible()
  await expect(tracking).toBeEditable()
  await expect(dialog.getByRole('alert')).toHaveCount(0)
  await tracking.fill('FIXED')
  await dialog.getByRole('button', { name: '确认发货' }).click()
  await expect(dialog).toBeHidden()
  expect(requests[1]).toEqual(requests[0])
  expect(requests[2]).toEqual({ ...requests[0], trackingNo: 'FIXED', clientRequestId: expect.any(String) })
  expect(requests[2].clientRequestId).not.toBe(requests[0].clientRequestId)
})

test('单笔发货重试遇权限拒绝和占用释放中保持原请求，取消完成后换键', async ({ page }) => {
  const requests: Shipment[] = []
  await page.route('**/api/v1/admin/logistics/shipping', route => {
    const item = route.request().postDataJSON()
    requests.push(item)
    if (requests.length === 1) return route.fulfill({ status: 504 })
    if (requests.length === 2) return route.fulfill({ status: 403, json: { message: '权限不足' } })
    if (requests.length === 3) return route.fulfill({ json: { code: 50020012, message: '无权访问该运单' } })
    const data = requests.length <= 5
      ? { ...receipt(item), shippingStatus: 7, outboundState: requests.length === 4 ? 'RELEASING_CLAIM' : 'CANCELLED' }
      : receipt(item)
    return route.fulfill({ json: { code: 200, data } })
  })
  const dialog = await openManagedShipment(page)
  const retry = dialog.getByRole('button', { name: '重试原发货请求' })
  const tracking = dialog.getByPlaceholder('输入运单号')
  for (const message of ['权限不足', '无权访问该运单']) {
    await retry.click()
    await expect(page.getByText(message)).toBeVisible()
    await expect(tracking).toBeDisabled()
  }
  await retry.click()
  await expect(dialog.getByRole('alert')).toContainText('释放')
  await expect(tracking).toBeDisabled()
  await retry.click()
  await expect(tracking).toBeEditable()
  await expect(page.locator('.el-message--warning')).toContainText('已取消')
  await expect(page.locator('.el-message--success')).toHaveCount(0)
  await dialog.getByRole('button', { name: '确认发货' }).click()
  await expect(dialog).toBeHidden()
  expect(requests.slice(0, 5)).toEqual(Array(5).fill(requests[0]))
  expect(requests[5].clientRequestId).not.toBe(requests[0].clientRequestId)
})

test('托管仓待出库订单在提交成功后和重新加载后均不可重复发货', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const paidOrder = {
    status: 1, statusText: '已支付', inventoryReserved: true,
    items: [{ id: '77', skuId: '88', quantity: 2 }],
  }
  const waitingToShip = { ...paidOrder, fulfillmentStatus: 'WAITING_SHIP' }
  const pendingOutbound = { ...paidOrder, fulfillmentStatus: 'PENDING_OUTBOUND' }
  let releaseRefresh!: () => void
  const delayedRefresh = new Promise<void>(resolve => { releaseRefresh = resolve })
  let listRequests = 0
  await page.route('**/api/v1/admin/orders?*', async route => {
    const requestNumber = ++listRequests
    if (requestNumber === 2) await delayedRefresh
    const records = [
      { ...(requestNumber < 3 ? waitingToShip : pendingOutbound), id: '101', orderNo: 'ORD-101' },
      { ...waitingToShip, id: '102', orderNo: 'ORD-102' },
      { ...pendingOutbound, id: '103', orderNo: 'ORD-103' },
    ]
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '8', warehouseName: '测试仓', stockMode: 1, status: 1 }] } },
  }))
  await page.route('**/api/v1/admin/logistics/shipping', route => route.fulfill({
    json: { code: 200, data: receipt(route.request().postDataJSON()) },
  }))

  const order = (orderNo: string) => page.getByRole('row').filter({ hasText: orderNo })
  const shipButton = (orderNo: string) => order(orderNo).getByRole('button', { name: '发货', exact: true })
  const expectPendingOutbound = async (orderNo: string) => {
    await expect(order(orderNo).getByRole('cell', { name: '待出库', exact: true })).toBeVisible()
    await expect(shipButton(orderNo)).toBeDisabled()
  }
  try {
    await page.goto('/orders')
    await expectPendingOutbound('ORD-103')
    await shipButton('ORD-101').click()
    const dialog = page.getByRole('dialog', { name: '订单发货' })
    await dialog.getByText('选择托管仓或自行发货', { exact: true }).click()
    await page.getByRole('option', { name: '测试仓（托管仓）' }).click()
    await dialog.getByText('选择物流公司', { exact: true }).click()
    await page.getByRole('option', { name: '测试快递' }).click()
    await dialog.getByPlaceholder('输入运单号').fill('TRACK-101')
    await dialog.getByRole('button', { name: '确认发货' }).click()
    await expect(dialog).toBeHidden()
    await expectPendingOutbound('ORD-101')

    const refreshed = page.waitForResponse('**/api/v1/admin/orders?*')
    releaseRefresh()
    await (await refreshed).finished()
    await expect(page.locator('.table-card .el-loading-mask')).toBeHidden()
    await expectPendingOutbound('ORD-101')

    await page.reload()
    await expectPendingOutbound('ORD-101')
    await expect(shipButton('ORD-102')).toBeEnabled()
  } finally {
    releaseRefresh()
  }
})

async function mockWarehouseRetry(page: Page) {
  const warehouseId = '9223372036854775807'
  const pages: number[] = []
  await page.route('**/api/v1/admin/warehouses?*', route => {
    const current = Number(new URL(route.request().url()).searchParams.get('page'))
    pages.push(current)
    if (pages.length === 2) return route.fulfill({ status: 503 })
    const records = current === 1 ? [
      { id: '1', stockMode: 0, status: 1, warehouseName: '轻仓' },
      { id: '2', stockMode: 1, status: 0, warehouseName: '停用仓' },
    ] : [{ id: warehouseId, stockMode: 1, status: 1, warehouseName: '末页仓' }]
    return route.fulfill({ json: { code: 200, data: { records, total: '3' } } })
  })
  return { pages, warehouseId }
}

test('单笔发货重试仓库分页保留运单号，仅可选择自行发货或已启用的托管仓', async ({ page }) => {
  await mockOrder(page)
  const { pages, warehouseId } = await mockWarehouseRetry(page)
  await page.route('**/api/v1/admin/logistics/shipping', route => route.fulfill({
    json: { code: 200, data: receipt(route.request().postDataJSON()) },
  }))
  await page.goto('/orders')
  await page.getByRole('button', { name: '发货', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '订单发货' })
  await expect(dialog.getByRole('alert')).toHaveText('仓库选项加载失败')
  const tracking = dialog.getByPlaceholder('输入运单号')
  await tracking.fill('TRACK-LAST')
  await dialog.getByText('选择托管仓或自行发货', { exact: true }).click()
  await expect(page.getByRole('option')).toHaveText(['自行发货'])
  await page.getByRole('option', { name: '自行发货' }).click()
  await dialog.getByRole('button', { name: '重试加载仓库' }).click()
  await expect(dialog.getByText('仓库选项加载中…')).toBeHidden()
  await expect(tracking).toHaveValue('TRACK-LAST')
  await dialog.getByText('自行发货', { exact: true }).click()
  await expect(page.getByRole('option')).toHaveText(['自行发货', '末页仓（托管仓）'])
  await page.getByRole('option', { name: '末页仓（托管仓）' }).click()
  await dialog.getByText('选择物流公司', { exact: true }).click()
  await page.getByRole('option', { name: '测试快递' }).click()
  expect(pages).toEqual([1, 2, 1, 2])
  const request = page.waitForRequest('**/api/v1/admin/logistics/shipping')
  await dialog.getByRole('button', { name: '确认发货' }).click()
  expect((await request).postDataJSON()).toMatchObject({ warehouseId, trackingNo: 'TRACK-LAST' })
  await expect(dialog).toBeHidden()
})

test('批量发货重试仓库选项保留预览，末页托管仓可用且仍可自行发货', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
  const { pages, warehouseId } = await mockWarehouseRetry(page)
  await page.route('**/api/v1/admin/logistics/shipping/batch', route => route.fulfill({
    json: { code: 200, data: [receipt(route.request().postDataJSON().items[0])] },
  }))

  await page.goto('/logistics/batch')
  await page.getByPlaceholder(/^每行一条/).fill('101,5,TRACK-101,150')
  await page.getByText('批量选择发货方式', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await page.getByRole('button', { name: '解析数据' }).click()
  const tracking = page.getByPlaceholder('运单号', { exact: true })
  await tracking.fill('TRACK-FIXED')
  await page.getByRole('button', { name: '重试加载仓库' }).click()
  await expect(page.getByText('仓库选项加载中…')).toBeHidden()
  await page.getByRole('row').getByText('自行发货', { exact: true }).click()
  await expect(page.getByRole('option')).toHaveText(['自行发货', '末页仓（托管仓）'])
  await page.getByRole('option', { name: '末页仓（托管仓）' }).click()
  expect(pages).toEqual([1, 2, 1, 2])
  const batch = page.waitForRequest('**/api/v1/admin/logistics/shipping/batch')
  await page.getByRole('button', { name: '提交批量发货' }).click()
  expect((await batch).postDataJSON().items).toMatchObject([{ warehouseId, trackingNo: 'TRACK-FIXED' }])
})

test('批量发货修改默认值只更新继承项，保留输入的物流公司和行级编辑', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [
      { id: '5', providerName: '原快递' }, { id: '6', providerName: '新快递' }, { id: '7', providerName: '指定快递' },
    ] },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [
      { id: '8', warehouseName: '新仓', stockMode: 1, status: 1 },
      { id: '9', warehouseName: '指定仓', stockMode: 1, status: 1 },
    ] } },
  }))
  await page.route('**/api/v1/admin/logistics/shipping/batch', route => route.fulfill({
    json: { code: 200, data: route.request().postDataJSON().items.map(receipt) },
  }))
  await page.goto('/logistics/batch')
  await page.getByPlaceholder(/^每行一条/).fill('101,,TRACK-101\n102,5,TRACK-102\n103,,TRACK-103')
  const defaults = page.locator('.batch-ship-page .el-card').first()
  await defaults.getByText('选择物流公司').click()
  await page.getByRole('option', { name: '原快递' }).click()
  await defaults.getByText('批量选择发货方式').click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await page.getByRole('button', { name: '解析数据' }).click()
  const rows = page.getByRole('row').filter({ has: page.getByPlaceholder('运单号', { exact: true }) })
  await rows.first().getByPlaceholder('运单号').fill('EDITED')
  await rows.last().getByText('原快递').click()
  await page.getByRole('option', { name: '指定快递' }).click()
  await rows.last().getByText('自行发货').click()
  await page.getByRole('option', { name: '指定仓（托管仓）' }).click()
  await defaults.getByText('原快递').click()
  await page.getByRole('option', { name: '新快递' }).click()
  await defaults.getByText('自行发货').click()
  await page.getByRole('option', { name: '新仓（托管仓）' }).click()
  await expect(rows.first()).toContainText('新快递')
  await expect(rows.first()).toContainText('新仓（托管仓）')
  const batch = page.waitForRequest('**/api/v1/admin/logistics/shipping/batch')
  await page.getByRole('button', { name: '提交批量发货' }).click()
  expect((await batch).postDataJSON().items).toMatchObject([
    { orderId: '101', providerId: '6', warehouseId: '8', trackingNo: 'EDITED' },
    { orderId: '102', providerId: '5', warehouseId: '8' },
    { orderId: '103', providerId: '7', warehouseId: '9' },
  ])
})

test('批量发货部分失败后仅编辑并重试失败行', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '8', warehouseName: '测试仓', stockMode: 1, status: 1 }] } },
  }))
  const requests: Shipment[][] = []
  const failure = '运单号已存在'
  await page.route('**/api/v1/admin/logistics/shipping/batch', route => {
    requests.push(route.request().postDataJSON().items)
    const data = requests.length === 1 ? [
      receipt(requests[0][0]),
      { orderId: '102', outboundError: failure },
      receipt(requests[0][2]),
    ] : [receipt(requests[1][0])]
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/logistics/batch')
  await page.getByPlaceholder(/^每行一条/).fill('101,5,TRACK-101,150\n\n102,5,TRACK-102,200\n103,5,TRACK-103,250')
  await page.getByText('批量选择发货方式', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await page.getByRole('button', { name: '解析数据' }).click()
  const warehouseOrder = page.getByRole('row').filter({ has: page.getByRole('cell', { name: '103', exact: true }) })
  await warehouseOrder.getByText('自行发货', { exact: true }).click()
  await page.getByRole('option', { name: '测试仓（托管仓）' }).click()
  const submit = page.getByRole('button', { name: '提交批量发货' })
  await submit.click()

  const summary = page.getByRole('alert').filter({ hasText: '已发货' })
  await expect(summary).toHaveText('已发货 1 条，待出库 1 条，失败 1 条')
  const errorRow = page.getByRole('row').filter({ hasText: failure })
  await expect(errorRow.getByRole('cell').first()).toHaveText('3')
  await expect(errorRow.getByRole('cell', { name: '102', exact: true })).toBeVisible()
  const tracking = page.getByPlaceholder('运单号', { exact: true })
  await expect(tracking).toHaveCount(1)
  await expect(tracking).toHaveValue('TRACK-102')
  const retryRow = page.getByRole('row').filter({ has: tracking })
  await expect(retryRow.getByRole('cell').first()).toHaveText('3')

  await tracking.fill('TRACK-102-FIXED')
  await submit.click()
  await expect(summary).toHaveText('已发货 1 条，待出库 0 条')
  await expect(tracking).toHaveCount(0)
  expect(requests).toHaveLength(2)
  expect(requests[0]).toEqual([
    { orderId: '101', providerId: '5', warehouseId: null, trackingNo: 'TRACK-101', packageWeight: 150, clientRequestId: expect.any(String) },
    { orderId: '102', providerId: '5', warehouseId: null, trackingNo: 'TRACK-102', packageWeight: 200, clientRequestId: expect.any(String) },
    { orderId: '103', providerId: '5', warehouseId: '8', trackingNo: 'TRACK-103', packageWeight: 250, clientRequestId: expect.any(String) },
  ])
  expect(requests[1]).toEqual([{ ...requests[0][1], trackingNo: 'TRACK-102-FIXED' }])
})

test('批量发货超时后快照查询失败、回执不符或缺失均保留原请求', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  const requests: Shipment[][] = []
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/logistics/shipping/batch', async route => {
    const items: Shipment[] = route.request().postDataJSON().items
    requests.push(items)
    if (requests.length === 1) {
      await delayed
      return route.fulfill({ status: 504 })
    }
    const data = requests.length === 2 ? [
      receipt(items[0]),
      { orderId: '102', outboundError: '订单快照读取失败' },
      { ...receipt(items[2]), providerId: '6' },
      { ...receipt(items[3]), warehouseId: '8' },
    ] : items.map(receipt)
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/logistics/batch')
  const draft = page.getByPlaceholder(/^每行一条/)
  await draft.fill([101, 102, 103, 104, 105].map(id => `${id},5,TRACK-${id},150`).join('\n'))
  await page.getByText('批量选择发货方式', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  const parse = page.getByRole('button', { name: '解析数据' })
  await parse.click()
  const submit = page.getByRole('button', { name: '提交批量发货' })
  const tracking = page.getByPlaceholder('运单号', { exact: true })
  await tracking.first().fill('  TRACK-EDITED  ')
  try {
    await submit.dblclick()
    await expect.poll(() => requests.length).toBe(1)
    await expect(tracking.first()).toBeDisabled()
    await expect(draft).toBeDisabled()
  } finally {
    release()
  }
  const summary = page.getByRole('alert').filter({ hasText: '已发货' })
  await expect(summary).toContainText('待确认 5 条')
  await expect(parse).toBeDisabled()
  await expect(page.getByRole('button', { name: '清空' })).toBeDisabled()
  await expect(page.getByRole('button', { name: '删除' }).first()).toBeDisabled()
  await expect(tracking.first()).toBeDisabled()
  await submit.click()
  await expect(summary).toHaveText('已发货 1 条，待出库 0 条，待确认 4 条')
  await expect(page.getByRole('row').filter({ hasText: '订单快照读取失败' })).toContainText('人工核实')
  await expect(page.getByRole('link', { name: '核对发货单' })).toHaveAttribute('href', '/logistics/shipping')
  const defaults = page.locator('.batch-ship-page .el-card').first().getByRole('combobox')
  await expect(defaults.nth(0)).toBeDisabled()
  await expect(defaults.nth(1)).toBeDisabled()
  expect(requests[0][0].trackingNo).toBe('TRACK-EDITED')
  expect(requests[1]).toEqual(requests[0])
  await expect(tracking).toHaveCount(4)
  await expect(tracking.first()).toHaveValue('TRACK-102')
  for (const index of [0, 1, 2, 3]) await expect(tracking.nth(index)).toBeDisabled()
  await submit.click()
  await expect(summary).toHaveText('已发货 4 条，待出库 0 条')
  await expect(tracking).toHaveCount(0)
  await expect(draft).toBeEnabled()
  expect(requests[2]).toEqual(requests[0].slice(1))
})

test('批量发货仅解锁身份匹配且占用释放完成的取消行', async ({ page }) => {
  await mockOrder(page)
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '8', warehouseName: '测试仓', stockMode: 1, status: 1 }] } },
  }))
  const requests: Shipment[][] = []
  await page.route('**/api/v1/admin/logistics/shipping/batch', route => {
    const items: Shipment[] = route.request().postDataJSON().items
    requests.push(items)
    if (requests.length === 1) return route.abort('connectionreset')
    const data = requests.length === 2 ? [
      { ...receipt(items[0]), shippingStatus: 7, outboundState: 'CANCELLED' },
      { ...receipt(items[1]), shippingStatus: 7, outboundState: 'RELEASING_CLAIM' },
      { ...receipt(items[2]), shippingStatus: 7, outboundState: 'CANCELLED', trackingNo: 'OTHER' },
      { ...receipt(items[3]), shippingStatus: 7 },
      receipt(items[4]),
    ] : items.map(receipt)
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/logistics/batch')
  await page.getByPlaceholder(/^每行一条/).fill([101, 102, 103, 104, 105].map(id => `${id},5,TRACK-${id},150`).join('\n'))
  await page.getByText('批量选择发货方式', { exact: true }).click()
  await page.getByRole('option', { name: '测试仓（托管仓）' }).click()
  await page.getByRole('button', { name: '解析数据' }).click()
  const submit = page.getByRole('button', { name: '提交批量发货' })
  const summary = page.getByRole('alert').filter({ hasText: '已发货' })
  await submit.click()
  await expect(summary).toContainText('待确认 5 条')
  await submit.click()
  await expect(summary).toHaveText('已发货 0 条，待出库 1 条，失败 1 条，待确认 3 条')
  const tracking = page.getByPlaceholder('运单号', { exact: true })
  await expect(tracking).toHaveCount(4)
  for (const index of [1, 2, 3]) await expect(tracking.nth(index)).toBeDisabled()
  await tracking.first().fill('NEW-101')
  await submit.click()
  await expect(summary).toHaveText('已发货 0 条，待出库 4 条')
  expect(requests[1]).toEqual(requests[0])
  expect(requests[2][0].clientRequestId).not.toBe(requests[0][0].clientRequestId)
  expect(requests[2]).toEqual([
    { ...requests[0][0], trackingNo: 'NEW-101', clientRequestId: expect.any(String) },
    ...requests[0].slice(1, 4),
  ])
})

test('移除批量发货文件后撤销文件预览并保留手动草稿', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  await page.route('**/api/v1/admin/logistics/shipping/batch', route => route.fulfill({
    json: { code: 200, data: [receipt(route.request().postDataJSON().items[0])] },
  }))

  await page.goto('/logistics/batch')
  const draft = page.getByPlaceholder(/^每行一条/)
  const parse = page.getByRole('button', { name: '解析数据' })
  const submit = page.getByRole('button', { name: '提交批量发货' })
  const fileTab = page.getByRole('tab', { name: '上传文件' })
  const manualTab = page.getByRole('tab', { name: '手动输入' })
  const fileEntry = page.locator('.el-upload-list__item').filter({ hasText: 'orders.csv' })
  const fileText = '202,5,TRACK-FILE,150'
  const upload = async () => {
    await fileTab.click()
    await page.locator('input[type="file"]').setInputFiles({
      name: 'orders.csv', mimeType: 'text/csv', buffer: Buffer.from(fileText),
    })
    await expect(draft).toBeVisible()
    await expect(draft).toHaveValue(fileText)
  }
  const remove = async () => {
    await fileTab.click()
    await fileEntry.press('Delete')
    await expect(fileEntry).toHaveCount(0)
    await manualTab.click()
  }

  await draft.fill('101,5,TRACK-DRAFT,100')
  await page.getByText('批量选择发货方式', { exact: true }).click()
  await page.getByRole('option', { name: '自行发货' }).click()
  await upload()
  await parse.click()
  const fileOrder = page.getByRole('cell', { name: '202', exact: true })
  await expect(fileOrder).toBeVisible()
  await remove()
  await expect(draft).toHaveValue('101,5,TRACK-DRAFT,100')
  await expect(submit).toHaveCount(0)
  await parse.click()
  await expect(page.getByRole('cell', { name: '101', exact: true })).toBeVisible()
  await expect(fileOrder).toHaveCount(0)

  await upload()
  await parse.click()
  await expect(fileOrder).toBeVisible()
  const independentDraft = '303,5,TRACK-MANUAL,200'
  await draft.fill(independentDraft)
  await parse.click()
  await remove()
  await expect(draft).toHaveValue(independentDraft)
  await expect(page.getByRole('cell', { name: '303', exact: true })).toBeVisible()
  await expect(fileOrder).toHaveCount(0)
  const submitted = page.waitForRequest(request => request.method() === 'POST'
    && request.url().endsWith('/logistics/shipping/batch'))
  await submit.click()
  expect((await submitted).postDataJSON().items).toEqual([
    { orderId: '303', providerId: '5', warehouseId: null, trackingNo: 'TRACK-MANUAL',
      packageWeight: 200, clientRequestId: expect.any(String) },
  ])
})

test('批量发货读取文件时禁止提交旧预览，延迟完成后保留较新的手动草稿和预览', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    const readAsText = FileReader.prototype.readAsText
    FileReader.prototype.readAsText = function (file, encoding) {
      const onload = this.onload
      this.onload = null
      this.addEventListener('load', event => {
        window.addEventListener('playwright:finish-file-read', () => onload?.call(this, event), { once: true })
        document.documentElement.dataset.fileReadReady = 'true'
      }, { once: true })
      readAsText.call(this, file, encoding)
    }
  })
  await page.route('**/api/v1/admin/logistics/providers/all', route => route.fulfill({
    json: { code: 200, data: [{ id: '5', providerName: '测试快递' }] },
  }))

  await page.goto('/logistics/batch')
  const draft = page.getByPlaceholder(/^每行一条/)
  const parse = page.getByRole('button', { name: '解析数据' })
  const submit = page.getByRole('button', { name: '提交批量发货' })
  await draft.fill('101,5,TRACK-OLD,100')
  await parse.click()
  await expect(submit).toBeVisible()
  await page.getByRole('tab', { name: '上传文件' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: 'orders.csv', mimeType: 'text/csv', buffer: Buffer.from('202,5,TRACK-FILE,150'),
  })
  await expect(page.locator('html')).toHaveAttribute('data-file-read-ready', 'true')
  await expect(submit).toBeHidden()
  await expect(parse).toBeDisabled()
  await expect(page.getByText('正在读取文件…')).toBeVisible()
  await page.getByRole('tab', { name: '手动输入' }).click()

  const manualText = '303,5,TRACK-MANUAL,200'
  const manualOrder = page.getByRole('cell', { name: '303', exact: true })
  await draft.fill(manualText)
  await parse.click()
  await expect(manualOrder).toBeVisible()

  await page.evaluate(() => window.dispatchEvent(new Event('playwright:finish-file-read')))
  await expect(draft).toHaveValue(manualText)
  await expect(manualOrder).toBeVisible()
  await parse.click()
  await expect(manualOrder).toBeVisible()
  await expect(page.getByPlaceholder('运单号', { exact: true })).toHaveValue('TRACK-MANUAL')
  await expect(page.getByRole('cell', { name: '202', exact: true })).toHaveCount(0)
})

test('批量发货文件读取失败后保留草稿、撤销旧预览并允许重新上传', async ({ page }) => {
  await mockOrder(page)
  await page.addInitScript(() => {
    const readAsText = FileReader.prototype.readAsText
    FileReader.prototype.readAsText = function (file, encoding) {
      if (file instanceof File && file.name === 'broken.csv') {
        this.dispatchEvent(new ProgressEvent('error'))
        return
      }
      readAsText.call(this, file, encoding)
    }
  })
  await page.goto('/logistics/batch')
  const draft = page.getByPlaceholder(/^每行一条/)
  const parse = page.getByRole('button', { name: '解析数据' })
  const submit = page.getByRole('button', { name: '提交批量发货' })
  await draft.fill('101,5,TRACK-OLD,100')
  await parse.click()
  await expect(submit).toBeVisible()
  await page.getByRole('tab', { name: '上传文件' }).click()
  const input = page.locator('input[type="file"]')
  const file = { name: 'broken.csv', mimeType: 'text/csv', buffer: Buffer.from('202,5,TRACK-FILE,150') }
  await input.setInputFiles(file)
  await expect(page.getByText(/文件读取失败/)).toBeVisible()
  await expect(submit).toBeHidden()
  await expect(parse).toBeEnabled()
  await page.getByRole('tab', { name: '手动输入' }).click()
  await expect(draft).toHaveValue('101,5,TRACK-OLD,100')
  await page.getByRole('tab', { name: '上传文件' }).click()
  await input.setInputFiles({ ...file, name: 'orders.csv' })
  await expect(draft).toHaveValue('202,5,TRACK-FILE,150')
  await parse.click()
  await expect(page.getByRole('cell', { name: '202', exact: true })).toBeVisible()
})

test('运费模板支持留空及清除规则，输入无效时拦截保存', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let created: any
  let updated: any
  await page.route('**/api/v1/admin/logistics/templates**', route => {
    const method = route.request().method()
    if (method === 'POST') created = route.request().postDataJSON()
    if (method === 'PUT') updated = route.request().postDataJSON()
    const data = method === 'GET' ? {
      records: [{ id: '21', templateName: '已有模板', freeCondition: '{"type":"amount","threshold":99}' }], total: 1,
    } : {}
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/logistics/template')
  await expect(page.getByText('运费模板和包邮条件尚未用于商城结算')).toBeVisible()
  await page.getByRole('button', { name: '新增模板' }).click()
  await page.getByPlaceholder('如 全国统一运费').fill('全国统一运费')
  await page.getByPlaceholder(/threshold/).fill('[]')
  await page.getByRole('button', { name: '确认', exact: true }).click()
  await expect(page.getByText(/包邮条件请输入有效的 JSON 对象/)).toBeVisible()
  expect(created).toBeUndefined()
  await page.getByPlaceholder(/threshold/).clear()
  await page.getByRole('button', { name: '确认', exact: true }).click()
  await expect.poll(() => created).toMatchObject({ freeCondition: null, regionRules: null })
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByPlaceholder(/threshold/).clear()
  await page.getByRole('button', { name: '确认', exact: true }).click()
  await expect.poll(() => updated).toMatchObject({ freeCondition: '' })
})

test('停用物流公司取消编辑后新增不沿用状态，编辑留空时保留敏感配置', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const provider = {
    id: '7', providerCode: 'OLD', providerName: '原快递', providerLogo: 'old.png', customerAccount: '001',
    priority: 0, supportWaybill: 1, status: 0, statusText: '停用',
    apiKey: 'masked', apiSecret: 'masked', aggregationCode: 'masked',
  }
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/logistics/providers**', route => {
    const request = route.request()
    if (request.method() === 'GET') {
      return route.fulfill({ json: { code: 200, data: { records: [provider], total: 1 } } })
    }
    writes.push({ method: request.method(), body: request.postDataJSON() })
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/logistics/providers')
  const edit = page.getByRole('button', { name: '编辑', exact: true })
  const dialog = page.getByRole('dialog')
  await edit.click()
  const secrets = dialog.getByPlaceholder('留空保留现有配置')
  await expect(secrets).toHaveCount(3)
  for (const field of await secrets.all()) await expect(field).toHaveValue('')
  await secrets.first().fill('取消的修改')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: '新增物流公司' }).click()
  await dialog.getByPlaceholder('如 SF, ZTO').fill('NEW')
  await dialog.getByPlaceholder('如 顺丰速运').fill('新快递')
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(dialog).toBeHidden()

  await edit.click()
  await secrets.first().fill('  ')
  await secrets.nth(1).fill('new-secret')
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([
    { method: 'POST', body: {
      providerCode: 'NEW', providerName: '新快递', providerLogo: '', customerAccount: '',
      priority: 99, supportWaybill: 0, apiKey: '', apiSecret: '', aggregationCode: '',
    } },
    { method: 'PUT', body: {
      providerName: '原快递', providerLogo: 'old.png', customerAccount: '001',
      priority: 0, supportWaybill: 1, apiSecret: 'new-secret',
    } },
  ])
})

test('物流公司保存中防止重复提交和关闭，失败后保留输入并允许重试', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  let attempts = 0
  await page.route('**/api/v1/admin/logistics/providers**', async route => {
    if (route.request().method() === 'GET') {
      return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
    }
    if (++attempts === 1) {
      await delayed
      return route.fulfill({ json: { code: 50030002, message: '物流公司编码已存在' } })
    }
    return route.fulfill({ json: { code: 200 } })
  })

  try {
    await page.goto('/logistics/providers')
    await page.getByRole('button', { name: '新增物流公司' }).click()
    const dialog = page.getByRole('dialog')
    const code = dialog.getByPlaceholder('如 SF, ZTO')
    const confirm = dialog.getByRole('button', { name: '确认' })
    await code.fill('OLD')
    await dialog.getByPlaceholder('如 顺丰速运').fill('新快递')
    await confirm.dblclick()
    await expect(confirm).toBeDisabled()
    await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeVisible()
    release()
    await expect(page.getByText('物流公司编码已存在')).toBeVisible()
    await expect(code).toHaveValue('OLD')
    await code.fill('NEW')
    await confirm.click()
    await expect(dialog).toBeHidden()
    expect(attempts).toBe(2)
  } finally {
    release()
  }
})

for (const { path, endpoint, nameField, label } of [
  { path: '/logistics/providers', endpoint: 'providers', nameField: 'providerName', label: '物流公司' },
  { path: '/logistics/template', endpoint: 'templates', nameField: 'templateName', label: '运费模板' },
]) {
  const listUrl = (url: URL) => url.pathname === `/api/v1/admin/logistics/${endpoint}`

  test(`${label}翻页失败隐藏旧记录，重试原页并区分真实空列表`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    const pages: string[] = []
    await page.route(`**/api/v1/admin/logistics/${endpoint}?*`, route => {
      const pageNumber = new URL(route.request().url()).searchParams.get('page')!
      pages.push(pageNumber)
      if (pages.length === 2) return route.fulfill({ status: 503 })
      const records = pages.length === 1 ? [{ [nameField]: '旧记录', status: 1 }] : []
      return route.fulfill({ json: { code: 200, data: { records, total: pages.length === 1 ? '21' : '0' } } })
    })
    await page.goto(path)
    await expect(page.getByText('旧记录')).toBeVisible()
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(page.getByText(`${label}加载失败`)).toBeVisible()
    await expect(page.getByText('旧记录')).toHaveCount(0)
    await expect(page.getByRole('button', { name: /编辑|删除|停用/ })).toHaveCount(0)
    await expect(page.locator('.el-table__empty-text')).toHaveCount(0)
    await page.getByRole('button', { name: '重试' }).click()
    await expect(page.locator('.el-table .el-loading-mask')).toBeHidden()
    await expect(page.locator('.el-table__empty-text')).toBeVisible()
    expect(pages).toEqual(['1', '2', '2'])
    await expect(page.getByRole('button', { name: '重试' })).toHaveCount(0)
  })

  test(`${label}总数为字符串时可翻页，加载失败后按原页重试`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    const queries: Record<string, string>[] = []
    await page.route(listUrl, route => {
      const query = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(query)
      if (queries.length === 2) return route.fulfill({ json: { code: 503, message: `${label}查询暂不可用` } })
      if (queries.length === 3) return route.fulfill({ status: 503 })
      return route.fulfill({
        json: { code: 200, data: { records: [{ [nameField]: `${label}-${query.page}` }], total: '21' } },
      })
    })

    await page.goto(path)
    const oldCell = page.getByRole('cell', { name: `${label}-1`, exact: true })
    await expect(oldCell).toBeVisible()
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    const alert = page.getByRole('alert').filter({ hasText: /加载失败|查询暂不可用/ })
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(alert).toHaveText(`${label}查询暂不可用`)
    await expect(oldCell).toHaveCount(0)
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '删除', exact: true })).toHaveCount(0)
    await retry.click()
    await expect(alert).toHaveText(`${label}加载失败`)
    await retry.click()
    await expect(page.getByRole('cell', { name: `${label}-2`, exact: true })).toBeVisible()
    await expect(alert).toHaveCount(0)
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toBeVisible()
    const secondPage = { page: '2', size: '20' }
    expect(queries).toEqual([{ ...secondPage, page: '1' }, secondPage, secondPage, secondPage])
  })

  test(`${label}迟到的越界页响应不会覆盖当前页错误`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    let releaseSecond!: () => void
    const pendingSecond = new Promise<void>(resolve => { releaseSecond = resolve })
    const queries: string[] = []
    await page.route(listUrl, async route => {
      const { page: pageNumber } = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(pageNumber)
      if (pageNumber === '2') {
        await pendingSecond
        return route.fulfill({ json: { code: 200, data: { records: [], total: '20' } } })
      }
      if (pageNumber === '3') return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: { records: [{ [nameField]: `${label}-1` }], total: '41' } } })
    })

    const secondPage = (url: string) => listUrl(new URL(url)) && new URL(url).searchParams.get('page') === '2'
    try {
      await page.goto(path)
      await expect(page.getByRole('cell', { name: `${label}-1`, exact: true })).toBeVisible()
      const pager = page.locator('.el-pager')
      const request = page.waitForRequest(request => secondPage(request.url()))
      await pager.getByText('2', { exact: true }).click()
      await request
      await pager.getByText('3', { exact: true }).click()
      const alert = page.getByRole('alert').filter({ hasText: '加载失败' })
      await expect(alert).toHaveText(`${label}加载失败`)

      const response = page.waitForResponse(response => secondPage(response.url()))
      releaseSecond()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(alert).toHaveText(`${label}加载失败`)
      await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
      expect(queries).toEqual(['1', '2', '3'])
    } finally {
      releaseSecond()
    }
  })

  test(`${label}加载失败后从真实网关重试`, {
    tag: ['@live', '@live-admin-list-retry'],
  }, async ({ page }) => {
    const headers = await signInAdmin(page)
    const permission = await page.request.get(`/api/v1/admin/logistics/${endpoint}?page=1&size=20`, { headers })
    test.skip(permission.status() === 403, `当前网关测试账号缺少${label}列表权限`)
    await page.route(listUrl, route => route.fulfill({ status: 503 }), { times: 1 })
    const failedResponse = page.waitForResponse(response => listUrl(new URL(response.url())))
    await page.goto(path)
    const alert = page.getByRole('alert').filter({ hasText: '加载失败' })
    await expect(alert).toHaveText(`${label}加载失败`)

    const response = page.waitForResponse(response => listUrl(new URL(response.url())))
    await page.getByRole('button', { name: '重试', exact: true }).click()
    const listing = await response
    expect(listing.url()).toBe((await failedResponse).url())
    const data = await gatewayData<{ records: Record<string, string>[] }>(listing)
    await expect(alert).toHaveCount(0)
    const rows = page.locator('.el-table__body tbody tr')
    await expect(rows).toHaveCount(data.records.length)
    if (data.records.length) {
      await expect(rows.first()).toContainText(data.records[0][nameField])
    } else {
      await expect(page.getByText('暂无数据', { exact: true })).toBeVisible()
    }
  })
}

test('发货单总数为字符串时可翻页，筛选回到第一页并能打开详情', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'super_admin')
  })
  await page.route('**/api/**', route => route.fulfill({ json: { code: 200, data: {} } }))
  const shipping = {
    id: '21', shippingNo: 'SH-21', orderNo: 'ORD-21', shippingStatus: 1,
    shippingStatusText: '已交运', trackingNo: 'TRACK-21',
  }
  await page.route('**/api/v1/admin/logistics/shipping?*', route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = params.get('page')
    const filtered = params.get('orderNo') === shipping.orderNo
    const records = filtered
      ? pageNumber === '1' ? [shipping] : []
      : pageNumber === '2' ? [shipping] : [{ ...shipping, id: '1', orderNo: 'ORD-01' }]
    return route.fulfill({ json: { code: 200, data: { records, total: filtered ? '1' : '21' } } })
  })
  await page.route('**/api/v1/admin/logistics/shipping/21', route => route.fulfill({
    json: { code: 200, data: { ...shipping, items: [{ id: '1', orderItemId: '77', skuId: '88', quantity: 2 }] } },
  }))

  await page.goto('/dashboard')
  const shippingLink = page.getByRole('navigation').getByRole('link', { name: '发货单管理', exact: true })
  await shippingLink.click()
  await expect(page).toHaveURL(/\/logistics\/shipping$/)
  await expect(shippingLink).toHaveClass(/\bactive\b/)
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await expect(page.getByText(shipping.orderNo)).toBeVisible()
  await page.getByPlaceholder('订单号').fill(shipping.orderNo)
  const filteredRequest = page.waitForRequest(request => new URL(request.url()).searchParams.get('orderNo') === shipping.orderNo)
  await page.getByRole('button', { name: '查询' }).click()
  expect(new URL((await filteredRequest).url()).searchParams.get('page')).toBe('1')
  await expect(page.locator('.el-pagination')).toBeHidden()
  await expect(page.getByText(shipping.orderNo)).toBeVisible()
  await page.getByRole('button', { name: '详情' }).click()
  await expect(page).toHaveURL(/\/logistics\/shipping\/21$/)
  await expect(shippingLink).toHaveClass(/\bactive\b/)
  await expect(page.getByText(shipping.trackingNo)).toBeVisible()
  await expect(page.getByRole('cell', { name: '88' })).toBeVisible()
})
