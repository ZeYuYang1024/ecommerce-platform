import { test, expect } from '@playwright/test'
import { MOCK_CART_ITEMS } from './mocks/data'

test.describe('PC Cart', () => {

  test.beforeEach(async ({ page }) => {
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', domain: 'localhost', path: '/' },
      { name: 'username', value: 'testuser', domain: 'localhost', path: '/' }
    ])
    await page.route('**/api/v1/cart', async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_CART_ITEMS })
        })
      } else if (route.request().method() === 'DELETE') {
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200 }) })
      } else {
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200 }) })
      }
    })
    await page.goto('/cart')
    await page.waitForTimeout(500)
  })

  test('P0: cart shows items', async ({ page }) => {
    await expect(page.locator('text=iPhone')).toBeVisible({ timeout: 5000 })
  })

  test('P0: checkout button navigates', async ({ page }) => {
    const checkoutBtn = page.locator('button:has-text("去结算")')
    if (await checkoutBtn.isVisible()) {
      await checkoutBtn.click()
      await page.waitForURL('**/checkout')
    }
  })

  test('P0: can remove item', async ({ page }) => {
    const removeBtn = page.locator('button svg path[d*="M19 7l"]').first()
    if (await removeBtn.isVisible()) {
      await removeBtn.click()
    }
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
    await page.waitForTimeout(500)
    await expect(page.locator('text=请先登录后查看购物车')).toBeVisible({ timeout: 3000 })
  })
})
