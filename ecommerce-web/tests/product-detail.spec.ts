import { test, expect } from '@playwright/test'
import { gatewayData, registerBuyer } from './liveGateway'
import { MOCK_CART_ITEMS, MOCK_PRODUCT_DETAIL, MOCK_PRODUCTS } from './mocks/data'

const buyerToken = (sub: string) => `mock.${Buffer.from(JSON.stringify({ sub })).toString('base64url')}.signature`
const cartStorageKey = 'pending-cart-additions:buyer:71'
const receiptRoute = '**/api/v1/cart/add-requests/*?*'

test.beforeEach(async ({ page }, testInfo) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  if (testInfo.tags.includes('@live')) return
  await page.route('https://cdn.test/**', route => route.fulfill({
    contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"/>'
  }))
  await page.route('**/api/v1/recommendations/events', route => route.fulfill({ json: { code: 200 } }))
  await page.route('**/api/v1/products/1/reviews', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/files/*/url', route => {
    const path = new URL(route.request().url()).pathname
    const objectName = path.split('/').at(-2)
    return route.fulfill({ json: { code: 200, data: `https://cdn.test/${objectName}` } })
  })
  await page.route('**/api/v1/products/1', route => route.fulfill({ json: { code: 200, data: MOCK_PRODUCT_DETAIL } }))
})

test.describe('PC Product Detail', () => {
  test('P0: product detail loads with SKU options', async ({ page }) => {
    await page.goto('/products/1')
    await expect(page.locator('h1')).toContainText('iPhone')
    await expect(page.locator('button:has-text("128GB")')).toBeVisible()
  })

  test('P0: product detail resolves object-name images through file service', async ({ page }) => {
    await page.goto('/products/1')
    const mainImage = page.locator('img[alt="iPhone 15 Pro"]').first()
    await expect(mainImage).toHaveAttribute('src', /https:\/\/cdn\.test\/iphone\.jpg/)
  })

  test('P0: add to cart button disabled without SKU', async ({ page }) => {
    await page.goto('/products/1')
    await expect(page.getByRole('button', { name: '请选择规格' })).toBeDisabled()
  })

  test('P0: select SKU enables add to cart', async ({ page }) => {
    await page.goto('/products/1')
    await page.locator('button:has-text("128GB")').click()
    await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
  })

  test('切换规格保留查询参数和锚点，前进后退不重复加载商品和评价，刷新保留选择', async ({ page }) => {
    const requests: string[] = []
    page.on('request', request => {
      const path = new URL(request.url()).pathname
      if (/\/api\/v1\/products\/1(\/reviews)?$/.test(path)) requests.push(path)
    })
    await page.goto('/products/1?sku=101&source=cart#details')
    const first = page.getByRole('button', { name: /128GB/ })
    const second = page.getByRole('button', { name: /256GB/ })
    await expect(first).toHaveAttribute('aria-pressed', 'true')
    await second.click()
    await expect(page).toHaveURL('/products/1?sku=102&source=cart#details')
    await expect(second).toHaveAttribute('aria-pressed', 'true')
    await page.goBack()
    await expect(first).toHaveAttribute('aria-pressed', 'true')
    await page.goForward()
    await expect(second).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByText('暂无评价')).toBeVisible()
    expect(requests).toEqual(['/api/v1/products/1', '/api/v1/products/1/reviews'])
    await page.reload()
    await expect(second).toHaveAttribute('aria-pressed', 'true')
  })

  test('返回无效规格链接时清空已选规格', async ({ page }) => {
    await page.goto('/products/1?sku=999')
    const choose = page.getByRole('button', { name: '请选择规格' })
    await expect(choose).toBeDisabled()
    await page.getByRole('button', { name: /128GB/ }).click()
    await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
    await page.goBack()
    await expect(choose).toBeDisabled()
    await expect(page.getByText('已选规格')).toHaveCount(0)
  })

  test('guest login returns to the original selected SKU for confirmation', async ({ page }) => {
    let cartAdds = 0
    await page.route('**/api/v1/auth/login', route => route.fulfill({
      json: { code: 200, data: { token: 'mock-token', username: 'buyer' } }
    }))
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/cart/items', route => {
      cartAdds++
      return route.fulfill({ json: { code: 200 } })
    })
    await page.goto('/products/1?sku=101&source=search#spec')
    await page.getByRole('button', { name: /256GB/ }).click()
    await page.getByRole('button', { name: '加入购物车' }).click()
    await page.getByPlaceholder('用户名').fill('buyer')
    await page.getByPlaceholder('密码').fill('test-password')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL('/products/1?sku=102&source=search#spec')
    await expect(page.getByRole('button', { name: /256GB/ })).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
    expect(cartAdds).toBe(0)
  })
  test('P0: stale login should be cleared when cart prefetch returns 401', async ({ page, context, baseURL }) => {
    await context.addCookies([
      { name: 'token', value: 'expired-token', url: baseURL! },
      { name: 'username', value: 'zhangsan', url: baseURL! }
    ])
    await page.route('**/api/v1/cart', async (route) => {
      await route.fulfill({
        status: 401,
        contentType: 'application/json',
        body: JSON.stringify({ code: 401, message: 'Unauthorized' })
      })
    })

    const [cartResponse] = await Promise.all([
      page.waitForResponse('**/api/v1/cart'),
      page.goto('/products/1'),
    ])
    expect(cartResponse.status()).toBe(401)
    expect(cartResponse.request().headers().authorization).toBe('Bearer expired-token')
    await expect(page.getByRole('link', { name: '登录', exact: true })).toBeVisible()
    await expect.poll(async () => (await context.cookies()).filter(cookie =>
      cookie.name === 'token' || cookie.name === 'username'
    )).toEqual([])
  })
})

test('重复和空规格在选择、刷新、加购和结算时均可区分，保留完整 ID', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  const spu = { ...MOCK_PRODUCT_DETAIL.spu, id: '1987654321098765400', name: '上衣' }
  const skus = [
    { id: '1987654321098765401', name: 'M', spec: '{"颜色":"红色"}' },
    { id: '1987654321098765402', name: 'M', spec: { 颜色: '蓝色' } },
    { id: '1987654321098765403', name: null, spec: { 颜色: '白色' } },
    { id: '1987654321098765404', name: '', spec: 'invalid' },
    { id: '1987654321098765405', name: '', spec: { 颜色: null } },
    { id: '1987654321098765406', name: 'M', spec: '{"颜色":"蓝色"}' },
    { id: '1987654321098765407', name: '均码', spec: {} },
  ].map(sku => ({ ...sku, price: '20.00' }))
  const rows: { skuId: string; name: string; clientRequestId: string }[] = []
  await page.route('**/api/v1/products/1', route => route.fulfill({ json: { code: 200, data: { spu, skus } } }))
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: rows } }))
  await page.route('**/api/v1/cart/items', route => {
    rows.push({ ...route.request().postDataJSON(), checked: true })
    return route.fulfill({ json: { code: 200 } })
  })
  await page.route('**/api/v1/users/addresses', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))

  const optionNames = [
    '红色', `SKU ${skus[1].id}`, '白色', `SKU ${skus[3].id}`, `SKU ${skus[4].id}`, `SKU ${skus[5].id}`, '均码',
  ]
  await page.goto(`/products/1?sku=${skus[5].id}`)
  const selected = page.getByText('已选规格', { exact: true }).locator('..')
  await expect(page.getByRole('button', { name: `SKU ${skus[5].id}`, pressed: true })).toBeVisible()
  await expect(selected).toContainText(`SKU ${skus[5].id}`)
  await expect(selected).toContainText('蓝色')
  for (const [index, sku] of skus.entries()) {
    const option = page.getByRole('button', { name: optionNames[index] })
    await option.click()
    await expect(page).toHaveURL(`/products/1?sku=${sku.id}`)
    await expect(option).toHaveAttribute('aria-pressed', 'true')
    await expect(selected).toContainText(optionNames[index])
    if (sku.name) await expect(selected).toContainText(sku.name)
    await page.getByRole('button', { name: '加入购物车', exact: true }).click()
    await expect(page.getByText('已加入购物车')).toBeVisible()
    expect(rows[index]).toMatchObject({
      skuId: sku.id, spuId: spu.id, quantity: 1, clientRequestId: expect.stringMatching(/^[a-zA-Z0-9_-]{1,64}$/),
    })
  }
  expect(new Set(rows.map(row => row.clientRequestId)).size).toBe(skus.length)
  expect(rows.map(row => row.name)).toEqual([
    '上衣 - M · 颜色: 红色', `上衣 - M · 颜色: 蓝色 - SKU ${skus[1].id}`, '上衣 - 颜色: 白色',
    `上衣 - SKU ${skus[3].id}`, `上衣 - SKU ${skus[4].id}`,
    `上衣 - M · 颜色: 蓝色 - SKU ${skus[5].id}`, '上衣 - 均码',
  ])
  await page.getByRole('link', { name: '购物车', exact: true }).click()
  await page.setViewportSize({ width: 375, height: 667 })
  async function expectFullNames() {
    for (const row of rows) {
      const label = page.getByText(row.name, { exact: true })
      await expect(label).toBeVisible()
      expect(await label.evaluate(el => el.scrollWidth <= el.clientWidth
        && el.getBoundingClientRect().right <= window.innerWidth)).toBe(true)
    }
  }
  await expectFullNames()
  await page.getByRole('button', { name: '去结算' }).click()
  await expect(page.getByRole('heading', { name: '确认订单' })).toBeVisible()
  await expectFullNames()
})

test('加购请求未返回时重复点击只发出一次请求', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/recommendations/events', route => route.fulfill({ json: { code: 200 } }))
  let release!: () => void
  const delay = new Promise<void>(resolve => { release = resolve })
  let submissions = 0
  await page.route('**/api/v1/cart/items', async route => {
    submissions++
    await delay
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/products/1', { waitUntil: 'domcontentloaded' })
  await page.getByRole('button', { name: /128GB/ }).click()
  await page.getByRole('button', { name: '加入购物车' }).evaluate((button: HTMLButtonElement) => {
    button.click()
    button.click()
  })
  await expect(page.getByRole('button', { name: '加入中…' })).toBeDisabled()
  const saved = await page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || '{}'), cartStorageKey)
  expect(saved['101'].payload.clientRequestId).toMatch(/^[a-zA-Z0-9_-]{1,64}$/)
  release()
  await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
  expect(submissions).toBe(1)
})

test('同一规格的其他加购不会确认本次请求，查到本次回执后才确认', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  const item = MOCK_CART_ITEMS[0]
  let quantity = 2
  let clientRequestId: string
  let committed = false
  await page.route('**/api/v1/cart', route => route.fulfill({
    json: { code: 200, data: [{ ...item, skuId: String(item.skuId), quantity }] },
  }))
  await page.route('**/api/v1/cart/items', route => {
    clientRequestId = route.request().postDataJSON().clientRequestId
    quantity++
    return route.abort()
  })
  await page.route(receiptRoute, route => {
    const url = new URL(route.request().url())
    expect(url.pathname).toBe(`/api/v1/cart/add-requests/${clientRequestId}`)
    expect(Object.fromEntries(url.searchParams)).toEqual({ skuId: '101', quantity: '1' })
    return route.fulfill({ json: { code: 200, data: committed } })
  })
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  await expect(page.getByRole('status')).toHaveText('加购结果待确认')
  await expect(add).toBeDisabled()
  committed = true
  quantity = 1
  await page.getByRole('button', { name: '重新查询加购结果' }).click()
  await expect(page.getByRole('status')).toHaveText('已加入购物车')
  await expect(add).toBeEnabled()
})

for (const firstWriteCommitted of [false, true]) {
  test(`首次加购${firstWriteCommitted ? '已写入但丢失响应' : '未写入'}时刷新后先查回执，仅未写入时重放原请求`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
    const item = MOCK_CART_ITEMS[0]
    const applied = new Set<string>()
    const submissions: { clientRequestId: string }[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: [{ ...item, quantity: 2 + applied.size }] },
    }))
    let receiptAvailable = false
    await page.route(receiptRoute, route => {
      if (!receiptAvailable) return route.fulfill({ status: 503 })
      const id = new URL(route.request().url()).pathname.split('/').at(-1)!
      expect(id).toBe(submissions[0].clientRequestId)
      return route.fulfill({ json: { code: 200, data: applied.has(id) } })
    })
    await page.route('**/api/v1/cart/items', route => {
      const payload = route.request().postDataJSON()
      submissions.push(payload)
      if (firstWriteCommitted || submissions.length > 1) applied.add(payload.clientRequestId)
      return submissions.length === 1 ? route.abort() : route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/products/1?sku=101')
    const add = page.getByRole('button', { name: '加入购物车', exact: true })
    await add.click()
    await expect(page.getByRole('status')).toHaveText('加购结果待确认')
    await page.context().addCookies([{ name: 'token', value: `${buyerToken('71')}-renewed`, url: baseURL! }])
    await page.reload()
    await expect(add).toBeDisabled()
    const retry = page.getByRole('button', { name: '重试上次加购' })
    const unavailable = page.waitForResponse(receiptRoute)
    await retry.click()
    expect((await unavailable).status()).toBe(503)
    await expect(retry).toBeEnabled()
    expect(submissions).toHaveLength(1)
    receiptAvailable = true
    await retry.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    await expect(add).toBeEnabled()
    expect(submissions[0].clientRequestId).toMatch(/^[a-zA-Z0-9_-]{1,64}$/)
    const expectedWrites = firstWriteCommitted ? 1 : 2
    expect(submissions).toHaveLength(expectedWrites)
    if (!firstWriteCommitted) expect(submissions[1]).toEqual(submissions[0])
    expect(applied.size).toBe(1)
    expect(await page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || '{}'), cartStorageKey)).toEqual({})

    await add.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    expect(submissions).toHaveLength(expectedWrites + 1)
    expect(submissions[expectedWrites].clientRequestId).not.toBe(submissions[0].clientRequestId)
    expect(applied.size).toBe(2)
  })
}

test('加购回执有效期结束后重试只查询回执', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  let submissions = 0
  let lookups = 0
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/cart/items', route => {
    submissions++
    return route.abort()
  })
  await page.route(receiptRoute, route => {
    lookups++
    return route.fulfill({ json: { code: 200, data: false } })
  })

  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  await expect(page.getByRole('status')).toHaveText('加购结果待确认')
  await page.clock.setFixedTime(new Date(Date.now() + 24 * 60 * 60 * 1000))
  await page.getByRole('button', { name: '重试上次加购' }).click()
  await expect(page.getByRole('alert')).toHaveText('上次加购回执已过期，请先核对购物车再重新加购')
  await expect(add).toBeEnabled()
  expect({ submissions, lookups }).toEqual({ submissions: 1, lookups: 2 })
})

test('不同规格并发加购时各自保留请求，确认一个规格后仍可恢复另一个规格', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  let releaseFirstAddition!: () => void
  const firstAddition = new Promise<void>(resolve => { releaseFirstAddition = resolve })
  const items: unknown[] = []
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: items } }))
  await page.route(receiptRoute, route => route.fulfill({ json: { code: 200, data: false } }))
  await page.route('**/api/v1/cart/items', async route => {
    const skuId = Number(route.request().postDataJSON().skuId)
    if (skuId === 101) {
      await firstAddition
      return route.abort()
    }
    items.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  try {
    await add.click()
    await expect(page.getByRole('button', { name: '加入中…' })).toBeDisabled()
    await page.getByRole('button', { name: /256GB/ }).click()
    await add.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    const saved = await page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || '{}'), cartStorageKey)
    expect(Object.keys(saved)).toEqual(['101'])
  } finally {
    releaseFirstAddition()
  }
  await page.goto('/products/1?sku=101')
  await expect(page.getByRole('button', { name: '重新查询加购结果' })).toBeVisible()
})

test('加购超时且首次核对失败时阻止重复提交，直到取得回执', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  let submissions = 0
  let lookups = 0
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: lookups === 3 ? [MOCK_CART_ITEMS[0]] : [] } }))
  await page.route(receiptRoute, route => {
    if (++lookups === 1) return route.fulfill({ status: 503 })
    return route.fulfill({ json: { code: 200, data: lookups === 3 } })
  })
  await page.route('**/api/v1/cart/items', () => { submissions++ })
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  const check = page.getByRole('button', { name: '重新查询加购结果' })
  await add.click()
  await expect(check).toBeVisible({ timeout: 8000 })
  await expect(add).toBeDisabled()
  await expect(page.getByRole('link', { name: '查看购物车' })).toHaveAttribute('href', '/cart')
  const unchanged = page.waitForResponse(receiptRoute)
  await check.click()
  await unchanged
  await expect(check).toBeVisible()
  await expect(add).toBeDisabled()

  await check.click()
  await expect(page.getByRole('status')).toHaveText('已加入购物车')
  await expect(add).toBeEnabled()
  expect(submissions).toBe(1)
})

test('加购明确被拒绝时显示原因并允许重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/cart/items', route => route.fulfill({
    json: { code: 35010003, message: '商品规格不可用，请刷新商品详情' },
  }))
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  await expect(page.getByRole('alert')).toHaveText('商品规格不可用，请刷新商品详情')
  await expect(add).toBeEnabled()
  await expect(page.getByRole('button', { name: '重新查询加购结果' })).toHaveCount(0)
})

test('旧会话的加购重放结果不会刷新新账号或保留重放入口', async ({ page, baseURL }) => {
  const oldToken = buyerToken('71')
  const newToken = buyerToken('72')
  await page.context().addCookies([{ name: 'token', value: oldToken, url: baseURL! }])
  await page.route('**/api/v1/products?*', route => route.fulfill({ json: { code: 200, data: MOCK_PRODUCTS } }))
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/auth/login', route => route.fulfill({
    json: { code: 200, data: { token: newToken, username: '新买家' } },
  }))
  let newSessionReads = 0
  await page.route('**/api/v1/cart', route => {
    if (route.request().headers().authorization === `Bearer ${newToken}`) newSessionReads++
    return route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.route(receiptRoute, route => route.fulfill({ json: { code: 200, data: false } }))
  let releaseAdd!: () => void
  const delay = new Promise<void>(resolve => { releaseAdd = resolve })
  let submissions = 0
  await page.route('**/api/v1/cart/items', async route => {
    if (++submissions === 1) return route.abort()
    await delay
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  const retry = page.getByRole('button', { name: '重试上次加购' })
  const [oldAdd] = await Promise.all([page.waitForRequest('**/api/v1/cart/items'), retry.click()])
  const aborted = page.waitForEvent('requestfailed', request => request === oldAdd)
  try {
    await page.getByRole('button', { name: '退出' }).click()
    await aborted
    await page.getByRole('link', { name: '全部商品', exact: true }).click()
    await page.getByRole('link', { name: /iPhone 15 Pro/ }).click()
    await page.getByRole('button', { name: /128GB/ }).click()
    await add.click()
    await page.getByPlaceholder('用户名').fill('new-buyer')
    await page.getByPlaceholder('密码').fill('test-password')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(add).toBeEnabled()
    await expect(retry).toHaveCount(0)
    await expect.poll(() => newSessionReads).toBe(1)
  } finally {
    releaseAdd()
  }
  await (await oldAdd.response())?.finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  expect(newSessionReads).toBe(1)
  expect(submissions).toBe(2)
  await expect(page.getByText('已加入购物车')).toHaveCount(0)
  const saved = await page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || '{}'), cartStorageKey)
  expect(saved['101'].payload.clientRequestId).toBe(oldAdd.postDataJSON().clientRequestId)
})

test('商品正文和评价可先于慢图展示，失败图片可在站内重新解析', async ({ page }) => {
  let release!: () => void
  const delay = new Promise<void>(resolve => { release = resolve })
  let mainImageRequests = 0
  const product = {
    ...MOCK_PRODUCT_DETAIL.spu, images: '["slow.jpg"]',
    detail: '<p>正文说明 <strong>额外参数</strong></p><script>unsafe</script>'
  }
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/products/1/reviews')) return route.fulfill({ json: { code: 200, data: [
      { id: '1', username: '买家甲', rating: 5, content: '评价内容' }
    ] } })
    if (path.endsWith('/products/1')) return route.fulfill({ json: { code: 200, data: { ...MOCK_PRODUCT_DETAIL, spu: product } } })
    if (path.endsWith('/products')) return route.fulfill({ json: { code: 200, data: { records: [product], total: 1 } } })
    if (path.endsWith('/files/iphone.jpg/url')) {
      if (++mainImageRequests === 1) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: 'https://cdn.test/iphone.jpg' } })
    }
    if (path.endsWith('/files/slow.jpg/url')) {
      await delay
      return route.fulfill({ json: { code: 200, data: 'https://cdn.test/slow.jpg' } })
    }
    return route.fulfill({ json: { code: 200, data: [] } })
  })

  await page.goto('/products/1')
  try {
    await expect(page.getByRole('heading', { name: 'iPhone 15 Pro' })).toBeVisible()
    await page.getByRole('button', { name: /128GB/ }).click()
    await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
    await expect(page.getByText('额外参数')).toBeVisible()
    await expect(page.getByText('评价内容')).toBeVisible()
    await expect(page.locator('.product-description script')).toHaveCount(0)
    await expect.poll(() => mainImageRequests).toBe(1)
  } finally {
    release()
  }
  await page.getByRole('link', { name: '全部商品' }).click()
  await expect(page.getByRole('img', { name: 'iPhone 15 Pro' })).toHaveAttribute('src', 'https://cdn.test/iphone.jpg')
  expect(mainImageRequests).toBe(2)
})

test('多个商品卡片使用同一个过期链接时合并重新解析', async ({ page }) => {
  const firstProduct = MOCK_PRODUCT_DETAIL.spu
  const secondProduct = { ...firstProduct, id: 2, name: '同图商品' }
  const expiredUrl = 'https://cdn.test/expired.jpg'
  const freshUrl = 'https://cdn.test/refreshed.jpg'
  let requests = 0
  let releaseExpired!: () => void
  const expired = new Promise<void>(resolve => { releaseExpired = resolve })
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/products?*', route => route.fulfill({
    json: { code: 200, data: { records: [firstProduct, secondProduct], total: 2 } }
  }))
  await page.route('**/api/v1/files/iphone.jpg/url', route => route.fulfill({
    json: { code: 200, data: ++requests === 1 ? expiredUrl : freshUrl }
  }))
  await page.route(expiredUrl, async route => {
    await expired
    await route.fulfill({ status: 403 })
  })

  const first = page.getByRole('img', { name: firstProduct.name })
  const second = page.getByRole('img', { name: secondProduct.name })
  try {
    await page.goto('/products', { waitUntil: 'domcontentloaded' })
    await expect(first).toHaveAttribute('src', expiredUrl)
    await expect(second).toHaveAttribute('src', expiredUrl)
    expect(requests).toBe(1)
  } finally {
    releaseExpired()
  }
  await expect(first).toHaveAttribute('src', freshUrl)
  await expect(second).toHaveAttribute('src', freshUrl)
  await expect.poll(() => second.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBe(10)
  expect(requests).toBe(2)
})

test('详情图重新解析后仍无法加载时显示占位图', async ({ page }) => {
  let requests = 0
  const directUrl = 'https://cdn.test/direct.jpg'
  const spu = { ...MOCK_PRODUCT_DETAIL.spu, images: JSON.stringify([directUrl]) }
  await page.route('**/api/v1/products/1', route => route.fulfill({
    json: { code: 200, data: { ...MOCK_PRODUCT_DETAIL, spu } }
  }))
  await page.route('**/api/v1/files/iphone.jpg/url', route => route.fulfill({
    json: { code: 200, data: `https://cdn.test/broken-${++requests}.jpg` }
  }))
  await page.route(/https:\/\/cdn\.test\/(?:broken-\d+|direct)\.jpg/, route => route.fulfill({ status: 403 }))

  const failures = ['broken-1.jpg', 'broken-2.jpg', 'direct.jpg'].map(file =>
    page.waitForResponse(`https://cdn.test/${file}`)
  )
  await Promise.all([...failures, page.goto('/products/1')])
  await expect(page.getByRole('img', { name: spu.name })).toHaveAttribute('src', '/placeholder.svg')
  await expect(page.getByRole('img', { name: '商品图片' })).toHaveAttribute('src', '/placeholder.svg')
  expect(requests).toBe(2)
})

test('加购真实写入且响应丢失后查询回执，接口未部署时保持待确认', { tag: '@live' }, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const cartPath = '/api/v1/cart'
  const itemPath = `${cartPath}/items`
  const skuId = '1'
  const probePath = `${cartPath}/add-requests/live-receipt-probe`
  const probe = await page.request.get(probePath, { headers, params: { skuId, quantity: 1 } })
  const receiptEndpointMissing = probe.status() === 404
  if (receiptEndpointMissing) {
    expect(await probe.json()).toMatchObject({
      code: 404,
      message: `No static resource ${probePath.slice(1)} for request '${probePath}'.`,
    })
  } else {
    expect(await gatewayData<boolean>(probe)).toBe(false)
  }
  const skuQuantity = async () => {
    const items = await gatewayData<Array<{ skuId: string; quantity: number }>>(await page.request.get(cartPath, { headers }))
    return items.find(item => String(item.skuId) === skuId)?.quantity
  }
  await gatewayData(await page.request.post(itemPath, { headers, data: { skuId, quantity: 2 } }))
  let submissions = 0
  let failLookup = true
  try {
    await page.route(`**${itemPath}`, async route => {
      submissions++
      await gatewayData(await route.fetch({ maxRetries: 0 }))
      return route.abort()
    })
    await page.route(receiptRoute, route => {
      if (failLookup) {
        failLookup = false
        return route.fulfill({ status: 503 })
      }
      return route.continue()
    })
    await page.goto(`/products/1?sku=${skuId}`)
    const add = page.getByRole('button', { name: '加入购物车', exact: true })
    await add.click()
    const check = page.getByRole('button', { name: '重新查询加购结果' })
    await expect(check).toBeVisible()
    await expect(add).toBeDisabled()
    expect(await skuQuantity()).toBe(3)
    const lookup = page.waitForResponse(receiptRoute)
    await check.click()
    const receipt = await lookup
    if (receiptEndpointMissing) {
      expect(receipt.status()).toBe(404)
      await expect(check).toBeEnabled()
      const retried = page.waitForResponse(receiptRoute)
      await page.getByRole('button', { name: '重试上次加购' }).click()
      expect((await retried).status()).toBe(404)
      await expect(check).toBeEnabled()
      await expect(page.getByRole('status')).toHaveText('加购结果待确认')
      await expect(add).toBeDisabled()
      await page.clock.setFixedTime(new Date(Date.now() + 24 * 60 * 60 * 1000))
      await page.getByRole('button', { name: '重试上次加购' }).click()
      await expect(page.getByRole('alert')).toHaveText('上次加购回执已过期，请先核对购物车再重新加购')
      await expect(add).toBeEnabled()
    } else {
      expect(await gatewayData<boolean>(receipt)).toBe(true)
      await expect(page.getByRole('status')).toHaveText('已加入购物车')
      await expect(add).toBeEnabled()
    }
    expect(await skuQuantity()).toBe(3)
    expect(submissions).toBe(1)
  } finally {
    await gatewayData(await page.request.delete(`${itemPath}/${skuId}`, { headers }))
  }
})

test('详情和评价超时后可独立重试，保留规格、查询和锚点，评价失败仍可加购', async ({ page, baseURL }) => {
  test.setTimeout(22000)
  await page.context().addCookies([{ name: 'token', value: buyerToken('71'), url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/cart/items', route => route.fulfill({ json: { code: 200 } }))
  let details = 0
  let reviews = 0
  await page.route('**/api/v1/products/1', route => {
    if (++details === 1) return
    return route.fallback()
  })
  await page.route('**/api/v1/products/1/reviews', route => {
    if (++reviews === 1) return
    return route.fulfill({ json: { code: 200, data: [{ id: '1', rating: 5, content: '重试后的评价' }] } })
  })
  const url = '/products/1?sku=102&source=cart#details'
  const failed: string[] = []
  page.on('requestfailed', request => {
    if (request.url().includes('/api/v1/products/')) failed.push(new URL(request.url()).pathname)
  })
  await page.goto(url)
  await expect(page.getByRole('alert')).toContainText('商品详情加载超时', { timeout: 8000 })
  await page.getByRole('button', { name: '重新加载' }).click()
  const selected = page.getByRole('button', { name: /256GB/ })
  await expect(selected).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByRole('alert')).toContainText('评价加载超时', { timeout: 8000 })
  const addition = page.waitForRequest('**/api/v1/cart/items')
  await page.getByRole('button', { name: '加入购物车' }).click()
  expect(String((await addition).postDataJSON().skuId)).toBe('102')
  await page.getByRole('button', { name: '重试评价加载' }).click()
  await expect(page.getByText('重试后的评价')).toBeVisible()
  await expect(selected).toHaveAttribute('aria-pressed', 'true')
  await expect(page).toHaveURL(url)
  expect([details, reviews]).toEqual([2, 2])
  expect(failed).toEqual(['/api/v1/products/1', '/api/v1/products/1/reviews'])
})

for (const suffix of ['', '/reviews']) {
  test(`离开商品页时立即取消未完成的${suffix ? '评价' : '详情'}请求`, async ({ page }) => {
    const endpoint = `**/api/v1/products/1${suffix}`
    await page.route(endpoint, () => {})
    const pending = page.waitForRequest(endpoint)
    await page.goto('/products/1')
    const request = await pending
    const cancelled = page.waitForEvent('requestfailed', { predicate: req => req === request, timeout: 3000 })
    await page.evaluate(() => (document.getElementById('__nuxt') as any).__vue_app__
      .config.globalProperties.$router.push('/login'))
    await cancelled
    await expect(page).toHaveURL(/\/login$/)
  })
}
