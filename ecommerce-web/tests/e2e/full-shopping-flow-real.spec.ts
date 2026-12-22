import { randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import type { APIResponse } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { gatewayData, registerBuyer } from '../liveGateway'

type ResultResponse = Pick<APIResponse, 'ok' | 'url' | 'status' | 'text'>
const inventoryPort = 8083 + Number(process.env.DEMO_PORT_OFFSET || 0)
const catalogUnavailable = 35010004

async function responseBody(response: ResultResponse) {
  const status = `${response.url()} returned HTTP ${response.status()}`
  expect(response.ok(), status).toBe(true)
  const text = await response.text()
  expect(text.trim(), `${status} with an empty response body`).not.toBe('')
  return JSON.parse(text)
}

async function result(response: ResultResponse) {
  const body = await responseBody(response)
  expect(body.code, body.message).toBe(200)
  return body.data
}

async function availableStock(
  request: { get(url: string): Promise<ResultResponse> },
  skuId: string,
  inventoryUrl = process.env.PLAYWRIGHT_INVENTORY_URL || `http://127.0.0.1:${inventoryPort}`,
): Promise<number> {
  const url = new URL(`/api/v1/inventory/${skuId}`, inventoryUrl).href
  const stock = await result(await request.get(url))
  return stock.availableStock
}

test('reports the URL and status when an API response is empty', async () => {
  const url = 'http://127.0.0.1:8083/api/v1/inventory/1'
  const response: ResultResponse = {
    ok: () => true,
    status: () => 200,
    url: () => url,
    text: async () => '',
  }

  await expect(result(response)).rejects.toThrow(`${url} returned HTTP 200 with an empty response body`)
})

test('reads available stock from the configured inventory service', async () => {
  const inventoryUrl = 'http://127.0.0.1:18083'
  const request = {
    async get(url: string) {
      expect(url).toBe(`${inventoryUrl}/api/v1/inventory/1`)
      return {
        ok: () => true,
        status: () => 200,
        url: () => url,
        text: async () => JSON.stringify({ code: 200, data: { availableStock: 0, totalStock: 3 } }),
      }
    },
  }

  await expect(availableStock(request, '1', inventoryUrl)).resolves.toBe(0)
})

test('recovers an out-of-range search page with the real catalog', async ({ page }) => {
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  await page.goto('/search?keyword=BCD-500&categoryId=11&sort=price_asc&page=2&size=20')
  const recover = page.getByRole('link', { name: '返回第 1 页' })
  await expect(recover).toBeVisible()
  const keyword = page.getByPlaceholder('搜索商品...')
  await keyword.fill('尚未提交')
  await recover.click()
  await expect(page.getByRole('link', { name: /海尔双开门冰箱 BCD-500/ })).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({
    keyword: 'BCD-500', categoryId: '11', sort: 'price_asc', size: '20',
  })
})

test('recovers an out-of-range storefront catalog page through the gateway', { tag: '@live-storefront-catalog-page' }, async ({ page }) => {
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  const filters = { keyword: 'BCD-500', categoryId: '11', size: '20' }
  const catalogPath = /\/api\/v1\/products\?/
  const outsidePage = page.waitForResponse(catalogPath)
  await page.goto('/products?' + new URLSearchParams({ ...filters, page: '2' }))
  const outsideResponse = await outsidePage
  expect(Object.fromEntries(new URL(outsideResponse.url()).searchParams)).toEqual({ ...filters, page: '2' })
  const outside = await gatewayData<{ records: unknown[]; total: string | number }>(outsideResponse)
  expect(outside.records).toEqual([])
  expect(Number(outside.total)).toBeGreaterThan(0)

  const firstPage = page.waitForResponse(catalogPath)
  await page.getByRole('link', { name: '返回第 1 页' }).click()
  const recoveredResponse = await firstPage
  expect(Object.fromEntries(new URL(recoveredResponse.url()).searchParams)).toEqual({ ...filters, page: '1' })
  await gatewayData(recoveredResponse)
  await expect(page.getByRole('link', { name: /海尔双开门冰箱 BCD-500/ })).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual(filters)
})

test('normalizes storefront category links through the gateway', { tag: '@live-storefront-category-query' }, async ({ page }) => {
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  const category = page.getByRole('combobox', { name: '商品分类' })
  const seededProduct = page.getByRole('link', { name: /海尔双开门冰箱 BCD-500/ })
  const filters = { keyword: 'BCD-500', size: '20' }
  const searchFilters = { ...filters, sort: 'price_asc' }

  for (const { path, endpoint, query, requestFilters } of [
    { path: '/products', endpoint: /\/api\/v1\/products\?/, query: { ...filters, categoryId: '9223372036854775808' }, requestFilters: filters },
    { path: '/search', endpoint: /\/api\/v1\/search\?/, query: { ...searchFilters, categoryId: 'invalid' }, requestFilters: searchFilters },
  ]) {
    const pending = page.waitForResponse(endpoint)
    await page.goto(path + '?' + new URLSearchParams(query))
    const response = await pending
    expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual({ ...requestFilters, page: '1' })
    await gatewayData(response)
    await expect(category).toHaveValue('')
    await expect(seededProduct).toBeVisible()
  }

  const pending = page.waitForResponse(/\/api\/v1\/search\?/)
  await page.goto('/search?' + new URLSearchParams({ ...searchFilters, categoryId: '0001' }))
  const response = await pending
  const { categoryIds, ...params } = Object.fromEntries(new URL(response.url()).searchParams)
  expect(params).toEqual({ ...searchFilters, page: '1' })
  expect(categoryIds?.split(',')).toEqual(expect.arrayContaining(['1', '11']))
  await gatewayData(response)
  await expect(category).toHaveValue('1')
  await expect(seededProduct).toBeVisible()
})

test('retries the order list through the gateway after a temporary failure', { tag: '@live-order-list-retry' }, async ({ page, baseURL }) => {
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  const { headers } = await registerBuyer(page, baseURL!)
  const listPath = /\/api\/v1\/orders(?:\?.*)?$/
  const expectedQuery = { page: '1', size: '10' }
  await page.route(listPath, route => {
    expect(Object.fromEntries(new URL(route.request().url()).searchParams)).toEqual(expectedQuery)
    return route.fulfill({ status: 503, json: { message: '订单服务暂不可用' } })
  }, { times: 1 })

  await page.goto('/user/orders')
  await expect(page.getByRole('alert')).toHaveText('订单服务暂不可用')
  await expect(page.getByText('暂无订单')).toBeHidden()
  const listResponse = page.waitForResponse(response =>
    listPath.test(response.url()) && response.request().method() === 'GET'
  )
  await page.getByRole('button', { name: '重试加载订单' }).click()
  const response = await listResponse
  expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual(expectedQuery)
  expect(await response.request().headerValue('authorization')).toBe(headers.Authorization)
  const orders = await gatewayData<{ records: unknown[]; total: number }>(response)
  expect(orders.records).toEqual([])
  expect(Number(orders.total)).toBe(0)
  await expect(page.getByText('暂无订单')).toBeVisible()
  await expect(page.getByRole('alert')).toBeHidden()
})

test('retries a timed-out order list through the gateway', { tag: '@live-order-list-timeout' }, async ({ page, baseURL }) => {
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  const { headers } = await registerBuyer(page, baseURL!)
  const listPath = /\/api\/v1\/orders\?.*$/
  const expectedQuery = { page: '1', size: '10' }
  let releaseRequest!: () => void
  const pendingRequest = new Promise<void>(resolve => { releaseRequest = resolve })
  await page.route(listPath, async route => {
    await pendingRequest
    await route.abort()
  }, { times: 1 })

  try {
    const firstRequest = page.waitForRequest(listPath)
    await page.goto('/user/orders')
    expect(Object.fromEntries(new URL((await firstRequest).url()).searchParams)).toEqual(expectedQuery)
    await expect(page.getByRole('status')).toHaveText('正在加载订单…')
    await expect(page.getByRole('alert')).toHaveText('订单加载超时，请重试', { timeout: 8000 })
    await expect(page.getByText('暂无订单')).toBeHidden()
  } finally {
    releaseRequest()
  }

  const pendingRetry = page.waitForResponse(listPath)
  await page.getByRole('button', { name: '重试加载订单' }).click()
  const response = await pendingRetry
  expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual(expectedQuery)
  expect(await response.request().headerValue('authorization')).toBe(headers.Authorization)
  const orders = await gatewayData<{ records: unknown[]; total: number | string }>(response)
  expect(orders.records).toEqual([])
  expect(Number(orders.total)).toBe(0)
  await expect(page.getByText('暂无订单')).toBeVisible()
  await expect(page.getByRole('alert')).toBeHidden()
})

const repository = fileURLToPath(new URL('../../../', import.meta.url))

function orderSql(compose: string[], statement: string) {
  return execFileSync('docker', [
    'compose', ...compose, 'exec', '-T', 'mysql', 'sh', '-c',
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -Nse "$1" ecommerce_order', 'mysql', statement,
  ], { cwd: repository, encoding: 'utf-8', timeout: 5000 }).trim()
}

test('buys and fully refunds a seeded SKU, restoring available stock', async ({ page, request, baseURL }) => {
  test.setTimeout(150_000)
  await page.route(/^https:\/\/fonts\.(googleapis|gstatic)\.com\//, route => route.abort())
  const login = { username: `e2e_${randomUUID().slice(0, 12)}`, password: randomUUID().slice(0, 30) }
  const account = await result(await request.post('/api/v1/auth/register', { data: login }))
  const headers = { Authorization: `Bearer ${account.token}` }
  await result(await request.post('/api/v1/users/addresses', {
    headers,
    data: {
      receiverName: '冒烟测试', receiverPhone: '13800000001', province: '北京市',
      city: '北京市', district: '朝阳区', detail: '测试地址 1 号', isDefault: 1,
    },
  }))

  const skuId = '1'
  const getAvailableStock = () => availableStock(request, skuId)
  const stockBefore = await getAvailableStock()
  expect(stockBefore).toBeGreaterThan(0)

  const uncheckedSkuId = '2'
  // The cart returns a catalog failure before writing the line.
  await expect.poll(async () => {
    const body = await responseBody(await request.post('/api/v1/cart/items', {
      headers, data: { skuId: uncheckedSkuId, quantity: 1, checked: false },
    }))
    if (body.code !== catalogUnavailable) expect(body.code, body.message).toBe(200)
    return body.code
  }, { message: 'Cart can resolve the seeded SKU through the catalog service', timeout: 45_000 }).toBe(200)

  await page.goto('/login')
  await page.getByPlaceholder('用户名').fill(login.username)
  await page.getByPlaceholder('密码').fill(login.password)
  const signedIn = page.waitForResponse(res =>
    new URL(res.url()).pathname === '/api/v1/auth/login' && res.request().method() === 'POST')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await result(await signedIn)
  await expect(page).toHaveURL(/\/$/)

  await page.goto('/products/1')
  await expect(page.getByRole('heading', { name: '海尔双开门冰箱 BCD-500' })).toBeVisible()
  await page.getByRole('button', { name: /BCD-500 银灰色/ }).click()
  const added = page.waitForResponse(res =>
    new URL(res.url()).pathname === '/api/v1/cart/items' && res.request().method() === 'POST')
  await page.getByRole('button', { name: '加入购物车', exact: true }).click()
  await result(await added)

  await page.goto('/cart')
  await expect(page.getByText('海尔双开门冰箱 BCD-500 - BCD-500 银灰色')).toBeVisible()
  await page.getByRole('button', { name: '去结算' }).click()
  await expect(page).toHaveURL(/\/checkout$/)
  await expect(page.getByText(/测试地址 1 号/)).toBeVisible()
  const couponSelect = page.getByLabel('优惠券', { exact: true })
  const continueWithoutCoupon = page.getByRole('button', { name: '不使用优惠券，继续结算' })
  await expect(couponSelect.or(continueWithoutCoupon)).toBeVisible({ timeout: 15_000 })
  if (await continueWithoutCoupon.isVisible()) await continueWithoutCoupon.click()
  const submitted = page.waitForResponse(res =>
    new URL(res.url()).pathname === '/api/v1/orders' && res.request().method() === 'POST')
  const cleaned = page.waitForResponse(res =>
    /^\/api\/v1\/orders\/no\/[^/]+\/cart-cleanup$/.test(new URL(res.url()).pathname) && res.request().method() === 'POST')
  await page.getByRole('button', { name: '提交订单' }).click()
  const submission = await submitted
  const { id, orderNo } = await result(submission)
  try {
    expect(orderNo).toMatch(/^[A-Z0-9]+$/)
    const checkout = submission.request().postDataJSON()
    expect(checkout.clientRequestId).toBeTruthy()
    expect(checkout.userCouponId).toBeNull()
    const retried = await result(await request.post('/api/v1/orders', { headers, data: checkout }))
    expect(retried.orderNo).toBe(orderNo)
    await result(await cleaned)
    await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
    await expect.poll(async () => {
      const cart = await result(await request.get('/api/v1/cart', { headers }))
      return cart.map((item: { skuId: string | number }) => String(item.skuId))
    }).toEqual([uncheckedSkuId])

    await expect.poll(getAvailableStock, { timeout: 30_000 }).toBe(stockBefore - 1)
  } catch (failure) {
    // Release this run's stock reservation if checkout fails before payment.
    try {
      await result(await request.put(`/api/v1/orders/${id}/cancel`, { headers }))
    } catch (cancellationFailure) {
      throw new AggregateError([failure, cancellationFailure], 'Checkout and pending order cancellation both failed')
    }
    throw failure
  }

  await page.getByRole('button', { name: '确认支付' }).click()
  await expect(page.getByText('支付成功！')).toBeVisible()
  const getOrder = async () => result(await request.get(`/api/v1/orders/no/${orderNo}`, { headers }))
  await expect.poll(async () => (await getOrder()).status, { timeout: 30_000 }).toBe(1)
  const order = await getOrder()
  expect(order.orderNo).toBe(orderNo)
  expect(order.items).toMatchObject([{ skuId, quantity: 1 }])

  expect(await getAvailableStock()).toBe(stockBefore - 1)
  await page.getByRole('link', { name: /查看订单/ }).click()
  await expect(page.getByText(orderNo, { exact: false })).toBeVisible()

  if (process.env.PLAYWRIGHT_VERIFY_OUTBOX === '1') {
    await test.step('reclaim an expired send and consume the replay without deducting stock again', async () => {
      const storefrontPort = new URL(baseURL!).port
      const defaultLogs = storefrontPort === '3000' ? '.build-local/demo' : `.build-local/demo/${storefrontPort}`
      const logs = resolve(repository, process.env.DEMO_LOG_DIR || defaultLogs)
      const binding = resolve(logs, 'compose-project')
      const compose: string[] = []
      if (existsSync(binding) || storefrontPort !== '3000') {
        const [port, project] = readFileSync(binding, 'utf-8').trim().split(' ')
        expect(port, `Expected ${binding} to match ${baseURL}`).toBe(storefrontPort)
        expect(project, `Expected a demo Compose project in ${binding}`).toMatch(/^ecommerce-demo-[a-z0-9]+$/)
        compose.push('--project-name', project)
      }
      const sending = 1
      const sent = 2
      const id = orderSql(compose, `SELECT id FROM message_outbox
                           WHERE aggregate_type = 'order' AND aggregate_id = '${orderNo}' AND topic = 'order-created'`)
      expect(id, `Expected one order-created Outbox row for ${orderNo}`).toMatch(/^\d+$/)
      const status = () => orderSql(compose, `SELECT status FROM message_outbox WHERE id = ${id}`)
      await expect.poll(status, { timeout: 30_000 }).toBe(String(sent))
      const log = resolve(logs, 'ecommerce-inventory.log')
      const logOffset = readFileSync(log).length
      expect(orderSql(compose, `UPDATE message_outbox SET status = ${sending}, next_retry_at = '2000-01-01 00:00:00'
                       WHERE id = ${id} AND status = ${sent}; SELECT ROW_COUNT()`)).toBe('1')
      await expect.poll(status, { timeout: 30_000 }).toBe(String(sent))
      const duplicateEvent = `Skip duplicated inventory event: topic=order-created orderNo=${orderNo}`
      await expect.poll(() => readFileSync(log).subarray(logOffset).includes(duplicateEvent), {
        message: `Expected the replay for ${orderNo} to be skipped in ${log}`,
        timeout: 30_000,
      }).toBe(true)
      expect(await getAvailableStock()).toBe(stockBefore - 1)
      expect((await getOrder()).status).toBe(1)
    })
  }

  await test.step('request a full refund, approve it and restore stock once', async () => {
    await page.goto(`/user/orders/${orderNo}`)
    await page.getByRole('button', { name: '申请全额退款' }).click()
    await page.getByLabel('退款原因').fill('冒烟测试全额退款')
    const applied = page.waitForResponse(res => res.url().endsWith(`/${orderNo}/after-sale`)
      && res.request().method() === 'POST')
    await page.getByRole('button', { name: '提交退款申请' }).click()
    const application = await result(await applied)
    expect(application.status).toBe('PENDING')
    expect(Number(application.amount)).toBe(Number(order.totalAmount))
    await expect(page.getByText('待审核', { exact: true })).toBeVisible()

    const duplicate = await result(await request.post(`/api/v1/orders/no/${orderNo}/after-sale`, {
      headers, data: { reason: '重复提交测试' },
    }))
    expect(duplicate.id).toBe(application.id)
    expect(duplicate.reason).toBe(application.reason)

    const admin = await result(await request.post('/api/v1/auth/admin/login', {
      data: { username: 'admin', password: 'admin123' },
    }))
    const reviewed = await result(await request.put(`/api/v1/admin/orders/after-sales/${application.id}/review`, {
      headers: { Authorization: `Bearer ${admin.token}` }, data: { approved: true },
    }))
    expect(reviewed.status).toBe('REFUNDING')
    await expect.poll(async () => (await getOrder()).status, { timeout: 45_000 }).toBe(5)
    await expect.poll(getAvailableStock, { timeout: 30_000 }).toBe(stockBefore)

    const payment = await result(await request.get(`/api/v1/payment/orders/${orderNo}`, { headers }))
    expect(payment.status).toBe(3)
    await page.getByRole('button', { name: '刷新进度' }).click()
    await expect(page.getByText(/退款单号 REF/)).toBeVisible()
  })
})
