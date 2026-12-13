import { test, expect } from '@playwright/test'
import { MOCK_PRODUCTS } from './mocks/data'

test.describe('PC Home', () => {

  test.beforeEach(async ({ page }) => {
    await page.route('**/api/v1/products*', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: MOCK_PRODUCTS })
      })
    })
    await page.goto('/')
  })

  test('P0: home page loads with product grid', async ({ page }) => {
    await expect(page.locator('h1')).toContainText('品质好物')
  })

  test('375px 下商城导航、购物车和登录入口均可操作', async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
    const header = page.getByRole('banner')
    const nav = header.getByRole('navigation', { name: '商城导航' })
    for (const name of ['全部商品', '分类', '智能客服', '购物车', '登录']) {
      const link = header.getByRole('link', { name, exact: true })
      await expect(link).toBeInViewport({ ratio: 1 })
      await link.click({ trial: true })
    }
    await nav.getByRole('link', { name: '分类' }).click()
    await expect(page.getByRole('heading', { name: '商品分类' })).toBeVisible()
    await nav.getByRole('link', { name: '智能客服' }).click()
    await expect(page.getByRole('heading', { name: '智能客服助手' })).toBeVisible()
  })

  test('P0: search box exists and works', async ({ page }) => {
    await page.fill('input[placeholder="搜索商品..."]', 'iPhone')
    await page.click('button:has-text("搜索")')
    await page.waitForURL('**/search?keyword=iPhone**')
  })

  test('P1: product cards are clickable', async ({ page }) => {
    const card = page.locator('a[href^="/products/"]').first()
    await expect(card).toBeVisible()
    await card.click()
    await page.waitForURL('**/products/*')
  })

  test('P1: "查看全部" link navigates to products', async ({ page }) => {
    await page.click('a:has-text("查看全部")')
    await page.waitForURL('**/products')
  })
})
