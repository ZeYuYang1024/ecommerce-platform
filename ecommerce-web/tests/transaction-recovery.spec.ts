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
      return route.fulfill({ json: { code: 200, data: { status: 1 } } })
    }
    if (pathname.endsWith('/payment/orders/DEMO')) {
      return route.fulfill({ json: payments ? { code: 200, data: { status: 1 } } : { code: 50010001 } })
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
      return route.fulfill({ json: paid ? { code: 200, data: { status: 1 } } : { code: 50010001 } })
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
      const responses = [{ code: 50010001 }, { code: 50010001 }, { code: 200, data: { status: 1 } }]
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
        const json = !rejectionCode || submitted ? { code: 200, data: { status: 3 } } : { code: 50010001 }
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
        return route.fulfill({ json: { code: 200, data: { status: 3 } } })
      }
      const data = path.endsWith('/orders/no/DEMO') ? { ...pendingOrder(), status: orderStatus } : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/payment/DEMO')
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    await expect(page.getByText('支付成功！')).toHaveCount(0)
  })
}

test('取消订单等待补偿退款时，在已支付记录和查询失败后仍可追踪退款', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let lookups = 0
  const responses = [
    { json: { code: 200, data: { status: 1 } } },
    { status: 503 },
    { json: { code: 200, data: { status: 2 } } },
    { json: { code: 200, data: { status: 3 } } },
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
      const json = ++lookups === 3 ? { code: 200, data: { status: 3 } } : { code: 50010001 }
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
