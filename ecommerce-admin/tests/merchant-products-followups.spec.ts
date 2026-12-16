import { expect, test } from '@playwright/test'
import { MOCK_CATEGORIES_TREE } from './mocks/data'

function makeJwt(payload) {
  const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
  return `${encode({ alg: 'HS256', typ: 'JWT' })}.${encode(payload)}.signature`
}

test.describe('Merchant product follow-ups', () => {
  test.beforeEach(async ({ page }) => {
    const merchantToken = makeJwt({
      sub: '2001',
      username: 'merchant-a',
      role: 'admin',
      type: 'merchant',
      merchantId: 2001
    })

    await page.addInitScript((token) => {
      localStorage.setItem('token', token)
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    }, merchantToken)

    await page.route('**/api/v1/categories', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: MOCK_CATEGORIES_TREE })
      })
    })
  })

  test('merchant products page should use merchant list endpoint and merchant create route', async ({ page }) => {
    let merchantListHit = 0
    let platformListHit = 0

    await page.route('**/api/v1/admin/merchant/products*', async (route) => {
      merchantListHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { records: [], total: 0, current: 1, size: 10 }
        })
      })
    })

    await page.route('**/api/v1/admin/products*', async (route) => {
      platformListHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { records: [], total: 0, current: 1, size: 10 }
        })
      })
    })

    await page.goto('/merchant/products')
    await expect(page.getByRole('button', { name: '新增商品' })).toBeVisible()

    expect(merchantListHit).toBeGreaterThan(0)
    expect(platformListHit).toBe(0)

    await page.getByRole('button', { name: '新增商品' }).click()
    await expect(page).toHaveURL(/\/merchant\/products\/create$/)
  })

  test('merchant create form should submit to merchant endpoint and return to merchant list', async ({ page }) => {
    const submissions: unknown[] = []
    let platformCreateHit = 0

    await page.route('**/api/v1/admin/merchant/products*', async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 200,
            data: { records: [], total: 0, current: 1, size: 10 }
          })
        })
        return
      }

      submissions.push(route.request().postDataJSON())
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { id: 101, name: 'merchant-created' }
        })
      })
    })

    await page.route('**/api/v1/admin/products*', async (route) => {
      platformCreateHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { id: 101, name: 'platform-created' }
        })
      })
    })

    await page.goto('/merchant/products/create')
    await page.getByPlaceholder('请输入商品名称').fill('商家新商品')
    const save = page.getByRole('button', { name: '创建商品' })
    await page.locator('.el-form-item').filter({ hasText: '商品分类' }).locator('.el-select__wrapper').click()
    await page.locator('.el-tree-node__content').first().click()
    await save.click()
    await expect(page.locator('.el-message--warning')).toHaveText('请输入 SKU #1 的售价')
    expect(submissions).toHaveLength(0)
    await page.getByPlaceholder('售价', { exact: true }).fill('0')
    await save.click()

    await expect(page).toHaveURL(/\/merchant\/products$/)
    expect(submissions).toMatchObject([{
      spu: { name: '商家新商品', categoryId: 1 },
      skus: [{ price: '0' }],
    }])
    expect(platformCreateHit).toBe(0)
  })

  test('商家商品列表区分零元售价与缺省售价', async ({ page }) => {
    await page.route('**/api/v1/admin/merchant/products?*', route => route.fulfill({ json: {
      code: 200, data: { records: [
        { id: '21', name: '零元商品', status: 0, minPrice: 0 },
        { id: '22', name: '无报价商品', status: 0, minPrice: null },
      ], total: 2 },
    } }))
    await page.goto('/merchant/products')
    await expect(page.getByRole('row', { name: /零元商品/ }).locator('.price-text')).toHaveText('¥0')
    await expect(page.getByRole('row', { name: /无报价商品/ }).locator('.price-text')).toHaveText('¥--')
  })

  test('商家上架失败时保留当前状态并显示原因', async ({ page }) => {
    await page.route('**/api/v1/admin/merchant/products?*', route => route.fulfill({ json: {
      code: 200, data: { records: [{ id: '21', name: '下架商品', status: 0 }], total: 1 }
    } }))
    await page.route('**/api/v1/admin/merchant/products/21/status', route => route.fulfill({ json: {
      code: 20010013, message: '商家当前不可销售商品'
    } }))
    await page.goto('/merchant/products')
    await page.locator('.el-switch__core').click()
    await expect(page.getByText('商家当前不可销售商品')).toBeVisible()
    await expect(page.getByRole('switch')).toHaveAttribute('aria-checked', 'false')
  })

  test('商家上架成功后重新加载当前页，迟到的分页响应不能恢复旧状态', async ({ page }) => {
    let finishUpdate!: () => void
    let releaseOldPage!: () => void
    const update = new Promise<void>(resolve => { finishUpdate = resolve })
    const oldPage = new Promise<void>(resolve => { releaseOldPage = resolve })
    const endpoint = '/api/v1/admin/merchant/products'
    const queries: string[] = []
    const writes: unknown[] = []
    await page.route(`**${endpoint}/21/status`, async route => {
      writes.push(route.request().postDataJSON())
      await update
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route(`**${endpoint}?*`, async route => {
      const params = new URL(route.request().url()).searchParams
      queries.push(`${params.get('page')}/${params.get('size')}`)
      const status = queries.length >= 3 ? 1 : 0
      if (queries.length === 2) await oldPage
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: '21', name: '商家商品', status }], total: 30,
      } } })
    })
    try {
      await page.goto('/merchant/products')
      await page.locator('.el-switch__core').dblclick()
      await expect.poll(() => writes.length).toBe(1)
      await page.locator('.el-pager').getByText('2', { exact: true }).click()
      await expect.poll(() => queries.length).toBe(2)
      await expect(page.getByRole('switch')).toHaveCount(0)
      finishUpdate()
      const toggle = page.getByRole('switch')
      await expect(toggle).toHaveAttribute('aria-checked', 'true')
      const delayed = page.waitForResponse(`**${endpoint}?*`)
      releaseOldPage()
      await (await delayed).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(toggle).toHaveAttribute('aria-checked', 'true')
      expect(queries).toEqual(['1/10', '2/10', '2/10'])
      expect(writes).toEqual([{ status: 1 }])
    } finally {
      finishUpdate()
      releaseOldPage()
    }
  })

  test('商家翻页失败时移除旧商品操作并按失败页码和页大小重试', async ({ page }) => {
    let releaseSecond!: () => void
    const secondPage = new Promise<void>(resolve => { releaseSecond = resolve })
    const queries: { page: string | null; size: string | null }[] = []
    const endpoint = '/api/v1/admin/merchant/products'
    const isSecondPage = (url: string) => {
      const { pathname, searchParams } = new URL(url)
      return pathname === endpoint && searchParams.get('page') === '2'
    }
    await page.route(`**${endpoint}?*`, async route => {
      const params = new URL(route.request().url()).searchParams
      const current = params.get('page')
      const size = params.get('size')
      queries.push({ page: current, size })
      if (current === '2') await secondPage
      if (current === '3' && queries.filter(query => query.page === '3').length === 1) {
        return route.fulfill({ status: 503, json: { message: '商品分页暂不可用' } })
      }
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: current, name: `商家商品-${current}`, status: 0 }], total: '61',
      } } })
    })

    try {
      await page.goto('/merchant/products')
      const firstRow = page.getByRole('cell', { name: '商家商品-1', exact: true })
      await expect(firstRow).toBeVisible()
      await page.locator('.el-pagination__sizes .el-select').click()
      await Promise.all([
        page.waitForResponse(response => {
          const { pathname, searchParams } = new URL(response.url())
          return pathname === endpoint && searchParams.get('size') === '20'
        }, { timeout: 5000 }),
        page.getByRole('option', { name: '20条/页', exact: true }).click(),
      ])
      await expect(firstRow).toBeVisible()

      const pager = page.locator('.el-pager')
      const pending = page.waitForRequest(request => isSecondPage(request.url()))
      await pager.getByText('2', { exact: true }).click()
      await pending
      await expect(firstRow).toHaveCount(0)
      await pager.getByText('3', { exact: true }).click()
      const error = page.getByRole('alert')
      await expect(error).toHaveText('商品分页暂不可用')

      const delayed = page.waitForResponse(response => isSecondPage(response.url()))
      releaseSecond()
      await (await delayed).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(error).toHaveText('商品分页暂不可用')
      await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
      await expect(page.getByRole('switch')).toHaveCount(0)
      await expect(pager.locator('.is-active')).toHaveText('3')

      await page.getByRole('button', { name: '重试', exact: true }).click()
      await expect(page.getByRole('cell', { name: '商家商品-3', exact: true })).toBeVisible()
      await expect(error).toHaveCount(0)
      expect(queries).toEqual([
        { page: '1', size: '10' },
        { page: '1', size: '20' },
        { page: '2', size: '20' },
        { page: '3', size: '20' },
        { page: '3', size: '20' },
      ])
    } finally {
      releaseSecond()
    }
  })

  for (const delayedPage of [2, 3]) {
    test(`快速翻页时第 ${delayedPage} 页延迟仍只展示第三页商品`, async ({ page }) => {
      let releaseSecond!: () => void
      let releaseThird!: () => void
      const second = new Promise<void>(resolve => { releaseSecond = resolve })
      const third = new Promise<void>(resolve => { releaseThird = resolve })
      await page.route('**/api/v1/admin/merchant/products?*', async route => {
        const current = Number(new URL(route.request().url()).searchParams.get('page'))
        if (current === 2) await second
        if (current === 3) await third
        return route.fulfill({ json: { code: 200, data: {
          records: [{ id: String(current), name: `商家商品-${current}`, status: 0 }], total: 30,
        } } })
      })
      const isProductPage = (url: string, pageNumber: number) => {
        const { pathname, searchParams } = new URL(url)
        return pathname === '/api/v1/admin/merchant/products' && searchParams.get('page') === String(pageNumber)
      }

      try {
        await page.goto('/merchant/products')
        await expect(page.getByRole('cell', { name: '商家商品-1', exact: true })).toBeVisible()
        const pager = page.locator('.el-pager')
        const secondRequest = page.waitForRequest(request => isProductPage(request.url(), 2))
        const quickResponse = page.waitForResponse(response => isProductPage(response.url(), delayedPage === 2 ? 3 : 2))
        await pager.getByText('2', { exact: true }).click()
        await secondRequest
        const thirdRequest = page.waitForRequest(request => isProductPage(request.url(), 3))
        await pager.getByText('3', { exact: true }).click()
        await thirdRequest
        if (delayedPage === 2) releaseThird()
        else releaseSecond()
        await (await quickResponse).finished()
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))

        const mask = page.locator('.el-table .el-loading-mask')
        if (delayedPage === 2) {
          await expect(page.getByRole('cell', { name: '商家商品-3', exact: true })).toBeVisible()
          await expect(mask).toBeHidden()
        } else {
          await expect(mask).toBeVisible()
          await expect(page.getByRole('cell', { name: '商家商品-2', exact: true })).toHaveCount(0)
        }

        const delayedResponse = page.waitForResponse(response => isProductPage(response.url(), delayedPage))
        if (delayedPage === 2) releaseSecond()
        else releaseThird()
        await (await delayedResponse).finished()
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
        await expect(page.getByRole('cell', { name: '商家商品-3', exact: true })).toBeVisible()
        await expect(page.getByRole('cell', { name: '商家商品-2', exact: true })).toHaveCount(0)
        await expect(mask).toBeHidden()
      } finally {
        releaseSecond()
        releaseThird()
      }
    })
  }
})
