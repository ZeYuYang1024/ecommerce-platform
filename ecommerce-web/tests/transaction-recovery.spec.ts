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
