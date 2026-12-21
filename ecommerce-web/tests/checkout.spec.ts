import { test, expect } from '@playwright/test'
import { MOCK_CART_ITEMS } from './mocks/data'

const MOCK_ADDRESSES = [
  {
    id: 1,
    receiverName: 'TestUser',
    receiverPhone: '13800001111',
    province: '北京市',
    city: '北京市',
    district: '朝阳区',
    detail: '测试地址 1 号',
    isDefault: true
  }
]

test.describe('PC Checkout', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'testuser', url: baseURL! }
    ])
    await page.route('**/api/v1/cart', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: MOCK_CART_ITEMS })
      })
    })
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({
      json: { code: 200, data: [] },
    }))
    await page.route('**/api/v1/users/addresses**', async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_ADDRESSES })
        })
      } else {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: { ...MOCK_ADDRESSES[0], id: 2, isDefault: false } })
        })
      }
    })
    await page.route('**/api/v1/orders', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { id: 1, orderNo: '202605101200000001', status: 0, totalAmount: '15998.00' } })
      })
    })
    await page.route('**/api/v1/orders/no/202605101200000001/cart-cleanup', route =>
      route.fulfill({ json: { code: 200 } }))
    await page.goto('/checkout')
    await page.waitForTimeout(500)
  })

  test('P0: checkout page shows order summary', async ({ page }) => {
    await expect(page.locator('h1')).toContainText('确认订单')
    await expect(page.getByText('iPhone')).toBeVisible({ timeout: 5000 })
  })

  test('P0: shows default receiver address', async ({ page }) => {
    await expect(page.getByText('收货地址')).toBeVisible()
    await expect(page.locator('.bg-amber-50').getByText('TestUser', { exact: true })).toBeVisible()
    await expect(page.locator('.bg-amber-50').getByText('13800001111')).toBeVisible()
  })

  test('P0: submit order works', async ({ page }) => {
    await page.click('button:has-text("提交订单")')
    await page.waitForURL('**/payment/202605101200000001')
  })

  test('购物车清理返回业务码 503 时保留原订单，重试成功后才进入支付页', async ({ page }) => {
    const orderNo = '202605101200000001'
    const submissions: { clientRequestId: string }[] = []
    const cleanups: unknown[] = []
    await page.route('**/api/v1/orders', route => {
      submissions.push(route.request().postDataJSON())
      return route.fallback()
    })
    await page.route('**/api/v1/orders/checkout/*', route => {
      expect(new URL(route.request().url()).pathname).toBe(`/api/v1/orders/checkout/${submissions[0].clientRequestId}`)
      return route.fulfill({ json: {
        code: 200, data: { ...submissions[0], orderNo, status: 0, totalAmount: '15998.00' },
      } })
    })
    await page.route(`**/api/v1/orders/no/${orderNo}/cart-cleanup`, route => {
      cleanups.push(route.request().postDataJSON())
      return route.fulfill({ json: cleanups.length === 1
        ? { code: 503, message: '购物车更新暂不可用，请重试' } : { code: 200 } })
    })

    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await submit.click()
    await expect(page.getByText(/购物车更新失败/)).toBeVisible()
    await expect(page).toHaveURL('/checkout')
    await expect(submit).toBeDisabled()
    await page.getByRole('button', { name: '查询上次订单' }).click()
    await expect(page).toHaveURL(`/payment/${orderNo}`)
    expect(submissions).toHaveLength(1)
    expect(cleanups).toHaveLength(2)
    expect(cleanups[1]).toEqual(cleanups[0])
  })

  test('清理持续失败时回查购物车，已购商品全部移除后才可确认变价并支付原订单', async ({ page }) => {
    const orderNo = '202605101200000001'
    const submissions: { clientRequestId: string }[] = []
    await page.route('**/api/v1/orders', route => {
      submissions.push(route.request().postDataJSON())
      return route.fallback()
    })
    await page.route('**/api/v1/orders/checkout/*', route => route.fulfill({ json: {
      code: 200, data: { ...submissions[0], orderNo, status: 0, totalAmount: '16000.00' },
    } }))
    let cleanups = 0
    await page.route(`**/api/v1/orders/no/${orderNo}/cart-cleanup`, route => {
      cleanups++
      return route.fulfill({ status: 500 })
    })
    await page.getByRole('button', { name: '提交订单', exact: true }).click()
    const error = page.getByText(/购物车更新失败/)
    await expect(error).toBeVisible()
    const lookup = page.getByRole('button', { name: '查询上次订单' })
    const confirm = page.getByRole('button', { name: '确认金额并去支付' })
    const other = { ...MOCK_CART_ITEMS[0], skuId: '301', checked: false }
    let remaining = [other, { ...MOCK_CART_ITEMS[1], skuId: '201', checked: false }]
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: remaining } }))
    await lookup.click()
    await expect(page.getByRole('alert')).toContainText('¥16000.00')
    await expect(error).toBeVisible()
    await expect(confirm).toHaveCount(0)
    await expect(page.getByRole('link', { name: '核对购物车' })).toHaveAttribute('href', '/cart')
    expect(cleanups).toBe(2)

    remaining = [other]
    await page.route('**/api/v1/cart', route => route.fulfill({ status: 503 }), { times: 1 })
    await lookup.click()
    await expect(page.getByText(/购物车加载失败/)).toBeVisible()
    await expect(error).toBeVisible()
    await expect(confirm).toHaveCount(0)

    const attemptsBeforeRecovery = cleanups
    await lookup.click()
    await expect(confirm).toBeEnabled()
    expect(cleanups).toBe(attemptsBeforeRecovery)
    await expect(page).toHaveURL('/checkout')
    await confirm.click()
    await expect(page).toHaveURL(`/payment/${orderNo}`)
    expect(submissions).toHaveLength(1)
    expect(await page.evaluate(() => sessionStorage.getItem('pending-checkout:testuser'))).toBeNull()
  })

  test('P1: not logged in redirects', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto('/checkout')
    await page.waitForTimeout(500)
    await expect(page.getByText('请先登录').first()).toBeVisible({ timeout: 3000 })
  })
})
