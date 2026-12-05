import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'
import { MOCK_PRODUCTS } from './mocks/data'

const productListPath = /\/api\/v1\/admin\/products(?:\?.*)?$/
const pagedProducts = Array.from({ length: 11 }, (_, index) => ({
  ...MOCK_PRODUCTS[1],
  id: index + 100,
  name: `分页测试商品 ${index + 1}`,
}))

async function mockProductPages(page: Page, products = MOCK_PRODUCTS) {
  await page.route(productListPath, route => {
    const params = new URL(route.request().url()).searchParams
    const current = Number(params.get('page'))
    const size = Number(params.get('size'))
    const keyword = params.get('keyword')
    const status = params.get('status')
    const filtered = products.filter(product => (
      (!keyword || product.name.includes(keyword)) && (!status || product.status === Number(status))
    ))
    return route.fulfill({
      json: { code: 200, data: { current, size, total: filtered.length, records: filtered.slice((current - 1) * size, current * size) } },
    })
  })
}

async function gotoProductList(page: Page) {
  const listResponse = page.waitForResponse((response) => (
    response.request().method() === 'GET'
    && response.url().includes('/api/v1/admin/products')
  ))

  await page.goto('/products')
  await listResponse
}

test.describe('Product List', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
    })

    await mockProductPages(page)

    await page.route('**/api/v1/files/*/url', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: 'https://picsum.photos/200' }),
      })
    })

    await page.route('**/api/v1/admin/products/*/status', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, message: 'success' }),
      })
    })

    await page.route('**/api/v1/admin/products/*', async (route) => {
      if (route.request().method() === 'DELETE') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success' }),
        })
      } else {
        await route.continue()
      }
    })

    await gotoProductList(page)
  })

  test('P0: product list loads with data rows', async ({ page }) => {
    await expect(page.locator('.el-table__body tr')).not.toHaveCount(0)
  })

  test('P0: pagination component is visible', async ({ page }) => {
    await expect(page.locator('.el-pagination')).toBeVisible()
  })

  test('列表与分页先显示，各缩略图独立更新并忽略旧筛选的回包', async ({ page }) => {
    await mockProductPages(page, [
      { ...MOCK_PRODUCTS[0], name: '测试 慢图', mainImage: 'slow-test.jpg' },
      { ...MOCK_PRODUCTS[1], name: '测试 快图', mainImage: 'fast-test.jpg' },
      { ...MOCK_PRODUCTS[2], name: '测试 失败图', mainImage: 'broken-test.jpg' },
      { ...MOCK_PRODUCTS[2], id: 4, name: '另一筛选', mainImage: '/other-test.svg' },
    ])
    let releaseImage!: () => void
    const pending = new Promise<void>(resolve => { releaseImage = resolve })
    const slowImagePath = '**/api/v1/files/slow-test.jpg/url'
    await page.route(slowImagePath, async route => {
      await pending
      return route.fulfill({ json: { code: 200, data: '/slow-test.svg' } })
    })
    await page.route('**/api/v1/files/fast-test.jpg/url', route => route.fulfill({
      json: { code: 200, data: '/fast-test.svg' },
    }))
    await page.route('**/api/v1/files/broken-test.jpg/url', route => route.fulfill({ status: 503 }))
    let slowPreviews = 0
    await page.route('**/*-test.svg', route => {
      if (route.request().url().endsWith('/slow-test.svg')) slowPreviews++
      return route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg"/>' })
    })

    const search = page.getByPlaceholder('搜索商品...')
    const row = (name: string) => page.getByRole('row').filter({ hasText: name })
    try {
      const slowRequest = page.waitForRequest(slowImagePath)
      const failedImage = page.waitForResponse('**/api/v1/files/broken-test.jpg/url')
      await search.fill('测试')
      await search.press('Enter')
      await slowRequest
      await (await failedImage).finished()
      await expect(page.locator('.product-name')).toHaveCount(3)
      await expect(page.locator('.el-pagination__total')).toContainText('3')
      await expect(page.locator('.el-loading-mask')).toHaveCount(0)
      await expect(row('测试 慢图').locator('.thumb-empty')).toBeVisible()
      await expect(row('测试 快图').locator('.thumb')).toHaveCSS('background-image', /fast-test\.svg/)
      await expect(row('测试 失败图').locator('.thumb-empty')).toBeVisible()

      await search.fill('另一筛选')
      await search.press('Enter')
      await expect(page.locator('.product-name')).toHaveText(['另一筛选'])
      const slowResponse = page.waitForResponse(slowImagePath)
      releaseImage()
      await (await slowResponse).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.locator('.product-name')).toHaveText(['另一筛选'])
      await expect(row('另一筛选').locator('.thumb')).toHaveCSS('background-image', /other-test\.svg/)
      expect(slowPreviews).toBe(0)
    } finally {
      releaseImage()
    }
  })

  for (const { label, failure } of [
    { label: 'HTTP failure', failure: { status: 503, json: { message: '服务不可用' } } },
    { label: 'business failure', failure: { json: { code: 500, message: '查询失败' } } },
  ]) {
    test(`retries the submitted filters and page after a ${label}`, async ({ page }) => {
      await mockProductPages(page, pagedProducts)
      const search = page.getByPlaceholder('搜索商品...')
      await search.fill('分页测试商品')
      await page.locator('.toolbar-left .el-select').click()
      await page.getByRole('option', { name: '下架' }).click()
      await expect(page.locator('.product-name')).toHaveCount(10)

      const expectedQuery = { keyword: '分页测试商品', status: '0', page: '2', size: '10' }
      await page.route(productListPath, route => {
        expect(Object.fromEntries(new URL(route.request().url()).searchParams)).toEqual(expectedQuery)
        return route.fulfill(failure)
      }, { times: 1 })
      await page.getByRole('button', { name: '下一页' }).click()
      await expect(page.getByRole('alert')).toHaveText('商品列表加载失败')

      await search.fill('尚未提交的关键词')
      const retry = page.waitForRequest(productListPath)
      await page.getByRole('button', { name: '重试' }).click()
      expect(Object.fromEntries(new URL((await retry).url()).searchParams)).toEqual(expectedQuery)
      await expect(page.locator('.product-name')).toHaveText([pagedProducts[10].name])
      await expect(page.locator('.el-pagination__jump input')).toHaveValue('2')
      await expect(page.getByRole('alert')).toHaveCount(0)
    })
  }

  test('keeps the newer results when a superseded request fails', async ({ page }) => {
    const olderQuery = (url: URL) => productListPath.test(url.href) && url.searchParams.get('keyword') === 'iPhone'
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    await page.route(olderQuery, async route => {
      await pending
      await route.fulfill({ status: 503, json: { message: '服务不可用' } })
    })

    const search = page.getByPlaceholder('搜索商品...')
    const olderRequest = page.waitForRequest(request => olderQuery(new URL(request.url())))
    const olderResponse = page.waitForResponse(response => olderQuery(new URL(response.url())))
    try {
      await search.fill('iPhone')
      await search.press('Enter')
      await olderRequest
      await search.fill('AirPods')
      await search.press('Enter')
      await expect(page.locator('.product-name')).toHaveText(['AirPods Pro'])
    } finally {
      release()
    }
    await (await olderResponse).finished()
    await expect(page.locator('.product-name')).toHaveText(['AirPods Pro'])
    await expect(page.getByRole('alert')).toHaveCount(0)
  })

  test('P0: redirects to /login when no token', async ({ page }) => {
    await page.addInitScript(() => localStorage.clear())
    await page.goto('/products')
    await page.reload()
    await page.waitForURL('**/login', { timeout: 5000 })
  })

  test('P0: search by typing Enter triggers data refresh', async ({ page }) => {
    await page.route('**/api/v1/admin/products*', async (route, req) => {
      const url = new URL(req.url())
      const keyword = url.searchParams.get('keyword')
      let filtered = [...MOCK_PRODUCTS]

      if (keyword) {
        filtered = filtered.filter((product) => product.name.includes(keyword))
      }

      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          message: 'success',
          data: {
            current: 1,
            size: 10,
            total: filtered.length,
            pages: 1,
            records: filtered,
          },
        }),
      })
    })

    const searchInput = page.locator('.toolbar-left .el-input input')
    await searchInput.fill('iPhone')
    await page.keyboard.press('Enter')
    await page.waitForTimeout(500)

    const rows = page.locator('.el-table__body tr')
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('iPhone')
  })

  test('P0: clear search restores full list', async ({ page }) => {
    const searchInput = page.locator('.toolbar-left .el-input input')
    await searchInput.fill('iPhone')
    await page.click('.el-input__clear')
    await page.waitForTimeout(500)

    const rows = page.locator('.el-table__body tr')
    await expect(rows).toHaveCount(MOCK_PRODUCTS.length)
  })

  test('P1: status select filters products', async ({ page }) => {
    await page.locator('.toolbar-left .el-select').first().click()
    await page.locator('.el-select-dropdown__item').first().click()
    await page.waitForTimeout(300)

    const rows = page.locator('.el-table__body tr')
    const count = await rows.count()
    expect(count).toBeLessThanOrEqual(MOCK_PRODUCTS.length)
  })

  test('P1: status toggle switch works', async ({ page }) => {
    await page.locator('.el-switch').first().click()
    await page.waitForTimeout(300)
  })

  test('shows why publishing was rejected and only disables the updating switch', async ({ page }) => {
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    await page.route('**/api/v1/admin/products/2/status', async route => {
      await pending
      await route.fulfill({ json: { code: 20010013, message: '商家当前不可销售商品' } })
    })

    const blockedRow = page.getByRole('row').filter({ hasText: 'AirPods Pro' })
    const blockedSwitch = blockedRow.getByRole('switch')
    const otherSwitch = page.getByRole('row').filter({ hasText: 'iPhone 15' }).getByRole('switch')
    const request = page.waitForRequest('**/api/v1/admin/products/2/status')
    await blockedRow.locator('.el-switch').click()
    try {
      expect((await request).postDataJSON()).toEqual({ status: 1 })
      await expect(blockedSwitch).toBeDisabled()
      await expect(otherSwitch).toBeEnabled()
    } finally {
      release()
    }

    await expect(page.getByText('商家当前不可销售商品')).toBeVisible()
    await expect(blockedSwitch).toBeEnabled()
    await expect(blockedSwitch).not.toBeChecked()
  })

  test('P1: product name is a clickable link', async ({ page }) => {
    const nameLink = page.locator('.el-table__body a').first()
    await expect(nameLink).toBeVisible()
    const href = await nameLink.getAttribute('href')
    expect(href).toContain('/products/')
  })

  test('P1: clicking product name navigates to detail', async ({ page }) => {
    await page.locator('.el-table__body a').first().click()
    await page.waitForURL('**/products/*')
    expect(page.url()).not.toContain('/edit')
  })

  test('P1: view button navigates to detail', async ({ page }) => {
    const firstRowActions = page.locator('.actions').first()
    await firstRowActions.locator('.el-button').nth(0).click()
    await page.waitForURL('**/products/*')
  })

  test('P1: edit button navigates to edit page', async ({ page }) => {
    const firstRowActions = page.locator('.actions').first()
    await firstRowActions.locator('.el-button').nth(1).click()
    await page.waitForURL('**/products/*/edit')
  })

  test('P1: delete popconfirm shows on click', async ({ page }) => {
    const firstRowActions = page.locator('.actions').first()
    await firstRowActions.locator('.el-button').nth(2).click()
    await expect(page.locator('.el-popconfirm')).toBeVisible()
  })

  test('P1: cancel delete does nothing', async ({ page }) => {
    const rowCountBefore = await page.locator('.el-table__body tr').count()
    const firstRowActions = page.locator('.actions').first()

    await firstRowActions.locator('.el-button').nth(2).click()
    await page.locator('.el-popconfirm__action .el-button:not(.el-button--primary)').first().click()
    await page.waitForTimeout(300)

    const rowCountAfter = await page.locator('.el-table__body tr').count()
    expect(rowCountAfter).toBe(rowCountBefore)
  })

  test('rejected deletion stays on the same page and confirmed deletion returns to the last page', async ({ page }) => {
    const products = [...pagedProducts]
    await mockProductPages(page, products)
    await gotoProductList(page)
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(page.locator('.product-name')).toHaveText([products[10].name])

    const listRequests: string[] = []
    page.on('request', request => {
      if (productListPath.test(request.url())) listRequests.push(new URL(request.url()).searchParams.get('page')!)
    })

    const deletedProductPath = `**/api/v1/admin/products/${products[10].id}`
    await page.route(deletedProductPath, route => route.fulfill({
      json: { code: 500, message: '商品仍有关联记录' },
    }), { times: 1 })

    const deleteButton = page.getByRole('button', { name: '删除', exact: true })
    const confirmButton = page.locator('.el-popconfirm__action .el-button--primary')
    await deleteButton.click()
    await confirmButton.click()
    await expect(page.getByText('商品仍有关联记录')).toBeVisible()
    await expect(page.locator('.el-pagination__jump input')).toHaveValue('2')
    await expect(page.locator('.product-name')).toHaveText([products[10].name])
    expect(listRequests).toEqual([])

    let finishDelete!: () => void
    const pending = new Promise<void>(resolve => { finishDelete = resolve })
    await page.route(deletedProductPath, async route => {
      await pending
      products.pop()
      await route.fulfill({ json: { code: 200 } })
    })

    const deleteRequest = page.waitForRequest(deletedProductPath)
    await deleteButton.click()
    await confirmButton.click()
    try {
      expect((await deleteRequest).method()).toBe('DELETE')
      await expect(deleteButton).toBeDisabled()
      expect(listRequests).toEqual([])
    } finally {
      finishDelete()
    }

    await expect(page.locator('.product-name')).toHaveText(pagedProducts.slice(0, -1).map(product => product.name))
    await expect(page.locator('.el-pagination__jump input')).toHaveValue('1')
  })

  test('P1: create button navigates to product create', async ({ page }) => {
    await page.locator('.toolbar > .el-button').click()
    await page.waitForURL('**/products/create')
  })

  test('P2: search keyword is bound to input', async ({ page }) => {
    const searchInput = page.locator('.toolbar-left .el-input input')
    await searchInput.fill('test-keyword')
    await expect(searchInput).toHaveValue('test-keyword')
    await page.click('.el-input__clear')
    await expect(searchInput).toHaveValue('')
  })

  test('P2: product without image shows placeholder', async ({ page }) => {
    await expect(page.locator('.thumb-empty').first()).toBeVisible()
  })

  test('P2: product list resolves object-name images to real preview URLs', async ({ page }) => {
    await expect(page.locator('.thumb').first()).toHaveCSS('background-image', /picsum\.photos\/200/)
  })

  test('P2: pagination shows correct total', async ({ page }) => {
    await expect(page.locator('.el-pagination')).toContainText(String(MOCK_PRODUCTS.length))
  })
})

for (const { label, failure } of [
  { label: '文件服务请求失败', failure: { status: 503, json: { code: 503 } } },
  { label: '文件服务返回空 URL', failure: { json: { code: 200, data: '' } } },
]) {
  test(`${label}后商品详情重试，同一图片成功后复用 URL`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    const product = { ...MOCK_PRODUCTS[0], images: '' }
    const previewUrl = '/test-product-preview.png'
    await page.route('**/api/v1/admin/products?*', route => route.fulfill({
      json: { code: 200, data: { records: [product], total: 1 } },
    }))
    await page.route(`**/api/v1/admin/products/${product.id}`, route => route.fulfill({
      json: { code: 200, data: { spu: product, skus: [] } },
    }))
    await page.route(`**${previewUrl}`, route => route.fulfill({
      contentType: 'image/png',
      body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ioAAAAASUVORK5CYII=', 'base64'),
    }))
    let imageRequests = 0
    await page.route(`**/api/v1/files/${product.mainImage}/url`, route => route.fulfill(
      ++imageRequests === 1 ? failure : { json: { code: 200, data: previewUrl } },
    ))

    const firstImage = page.waitForResponse(`**/api/v1/files/${product.mainImage}/url`)
    await page.goto('/products')
    await (await firstImage).finished()
    await expect(page.locator('.thumb-empty')).toBeVisible()
    await page.getByRole('link', { name: product.name }).click()
    await expect(page.locator('img.main-image')).toHaveAttribute('src', previewUrl)
    await page.getByRole('button', { name: '返回商品列表' }).click()
    await expect(page.locator('.thumb')).toHaveCSS('background-image', /test-product-preview\.png/)
    expect(imageRequests).toBe(2)
  })
}

test('真实网关商品目录在缩略图签名等待期间显示列表和总数 @live', async ({ page }) => {
  await signInAdmin(page)
  let releaseImages!: () => void
  const pending = new Promise<void>(resolve => { releaseImages = resolve })
  const imagePath = '**/api/v1/files/*/url'
  await page.route(imagePath, async route => {
    await pending
    await route.continue()
  })

  try {
    const response = page.waitForResponse(productListPath)
    const imageRequest = page.waitForRequest(imagePath)
    await page.goto('/products')
    const listing = await gatewayData<{ total: string; records: { name: string }[] }>(await response)
    expect(listing.records.length).toBeGreaterThan(0)
    await imageRequest
    await expect(page.locator('.product-name')).toHaveText(listing.records.map(product => product.name))
    await expect(page.locator('.el-pagination__total')).toContainText(String(listing.total))
    await expect(page.locator('.el-loading-mask')).toHaveCount(0)
  } finally {
    releaseImages()
  }
})
