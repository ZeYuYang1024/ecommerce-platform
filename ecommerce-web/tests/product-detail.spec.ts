import { test, expect } from '@playwright/test'
import { gatewayData, registerBuyer } from './liveGateway'
import { MOCK_CART_ITEMS, MOCK_PRODUCT_DETAIL, MOCK_PRODUCTS } from './mocks/data'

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
    await page.goto('/products/1')
    await page.getByRole('button', { name: /128GB/ }).click()
    await page.getByRole('button', { name: '加入购物车' }).click()
    await page.getByPlaceholder('用户名').fill('buyer')
    await page.getByPlaceholder('密码').fill('test-password')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(/\/products\/1\?sku=/)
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

test('加购请求未返回时重复点击只发出一次请求', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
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
  release()
  await expect(page.getByRole('button', { name: '加入购物车' })).toBeEnabled()
  expect(submissions).toBe(1)
})

test('加购响应丢失后核对已有规格的数量增量', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const item = MOCK_CART_ITEMS[0]
  let quantity = 2
  let submissions = 0
  await page.route('**/api/v1/cart', route => route.fulfill({
    json: { code: 200, data: [{ ...item, skuId: String(item.skuId), quantity }] },
  }))
  await page.route('**/api/v1/cart/items', route => {
    submissions++
    quantity++
    return route.abort()
  })
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  await expect(page.getByRole('status')).toHaveText('已加入购物车')
  await expect(add).toBeEnabled()
  await expect(page.getByRole('alert')).toHaveCount(0)
  expect({ submissions, quantity }).toEqual({ submissions: 1, quantity: 3 })
})

for (const firstWriteCommitted of [false, true]) {
  test(`首次加购${firstWriteCommitted ? '已写入但丢失响应' : '未写入'}时使用原请求重放`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
    const item = MOCK_CART_ITEMS[0]
    const applied = new Set<string>()
    const submissions: { clientRequestId: string }[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: [{ ...item, quantity: submissions.length < 2 ? 2 : 2 + applied.size }] },
    }))
    await page.route('**/api/v1/cart/items', route => {
      const payload = route.request().postDataJSON()
      submissions.push(payload)
      if (firstWriteCommitted || submissions.length > 1) applied.add(payload.clientRequestId)
      return submissions.length === 1 ? route.abort() : route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/products/1?sku=101')
    const add = page.getByRole('button', { name: '加入购物车', exact: true })
    await add.click()
    await expect(add).toBeDisabled()
    await page.getByRole('button', { name: '重试上次加购' }).click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    await expect(add).toBeEnabled()
    expect(submissions[0].clientRequestId).toMatch(/^[a-zA-Z0-9_-]{1,64}$/)
    expect(submissions).toEqual([submissions[0], submissions[0]])
    expect(applied.size).toBe(1)

    await add.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    expect(submissions).toHaveLength(3)
    expect(submissions[2].clientRequestId).not.toBe(submissions[0].clientRequestId)
    expect(applied.size).toBe(2)
  })
}

test('不同规格同时加购时各自使用本次查询的数量', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const firstItem = { ...MOCK_CART_ITEMS[0], quantity: 2 }
  const secondItem = { ...firstItem, skuId: 102, quantity: 1 }
  const submissions: number[] = []
  let reads = 0
  let releaseFirstBaseline!: () => void
  const firstBaseline = new Promise<void>(resolve => { releaseFirstBaseline = resolve })
  await page.route('**/api/v1/cart', async route => {
    if (++reads === 2) {
      await firstBaseline
      return route.fulfill({ json: { code: 200, data: [firstItem] } })
    }
    const items = submissions.includes(102) ? [firstItem, secondItem] : [firstItem]
    return route.fulfill({ json: { code: 200, data: items } })
  })
  await page.route('**/api/v1/cart/items', route => {
    const skuId = Number(route.request().postDataJSON().skuId)
    submissions.push(skuId)
    return skuId === 101 ? route.abort() : route.fulfill({ json: { code: 200 } })
  })
  await Promise.all([page.waitForResponse('**/api/v1/cart'), page.goto('/products/1?sku=101')])
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  try {
    await add.click()
    await expect.poll(() => reads).toBe(2)
    await page.getByRole('button', { name: /256GB/ }).click()
    await add.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    expect(submissions).toEqual([102])
  } finally {
    releaseFirstBaseline()
  }
  await page.getByRole('button', { name: /128GB/ }).click()
  const check = page.getByRole('button', { name: '重新查询加购结果' })
  await expect(check).toBeVisible()
  firstItem.quantity++
  await check.click()
  await expect(page.getByRole('status')).toHaveText('已加入购物车')
  expect(submissions).toEqual([102, 101])
})

test('加购超时且首次核对失败时阻止重复提交，直到查到新增数量', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const item = MOCK_CART_ITEMS[0]
  let quantity = 2
  let submissions = 0
  let failLookup = true
  await page.route('**/api/v1/cart', route => {
    if (submissions && failLookup) {
      failLookup = false
      return route.fulfill({ status: 503 })
    }
    return route.fulfill({ json: { code: 200, data: [{ ...item, quantity }] } })
  })
  await page.route('**/api/v1/cart/items', () => { submissions++ })
  await page.goto('/products/1?sku=101')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  const check = page.getByRole('button', { name: '重新查询加购结果' })
  await add.click()
  await expect(check).toBeVisible({ timeout: 8000 })
  await expect(add).toBeDisabled()
  await expect(page.getByRole('link', { name: '查看购物车' })).toHaveAttribute('href', '/cart')
  const unchanged = page.waitForResponse('**/api/v1/cart')
  await check.click()
  await unchanged
  await expect(check).toBeVisible()
  await expect(add).toBeDisabled()

  quantity++
  await check.click()
  await expect(page.getByRole('status')).toHaveText('已加入购物车')
  await expect(add).toBeEnabled()
  expect(submissions).toBe(1)
})

test('加购明确被拒绝时显示原因并允许重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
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
  await page.context().addCookies([{ name: 'token', value: 'old-token', url: baseURL! }])
  await page.route('**/api/v1/products?*', route => route.fulfill({ json: { code: 200, data: MOCK_PRODUCTS } }))
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/auth/login', route => route.fulfill({
    json: { code: 200, data: { token: 'new-token', username: '新买家' } },
  }))
  let newSessionReads = 0
  await page.route('**/api/v1/cart', route => {
    if (route.request().headers().authorization === 'Bearer new-token') newSessionReads++
    return route.fulfill({ json: { code: 200, data: [] } })
  })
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
  try {
    await page.getByRole('button', { name: '退出' }).click()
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

test('加购真实写入且响应丢失后核对数量，避免重复加入', { tag: '@live' }, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const cartPath = '/api/v1/cart'
  const itemPath = `${cartPath}/items`
  const skuId = '1'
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
    await page.route(`**${cartPath}`, route => {
      if (submissions && failLookup) {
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
    await check.click()
    await expect(page.getByRole('status')).toHaveText('已加入购物车')
    await expect(add).toBeEnabled()
    expect(await skuQuantity()).toBe(3)
    expect(submissions).toBe(1)
  } finally {
    await gatewayData(await page.request.delete(`${itemPath}/${skuId}`, { headers }))
  }
})
