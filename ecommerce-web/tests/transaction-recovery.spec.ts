import { expect, test } from '@playwright/test'

function pendingOrder(items: { id: string; name: string }[] = []) {
  return {
    id: '90', orderNo: 'DEMO', status: 0, totalAmount: 20, items,
    paymentExpiresAt: new Date(Date.now() + 60000).toISOString(),
  }
}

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

for (const submitBeforeRefund of [false, true]) {
  test(`${submitBeforeRefund ? '支付接口提示已支付' : '打开待支付订单'}时按查询结果显示退款`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let submitted = false
    await page.route('**/api/v1/**', route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/payment/pay')) {
        submitted = true
        return route.fulfill({ json: { code: 50010002 } })
      }
      if (path.endsWith('/payment/orders/DEMO')) {
        const json = !submitBeforeRefund || submitted ? { code: 200, data: { status: 3 } } : { code: 50010001 }
        return route.fulfill({ json })
      }
      const data = path.endsWith('/orders/no/DEMO') ? pendingOrder() : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/payment/DEMO')
    const pay = page.getByRole('button', { name: '确认支付', exact: true })
    if (submitBeforeRefund) await pay.click()
    await expect(page.getByText('已退款', { exact: true })).toBeVisible()
    await expect(pay).toHaveCount(0)
    await expect(page.getByText('支付成功！')).toHaveCount(0)
  })
}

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
