import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
})

function pendingOrder(items: { id: string; name: string; image?: string }[] = []) {
  return {
    id: '90', orderNo: 'DEMO', status: 0, totalAmount: 20, items,
    paymentExpiresAt: new Date(Date.now() + 60000).toISOString(),
  }
}

test('订单列表、详情和支付页使用相同的商品名称和图片替代文字', async ({ page, baseURL }) => {
  await page.setViewportSize({ width: 375, height: 667 })
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const order = {
    ...pendingOrder(),
    totalAmount: 9039,
    items: [
      { id: '1', name: '衬衫 · 颜色：蓝色', skuId: '42', price: 1000, quantity: 1, totalPrice: 1000 },
      { id: '2', name: '   ', skuId: '9007199254740993123', price: 6999, quantity: 1, totalPrice: 6999 },
      { id: '3', name: null, skuId: null, price: 1000, quantity: 1, totalPrice: 1000 },
      { id: '4', name: '上衣 - M · 颜色: 蓝色', skuId: '1987654321098765402', price: 20, quantity: 1, totalPrice: 20 },
      { id: '5', name: '上衣 - M · 颜色: 蓝色', skuId: '1987654321098765406', price: 20, quantity: 1, totalPrice: 20 },
    ],
  }
  await page.route('**/api/v1/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/payment/orders/DEMO')) return route.fulfill({ json: { code: 50010001 } })
    const data = pathname.endsWith('/orders') ? { records: [order], total: 1 }
      : pathname.endsWith('/orders/no/DEMO') ? order : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/user/orders')
  for (const path of ['/user/orders', '/user/orders/DEMO', '/payment/DEMO']) {
    if (path !== '/user/orders') await page.locator(`main a[href="${path}"]`).click()
    await expect(page).toHaveURL(new URL(path, page.url()).href)
    for (const name of [
      '衬衫 · 颜色：蓝色', 'SKU 9007199254740993123', '商品规格',
      '上衣 - M · 颜色: 蓝色 - SKU 1987654321098765402', '上衣 - M · 颜色: 蓝色 - SKU 1987654321098765406',
    ]) {
      const label = page.getByText(name, { exact: true })
      await expect(label).toBeVisible()
      expect(await label.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
      await expect(page.getByRole('img', { name, exact: true })).toBeVisible()
    }
  }
})

test('订单详情恢复可见时已到支付截止点，仍可取消和核对丢失的取消响应', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.clock.setFixedTime(new Date('2026-06-01T00:00:00Z'))
  const order = { ...pendingOrder(), paymentExpiresAt: '2026-06-01 08:30:00' }
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders/90/cancel')) return route.abort()
    if (path.endsWith('/orders/no/DEMO')) {
      if (++lookups === 2) return route.abort()
      return route.fulfill({ json: { code: 200, data: lookups === 1 ? order : { ...order, status: 4 } } })
    }
    return route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.goto('/user/orders/DEMO')
  const pay = page.getByRole('link', { name: '去支付' })
  await expect(pay).toBeVisible()
  await page.clock.setFixedTime(new Date('2026-06-01T00:30:00Z'))
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await expect(page.getByText('已超过支付时限')).toBeVisible()
  await expect(pay).toHaveCount(0)
  await expect(page.getByRole('link', { name: '查询支付结果' })).toHaveAttribute('href', '/payment/DEMO')
  await page.getByRole('button', { name: '取消订单' }).click()
  await page.getByRole('button', { name: '重新查询订单' }).click()
  await expect(page.getByText('已取消', { exact: true })).toBeVisible()
  await expect(pay).toHaveCount(0)
})

test('详情的取消响应丢失后，返回列表仍可确认同一笔订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const order = { ...pendingOrder(), statusText: 'PENDING' }
  const other = { ...order, id: '91', orderNo: 'OTHER' }
  const cancelled = { ...order, status: 4, statusText: 'CANCELLED' }
  let submissions = 0
  let lookups = 0
  let releaseLookup!: () => void
  const pendingLookup = new Promise<void>(resolve => { releaseLookup = resolve })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders/90/cancel')) {
      submissions++
      return route.abort()
    }
    if (path.endsWith('/orders/no/DEMO')) {
      if (++lookups === 2) {
        await pendingLookup
        return route.fulfill({ status: 502 })
      }
      const data = lookups === 1 ? order : cancelled
      return route.fulfill({ json: { code: 200, data } })
    }
    const data = path.endsWith('/orders') ? { records: [order, other], total: 2 }
      : path.endsWith('/orders/no/OTHER') ? other : { canApply: false }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/user/orders/DEMO')
  const detail = page.getByRole('main')
  try {
    await detail.getByRole('button', { name: '取消订单' }).click()
    await expect(detail.getByRole('status')).toHaveText('正在确认取消结果…')
    await expect(detail.getByRole('link', { name: '去支付' })).toHaveCount(0)
    await expect(detail.getByRole('button', { name: '取消订单' })).toHaveCount(0)
    await page.getByRole('link', { name: '返回订单列表' }).click()
    await page.getByRole('link', { name: /订单号: OTHER/ }).click()
    await expect(page.getByText('订单号: OTHER', { exact: true })).toBeVisible()
    await expect(detail.getByRole('link', { name: '去支付' })).toHaveAttribute('href', '/payment/OTHER')
  } finally {
    releaseLookup()
  }
  await expect(detail.getByRole('button', { name: '重新查询订单' })).toHaveCount(0)
  await page.getByRole('link', { name: '返回订单列表' }).click()
  const target = page.getByRole('article').filter({ hasText: 'DEMO' })
  await expect(target.getByRole('status')).toHaveText('取消结果待确认')
  await expect(target.getByRole('link', { name: '去支付' })).toHaveCount(0)
  await target.getByRole('button', { name: '重新查询订单' }).click()
  await expect(target.getByText('已取消', { exact: true })).toBeVisible()
  await expect(target.getByRole('button', { name: '取消订单' })).toHaveCount(0)
  await expect(target.getByRole('link', { name: '去支付' })).toHaveCount(0)
  expect({ submissions, lookups }).toEqual({ submissions: 1, lookups: 3 })

  await target.getByRole('link', { name: /订单号: DEMO/ }).click()
  await expect(detail.getByRole('heading', { name: '订单详情' })).toBeVisible()
  await expect(detail.getByText('已取消', { exact: true })).toBeVisible()
  await page.reload()
  await expect(detail.getByText('已取消', { exact: true })).toBeVisible()
  await expect(detail.getByText('CANCELLED', { exact: true })).toHaveCount(0)
  await expect(detail.getByRole('link', { name: '去支付' })).toHaveCount(0)
})

test('取消请求超时后，首次查到待支付仍需重查', async ({ page, baseURL }) => {
  test.setTimeout(20000)
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let submissions = 0
  let lookups = 0
  let releaseSubmit!: () => void
  const pendingSubmit = new Promise<void>(resolve => { releaseSubmit = resolve })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders/90/cancel')) {
      submissions++
      await pendingSubmit
      return route.abort()
    }
    if (path.endsWith('/orders/no/DEMO')) {
      lookups++
      return route.fulfill({ json: { code: 200, data: { ...pendingOrder(), statusText: '待支付' } } })
    }
    return route.fulfill({ json: { code: 200, data: [] } })
  })

  const cancel = page.getByRole('button', { name: '取消订单' })
  const pay = page.getByRole('link', { name: '去支付' })
  try {
    await page.goto('/user/orders/DEMO')
    await cancel.click()
    const retry = page.getByRole('button', { name: '重新查询订单' })
    await expect(retry).toBeEnabled({ timeout: 9000 })
    await expect(cancel).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await retry.click()
    await expect(cancel).toBeEnabled()
    await expect(pay).toBeVisible()
    await expect(retry).toHaveCount(0)
    expect({ submissions, lookups }).toEqual({ submissions: 1, lookups: 3 })
  } finally {
    releaseSubmit()
  }
})

test('旧会话的取消查询结果不会覆盖重新登录后显示的订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'old-token', url: baseURL! }])
  const orderPath = '**/api/v1/orders/no/DEMO'
  const order = { ...pendingOrder(), statusText: '待支付' }
  let oldLookups = 0
  let expireSession!: () => void
  let releaseLookup!: () => void
  const sessionExpiry = new Promise<void>(resolve => { expireSession = resolve })
  const pendingLookup = new Promise<void>(resolve => { releaseLookup = resolve })
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/orders/90/cancel', route => route.abort())
  await page.route('**/api/v1/auth/login', route => route.fulfill({
    json: { code: 200, data: { token: 'new-token', username: 'new-buyer' } },
  }))
  await page.route(`${orderPath}/after-sale`, async route => {
    if (route.request().headers().authorization === 'Bearer old-token') {
      await sessionExpiry
      return route.fulfill({ status: 401 })
    }
    return route.fulfill({ json: { code: 200, data: { canApply: false } } })
  })
  await page.route(orderPath, async route => {
    if (route.request().headers().authorization !== 'Bearer old-token') {
      return route.fulfill({ json: { code: 200, data: { ...order, receiverName: '新会话收货人' } } })
    }
    if (++oldLookups === 1) return route.fulfill({ json: { code: 200, data: order } })
    await pendingLookup
    return route.fulfill({ json: { code: 200, data: { ...order, status: 4, statusText: '已取消' } } })
  })

  await page.goto('/user/orders/DEMO')
  const oldResponse = page.waitForResponse(response => response.url().endsWith('/orders/no/DEMO')
    && (response.request().headers().authorization === 'Bearer old-token') && oldLookups === 2)
  try {
    await page.getByRole('button', { name: '取消订单' }).click()
    await expect.poll(() => oldLookups).toBe(2)
    expireSession()
    await page.getByRole('link', { name: '去登录' }).click()
    await page.getByPlaceholder('用户名').fill('new-buyer')
    await page.getByPlaceholder('密码').fill('test-password')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page.getByText(/新会话收货人/)).toBeVisible()
  } finally {
    expireSession()
    releaseLookup()
  }
  await (await oldResponse).finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(page.getByRole('link', { name: '去支付' })).toBeVisible()
  await expect(page.getByRole('button', { name: '取消订单' })).toBeEnabled()
  await expect(page.getByText('已取消', { exact: true })).toHaveCount(0)
})

test('支付页重试订单加载成功后才查询支付状态', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const requests: string[] = []
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/orders/no/DEMO', route => {
    requests.push('order')
    const json = requests.length === 1
      ? { code: 503, message: '订单查询暂不可用' }
      : { code: 200, data: pendingOrder() }
    return route.fulfill({ json })
  })
  await page.route('**/api/v1/payment/orders/DEMO', route => {
    requests.push('payment')
    return route.fulfill({ json: { code: 50010001 } })
  })

  const destination = '/payment/DEMO?source=order'
  await page.goto(destination)
  await expect(page.getByRole('alert')).toHaveText('订单查询暂不可用')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  await expect(pay).toHaveCount(0)
  expect(requests).toEqual(['order'])
  await page.getByRole('button', { name: '重试加载订单' }).click()
  await expect(pay).toBeEnabled()
  await expect(page).toHaveURL(new URL(destination, page.url()).href)
  expect(requests).toEqual(['order', 'order', 'payment'])
})

test('支付页仅在明确返回订单不存在时显示订单不存在', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/orders/no/MISSING', route => route.fulfill({ status: 404, json: { code: 40010001 } }))
  await page.goto('/payment/MISSING')
  await expect(page.getByRole('alert')).toHaveText('订单不存在')
  await expect(page.getByRole('button', { name: '重试加载订单' })).toHaveCount(0)
})

test('订单详情和支付页重试时读取真实订单 @live', async ({ page, baseURL, request }) => {
  const login = await request.post('/api/v1/auth/login', { data: {
    username: process.env.DEMO_GATEWAY_USERNAME || 'testuser',
    password: process.env.DEMO_GATEWAY_PASSWORD || 'test123',
  } })
  const session = await login.json()
  expect(session.code).toBe(200)
  const orders = await request.get('/api/v1/orders?page=1&size=1', {
    headers: { Authorization: `Bearer ${session.data.token}` },
  })
  const result = await orders.json()
  expect(result.code).toBe(200)
  const orderNo = result.data.records[0]?.orderNo
  expect(orderNo, '测试账号需要一笔已有订单').toBeTruthy()
  await page.context().addCookies([{ name: 'token', value: session.data.token, url: baseURL! }])

  const orderPath = `**/api/v1/orders/no/${encodeURIComponent(orderNo)}`
  for (const prefix of ['/user/orders', '/payment']) {
    const destination = `${prefix}/${encodeURIComponent(orderNo)}?source=order`
    await page.route(orderPath, route =>
      route.fulfill({ status: 503, json: { message: '订单服务暂不可用' } }), { times: 1 })
    await page.goto(destination)
    await expect(page.getByRole('alert')).toHaveText('订单服务暂不可用')
    const retry = page.waitForResponse(orderPath)
    await page.getByRole('button', { name: '重试加载订单' }).click()
    const detail = await (await retry).json()
    expect(detail.code).toBe(200)
    expect(detail.data.orderNo).toBe(orderNo)
    await expect(page.getByText(`订单号: ${orderNo}`, { exact: true })).toBeVisible()
    await expect(page).toHaveURL(new URL(destination, page.url()).href)
  }
})

test('图片重签期间仍可支付，第二个签名失效时显示占位图', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let releaseSigning!: () => void
  const signing = new Promise<void>(resolve => { releaseSigning = resolve })
  let signatures = 0
  let payments = 0
  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/files/payment-item.jpg/url')) {
      const signature = ++signatures
      if (signature === 2) await signing
      return route.fulfill({ json: { code: 200, data: `/signed-payment.svg?signature=${signature}` } })
    }
    if (pathname.endsWith('/payment/pay')) {
      payments++
      return route.fulfill({ json: { code: 200, data: { orderNo: 'DEMO', status: 1 } } })
    }
    if (pathname.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: payments ? { code: 200, data: { orderNo: 'DEMO', status: 1 } } : { code: 50010001 } })
    }
    const data = pathname.endsWith('/orders/no/DEMO')
      ? pendingOrder([{ id: '1', name: '待支付商品', image: 'payment-item.jpg' }]) : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/signed-payment.svg?*', route => route.fulfill({ status: 403 }))
  let secondImageFailure
  try {
    await page.goto('/payment/DEMO')
    await expect.poll(() => signatures).toBe(2)
    await page.getByRole('button', { name: '确认支付', exact: true }).click()
    await expect(page.getByText('支付成功！')).toBeVisible()
    expect(payments).toBe(1)
    secondImageFailure = page.waitForResponse('**/signed-payment.svg?signature=2', { timeout: 5000 })
  } finally {
    releaseSigning()
  }
  expect((await secondImageFailure).status()).toBe(403)
  const image = page.getByRole('img', { name: '待支付商品' })
  await expect(image).toHaveAttribute('src', '/placeholder.svg')
  await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBeGreaterThan(0)
  expect(signatures).toBe(2)
})

test('支付响应丢失后查询实际支付结果', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let paid = false
  let submissions = 0
  await page.route('**/api/v1/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/payment/pay')) {
      submissions++
      paid = true
      return route.abort()
    }
    if (pathname.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: paid ? { code: 200, data: { orderNo: 'DEMO', status: 1 } } : { code: 50010001 } })
    }
    const data = pathname.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  await page.getByRole('button', { name: '确认支付', exact: true }).click()
  await expect(page.getByText('支付成功！')).toBeVisible()
  expect(submissions).toBe(1)
})

test('支付提交超时且首次查无记录时仍需继续查询', async ({ page, baseURL }) => {
  test.setTimeout(25000)
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let lookups = 0
  let releaseSubmit!: () => void
  const pendingSubmit = new Promise<void>(resolve => { releaseSubmit = resolve })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      await pendingSubmit
      return route.abort()
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      const responses = [{ code: 50010001 }, { code: 50010001 }, { code: 200, data: { orderNo: 'DEMO', status: 1 } }]
      return route.fulfill({ json: responses[lookups++] })
    }
    const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })

  try {
    await page.goto('/payment/DEMO')
    await page.getByRole('button', { name: '确认支付', exact: true }).click()
    const lookup = page.getByRole('button', { name: '查询支付结果' })
    await expect(lookup).toBeEnabled({ timeout: 14000 })
    await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
    await lookup.click()
    await expect(page.getByText('支付成功！')).toBeVisible()
    expect(lookups).toBe(3)
  } finally {
    releaseSubmit()
  }
})

test('首次查单失败时仅允许查询，查无记录后才能支付', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) {
      if (lookups++ === 0) return route.fulfill({ status: 503, json: { code: 503 } })
      return route.fulfill({ json: { code: 50010001 } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  const lookup = page.getByRole('button', { name: '查询支付结果' })
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  await expect(lookup).toBeEnabled()
  await expect(pay).toHaveCount(0)
  await lookup.click()
  await expect(pay).toBeEnabled()
  await expect(page.getByText('暂未查到支付记录，可重试支付')).toBeVisible()
  await expect(lookup).toHaveCount(0)
})

for (const [change, expected] of [
  [{ status: 4 }, '已取消'],
  [{ status: 4, compensationRefundPending: true }, '退款中'],
  [{ paymentExpiresAt: '2020-01-01 00:00:00' }, '订单已超过支付时限'],
] as const) {
  test(`手动查无支付记录后核对跨页面变化，显示${expected}`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const order = pendingOrder()
    let lookups = 0
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/orders/DEMO')) {
        if (++lookups === 1) return route.fulfill({ status: 503 })
        return route.fulfill({ json: { code: 50010001 } })
      }
      return route.fulfill({ json: { code: 200, data: path.endsWith('/orders/no/DEMO') ? order : [] } })
    })

    await page.goto('/payment/DEMO')
    const query = page.getByRole('button', { name: '查询支付结果' })
    await expect(query).toBeEnabled()
    Object.assign(order, change)
    await query.click()
    await expect(page.getByText(expected, { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
    await expect(query).toHaveCount(expected === '退款中' ? 1 : 0)
  })
}

test('手动查无支付记录后，订单核对失败、错号、金额或时限无效时仍只能查询', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const order = pendingOrder()
  const responses = [order, null, { ...order, orderNo: 'OTHER' }, { ...order, paymentExpiresAt: 'invalid' },
    { ...order, totalAmount: null }, { ...order, totalAmount: 22.5 }]
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) {
      if (++lookups === 1) return route.abort()
      return route.fulfill({ json: { code: 50010001 } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? responses.shift() : []
    return data ? route.fulfill({ json: { code: 200, data } }) : route.abort()
  })

  await page.goto('/payment/DEMO')
  const query = page.getByRole('button', { name: '查询支付结果' })
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  for (let attempt = 0; attempt < 5; attempt++) {
    await expect(query).toBeEnabled()
    await expect(pay).toHaveCount(0)
    await query.click()
  }
  await expect(pay).toBeEnabled()
  await expect(page.getByText('¥22.5', { exact: true })).toHaveCount(2)
  expect(responses).toHaveLength(0)
})

for (const [scenario, rejectionCode] of [
  ['打开待支付订单', null],
  ['支付接口提示已支付', 50010002],
  ['支付接口提示订单不可支付', 50010003],
] as const) {
  test(`${scenario}时按查询结果显示退款`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let submitted = false
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/pay')) {
        submitted = true
        return route.fulfill({ json: { code: rejectionCode } })
      }
      if (path.endsWith('/payment/orders/DEMO')) {
        const json = !rejectionCode || submitted ? { code: 200, data: { orderNo: 'DEMO', status: 3 } } : { code: 50010001 }
        return route.fulfill({ json })
      }
      const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/payment/DEMO')
    const pay = page.getByRole('button', { name: '确认支付', exact: true })
    if (rejectionCode) await pay.click()
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    await expect(pay).toHaveCount(0)
    await expect(page.getByText('支付成功！')).toHaveCount(0)
  })
}

for (const orderStatus of [1, 2, 3]) {
  test(`订单状态为 ${orderStatus} 时按支付记录显示退款`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/orders/DEMO')) {
        return route.fulfill({ json: { code: 200, data: { orderNo: 'DEMO', status: 3 } } })
      }
      const data = path.endsWith('/orders/no/DEMO') ? { ...pendingOrder(), status: orderStatus } : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/payment/DEMO')
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
  })
}

for (const { status, compensationRefundPending, label } of [
  { status: 4, compensationRefundPending: true, label: '退款中' },
  { status: 4, compensationRefundPending: false, label: '已取消' },
  { status: 5, compensationRefundPending: true, label: '已退款' },
]) {
  test(`订单列表和详情区分普通取消与补偿退款（${label}）`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const order = { ...pendingOrder(), status, compensationRefundPending }
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      const data = path.endsWith('/orders') ? { records: [order], total: 1 }
        : path.endsWith('/orders/no/DEMO') ? order
        : path.endsWith('/after-sale') ? { canApply: false }
        : path.endsWith('/payment/orders/DEMO') ? { orderNo: 'DEMO', status: 2 } : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/user/orders')
    const query = page.getByRole('link', { name: '查询退款进度' })
    for (const view of ['列表', '详情']) {
      if (view === '详情') {
        await page.getByRole('link', { name: /订单号: DEMO/ }).click()
        await expect(page.getByRole('heading', { name: '订单详情' })).toBeVisible()
      }
      await expect(page.getByText(label, { exact: true })).toBeVisible()
      await expect(page.getByRole('link', { name: '去支付' })).toHaveCount(0)
      await expect(page.getByRole('button', { name: '取消订单' })).toHaveCount(0)
      if (label === '退款中') await expect(query).toHaveAttribute('href', '/payment/DEMO')
      else await expect(query).toHaveCount(0)
    }
    if (label === '退款中') {
      await query.click()
      await expect(page.getByRole('button', { name: '查询支付结果' })).toBeEnabled()
      await expect(page.getByRole('button', { name: '确认支付' })).toHaveCount(0)
    }
  })
}

test('取消结果待确认时不能查询补偿退款，确认后跨页保留进度直到已退款', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let lookups = 0
  let refunded = false
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders/90/cancel')) return route.abort()
    let data: unknown = []
    if (path.endsWith('/orders/no/DEMO')) {
      if (++lookups === 1) return route.fulfill({ status: 503 })
      data = lookups === 2 ? { ...pendingOrder(), status: 4, compensationRefundPending: true } : pendingOrder()
    } else if (path.endsWith('/orders')) {
      data = { records: [{ ...pendingOrder(), status: refunded ? 5 : 0 }], total: 1 }
    } else if (path.endsWith('/after-sale')) {
      data = { canApply: false }
    }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/user/orders')
  await page.getByRole('button', { name: '取消订单' }).click()
  const query = page.getByRole('link', { name: '查询退款进度' })
  await expect(page.getByText('取消结果待确认')).toBeVisible()
  await expect(query).toHaveCount(0)
  await page.getByRole('button', { name: '重新查询订单' }).click()
  await expect(page.getByText('退款中', { exact: true })).toBeVisible()
  await expect(query).toHaveAttribute('href', '/payment/DEMO')
  await page.getByRole('link', { name: /订单号: DEMO/ }).click()
  await expect(page.getByRole('heading', { name: '订单详情' })).toBeVisible()
  await expect(page.getByText('退款中', { exact: true })).toBeVisible()
  await expect(query).toHaveAttribute('href', '/payment/DEMO')
  refunded = true
  await page.getByRole('link', { name: '返回订单列表' }).click()
  await expect(page.getByText('已退款', { exact: true })).toBeVisible()
  await expect(query).toHaveCount(0)
})

test('取消订单等待补偿退款时，在已支付记录和查询失败后仍可追踪退款', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let lookups = 0
  const responses = [
    { json: { code: 200, data: { orderNo: 'DEMO', status: 1 } } },
    { status: 503 },
    { json: { code: 200, data: { orderNo: 'DEMO', status: 2 } } },
    { json: { code: 200, data: { orderNo: 'DEMO', status: 3 } } },
  ]
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) return route.fulfill(responses[lookups++])
    const data = path.endsWith('/orders/no/DEMO')
      ? { ...pendingOrder(), status: 4, compensationRefundPending: true } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  const retry = page.getByRole('button', { name: '查询支付结果' })
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  for (const attempt of [1, 2, 3]) {
    await expect(retry).toBeEnabled()
    expect(lookups).toBe(attempt)
    await expect(page.getByText('退款中', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await retry.click()
  }
  await expect(page.getByText('已退款', { exact: true })).toBeVisible()
  await expect(retry).toHaveCount(0)
  await expect(pay).toHaveCount(0)
  expect(lookups).toBe(4)
})

test('普通取消订单无需查询支付状态且不能再支付', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let paymentRequests = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.includes('/payment/')) paymentRequests++
    const data = path.endsWith('/orders/no/DEMO')
      ? { ...pendingOrder(), status: 4, compensationRefundPending: false } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  await expect(page.getByText('已取消', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '查询支付结果' })).toHaveCount(0)
  expect(paymentRequests).toBe(0)
})

for (const scenario of ['支付冲突', '支付回执丢失']) {
  test(`${scenario}后按最新订单追踪补偿退款，即使支付记录仍为已支付`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let submissions = 0
    let refunded = false
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/pay')) {
        submissions++
        return scenario === '支付冲突' ? route.fulfill({ json: { code: 50010002 } }) : route.abort()
      }
      if (path.endsWith('/payment/orders/DEMO')) {
        return route.fulfill({ json: submissions ? { code: 200, data: { orderNo: 'DEMO', status: 1 } } : { code: 50010001 } })
      }
      const data = path.endsWith('/orders/no/DEMO') ? {
        ...pendingOrder(), status: submissions ? (refunded ? 5 : 4) : 0, compensationRefundPending: !!submissions,
      } : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/payment/DEMO')
    const pay = page.getByRole('button', { name: '确认支付', exact: true })
    const query = page.getByRole('button', { name: '查询支付结果' })
    await pay.click()
    await expect(page.getByText('退款中', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    refunded = true
    await query.click()
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(query).toHaveCount(0)
    expect(submissions).toBe(1)
  })
}

test('支付回执丢失后核对超时、查无记录或订单号不匹配时只能查询，直到确认已退款', async ({ page, baseURL }) => {
  test.setTimeout(20000)
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let submissions = 0
  let checks = 0
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      submissions++
      return route.abort()
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      const missing = [1, 3].includes(++lookups)
      return route.fulfill({ json: missing ? { code: 50010001 } : { code: 200, data: { orderNo: 'DEMO', status: 1 } } })
    }
    if (submissions && path.endsWith('/orders/no/DEMO')) {
      // A missing receipt and a pending order cannot undo the earlier paid receipt.
      if (lookups === 3) return route.fulfill({ json: { code: 200, data: pendingOrder() } })
      if (++checks === 1) return
      const data = checks === 2 ? { orderNo: 'OTHER', status: 1 } : { orderNo: 'DEMO', status: 5 }
      return route.fulfill({ json: { code: 200, data } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  const query = page.getByRole('button', { name: '查询支付结果' })
  await pay.click()
  for (let attempt = 0; attempt < 3; attempt++) {
    await expect(query).toBeEnabled({ timeout: 8000 })
    await expect(page.getByText('支付结果待确认')).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await query.click()
  }
  await expect(page.getByText('已退款', { exact: true })).toBeVisible()
  await expect(query).toHaveCount(0)
  expect(submissions).toBe(1)
})

test('切换会话后忽略迟到的支付核对结果', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'old-token', url: baseURL! }])
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  let submitted = false
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    const old = route.request().headers().authorization === 'Bearer old-token'
    if (path.endsWith('/payment/pay')) {
      submitted = true
      return route.abort()
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: old && submitted ? { code: 200, data: { orderNo: 'DEMO', status: 1 } } : { code: 50010001 } })
    }
    if (path.endsWith('/orders/no/DEMO')) {
      if (old && submitted) await delayed
      const data = pendingOrder([{ id: '1', name: old ? '旧商品' : '新商品' }])
      return route.fulfill({ json: { code: 200, data } })
    }
    return route.fulfill({ json: { code: 200, data: [] } })
  })

  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  await expect(pay).toBeEnabled()
  const check = page.waitForRequest('**/api/v1/orders/no/DEMO')
  try {
    await pay.click()
    await check
    await page.evaluate(() => {
      const app = (document.getElementById('__nuxt') as any).__vue_app__
      app.config.globalProperties.$pinia._s.get('auth').token = 'new-token'
    })
    await expect(page.getByText('新商品')).toBeVisible()
    await expect(pay).toBeEnabled()
  } finally {
    release()
  }
  const oldResponse = await (await check).response()
  await oldResponse!.finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(pay).toBeEnabled()
  await expect(page.getByText('支付成功！')).toHaveCount(0)
})

test('支付冲突后核对失败或订单不匹配时只能查询，确认同一订单后才显示成功', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let submissions = 0
  const checks = [
    { status: 503 },
    { json: { code: 200, data: { orderNo: 'OTHER', status: 1 } } },
    { json: { code: 200, data: pendingOrder() } },
    { json: { code: 200, data: { ...pendingOrder(), status: 1 } } },
  ]
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      submissions++
      return route.fulfill({ status: 409, json: { code: 50010002 } })
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: submissions ? { code: 200, data: { orderNo: 'DEMO', status: 1 } } : { code: 50010001 } })
    }
    if (path.endsWith('/orders/no/DEMO')) {
      return route.fulfill(submissions ? checks.shift()! : { json: { code: 200, data: pendingOrder() } })
    }
    return route.fulfill({ json: { code: 200, data: [] } })
  })

  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  const query = page.getByRole('button', { name: '查询支付结果' })
  await pay.click()
  for (let attempt = 0; attempt < 3; attempt++) {
    await expect(query).toBeEnabled()
    await expect(page.getByText('支付结果待确认')).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await query.click()
  }
  await expect(page.getByText('支付成功！')).toBeVisible()
  await expect(query).toHaveCount(0)
  expect(submissions).toBe(1)
})

test('支付提示订单不可支付后刷新订单可继续追踪补偿退款', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let cancelled = false
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      cancelled = true
      return route.fulfill({ json: { code: 50010003 } })
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      const json = ++lookups === 3 ? { code: 200, data: { orderNo: 'DEMO', status: 3 } } : { code: 50010001 }
      return route.fulfill({ json })
    }
    const data = path.endsWith('/orders/no/DEMO') ? {
      ...pendingOrder(), status: cancelled ? 4 : 0, compensationRefundPending: cancelled,
    } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  await pay.click()
  await expect(page.getByText('退款中', { exact: true })).toBeVisible()
  await expect(pay).toHaveCount(0)
  await page.getByRole('button', { name: '查询支付结果' }).click()
  await expect(page.getByText('已退款', { exact: true })).toBeVisible()
})

test('支付提示订单不可支付时，未确认前只能查询，确认取消后显示已取消', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let submissions = 0
  let orderStatus = 0
  let paymentLookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      submissions++
      return route.fulfill({ json: { code: 50010003 } })
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      if (++paymentLookups === 2) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 50010001 } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? { ...pendingOrder(), status: orderStatus } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  const query = page.getByRole('button', { name: '查询支付结果' })
  await pay.click()
  await expect(query).toBeEnabled()
  await expect(pay).toHaveCount(0)
  await query.click()
  await expect(page.getByText('暂未确认支付结果，请继续查询')).toBeVisible()
  await expect(pay).toHaveCount(0)
  orderStatus = 4
  await query.click()
  await expect(page.getByText('已取消', { exact: true })).toBeVisible()
  await expect(pay).toHaveCount(0)
  await expect(query).toHaveCount(0)
  expect(submissions).toBe(1)
})

test('支付状态查询返回 401 时清空已显示的订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let releaseLookup!: () => void
  const pendingLookup = new Promise<void>(resolve => { releaseLookup = resolve })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) {
      await pendingLookup
      return route.fulfill({ status: 401, json: { code: 401 } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? pendingOrder([{ id: '7', name: '订单测试商品' }]) : []
    return route.fulfill({ json: { code: 200, data } })
  })

  try {
    await page.goto('/payment/DEMO')
    await expect(page.getByText('订单测试商品')).toBeVisible()
    releaseLookup()
    await expect(page.getByText('请先登录后查看订单')).toBeVisible()
    await expect(page.getByText('订单测试商品')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
  } finally {
    releaseLookup()
  }
})

test('支付查询忽略其他订单和不完整的回执，直到同一订单状态得到确认', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const invalid = [
    { orderNo: 'OTHER', status: 1 },
    { orderNo: 'OTHER', status: 2 },
    { orderNo: 'OTHER', status: 3 },
    { status: 1 },
    { orderNo: 'DEMO' },
    { orderNo: 'DEMO', status: '1' },
  ]
  let lookups = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    const data = path.endsWith('/payment/orders/DEMO') ? invalid[lookups++] ?? { orderNo: 'DEMO', status: 1 }
      : path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/payment/DEMO')
  for (let attempt = 1; attempt <= invalid.length; attempt++) {
    await expect(page.getByText('支付结果待确认', { exact: true })).toBeVisible()
    expect(lookups).toBe(attempt)
    await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await page.getByRole('button', { name: '查询支付结果' }).click()
  }
  await expect(page.getByText('支付成功！')).toBeVisible()
})

for (const code of [408, 499]) {
  test(`支付业务码 ${code} 先自动核对，手动查无记录后才允许重试`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let lookups = 0
    let submissions = 0
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/pay')) {
        submissions++
        return route.fulfill({ json: { code } })
      }
      if (path.endsWith('/payment/orders/DEMO')) {
        lookups++
        return route.fulfill({ json: { code: 50010001 } })
      }
      const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/payment/DEMO')
    const pay = page.getByRole('button', { name: '确认支付', exact: true })
    await pay.click()
    await expect(page.getByText('支付结果待确认', { exact: true })).toBeVisible()
    await expect(pay).toHaveCount(0)
    expect(lookups).toBe(2)
    await page.getByRole('button', { name: '查询支付结果' }).click()
    await expect(pay).toBeEnabled()
    expect(lookups).toBe(3)
    expect(submissions).toBe(1)
  })
}

for (const receipt of [{ orderNo: 'OTHER', status: 1 }, { status: 1 }, { orderNo: 'DEMO', status: 99 }]) {
  test(`支付提交回执 ${JSON.stringify(receipt)} 需重新核对且不可直接重付`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let submissions = 0
    let lookups = 0
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/pay')) {
        submissions++
        return route.fulfill({ json: { code: 200, data: receipt } })
      }
      if (path.endsWith('/payment/orders/DEMO')) {
        const json = ++lookups < 4 ? { code: 50010001 } : { code: 200, data: { orderNo: 'DEMO', status: 3 } }
        return route.fulfill({ json })
      }
      const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/payment/DEMO')
    const pay = page.getByRole('button', { name: '确认支付', exact: true })
    await pay.click()
    for (const count of [2, 3]) {
      await expect(page.getByText('支付结果待确认', { exact: true })).toBeVisible()
      expect(lookups).toBe(count)
      await expect(pay).toHaveCount(0)
      await expect(page.getByText('支付成功！')).toHaveCount(0)
      await page.getByRole('button', { name: '查询支付结果' }).click()
    }
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    expect(submissions).toBe(1)
  })
}

test('提交回执为退款中时查无记录或旧支付状态不会覆盖退款进度', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const receipts = [
    { code: 50010001 },
    { code: 50010001 },
    { code: 200, data: { orderNo: 'DEMO', status: 1 } },
    { code: 200, data: { orderNo: 'DEMO', status: 3 } },
  ]
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/pay')) {
      return route.fulfill({ json: { code: 200, data: { orderNo: 'DEMO', status: 2 } } })
    }
    if (path.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: receipts.shift() })
    }
    const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  await pay.click()
  for (let attempt = 0; attempt < 3; attempt++) {
    await expect(page.getByText('退款中', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await page.getByRole('button', { name: '查询支付结果' }).click()
  }
  await expect(page.getByText('已退款', { exact: true })).toBeVisible()
})

test('支付金额异常时只能重查，使用最新合法零金额支付', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const amounts = [undefined, null, ' ', false, [], -1, 'Infinity', 'NaN', '0.00']
  const paid: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) return route.fulfill({ json: { code: 50010001 } })
    if (path.endsWith('/payment/pay')) {
      paid.push(route.request().postDataJSON().amount)
      return route.fulfill({ json: { code: 200, data: { orderNo: 'DEMO', status: 1 } } })
    }
    const data = path.endsWith('/orders/no/DEMO') ? { ...pendingOrder(), totalAmount: amounts.shift() } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/payment/DEMO')
  const pay = page.getByRole('button', { name: '确认支付', exact: true })
  const query = page.getByRole('button', { name: '查询支付结果' })
  await expect(query).toBeEnabled()
  while (amounts.length) {
    await expect(page.getByText(/订单金额异常/)).toBeVisible()
    await expect(pay).toHaveCount(0)
    const refreshed = page.waitForResponse('**/orders/no/DEMO')
    await query.click()
    await refreshed
  }
  await expect(page.getByText('¥0.00').first()).toBeVisible()
  await pay.click()
  await expect(page.getByText('支付成功！')).toBeVisible()
  expect(paid).toEqual(['0.00'])
})

test('已支付订单金额缺失且回查滞后时不能退回待支付', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let reads = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/payment/orders/DEMO')) return route.fulfill({ json: { code: 50010001 } })
    const data = path.endsWith('/orders/no/DEMO') ? (++reads === 1
      ? { ...pendingOrder(), status: 1, totalAmount: null } : pendingOrder()) : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/payment/DEMO')
  const query = page.getByRole('button', { name: '查询支付结果' })
  await query.click()
  await expect(query).toBeEnabled()
  await expect(page.getByRole('button', { name: '确认支付', exact: true })).toHaveCount(0)
})
