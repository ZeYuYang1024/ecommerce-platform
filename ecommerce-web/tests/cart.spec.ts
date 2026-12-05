import { test, expect } from '@playwright/test'
import { MOCK_CART_ITEMS } from './mocks/data'

test.describe('PC Cart', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'testuser', url: baseURL! }
    ])
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: MOCK_CART_ITEMS } }))
    await page.goto('/cart')
  })

  test('P0: cart shows items', async ({ page }) => {
    await expect(page.locator('text=iPhone')).toBeVisible({ timeout: 5000 })
  })

  test('P0: checkout button navigates', async ({ page }) => {
    await page.route('**/api/v1/users/addresses', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.getByRole('button', { name: '去结算' }).click()
    await expect(page).toHaveURL(/\/checkout$/)
    await expect(page.getByRole('heading', { name: '确认订单' })).toBeVisible()
  })

  test('返回购物车后，迟到的旧查询不能覆盖新查询失败', async ({ page }) => {
    await page.route('**/api/v1/users/addresses', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
    const checkout = page.getByRole('button', { name: '去结算' })
    await expect(checkout).toBeEnabled()
    let releaseOld!: () => void
    const oldCart = new Promise<void>(resolve => { releaseOld = resolve })
    let queries = 0
    await page.route('**/api/v1/cart', async route => {
      if (++queries === 1) await oldCart
      else if (queries === 2) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: MOCK_CART_ITEMS } })
    })

    const [oldRequest] = await Promise.all([
      page.waitForRequest('**/api/v1/cart'),
      checkout.click(),
    ])
    const retry = page.getByRole('button', { name: '重试', exact: true })
    try {
      await page.goBack()
      await expect(retry).toBeVisible()
      await expect(checkout).toHaveCount(0)
    } finally {
      releaseOld()
    }
    await (await oldRequest.response())?.finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(retry).toBeVisible()
    await expect(checkout).toHaveCount(0)
    await retry.click()
    await expect(checkout).toBeEnabled()
  })

  test('P0: can remove item', async ({ page }) => {
    let removed = false
    const [firstItem, otherItem] = MOCK_CART_ITEMS
    await page.route('**/api/v1/cart/items/' + firstItem.skuId, route => {
      expect(route.request().method()).toBe('DELETE')
      removed = true
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: removed ? [otherItem] : MOCK_CART_ITEMS }
    }))
    await expect(page.getByText(firstItem.name)).toBeVisible()
    await page.locator('button').filter({ has: page.locator('svg path[d^="M19 7l"]') }).first().click()
    await expect(page.getByText(firstItem.name)).toHaveCount(0)
    await expect(page.getByText(otherItem.name)).toBeVisible()
    expect(removed).toBe(true)
  })

  test('rapid quantity clicks apply in order and rejected updates are visible', async ({ page }) => {
    const item = { skuId: 11, spuId: 12, name: '测试商品', quantity: 1, price: 12, checked: true }
    let available = true
    const adjustments: number[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: available ? [item] : [] },
    }))
    await page.route('**/api/v1/cart/items/11/quantity-adjustment', async route => {
      if (!available) {
        await route.fulfill({ json: { code: 35010001, message: '购物车商品不存在' } })
        return
      }
      const { delta } = route.request().postDataJSON()
      adjustments.push(delta)
      await new Promise(resolve => setTimeout(resolve, 200))
      item.quantity += delta
      await route.fulfill({ json: { code: 200 } })
    })
    await page.reload()
    await expect(page.getByText(item.name)).toBeVisible()
    const plus = page.getByRole('button', { name: '+', exact: true })
    await plus.dblclick()
    await expect(page.getByText('¥36.00', { exact: true }).first()).toBeVisible()
    expect(adjustments).toEqual([1, 1])

    available = false
    await plus.click()
    await expect(page.getByText('购物车是空的')).toBeVisible()
    await expect(page.getByRole('alert')).toHaveText('购物车商品不存在')
  })

  test('P1: not logged in shows login prompt', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto('/cart')
    await expect(page.locator('text=请先登录后查看购物车')).toBeVisible({ timeout: 3000 })
  })
})
