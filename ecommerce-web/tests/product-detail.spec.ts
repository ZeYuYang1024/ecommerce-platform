import { test, expect } from '@playwright/test'
import { MOCK_PRODUCT_DETAIL } from './mocks/data'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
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
