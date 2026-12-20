import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'
import { MOCK_STOCK } from './mocks/data'

const inventoryListPath = /\/api\/v1\/admin\/inventory(?:\?.*)?$/

function createInventoryRow(overrides = {}) {
  return {
    skuId: MOCK_STOCK.skuId,
    skuName: 'iPhone 15 128GB',
    spuName: 'iPhone 15',
    price: '6999.00',
    totalStock: MOCK_STOCK.totalStock,
    lockedStock: MOCK_STOCK.lockedStock,
    availableStock: MOCK_STOCK.availableStock,
    ...overrides,
  }
}

async function searchInventory(page, skuId) {
  const responsePromise = page.waitForResponse((response) => (
    response.request().method() === 'GET'
    && response.url().includes('/api/v1/admin/inventory')
    && response.url().includes(`skuId=${skuId}`)
  ))

  await page.locator('.toolbar-left .el-input input').fill(skuId)
  await page.locator('.toolbar-right .el-button').click()
  await responsePromise
}

test.describe('Inventory Management', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })

    const state = { row: createInventoryRow() }

    await page.route(/\/api\/v1\/admin\/inventory\b/, async (route, req) => {
      const url = new URL(req.url())

      if (req.method() === 'POST') {
        const body = JSON.parse(req.postData() || '{}')
        state.row.totalStock = body.totalStock
        state.row.availableStock = body.totalStock - state.row.lockedStock

        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success' }),
        })
        return
      }

      const skuId = url.searchParams.get('skuId')
      const records = skuId === '999' ? [] : [state.row]

      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            records,
            total: records.length,
            current: 1,
            size: 10,
          },
        }),
      })
    })

    await page.goto('/inventory')
    await expect(page.locator('.el-table__body tr')).toHaveCount(1)
  })

  test('P1: search by SKU ID shows stock data', async ({ page }) => {
    await searchInventory(page, '101')

    const row = page.locator('.el-table__body tr').first()
    await expect(row).toContainText('101')
    await expect(row).toContainText('500')
    await expect(row).toContainText('450')
  })

  test('P1: searching non-existent SKU shows empty state', async ({ page }) => {
    await searchInventory(page, '999')

    await expect(page.getByText('暂无库存记录')).toBeVisible()
  })

  test('P1: update stock quantity works', async ({ page }) => {
    await searchInventory(page, '101')

    await page.getByRole('button', { name: '更新库存' }).click()
    const numberInput = page.getByLabel('新总库存')
    await numberInput.fill('600')

    const updateRequest = page.waitForRequest((request) => (
      request.method() === 'POST'
      && request.url().includes('/api/v1/admin/inventory/101')
    ))
    const updateResponse = page.waitForResponse((response) => (
      response.request().method() === 'POST'
      && response.url().includes('/api/v1/admin/inventory/101')
    ))

    await page.getByRole('button', { name: '确认更新' }).click()
    const request = await updateRequest
    await updateResponse

    expect(JSON.parse(request.postData() || '{}').totalStock).toBe(600)
    await expect(page.locator('.el-dialog')).not.toBeVisible()
  })

  test('平台库存保留非法输入且不提交，修正为零后仅更新平台库存', async ({ page }) => {
    const updates: { path: string, body: unknown }[] = []
    await page.route(/\/api\/v1\/admin\/(merchant\/)?inventory\/\d+$/, route => {
      updates.push({ path: new URL(route.request().url()).pathname, body: route.request().postDataJSON() })
      return route.fulfill({ json: { code: 200 } })
    })
    await page.getByRole('button', { name: '更新库存' }).click()
    const dialog = page.getByRole('dialog')
    const stock = dialog.getByLabel('新总库存')
    const submit = dialog.getByRole('button', { name: '确认更新' })
    for (const invalid of ['-1', '2.6', '', '1e2', '2147483648']) {
      await stock.fill(invalid)
      await submit.click()
      await expect(stock).toHaveValue(invalid)
      await expect(page.getByText('新总库存必须为 0 到 2147483647 的整数').last()).toBeVisible()
    }
    expect(updates).toHaveLength(0)
    await stock.fill('0')
    await submit.click()
    await expect(dialog).toBeHidden()
    expect(updates).toEqual([{ path: '/api/v1/admin/inventory/101', body: { totalStock: 0 } }])
  })

  test('P2: clearable input clears the search field', async ({ page }) => {
    const searchInput = page.locator('.toolbar-left .el-input input')
    await searchInput.fill('101')
    await page.click('.toolbar-left .el-input__clear')
    await expect(searchInput).toHaveValue('')
  })

  test('P2: query updates when SKU ID changes', async ({ page }) => {
    await searchInventory(page, '101')
    await expect(page).toHaveURL(/skuId=101/)

    await searchInventory(page, '999')
    await expect(page).toHaveURL(/skuId=999/)
    await expect(page.getByText('暂无库存记录')).toBeVisible()
  })

  test('库存筛选拦截无效 SKU 并保留输入，修正后原样提交 64 位 ID', async ({ page }) => {
    const queries: URLSearchParams[] = []
    await page.route(inventoryListPath, route => {
      const params = new URL(route.request().url()).searchParams
      queries.push(params)
      return route.fulfill({ json: { code: 200, data: {
        records: [createInventoryRow({ skuId: params.get('skuId') })], total: 1,
      } } })
    })

    const skuInput = page.getByPlaceholder('SKU ID')
    for (const invalid of ['ABC', '9223372036854775808']) {
      await skuInput.fill(invalid)
      await skuInput.press('Enter')
      await expect(page.getByRole('alert')).toHaveText('请输入有效的 SKU ID')
      await expect(skuInput).toHaveValue(invalid)
      await expect(page).toHaveURL(/\/inventory$/)
      await expect(page.getByRole('cell', { name: String(MOCK_STOCK.skuId), exact: true })).toBeVisible()
    }
    expect(queries).toHaveLength(0)

    const skuId = '9223372036854775807'
    await searchInventory(page, skuId)
    await expect(page.getByRole('cell', { name: skuId, exact: true })).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(queries.map(query => Object.fromEntries(query))).toEqual([{ skuId, page: '1', size: '10' }])
  })

  test('库存翻页失败后清除旧行，按已提交 SKU、状态和分页重试', async ({ page }) => {
    const skuId = '9223372036854775807'
    const queries: Record<string, string>[] = []
    await page.route(inventoryListPath, route => {
      const query = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(query)
      if (queries.length === 2) return route.fulfill({ status: 503 })
      if (queries.length === 3) return route.fulfill({ json: { code: 503, message: '库存查询暂不可用' } })
      return route.fulfill({ json: { code: 200, data: {
        records: [createInventoryRow({ skuId, skuName: `库存第 ${query.page} 页` })], total: 21,
      } } })
    })

    await page.goto(`/inventory?skuId=${skuId}&stockStatus=0&size=20`)
    const firstRow = page.getByRole('cell', { name: '库存第 1 页', exact: true })
    await expect(firstRow).toBeVisible()
    await page.locator('.el-pager').getByText('2', { exact: true }).click()

    const alert = page.getByRole('alert')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(alert).toHaveText('库存加载失败')
    await expect(firstRow).toHaveCount(0)
    await expect(page.getByRole('button', { name: '更新库存' })).toHaveCount(0)
    await expect(page.getByText('暂无库存记录')).toHaveCount(0)

    const skuInput = page.getByPlaceholder('SKU ID')
    await skuInput.fill('101')
    await retry.click()
    await expect(alert).toHaveText('库存查询暂不可用')
    await retry.click()
    await expect(page.getByRole('cell', { name: '库存第 2 页', exact: true })).toBeVisible()
    await expect(alert).toHaveCount(0)
    await expect(skuInput).toHaveValue('101')
    const requestedPage = { skuId, stockStatus: '0', page: '2', size: '20' }
    expect(queries).toEqual([{ ...requestedPage, page: '1' }, requestedPage, requestedPage, requestedPage])
  })

  test('库存查询从 URL 恢复筛选、页码和页大小，并支持前进后退', async ({ page }) => {
    const skuId = '9223372036854775806'
    const queries: URLSearchParams[] = []
    await page.route(inventoryListPath, route => {
      const query = new URL(route.request().url()).searchParams
      queries.push(query)
      const skuName = `库存 ${query.get('page')}/${query.get('size')}`
      return route.fulfill({
        json: { code: 200, data: { records: [createInventoryRow({ skuId, skuName })], total: 60 } },
      })
    })

    const pageInput = page.locator('.el-pagination__jump input')
    const skuInput = page.getByPlaceholder('SKU ID')
    await page.goto(`/inventory?skuId=${skuId}&skuId=101&stockStatus&page=2&size=20`)
    await expect(page.getByText('库存 2/20', { exact: true })).toBeVisible()
    await expect(skuInput).toHaveValue(skuId)
    await expect(pageInput).toHaveValue('2')
    expect(queries.map(query => Object.fromEntries(query))).toEqual([{ skuId, page: '2', size: '20' }])

    await page.locator('.el-pagination .btn-next').click()
    await expect(page).toHaveURL(url => url.searchParams.get('page') === '3')
    await expect(page.getByText('库存 3/20', { exact: true })).toBeVisible()
    await page.reload()
    await expect(pageInput).toHaveValue('3')
    await expect(page.getByText('库存 3/20', { exact: true })).toBeVisible()

    await page.locator('.el-pagination__sizes .el-select').click()
    await page.getByRole('option', { name: /50/ }).click()
    await expect(page).toHaveURL(url => !url.searchParams.has('page') && url.searchParams.get('size') === '50')
    await expect(page.getByText('库存 1/50', { exact: true })).toBeVisible()

    await page.goBack()
    await expect(page.getByText('库存 3/20', { exact: true })).toBeVisible()
    await expect(pageInput).toHaveValue('3')
    await page.goBack()
    await expect(page.getByText('库存 2/20', { exact: true })).toBeVisible()
    await expect(skuInput).toHaveValue(skuId)
    await page.goForward()
    await expect(page.getByText('库存 3/20', { exact: true })).toBeVisible()

    await page.locator('.toolbar-left .el-select').click()
    await page.getByRole('option', { name: '缺货', exact: true }).click()
    await expect(page).toHaveURL(/stockStatus=0/)
    await expect(page.getByText('库存 1/20', { exact: true })).toBeVisible()
    expect(Object.fromEntries(queries.at(-1)!)).toEqual({ skuId, stockStatus: '0', page: '1', size: '20' })
  })

  test('库存查询失败后按 URL 条件重试，迟到的失败不能覆盖新查询', async ({ page }) => {
    const queries: Record<string, string>[] = []
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    await page.route(inventoryListPath, async route => {
      const params = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(params)
      if (queries.length === 1) return route.fulfill({ json: { code: 503, message: '库存查询暂不可用' } })
      if (queries.length === 2) {
        await delayed
        return route.fulfill({ status: 503, json: { message: '旧查询失败' } })
      }
      return route.fulfill({ json: { code: 200, data: { records: [createInventoryRow({ skuId: params.skuId })], total: 1 } } })
    })
    const path = '/inventory?skuId=101&stockStatus=0&page=2&size=20'
    const error = page.locator('.el-table').getByRole('alert')
    await page.goto(path)
    await expect(error).toHaveText('库存查询暂不可用')
    await expect(page.getByText('暂无库存记录')).toHaveCount(0)
    await expect(page.locator('.el-pagination')).toBeHidden()
    const input = page.getByPlaceholder('SKU ID')
    await input.fill('102')
    try {
      const retry = page.waitForRequest(inventoryListPath)
      await page.getByRole('button', { name: '重试' }).click()
      await retry
      await expect(page).toHaveURL(path)
      expect(queries).toEqual(Array(2).fill({ skuId: '101', stockStatus: '0', page: '2', size: '20' }))
      await expect(error).toHaveCount(0)
      await expect(page.getByText('暂无库存记录')).toHaveCount(0)
      await input.press('Enter')
      const cell = page.getByRole('cell', { name: '102', exact: true })
      await expect(cell).toBeVisible()
      const response = page.waitForResponse(inventoryListPath)
      release()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(cell).toBeVisible()
      await expect(error).toHaveCount(0)
    } finally {
      release()
    }
  })

  test('旧库存查询返回后仍更新当前筛选的 SKU', async ({ page }) => {
    let releaseFirst!: () => void
    const delayed = new Promise<void>(resolve => { releaseFirst = resolve })
    await page.route(inventoryListPath, async route => {
      const skuId = new URL(route.request().url()).searchParams.get('skuId')
      if (skuId === '101') await delayed
      return route.fulfill({ json: { code: 200, data: { records: [createInventoryRow({ skuId })], total: 1 } } })
    })
    const searchInput = page.getByPlaceholder('SKU ID')
    const firstQuery = (url: string) => inventoryListPath.test(url) && new URL(url).searchParams.get('skuId') === '101'
    try {
      const firstRequest = page.waitForRequest(request => firstQuery(request.url()))
      await searchInput.fill('101')
      await searchInput.press('Enter')
      await firstRequest
      await searchInput.fill('102')
      await searchInput.press('Enter')
      await expect(page.getByRole('cell', { name: '102', exact: true })).toBeVisible()
      const firstResponse = page.waitForResponse(response => firstQuery(response.url()))
      releaseFirst()
      await (await firstResponse).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.getByRole('cell', { name: '102', exact: true })).toBeVisible()
      await page.getByRole('button', { name: '更新库存' }).click()
      const updateRequest = page.waitForRequest(request => request.method() === 'POST' && request.url().includes('/api/v1/admin/inventory/'))
      await page.getByRole('button', { name: '确认更新' }).click()
      expect(new URL((await updateRequest).url()).pathname).toBe('/api/v1/admin/inventory/102')
    } finally {
      releaseFirst()
    }
  })

  test('P2: all stock fields are displayed correctly', async ({ page }) => {
    const row = page.locator('.el-table__body tr').first()
    await expect(row).toContainText('101')
    await expect(row).toContainText('iPhone 15 128GB')
    await expect(row).toContainText('iPhone 15')
    await expect(row).toContainText('6999.00')
    await expect(row).toContainText('500')
    await expect(row).toContainText('50')
    await expect(row).toContainText('450')
  })
})

test('库存查询按 URL 中的筛选从真实网关重试并在刷新后恢复', {
  tag: ['@live', '@live-admin-list-retry'],
}, async ({ page }) => {
  const headers = await signInAdmin(page)
  const initial = await gatewayData<{ records: { skuId: string }[] }>(
    await page.request.get('/api/v1/admin/inventory', { headers }),
  )
  expect(initial.records.length).toBeGreaterThan(0)
  const skuId = String(initial.records[0].skuId)

  await page.route(inventoryListPath, route => route.fulfill({ status: 503 }), { times: 1 })
  await page.goto(`/inventory?skuId=${skuId}&stockStatus&size=20`)
  const alert = page.getByRole('alert')
  await expect(alert).toHaveText('库存加载失败')
  const response = page.waitForResponse(inventoryListPath)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(Object.fromEntries(new URL(listing.url()).searchParams)).toEqual({ skuId, page: '1', size: '20' })
  const filtered = await gatewayData<{ records: { skuId: string }[] }>(listing)
  expect(filtered.records.map(record => String(record.skuId))).toEqual([skuId])
  await expect(page.getByRole('cell', { name: skuId, exact: true })).toBeVisible()
  await expect(alert).toHaveCount(0)

  const reloadResponse = page.waitForResponse(inventoryListPath)
  await page.reload()
  expect(new URL((await reloadResponse).url()).search).toBe(new URL(listing.url()).search)
  await expect(page.getByPlaceholder('SKU ID')).toHaveValue(skuId)
  await expect(page.getByRole('cell', { name: skuId, exact: true })).toBeVisible()
})
