import { test, expect } from '@playwright/test'

test('merchant can delete a review and see refresh failure without an unhandled rejection', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let listRequests = 0
  const pageErrors: string[] = []
  page.on('pageerror', error => pageErrors.push(error.message))
  await page.route('**/api/v1/admin/merchant/reviews*', async route => {
    listRequests += 1
    if (listRequests > 1) {
      await route.fulfill({ status: 500, contentType: 'application/json', body: '{"code":500}' })
      return
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [{ id: 42, content: 'Review to remove', rating: 5, createdAt: '2026-01-01', spuId: 7, username: 'buyer' }], total: 1, current: 1, size: 10 } })
    })
  })
  await page.route('**/api/v1/admin/merchant/reviews/42', route => route.fulfill({ status: 200, contentType: 'application/json', body: '{"code":200}' }))

  await page.goto('/merchant/reviews')
  await page.getByRole('button', { name: '删除' }).click()
  await page.getByRole('button', { name: '确定' }).click()

  await expect(page.getByText('删除成功', { exact: true })).toBeVisible()
  await expect(page.getByText(/刷新|加载.*失败/)).toBeVisible()
  expect(pageErrors).toEqual([])
})

test('merchant reviews page should use merchant review endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let merchantEndpointHit = false
  await page.route('**/api/v1/admin/merchant/reviews*', async (route) => {
    merchantEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.goto('/merchant/reviews')
  await page.waitForTimeout(300)

  expect(merchantEndpointHit).toBeTruthy()
  await expect(page.locator('.section-label')).toHaveText('评论管理')
})
