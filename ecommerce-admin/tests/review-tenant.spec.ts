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
    if (listRequests === 2) {
      await route.fulfill({ json: { code: 500, message: '评论列表暂不可用' } })
      return
    }
    if (listRequests === 3) {
      await route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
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
  const error = page.getByRole('alert').filter({ hasText: '刷新评论列表失败' })
  await expect(error).toContainText('删除成功，但刷新评论列表失败：评论列表暂不可用')
  await expect(page.getByText('Review to remove')).toHaveCount(0)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-pagination__total')).toContainText('0')
  expect(listRequests).toBe(3)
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

for (const merchant of [false, true]) {
  test(`${merchant ? '商家' : '平台'}评论列表只采纳当前页，查询失败后保留页码和页大小`, async ({ page }) => {
    await page.addInitScript(merchant => {
      localStorage.setItem('token', 'mock-token')
      if (merchant) localStorage.setItem('type', 'merchant')
    }, merchant)
    const path = merchant ? '/merchant/reviews' : '/reviews'
    const endpoint = `/api/v1/admin${path}`
    const release = new Map<string, () => void>()
    const pending = new Map(['2', '3', '4'].map(number => [number, new Promise<void>(resolve => {
      release.set(number, resolve)
    })]))
    const queries: Record<string, string>[] = []
    await page.route(`**${endpoint}?*`, async route => {
      const query = Object.fromEntries(new URL(route.request().url()).searchParams)
      const firstRequestForPage = !queries.some(previous => previous.page === query.page)
      queries.push(query)
      if (firstRequestForPage) await pending.get(query.page)
      if (query.page === '3' || (query.page === '4' && firstRequestForPage)) {
        return route.fulfill({ status: 503, json: { message: `第 ${query.page} 页不可用` } })
      }
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: query.page, content: `第 ${query.page} 页评论`, rating: 5 }],
        total: query.page === '2' ? 22 : 105,
      } } })
    })

    const matchesPage = (url: string, number: string) => {
      const { pathname, searchParams } = new URL(url)
      return pathname === endpoint && searchParams.get('page') === number
    }
    async function finish(number: string) {
      const response = page.waitForResponse(response => matchesPage(response.url(), number))
      release.get(number)!()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    }

    try {
      await page.goto(path)
      await expect(page.getByText('第 1 页评论', { exact: true })).toBeVisible()
      const resized = page.waitForResponse(response => new URL(response.url()).pathname === endpoint
        && new URL(response.url()).searchParams.get('size') === '20')
      await page.locator('.el-pagination__sizes .el-select').click()
      await page.getByRole('option', { name: /20/ }).click()
      await resized
      const pager = page.locator('.el-pager')
      for (const number of ['2', '3', '4']) {
        const requested = page.waitForRequest(request => matchesPage(request.url(), number))
        await pager.getByText(number, { exact: true }).click()
        await requested
      }

      const loading = page.locator('.el-table .el-loading-mask')
      const error = page.getByRole('alert').filter({ hasText: '加载评论列表失败' })
      await finish('3')
      await expect(loading).toBeVisible()
      await expect(loading).not.toHaveClass(/el-loading-fade-leave-active/)
      await expect(error).toHaveCount(0)
      await expect(page.getByText('第 1 页评论', { exact: true })).toHaveCount(0)

      await finish('4')
      await expect(error).toContainText('第 4 页不可用')
      await page.getByRole('button', { name: '重试', exact: true }).click()
      await expect(page.getByText('第 4 页评论', { exact: true })).toBeVisible()

      await finish('2')
      await expect(page.getByText('第 4 页评论', { exact: true })).toBeVisible()
      await expect(page.getByText('第 2 页评论', { exact: true })).toHaveCount(0)
      await expect(error).toHaveCount(0)
      await expect(pager.locator('.is-active')).toHaveText('4')
      await expect(page.locator('.el-pagination__total')).toContainText('105')
      expect(queries).toEqual([
        { page: '1', size: '10' },
        ...['1', '2', '3', '4', '4'].map(page => ({ page, size: '20' })),
      ])
    } finally {
      for (const finish of release.values()) finish()
    }
  })
}
