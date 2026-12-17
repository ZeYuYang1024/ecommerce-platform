import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
})

test('homepage product fetch failure shows error and retry recovers product list', async ({ page }) => {
  await page.route('**/api/v1/recommendations/**', route => route.fulfill({ json: { code: 200, data: {} } }))
  let productCalls = 0
  await page.route('**/api/v1/products?page=1&size=12', route => {
    productCalls += 1
    if (productCalls === 1) return route.abort('failed')
    return route.fulfill({ json: { code: 200, data: { records: [{ id: 'retry-product', name: '恢复商品' }] } } })
  })
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '最新上架' })).toBeVisible()
  await expect(page.getByText('商品加载失败，请重试')).toBeVisible()
  await page.getByRole('button', { name: '重试加载商品' }).click()
  await expect(page.getByText('恢复商品')).toBeVisible()
  expect(productCalls).toBe(2)
})

test('首页首屏和挂载后均显示加载状态，异常数据重试后才确认空列表', async ({ page }) => {
  const responses = [{}, { records: {} }, { records: [null] }, { records: [] }]
  let calls = 0
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/products?page=1&size=12', async route => {
    if (!calls) await pending
    return route.fulfill({ json: { code: 200, data: responses[calls++] } })
  })
  await page.route('**/api/v1/recommendations/popular?*', route => route.fulfill({
    json: { code: 200, data: { items: [{ id: 'recommended', name: '独立推荐' }] } },
  }))
  const empty = page.getByText('暂无上架商品')
  try {
    const response = await page.goto('/')
    const html = await response!.text()
    expect(html).toContain('正在加载商品')
    expect(html).not.toContain('暂无上架商品')
    await expect(page.getByText('独立推荐')).toBeVisible()
    await expect(page.getByRole('status', { name: '正在加载商品' })).toBeVisible()
    await expect(empty).toHaveCount(0)
  } finally {
    release()
  }
  for (const attempt of [1, 2, 3]) {
    await expect(page.getByRole('alert')).toHaveText('商品加载失败，请重试')
    await expect(empty).toHaveCount(0)
    expect(calls).toBe(attempt)
    await page.getByRole('button', { name: '重试加载商品' }).click()
  }
  await expect(empty).toBeVisible()
  await expect(page.getByText('独立推荐')).toBeVisible()
})

test('首页商品超时取消请求，连续点击重试只加载一次，离开首页取消未完成请求', async ({ page }) => {
  test.setTimeout(20000)
  let calls = 0
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  const path = '**/api/v1/products?page=1&size=12'
  await page.route(path, async route => {
    calls++
    await pending
    return route.abort()
  })
  await page.route('**/api/v1/recommendations/**', route => route.abort())
  try {
    const first = page.waitForRequest(path)
    await page.goto('/')
    await expect(page.getByRole('alert')).toHaveText('商品加载超时，请重试', { timeout: 8000 })
    expect(await (await first).response()).toBeNull()
    const second = page.waitForRequest(path)
    await page.getByRole('button', { name: '重试加载商品' }).evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    const retry = await second
    await expect(page.getByRole('status', { name: '正在加载商品' })).toBeVisible()
    await Promise.all([
      page.waitForEvent('requestfailed', { predicate: request => request === retry, timeout: 3000 }),
      page.getByRole('banner').getByRole('link', { name: '登录' }).click(),
    ])
    await expect(page).toHaveURL(url => url.pathname === '/login')
    expect(await retry.response()).toBeNull()
    expect(calls).toBe(2)
  } finally {
    release()
  }
})
