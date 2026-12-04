import { test, expect } from '@playwright/test'

test('merchant can delete a review and see a business failure on refresh', async ({ page }) => {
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
      await route.fulfill({ json: { code: 500, message: '评论列表暂不可用' } })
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
  await expect(page.getByText('删除成功，但刷新评论列表失败：评论列表暂不可用')).toBeVisible()
  expect(pageErrors).toEqual([])
})

test('platform shows a rejected review deletion without reporting success or refreshing', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let listRequests = 0
  await page.route('**/api/v1/admin/reviews?*', route => {
    listRequests += 1
    return route.fulfill({ json: { code: 200, data: {
      records: [{ id: 42, content: '待审核评论', rating: 5, createdAt: '2026-01-01', spuId: 7, username: 'buyer' }],
      total: 1,
    } } })
  })
  await page.route('**/api/v1/admin/reviews/42', route => route.fulfill({
    json: { code: 403, message: '当前评论不可删除' }
  }))

  await page.goto('/reviews')
  await page.getByRole('button', { name: '删除' }).click()
  await page.getByRole('button', { name: '确定' }).click()

  await expect(page.getByText('当前评论不可删除')).toBeVisible()
  await expect(page.getByText('删除成功', { exact: true })).toHaveCount(0)
  await expect(page.getByText('待审核评论')).toBeVisible()
  expect(listRequests).toBe(1)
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
