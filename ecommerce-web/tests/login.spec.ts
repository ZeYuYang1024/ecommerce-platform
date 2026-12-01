import { test, expect } from '@playwright/test'

test.describe('PC Login', () => {

  test.beforeEach(async ({ page }) => {
    await page.route('**/api/v1/auth/login', async (route, req) => {
      const body = JSON.parse(req.postData() || '{}')
      if (body.username === 'testuser' && body.password === '123456') {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: { token: 'mock-token', userId: 1, username: 'testuser' } })
        })
      } else {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 10001003, message: '密码错误' })
        })
      }
    })
    await page.goto('/login')
  })

  test('P1: login success redirects to home', async ({ page }) => {
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(new URL('/', page.url()).href)
  })

  test('login returns to a safe same-site intended destination', async ({ page }) => {
    await page.goto('/login?returnTo=%2Fuser%2Forders%3Fpage%3D2')
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(/\/user\/orders\?page=2$/)
  })

  test('login rejects external intended destinations', async ({ page }) => {
    await page.goto('/login?returnTo=https%3A%2F%2Fevil.example')
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(new URL('/', page.url()).href)
  })

  test('P1: login shows register link', async ({ page }) => {
    await expect(page.locator('a:has-text("立即注册")')).toBeVisible()
  })

  test('P1: register link navigates', async ({ page }) => {
    await page.click('a:has-text("立即注册")')
    await page.waitForURL('**/register')
  })
})
