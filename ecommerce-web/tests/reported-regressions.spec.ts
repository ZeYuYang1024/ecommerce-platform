import { expect, test } from '@playwright/test'
import { MOCK_ORDERS } from './mocks/data'

test('分类加载失败显示错误并可重试', async ({ page }) => {
  let attempts = 0
  await page.route('**/api/v1/categories', route => {
    attempts++
    return attempts === 1
      ? route.fulfill({ status: 503, json: { code: 500, message: '分类服务不可用' } })
      : route.fulfill({ json: { code: 200, data: [{ id: '1', name: '重试分类' }] } })
  })
  await page.goto('/categories')
  await expect(page.getByRole('alert')).toContainText('分类服务不可用')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('link', { name: '重试分类' })).toBeVisible()
  expect(attempts).toBe(2)
})

test('订单详情响应按路由 id 更新且旧响应不能覆盖新订单', async ({ page }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', domain: 'localhost', path: '/' }])
  const first = { ...MOCK_ORDERS[0], orderNo: 'ROUTE-ORDER-1', items: [] }
  const second = { ...MOCK_ORDERS[1], orderNo: 'ROUTE-ORDER-2', items: [] }
  let releaseFirst: (() => Promise<void>) | undefined
  await page.route('**/api/v1/orders/no/*', route => {
    if (route.request().url().endsWith('/ROUTE-ORDER-1')) {
      return new Promise<void>(resolve => { releaseFirst = async () => { await route.fulfill({ json: { code: 200, data: first } }); resolve() } })
    }
    return route.fulfill({ json: { code: 200, data: second } })
  })
  await page.goto('/user/orders/ROUTE-ORDER-1')
  await expect.poll(() => Boolean(releaseFirst)).toBe(true)
  await page.evaluate(() => (document.getElementById('__nuxt') as any).__vue_app__
    .config.globalProperties.$router.push('/user/orders/ROUTE-ORDER-2'))
  await expect(page.getByText('ROUTE-ORDER-2')).toBeVisible()
  await releaseFirst!()
  await expect(page.getByText('ROUTE-ORDER-1')).toHaveCount(0)
  await expect(page.getByText('ROUTE-ORDER-2')).toBeVisible()
})

test('个人资料加载失败显示错误并可重试', async ({ page }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', domain: 'localhost', path: '/' }])
  let attempts = 0
  await page.route('**/api/v1/auth/me', route => {
    attempts++
    return attempts === 1
      ? route.fulfill({ status: 503, json: { code: 500, message: '资料服务不可用' } })
      : route.fulfill({ json: { code: 200, data: { username: '测试用户', phone: '', avatar: '' } } })
  })
  await page.goto('/user/settings')
  await expect(page.getByRole('alert')).toContainText('资料服务不可用')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('heading', { name: '测试用户' })).toBeVisible()
  expect(attempts).toBe(2)
})
