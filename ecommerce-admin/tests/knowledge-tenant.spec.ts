import { test, expect } from '@playwright/test'

test('merchant knowledge page should render merchant documents from merchant endpoints', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let documentEndpointHit = false
  let categoryEndpointHit = false

  await page.route('**/api/v1/admin/merchant/knowledge/documents*', async (route) => {
    documentEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 200,
        data: {
          records: [
            {
              id: 1,
              title: '商家发货 FAQ',
              categoryId: 9,
              categoryName: '发货',
              status: 'published',
              chunkCount: 2,
              updateTime: '2026-05-16 10:00:00'
            }
          ],
          total: 1,
          current: 1,
          size: 20
        }
      })
    })
  })

  await page.route('**/api/v1/admin/merchant/knowledge/categories*', async (route) => {
    categoryEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: [{ id: 9, name: '发货' }] })
    })
  })

  await page.goto('/merchant/knowledge')

  await expect.poll(() => documentEndpointHit).toBeTruthy()
  await expect.poll(() => categoryEndpointHit).toBeTruthy()
  await expect(page.getByText('商家发货 FAQ')).toBeVisible()
  await expect(page.getByText('发货', { exact: true }).first()).toBeVisible()
})

test('merchant knowledge page should show merchant empty state copy', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  await page.route('**/api/v1/admin/merchant/knowledge/documents*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 20 } })
    })
  })

  await page.route('**/api/v1/admin/merchant/knowledge/categories*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: [] })
    })
  })

  await page.goto('/merchant/knowledge')

  await expect(page.getByText('暂无知识文档，新建后即可用于商家问答')).toBeVisible()
})

test('商家文档切换分类和状态均回到第一页，迟到结果不能覆盖失败状态', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
  })
  const documents = (url: URL) => url.pathname === '/api/v1/admin/merchant/knowledge/documents'
  await page.route('**/api/v1/admin/merchant/knowledge/categories', route => route.fulfill({ json: {
    code: 200, data: [{ id: 9, name: '发货文档' }],
  } }))
  const queries: Record<string, string>[] = []
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  let draftAttempts = 0
  await page.route(documents, async route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(params)
    if (params.status === 'draft' && ++draftAttempts === 1) {
      return route.fulfill({ json: { code: 503, message: '文档筛选暂不可用' } })
    }
    const categoryPage = params.categoryId && !params.status && params.page === '2'
    if (categoryPage) await delayed
    const title = params.status === 'draft' ? '重试后的草稿' : `第 ${params.page} 页${params.categoryId ? '分类' : '全部'}文档`
    return route.fulfill({ json: { code: 200, data: {
      records: [{ id: 1, title, status: params.status || 'published' }], total: categoryPage ? 85 : 21,
    } } })
  })

  try {
    await page.goto('/merchant/knowledge')
    const next = page.locator('.btn-next')
    await expect(page.getByText('第 1 页全部文档')).toBeVisible()
    await next.click()
    await expect(page.getByText('第 2 页全部文档')).toBeVisible()
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toBeVisible()

    await page.locator('.filter-row .el-select').first().click()
    await page.getByRole('option', { name: '发货文档' }).click()
    await expect(page.getByText('第 1 页分类文档')).toBeVisible()

    const categoryPage2 = (url: string) => {
      const parsed = new URL(url)
      return documents(parsed) && parsed.searchParams.get('page') === '2' && !parsed.searchParams.has('status')
    }
    const pending = page.waitForRequest(request => categoryPage2(request.url()))
    await next.click()
    await pending
    await expect(page.locator('.el-loading-mask:not(.el-loading-fade-leave-active)')).toBeVisible()
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
    await page.locator('.filter-row .el-select').last().click()
    await page.getByRole('option', { name: '草稿' }).click()
    const error = page.getByRole('alert')
    await expect(error).toHaveText('文档筛选暂不可用')

    const completed = page.waitForResponse(response => categoryPage2(response.url()))
    release()
    await (await completed).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(error).toHaveText('文档筛选暂不可用')
    for (const action of ['编辑', '重新索引', '删除']) {
      await expect(page.getByRole('button', { name: action, exact: true })).toHaveCount(0)
    }
    await expect(page.locator('.el-pagination__total')).toHaveCount(0)
    await page.getByRole('button', { name: '重试', exact: true }).click()
    await expect(page.getByText('重试后的草稿')).toBeVisible()
    await expect(error).toHaveCount(0)
    await expect(page.locator('.el-pagination__total')).toContainText('21')
    expect(queries).toEqual([
      { page: '1', size: '20' },
      { page: '2', size: '20' },
      { page: '1', size: '20', categoryId: '9' },
      { page: '2', size: '20', categoryId: '9' },
      ...[1, 2].map(() => ({ page: '1', size: '20', categoryId: '9', status: 'draft' })),
    ])
  } finally {
    release()
  }
})
