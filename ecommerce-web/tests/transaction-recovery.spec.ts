import { expect, test } from '@playwright/test'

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
    const data = pathname.endsWith('/orders/no/DEMO') ? {
      id: '90', orderNo: 'DEMO', status: 0, totalAmount: 20, items: [],
      paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
    } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/payment/DEMO')
  await page.getByRole('button', { name: '确认支付', exact: true }).click()
  await expect(page.getByText('支付成功！')).toBeVisible()
  expect(submissions).toBe(1)
})

test('支付提交持续无响应时自动查单并允许继续查询', async ({ page, baseURL }) => {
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
      const responses = [{ code: 50010001 }, { code: 503 }, { code: 200, data: { status: 1 } }]
      return route.fulfill({ json: responses[lookups++] })
    }
    const data = path.endsWith('/orders/no/DEMO') ? {
      id: '90', orderNo: 'DEMO', status: 0, totalAmount: 20, items: [],
      paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
    } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  try {
    await page.goto('/payment/DEMO')
    await page.getByRole('button', { name: '确认支付', exact: true }).click()
    const lookup = page.getByRole('button', { name: '查询支付结果' })
    await expect(lookup).toBeEnabled({ timeout: 14000 })
    await lookup.click()
    await expect(page.getByText('支付成功！')).toBeVisible()
  } finally {
    releaseSubmit()
  }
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
    const data = path.endsWith('/orders/no/DEMO') ? {
      id: '90', orderNo: 'DEMO', status: 0, totalAmount: 20, items: [{ id: '7', name: '订单测试商品' }],
      paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
    } : []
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
