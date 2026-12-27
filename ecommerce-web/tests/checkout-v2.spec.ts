import { test, expect } from '@playwright/test'
import { MOCK_CART_ITEMS } from './mocks/data'

test('checkout v2 recovers a lost issue, closes, then commits only a fresh authorization', async ({ page, baseURL }) => {
  test.skip(process.env.NUXT_PUBLIC_CHECKOUT_V2_ENABLED !== 'true', 'Requires checkout v2')
  await page.context().addCookies(['token', 'username'].map(name => ({ name, value: 'buyer', url: baseURL! })))
  const issues: { issueNonce: string; request: object }[] = []
  const posts: object[] = []
  let cleanups = 0
  let state = 'REGISTERED'
  let clientRequestId = 'v2_first'
  const orderNo = 'ORDER-1'
  const storage = () => page.evaluate(() => JSON.parse(localStorage.getItem('v2:pending-checkout:buyer') || 'null'))
  await page.route('**/api/v1/**', async route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.slice('/api/v1'.length)
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, data } })
    if (path === '/cart') return ok(MOCK_CART_ITEMS)
    if (path === '/users/addresses') return ok([{ id: 1, receiverName: 'Buyer', receiverPhone: '13800001111',
      province: '北京市', city: '北京市', district: '朝阳区', detail: '测试地址', isDefault: true }])
    if (path.endsWith('/cart-cleanup')) {
      cleanups++
      return ok(null)
    }
    if (!path.startsWith('/orders')) return ok([])
    expect(req.headers()['x-checkout-version']).toBe('2')
    if (path === '/orders/checkout-attempts') {
      const body = req.postDataJSON()
      expect(await storage()).toMatchObject({ issueNonce: body.issueNonce, payload: body.request })
      issues.push(body)
      if (issues.length === 1) return route.abort()
      if (issues.length === 3) clientRequestId = 'v2_second'
    } else if (path === '/orders/checkout-attempts/v2_first/close') {
      return ok({ clientRequestId, state: 'ABORT', reasonCode: 'CLOSED' })
    } else if (path === '/orders') {
      posts.push(req.postDataJSON())
      state = 'OPEN'
      return route.abort()
    } else if (path === '/orders/checkout/v2_second') {
      return ok({ ...issues[2].request, orderNo, status: 0, totalAmount: '15998.00' })
    } else expect(path).toBe('/orders/checkout-attempts/' + clientRequestId)
    return ok({ clientRequestId, state, orderNo: state === 'COMMIT' ? orderNo : null })
  })
  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await submit.click()
  await expect(page.getByText(/暂未确认下单结果/)).toBeVisible()
  await page.reload()
  await expect(page.getByText('重试上次提交', { exact: true })).toBeVisible()
  expect(issues[1]).toEqual(issues[0])
  await page.getByText('关闭未受理请求').click()
  await expect(page.getByText(/本次请求已终止/)).toBeVisible()
  expect(await storage()).toBeNull()
  expect(posts).toHaveLength(0)
  await submit.click()
  await expect(page.getByText(/订单处理中/)).toBeVisible()
  expect(issues[2].issueNonce).not.toBe(issues[0].issueNonce)
  expect(posts).toEqual([{ ...issues[2].request, clientRequestId }])
  expect(cleanups).toBe(0)
  state = 'COMMIT'
  await page.getByText('查询上次订单').click()
  await page.waitForURL('**/payment/ORDER-1')
  expect(cleanups).toBe(1)
  expect(posts).toHaveLength(1)
})
