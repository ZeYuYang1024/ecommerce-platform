import { expect, test } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'
import { useWarehouseActions } from '../src/utils/warehouseOptions.js'

test('编辑库位只能改名称和容量，库区按 ID 显示名称', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let update: unknown
  await page.route('**/api/v1/admin/warehouses**', route => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'PUT') update = route.request().postDataJSON()
    const warehouse = { id: '1', warehouseName: '测试仓' }
    const data = path.endsWith('/zones') ? [{ id: '2', zoneName: 'A 库区' }]
      : path.endsWith('/bins') ? [{ id: '3', zoneId: '2', binCode: 'A-01', binName: '原库位', capacity: 10 }]
        : { records: [warehouse], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/warehouse/list')
  await page.getByRole('tab', { name: '库位管理' }).click()
  const panel = page.getByRole('tabpanel', { name: '库位管理' })
  await panel.getByText('选择仓库', { exact: true }).click()
  await page.getByRole('option', { name: '测试仓' }).click()
  await expect(panel.getByRole('cell', { name: 'A 库区' })).toBeVisible()
  await panel.getByRole('button', { name: '编辑', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑库位' })
  await expect(dialog.getByText('A 库区', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('combobox')).toHaveCount(0)
  await dialog.getByPlaceholder('如 A-01-01').fill('新库位名')
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect.poll(() => update).toEqual({ binName: '新库位名', capacity: 10 })
})

test('同一 SKU 按库位录入实盘数量，并保留无效输入供修正', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ json: { code: 200, data: { records: [] } } }))
  await page.route('**/api/v1/admin/warehouse/checks?*', route => route.fulfill({ json: { code: 200, data: {
    records: [{ id: '21', checkNo: 'CHECK-21', status: 0 }], total: 1
  } } }))
  await page.route('**/api/v1/admin/warehouse/checks/21', route => route.fulfill({ json: { code: 200, data: { items: [
    { id: '31', skuId: '88', systemQty: 3, binId: '41', binCode: 'A-01' },
    { id: '32', skuId: '88', systemQty: 3, binId: '42', binCode: 'A-02' }
  ] } } }))
  const writes: { item: string; quantity: string | null }[] = []
  await page.route('**/api/v1/admin/warehouse/checks/21/items/*', route => {
    const { pathname, searchParams } = new URL(route.request().url())
    writes.push({ item: pathname.split('/').pop()!, quantity: searchParams.get('actualQty') })
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/warehouse/check')
  await page.getByRole('button', { name: '查看明细' }).click()
  const first = page.getByRole('row').filter({ hasText: 'A-01' })
  const second = page.getByRole('row').filter({ hasText: 'A-02' })
  await expect(first).toBeVisible()
  await second.getByRole('button', { name: /录入/ }).click()
  const dialog = page.getByRole('dialog', { name: '录入实盘数量' })
  await expect(dialog.getByText('A-02')).toBeVisible()
  const quantity = dialog.getByLabel('实盘数量')
  const confirm = dialog.getByRole('button', { name: '确认', exact: true })
  for (const invalid of ['2.5', '-1', '2147483648', '']) {
    await quantity.fill(invalid)
    await confirm.click()
    await expect(dialog.getByText('请输入 0 至 2147483647 的整数')).toBeVisible()
    await expect(quantity).toHaveValue(invalid)
    expect(writes).toEqual([])
  }

  await quantity.fill('0')
  await confirm.click()
  await expect(dialog).toBeHidden()
  await first.getByRole('button', { name: /录入/ }).click()
  await expect(dialog.getByText('A-01')).toBeVisible()
  await quantity.fill('2147483647')
  await confirm.click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ item: '32', quantity: '0' }, { item: '31', quantity: '2147483647' }])
})

test.beforeEach(async ({ page }) => {
  await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('username', 'admin')
    localStorage.setItem('type', 'super_admin')
  })
})

test('实盘保存期间禁止修改和关闭，失败后保留数量供重试', async ({ page }) => {
  const checks = '**/api/v1/admin/warehouse/checks'
  const records = [{ id: '21', checkNo: 'CHECK-21', status: 0 }]
  const item = { id: '31', skuId: '88', systemQty: 3, binCode: 'A-01' }
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ json: { code: 200, data: { records: [] } } }))
  await page.route(`${checks}?*`, route => route.fulfill({ json: { code: 200, data: { records, total: 1 } } }))
  await page.route(`${checks}/21`, route => route.fulfill({ json: { code: 200, data: { items: [item] } } }))
  const quantities: (string | null)[] = []
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route(`${checks}/21/items/31?*`, async route => {
    quantities.push(new URL(route.request().url()).searchParams.get('actualQty'))
    if (quantities.length === 1) {
      await delayed
      return route.fulfill({ json: { code: 503, message: '实盘保存失败' } })
    }
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/warehouse/check')
  await page.getByRole('button', { name: '查看明细' }).click()
  await page.getByRole('button', { name: '录入实盘' }).click()
  const dialog = page.getByRole('dialog', { name: '录入实盘数量' })
  const quantity = dialog.getByLabel('实盘数量')
  const confirm = dialog.getByRole('button', { name: '确认' })
  const cancel = dialog.getByRole('button', { name: '取消' })
  try {
    await quantity.fill('7')
    await confirm.click()
    await expect.poll(() => quantities).toEqual(['7'])
    await expect(quantity).toBeDisabled()
    await expect(cancel).toBeDisabled()
    await expect(dialog.locator('.el-dialog__headerbtn')).toBeHidden()
    await page.keyboard.press('Escape')
    await page.mouse.click(10, 10)
    await expect(dialog).toBeVisible()
  } finally {
    release()
  }
  await expect(page.getByText('实盘保存失败')).toBeVisible()
  await expect(quantity).toBeEnabled()
  await expect(quantity).toHaveValue('7')
  await expect(cancel).toBeEnabled()
  await expect(dialog.locator('.el-dialog__headerbtn')).toBeVisible()
  await quantity.fill('8')
  await confirm.click()
  await expect(dialog).toBeHidden()
  expect(quantities).toEqual(['7', '8'])
})

test('实盘保存为零后刷新失败，保留对应库位的数量并重试盘点明细', async ({ page }) => {
  const warehouse = { id: '9223372036854775806', warehouseName: '盘点仓' }
  const records = [
    { id: '1987654321098765431', checkNo: 'CHECK-A', warehouseId: warehouse.id, status: 0 },
    { id: '1987654321098765432', checkNo: 'CHECK-B', warehouseId: '9223372036854775807', status: 0 },
  ]
  const skuId = '1987654321098765433'
  const items = [
    { id: '1987654321098765434', skuId, systemQty: 3, binCode: 'A-01' },
    { id: '1987654321098765435', skuId, systemQty: 3, binId: '1987654321098765436' },
  ]
  const checks = '**/api/v1/admin/warehouse/checks'
  const detailUrl = `${checks}/${records[0].id}`
  let reads = 0
  const writes: string[] = []
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [warehouse] } },
  }))
  await page.route(`${checks}?*`, route => route.fulfill({ json: { code: 200, data: { records, total: 2 } } }))
  await page.route(detailUrl, route => {
    if (++reads === 2) return route.fulfill({ json: { code: 503, message: '明细暂不可用' } })
    const rows = reads === 1 ? items : [items[0], { ...items[1], actualQty: 0 }]
    return route.fulfill({ json: { code: 200, data: { items: rows } } })
  })
  await page.route(`${checks}/*/items/*`, route => {
    const request = route.request()
    const { pathname, search } = new URL(request.url())
    writes.push(`${request.method()} ${pathname}${search}`)
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/warehouse/check')
  const check = page.getByRole('row').filter({ hasText: 'CHECK-A' })
  await expect(check.getByRole('cell', { name: warehouse.warehouseName })).toBeVisible()
  await expect(page.getByRole('cell', { name: records[1].warehouseId, exact: true })).toBeVisible()
  await check.getByRole('button', { name: '查看明细' }).click()
  const detail = page.getByRole('dialog', { name: /盘点明细/ })
  await expect(detail.getByRole('cell', { name: skuId, exact: true })).toHaveCount(2)
  await expect(detail.getByText('SKU名称')).toHaveCount(0)
  const first = detail.getByRole('row').filter({ hasText: 'A-01' })
  const second = detail.getByRole('row').filter({ hasText: items[1].binId })
  const edit = second.getByRole('button', { name: '录入实盘' })
  await edit.click()
  const dialog = page.getByRole('dialog', { name: '录入实盘数量' })
  await expect(dialog.getByText(skuId)).toBeVisible()
  const quantity = dialog.getByLabel('实盘数量')
  await expect(quantity).toHaveValue('3')
  await quantity.fill('0')
  await dialog.getByRole('button', { name: '确认' }).click()

  await expect(detail.getByRole('alert')).toContainText('明细暂不可用')
  await expect(first.getByText('未盘点')).toBeVisible()
  await expect(second.getByRole('cell', { name: '0', exact: true })).toBeVisible()
  await expect(second.getByText('-3')).toBeVisible()
  await expect(edit).toBeDisabled()
  await detail.getByRole('button', { name: /重试/ }).click()
  await expect(detail.getByRole('alert')).toHaveCount(0)
  await edit.click()
  await expect(quantity).toHaveValue('0')
  expect(reads).toBe(3)
  expect(writes).toEqual([`PUT /api/v1/admin/warehouse/checks/${records[0].id}/items/${items[1].id}?actualQty=0`])
})

test('切换盘点单后，旧单实盘刷新延迟或失败不影响新单录入', async ({ page }) => {
  const checks = '**/api/v1/admin/warehouse/checks'
  const records = ['21', '22'].map(id => ({ id, checkNo: `CHECK-${id}`, status: 0 }))
  const item = { id: '31', skuId: '88', systemQty: 3, binCode: 'A-01' }
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  let reads = 0
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ json: { code: 200, data: { records: [] } } }))
  await page.route(`${checks}?*`, route => route.fulfill({ json: { code: 200, data: { records, total: 2 } } }))
  await page.route(`${checks}/21/items/31?*`, route => route.fulfill({ json: { code: 200 } }))
  await page.route(`${checks}/21`, async route => {
    if (++reads === 1) return route.fulfill({ json: { code: 200, data: { items: [item] } } })
    await delayed
    return route.fulfill({ status: 503, json: { message: '旧单刷新失败' } })
  })
  await page.route(`${checks}/22`, route => route.fulfill({
    json: { code: 200, data: { items: [{ ...item, id: '32', actualQty: 7 }] } },
  }))

  await page.goto('/warehouse/check')
  const open = (id: string) => page.getByRole('row').filter({ hasText: `CHECK-${id}` })
    .getByRole('button', { name: '查看明细' }).click()
  const detail = page.getByRole('dialog', { name: /盘点明细/ })
  const edit = detail.getByRole('button', { name: '录入实盘' })
  const record = page.getByRole('dialog', { name: '录入实盘数量' })
  try {
    await open('21')
    await edit.click()
    await record.getByRole('button', { name: '确认' }).click()
    await expect(record).toBeHidden()
    await expect.poll(() => reads).toBe(2)
    await expect(edit).toBeDisabled()
    await detail.locator('.el-dialog__headerbtn').click()
    await expect(detail).toBeHidden()
    await open('22')
    await expect(edit).toBeEnabled()
    const oldResponse = page.waitForResponse(`${checks}/21`)
    release()
    await (await oldResponse).finished()
    await edit.click()
    await expect(record.getByLabel('实盘数量')).toHaveValue('7')
    await expect(detail.getByRole('alert')).toHaveCount(0)
  } finally {
    release()
  }
})

test('库存查询的仓库选项分页失败后完整重试，保留 SKU 和末页仓库 ID', async ({ page }) => {
  const warehouses = [
    { id: '9223372036854775806', warehouseName: '首仓' },
    { id: '9223372036854775807', warehouseName: '末仓' },
  ]
  const pages: number[] = []
  await page.route('**/api/v1/admin/warehouses?*', route => {
    const current = Number(new URL(route.request().url()).searchParams.get('page'))
    pages.push(current)
    if (pages.length === 2) return route.fulfill({ json: { code: 500, message: '仓库读取失败' } })
    if (pages.length === 3) return route.abort()
    if (pages.length === 4) return route.fulfill({ json: { code: 200, data: { records: [], total: '0' } } })
    return route.fulfill({ json: { code: 200, data: { records: [warehouses[current - 1]], total: '2' } } })
  })
  await page.route('**/api/v1/admin/warehouse/stock?*', route => route.fulfill({ json: { code: 200, data: [] } }))

  await page.goto('/warehouse/stock')
  const skuId = '9223372036854775805'
  await page.getByPlaceholder('SKU ID').fill(skuId)
  const warehouse = page.getByRole('combobox', { name: '仓库' })
  await expect(page.getByRole('alert')).toHaveText('仓库读取失败')
  await warehouse.press('Enter')
  await expect(page.getByRole('option', { name: '首仓' })).toHaveCount(0)
  await warehouse.press('Escape')
  const retry = page.getByRole('button', { name: '重试加载仓库' })
  await retry.click()
  await expect(page.getByRole('alert')).toHaveText('仓库选项加载失败')
  await retry.click()
  await expect(page.getByText('暂无仓库', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '刷新仓库' }).click()
  await warehouse.press('Enter')
  await expect(page.getByRole('option', { name: '首仓' })).toBeVisible()
  await page.getByRole('option', { name: '末仓' }).click()
  expect(pages).toEqual([1, 2, 1, 1, 1, 2])
  const query = page.waitForRequest('**/api/v1/admin/warehouse/stock?*')
  await page.getByRole('button', { name: '查询' }).click()
  expect(Object.fromEntries(new URL((await query).url()).searchParams)).toEqual({ warehouseId: warehouses[1].id, skuId })
})

test('入库弹窗重试仓库选项保留明细，筛选可选全部仓库而创建仅限启用托管仓', async ({ page }) => {
  const records = [
    { id: '1', stockMode: 0, status: 1, warehouseName: '轻仓' },
    { id: '2', stockMode: 1, status: 0, warehouseName: '停用仓' },
    { id: '3', stockMode: 1, status: 1, warehouseName: '启用仓' },
  ]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ json: { code: 200, data: { records } } }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ status: 503 }), { times: 1 })
  let loads = 0
  await page.route('**/api/v1/admin/warehouse/inbounds?*', route => {
    loads++
    return route.fulfill({ json: { code: 200, data: { records: [{ inboundNo: 'IN-1', warehouseId: '2' }], total: 1 } } })
  })

  await page.goto('/warehouse/inbound')
  await page.getByRole('button', { name: '创建入库单' }).click()
  const dialog = page.getByRole('dialog')
  const sku = dialog.getByPlaceholder('SKU ID')
  await sku.fill('9876')
  await dialog.getByRole('button', { name: '重试加载仓库' }).click()
  await dialog.getByText('请选择仓库').click()
  await expect(page.getByRole('option')).toHaveText(['启用仓'])
  await page.getByRole('option', { name: '启用仓' }).click()
  await expect(sku).toHaveValue('9876')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole('cell', { name: '停用仓' })).toBeVisible()
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await expect(page.getByRole('option')).toHaveText(['轻仓', '停用仓', '启用仓'])
  expect(loads).toBe(1)
})

for (const [path, status] of [['check', '盘点中'], ['outbound', '待拣货']]) {
  test(`${path} 重试仓库选项保留状态筛选，不重复查询列表`, async ({ page }) => {
    const list = `**/api/v1/admin/warehouse/${path}s?*`
    let loads = 0
    await page.route(list, route => {
      loads++
      return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
    })
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
      json: { code: 200, data: { records: [{ id: '42', warehouseName: '筛选仓' }], total: 1 } },
    }))
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
      json: { code: 503, message: '仓库服务暂不可用' },
    }), { times: 1 })

    await page.goto(`/warehouse/${path}`)
    await page.getByRole('combobox', { name: '状态' }).press('Enter')
    await page.getByRole('option', { name: status }).click()
    await page.getByRole('button', { name: '重试加载仓库' }).click()
    await page.getByRole('combobox', { name: '仓库' }).press('Enter')
    await page.getByRole('option', { name: '筛选仓' }).click()
    expect(loads).toBe(1)
    const query = page.waitForRequest(list)
    await page.getByRole('button', { name: '查询' }).click()
    expect(Object.fromEntries(new URL((await query).url()).searchParams)).toMatchObject({ warehouseId: '42', status: '0' })
  })
}

test('保存仓库后迟到的仓库选项请求不能覆盖库区和库位的新选项', async ({ page }) => {
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  let loads = 0
  const options = (url: URL) => url.pathname.endsWith('/warehouses') && url.searchParams.get('size') !== '20'
  await page.route('**/api/v1/admin/warehouses**', async route => {
    if (route.request().method() === 'PUT') return route.fulfill({ json: { code: 200 } })
    if (options(new URL(route.request().url())) && ++loads === 1) {
      await delayed
      return route.fulfill({ json: { code: 503, message: '旧仓库请求失败' } })
    }
    const records = [{ id: '1', warehouseName: '更新仓' }]
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })

  try {
    await page.goto('/warehouse/list')
    await expect.poll(() => loads).toBe(1)
    await page.getByRole('button', { name: '编辑' }).click()
    await page.getByRole('dialog').getByRole('button', { name: '确认' }).click()
    await page.getByRole('tab', { name: '库区管理' }).click()
    await page.getByRole('tabpanel').getByText('选择仓库').click()
    await expect(page.getByRole('option', { name: '更新仓' })).toBeVisible()
    const response = page.waitForResponse(res => options(new URL(res.url())))
    release()
    await (await response).finished()
    await page.keyboard.press('Escape')
    await expect(page.getByRole('option', { name: '更新仓' })).toBeHidden()
    await page.getByRole('tab', { name: '库位管理' }).click()
    await page.getByRole('tabpanel').getByText('选择仓库').click()
    await expect(page.getByRole('option', { name: '更新仓' })).toBeVisible()
    await expect(page.getByText('旧仓库请求失败')).toHaveCount(0)
    expect(loads).toBe(2)
  } finally {
    release()
  }
})

test('盘点列表处理业务和 HTTP 失败，按原筛选与页码重试', async ({ page }) => {
  const warehouses = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: warehouses } },
  }))
  const pageTwoQueries: Record<string, string>[] = []
  await page.route('**/api/v1/admin/warehouse/checks?*', route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = params.get('page')
    const warehouse = params.get('warehouseId')
    if (pageNumber === '2') {
      pageTwoQueries.push(Object.fromEntries(params))
      if (pageTwoQueries.length === 1) {
        return route.fulfill({ json: { code: 503, message: '盘点查询暂不可用' } })
      }
      if (pageTwoQueries.length === 2) return route.fulfill({ status: 503 })
    }
    const records = warehouse
      ? [{ id: pageNumber, checkNo: `CHECK-${warehouse}-${pageNumber}`, status: 0 }]
      : []
    return route.fulfill({ json: { code: 200, data: { records, total: warehouse ? '21' : '0' } } })
  })

  await page.goto('/warehouse/check')
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '甲仓' }).click()
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '盘点中' }).click()
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByRole('cell', { name: 'CHECK-1-1' })).toBeVisible()
  await expect(page.getByRole('button', { name: '提交盘点' })).toBeVisible()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()

  const error = page.getByRole('alert')
  await expect(error).toHaveText('盘点查询暂不可用')
  await expect(page.getByRole('cell', { name: 'CHECK-1-1' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '提交盘点' })).toHaveCount(0)
  await expect(page.getByText('暂无数据', { exact: true })).toHaveCount(0)

  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '乙仓' }).click()
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await retry.click()
  await expect(error).toHaveText('盘点单加载失败')
  await retry.click()
  await expect(page.getByRole('cell', { name: 'CHECK-1-2' })).toBeVisible()
  await expect(error).toHaveCount(0)
  const expectedQuery = { page: '2', size: '20', warehouseId: '1', status: '0' }
  expect(pageTwoQueries).toEqual([expectedQuery, expectedQuery, expectedQuery])

  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByRole('cell', { name: 'CHECK-2-1' })).toBeVisible()
})

test('迟到的盘点请求失败不会隐藏新筛选的结果', async ({ page }) => {
  const pageErrors: Error[] = []
  page.on('pageerror', error => pageErrors.push(error))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  let releaseFirst!: () => void
  const delayed = new Promise<void>(resolve => { releaseFirst = resolve })
  const listUrl = '**/api/v1/admin/warehouse/checks?*'
  await page.route(listUrl, async route => {
    const status = new URL(route.request().url()).searchParams.get('status')
    if (status === null) {
      await delayed
      return route.fulfill({ status: 503, json: { message: '旧盘点查询失败' } })
    }
    const records = [{ id: '21', checkNo: 'CHECK-CURRENT', status: 0 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })

  try {
    const firstRequest = page.waitForRequest(listUrl)
    await page.goto('/warehouse/check')
    await firstRequest
    await page.getByRole('combobox', { name: '状态' }).press('Enter')
    await page.getByRole('option', { name: '盘点中' }).click()
    await page.getByRole('button', { name: '查询', exact: true }).click()
    const currentRow = page.getByRole('cell', { name: 'CHECK-CURRENT' })
    await expect(currentRow).toBeVisible()

    const firstResponse = page.waitForResponse(response => response.status() === 503)
    releaseFirst()
    await (await firstResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(currentRow).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(pageErrors).toHaveLength(0)
  } finally {
    releaseFirst()
  }
})

test('仓库列表翻页失败时移除旧操作，重试只读取原页', async ({ page }) => {
  const queries: Record<string, string>[] = []
  let optionsLoads = 0
  await page.route('**/api/v1/admin/warehouses?*', route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    if (params.size === '999') {
      optionsLoads++
      return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
    }
    queries.push(params)
    if (queries.length === 2) return route.fulfill({ json: { code: 503, message: '仓库查询暂不可用' } })
    if (queries.length === 3) return route.fulfill({ status: 503 })
    const records = [{ id: params.page, warehouseName: `仓库-${params.page}`, status: 1 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 21 } } })
  })

  await page.goto('/warehouse/list')
  const list = page.getByRole('tabpanel', { name: '仓库管理' })
  const actions = list.getByRole('button', { name: /^(编辑|停用|删除)$/ })
  const error = list.getByRole('alert')
  const retry = list.getByRole('button', { name: '重试' })
  await expect(actions).toHaveCount(3)
  await list.locator('.btn-next').click()
  await expect(error).toHaveText('仓库查询暂不可用')
  await expect(list.getByText('仓库-1')).toHaveCount(0)
  await expect(actions).toHaveCount(0)
  await expect(list.locator('.el-pagination')).toBeHidden()
  await retry.click()
  await expect(error).toHaveText('仓库列表加载失败')
  await retry.click()
  await expect(list.getByRole('cell', { name: '仓库-2' })).toBeVisible()
  await expect(error).toHaveCount(0)
  await expect(actions).toHaveCount(3)
  await expect(list.locator('.btn-next')).toBeDisabled()
  expect(queries).toEqual(['1', '2', '2', '2'].map(page => ({ page, size: '20' })))
  expect(optionsLoads).toBe(1)
})

test('仓库列表忽略迟到的翻页失败响应', async ({ page }) => {
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/warehouses?*', async route => {
    const { page, size } = Object.fromEntries(new URL(route.request().url()).searchParams)
    if (size === '999') return route.fulfill({ json: { code: 200, data: { records: [] } } })
    if (page === '2') {
      await delayed
      return route.fulfill({ status: 503, json: { message: '第二页加载失败' } })
    }
    const records = [{ id: page, warehouseName: `仓库-${page}` }]
    return route.fulfill({ json: { code: 200, data: { records, total: 41 } } })
  })

  try {
    await page.goto('/warehouse/list')
    const list = page.getByRole('tabpanel', { name: '仓库管理' })
    const second = page.waitForRequest('**/warehouses?page=2&size=20')
    await list.locator('.el-pager').getByText('2', { exact: true }).click()
    await second
    await expect(list.getByText('仓库-1')).toHaveCount(0)
    await list.locator('.el-pager').getByText('3', { exact: true }).click()
    const current = list.getByRole('cell', { name: '仓库-3' })
    await expect(current).toBeVisible()
    const response = page.waitForResponse('**/warehouses?page=2&size=20')
    release()
    await (await response).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(current).toBeVisible()
    await expect(list.getByRole('alert')).toHaveCount(0)
  } finally {
    release()
  }
})

test('仓库列表总数为字符串时可翻页', async ({ page }) => {
  await page.route('**/api/v1/admin/warehouses?*', route => {
    const pageNumber = new URL(route.request().url()).searchParams.get('page')
    const warehouse = { id: `198765432109876543${pageNumber}`, warehouseName: `测试仓-${pageNumber}` }
    return route.fulfill({
      json: { code: 200, data: { records: [warehouse], total: '21' } },
    })
  })

  await page.goto('/warehouse/list')
  await expect(page.getByRole('cell', { name: '测试仓-1', exact: true })).toBeVisible()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await expect(page.getByRole('cell', { name: '测试仓-2', exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: '1987654321098765432', exact: true })).toBeVisible()
})

for (const { path, endpoint, field, label } of [
  { path: '/warehouse/list', endpoint: 'warehouses', field: 'warehouseName', label: '仓库' },
  { path: '/logistics/providers', endpoint: 'logistics/providers', field: 'providerName', label: '物流公司' },
  { path: '/logistics/template', endpoint: 'logistics/templates', field: 'templateName', label: '运费模板' },
]) {
  for (const remaining of [20, 0]) {
    test(`${label}从末页删除后剩余 ${remaining} 条时回到第一页`, async ({ page }) => {
      let records = Array.from({ length: 21 }, (_, index) => ({
        id: String(index + 1), [field]: `${label}-${index + 1}`,
      }))
      const requestedPages: number[] = []
      await page.route(`**/api/v1/admin/${endpoint}**`, route => {
        const request = route.request()
        if (request.method() === 'DELETE') {
          records = records.slice(0, remaining)
          return route.fulfill({ json: { code: 200 } })
        }
        if (request.method() === 'POST') {
          records.push({ id: '22', [field]: request.postDataJSON()[field] })
          return route.fulfill({ json: { code: 200 } })
        }
        const params = new URL(request.url()).searchParams
        const pageNumber = Number(params.get('page'))
        const size = Number(params.get('size'))
        if (size === 20) requestedPages.push(pageNumber)
        return route.fulfill({ json: { code: 200, data: {
          records: records.slice((pageNumber - 1) * size, pageNumber * size),
          total: String(records.length),
        } } })
      })

      await page.goto(path)
      const list = path === '/warehouse/list'
        ? page.getByRole('tabpanel', { name: '仓库管理' })
        : page.getByRole('main')
      await list.locator('.el-pager').getByText('2', { exact: true }).click()
      const lastRow = list.getByRole('row').filter({ hasText: `${label}-21` })
      await lastRow.getByRole('button', { name: '删除', exact: true }).click()
      await page.getByRole('dialog', { name: '确认删除' }).getByRole('button', { name: '确定' }).click()

      await expect(list.locator('.el-pagination')).toBeHidden()
      await expect(lastRow).toHaveCount(0)
      if (remaining) {
        await expect(list.getByRole('cell', { name: `${label}-1`, exact: true })).toBeVisible()
      } else {
        await expect(list.getByText('暂无数据', { exact: true })).toBeVisible()
        if (path !== '/warehouse/list') {
          // 物流列表总数为零时只重置页码，通过下次刷新验证已回到第一页。
          expect(requestedPages).toEqual([1, 2, 2])
          await list.getByRole('button', { name: /^新增/ }).click()
          const dialog = page.getByRole('dialog', { name: /^新增/ })
          if (field === 'providerName') await dialog.getByPlaceholder('如 SF, ZTO').fill('SF')
          await dialog.getByLabel(/名称/).fill(`${label}-22`)
          await dialog.getByRole('button', { name: '确认' }).click()
          await expect(list.getByRole('cell', { name: `${label}-22`, exact: true })).toBeVisible()
        }
      }
      await expect.poll(() => requestedPages).toEqual([1, 2, 2, 1])
    })
  }
}

for (const { path, endpoint, numberField, label } of [
  { path: '/warehouse/check', endpoint: 'checks', numberField: 'checkNo', label: '盘点单' },
  { path: '/warehouse/inbound', endpoint: 'inbounds', numberField: 'inboundNo', label: '入库单' },
]) {
  test(`${label}总数为字符串时可翻页，按仓库筛选回到第一页`, async ({ page }) => {
    const warehouse = { id: '1987654321098765432', warehouseName: '筛选仓' }
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
      json: { code: 200, data: { records: [warehouse] } },
    }))
    await page.route(`**/api/v1/admin/warehouse/${endpoint}?*`, route => {
      const params = new URL(route.request().url()).searchParams
      const pageNumber = params.get('page')
      const filtered = params.get('warehouseId') === warehouse.id
      const number = `${filtered ? '筛选结果' : label}-${pageNumber}`
      return route.fulfill({
        json: { code: 200, data: { records: [{ [numberField]: number }], total: filtered ? '1' : '21' } },
      })
    })

    await page.goto(path)
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(page.getByRole('cell', { name: `${label}-2`, exact: true })).toBeVisible()
    await page.getByRole('combobox', { name: '仓库' }).press('Enter')
    await page.getByRole('option', { name: warehouse.warehouseName }).click()
    await page.getByRole('button', { name: '查询', exact: true }).click()
    await expect(page.getByRole('cell', { name: '筛选结果-1', exact: true })).toBeVisible()
    await expect(page.locator('.el-pagination')).toBeHidden()
  })
}

test('入库单显示所属仓库，上架明细采用实收数量并提交完整 ID', async ({ page }) => {
  const warehouse = { id: '1987654321098765432', warehouseName: '上海托管仓', stockMode: 1, status: 1 }
  const inbound = { id: '21', inboundNo: 'IN-21', warehouseId: warehouse.id, status: 1 }
  const item = { id: '1987654321098765433', skuId: '88', quantity: 9, receivedQty: 3 }
  const bin = { id: '1987654321098765434', binCode: 'A-01' }
  let submitted: unknown
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [warehouse] } },
  }))
  await page.route(`**/api/v1/admin/warehouses/${warehouse.id}/bins`, route => route.fulfill({
    json: { code: 200, data: [bin] },
  }))
  await page.route('**/api/v1/admin/warehouse/inbounds?*', route => route.fulfill({
    json: { code: 200, data: { records: [inbound], total: 1 } },
  }))
  await page.route('**/api/v1/admin/warehouse/inbounds/21', route => route.fulfill({
    json: { code: 200, data: { ...inbound, items: [item] } },
  }))
  await page.route('**/api/v1/admin/warehouse/inbounds/21/shelve', route => {
    submitted = route.request().postDataJSON()
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/warehouse/inbound')
  const row = page.getByRole('row').filter({ hasText: 'IN-21' })
  await expect(row.getByRole('cell', { name: '上海托管仓' })).toBeVisible()
  await row.getByRole('button', { name: '确认上架' }).click()
  const dialog = page.getByRole('dialog', { name: /选择库位/ })
  await expect(dialog.getByRole('cell', { name: '3', exact: true })).toBeVisible()
  await expect(dialog.getByRole('cell', { name: '9', exact: true })).toHaveCount(0)
  const confirm = dialog.getByRole('button', { name: '确认上架' })
  await expect(confirm).toBeDisabled()
  await dialog.getByText('选择库位', { exact: true }).click()
  await page.getByRole('option', { name: 'A-01' }).click()
  await confirm.click()
  await expect(dialog).toBeHidden()
  expect(submitted).toEqual({ placements: [{ itemId: item.id, binId: bin.id }] })
})

for (const paginate of [true, false]) {
  test(`入库单${paginate ? '翻页' : '重新筛选'}后忽略旧上架明细的迟到${paginate ? '成功' : '失败'}响应`, async ({ page }) => {
    const inbounds = '**/api/v1/admin/warehouse/inbounds'
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({ json: { code: 200, data: { records: [] } } }))
    await page.route('**/api/v1/admin/warehouses/1/bins', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route(`${inbounds}?*`, route => {
      const params = new URL(route.request().url()).searchParams
      const id = params.get('page') === '2' || params.has('status') ? '22' : '21'
      const records = [{ id, inboundNo: `IN-${id}`, warehouseId: '1', status: 1 }]
      return route.fulfill({ json: { code: 200, data: { records, total: 21 } } })
    })
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    const detail = `${inbounds}/21`
    await page.route(detail, async route => {
      await delayed
      if (!paginate) return route.fulfill({ status: 503, json: { message: '旧上架明细错误' } })
      return route.fulfill({ json: { code: 200, data: { items: [{ id: '31', skuId: '88' }] } } })
    })

    await page.goto('/warehouse/inbound')
    try {
      const request = page.waitForRequest(detail)
      await page.getByRole('button', { name: '确认上架' }).click()
      await request
      if (paginate) {
        await page.locator('.el-pager').getByText('2', { exact: true }).click()
      } else {
        await page.getByRole('combobox', { name: '状态' }).press('Enter')
        await page.getByRole('option', { name: '已收货' }).click()
        await page.getByRole('button', { name: '查询' }).click()
      }
      await expect(page.getByRole('cell', { name: 'IN-22' })).toBeVisible()
      const response = page.waitForResponse(detail)
      release()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.getByRole('dialog', { name: /选择库位/ })).toHaveCount(0)
      expect(await page.getByText('旧上架明细错误').count()).toBe(0)
    } finally {
      release()
    }
  })
}

test('入库单按 ID 防止重复确认收货，取消和失败后可重试', async ({ page }) => {
  const id = '2132242464185126913'
  let attempts = 0
  let received = false
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  await page.route('**/api/v1/admin/warehouse/inbounds?*', route => route.fulfill({
    json: { code: 200, data: { total: 2, records: [
      { id, inboundNo: 'IN-A', status: received ? 1 : 0 },
      { id: '2', inboundNo: 'IN-B', status: 0 },
    ] } },
  }))
  await page.route(`**/api/v1/admin/warehouse/inbounds/${id}/receive`, async route => {
    if (++attempts === 1) {
      await pending
      return route.fulfill({ json: { code: 500, message: '收货暂不可用' } })
    }
    received = true
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/warehouse/inbound')
  const row = page.getByRole('row').filter({ hasText: 'IN-A' })
  const receive = row.getByRole('button', { name: '确认收货' })
  const other = page.getByRole('row').filter({ hasText: 'IN-B' }).getByRole('button', { name: '确认收货' })
  const dialog = page.getByRole('dialog', { name: '确认收货' })
  const confirm = dialog.getByRole('button', { name: '确定' })
  await receive.click()
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(receive).toBeEnabled()
  expect(attempts).toBe(0)
  try {
    await receive.click()
    await confirm.click()
    await expect.poll(() => attempts).toBe(1)
    await expect(receive).toBeDisabled()
    await expect(other).toBeEnabled()
    await page.getByRole('button', { name: '查询', exact: true }).click()
    await expect(page.locator('.el-loading-mask')).toBeHidden()
    await expect(receive).toBeDisabled()
    await receive.dispatchEvent('click')
    await expect(dialog).toBeHidden()
  } finally {
    release()
  }
  await expect(page.getByText('收货暂不可用')).toBeVisible()
  await expect(receive).toBeEnabled()
  await receive.click()
  await confirm.click()
  await expect(row.getByText('已收货')).toBeVisible()
  expect(attempts).toBe(2)
})

test('入库单翻页、重试和收货后刷新均使用已提交筛选', async ({ page }) => {
  const listUrl = '**/api/v1/admin/warehouse/inbounds?*'
  const warehouses = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: warehouses } },
  }))
  const pageTwoQueries: Record<string, string>[] = []
  const listQueries: Record<string, string>[] = []
  let received = false
  await page.route(listUrl, route => {
    const params = new URL(route.request().url()).searchParams
    const query = Object.fromEntries(params)
    listQueries.push(query)
    const pageNumber = params.get('page')
    const warehouse = params.get('warehouseId')
    if (pageNumber === '2') {
      pageTwoQueries.push(query)
      if (pageTwoQueries.length === 1) {
        return route.fulfill({ json: { code: 503, message: '入库查询暂不可用' } })
      }
      if (pageTwoQueries.length === 2) return route.fulfill({ status: 503 })
    }
    const records = warehouse && !(pageNumber === '2' && received)
      ? [{ id: pageNumber, inboundNo: `IN-${warehouse}-${pageNumber}`, status: 0 }]
      : []
    const total = !warehouse ? '0' : warehouse === '1' && received ? '20' : '21'
    return route.fulfill({ json: { code: 200, data: { records, total } } })
  })
  await page.route('**/api/v1/admin/warehouse/inbounds/2/receive', route => {
    received = true
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/warehouse/inbound')
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '甲仓' }).click()
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '待收货' }).click()
  const search = page.getByRole('button', { name: '查询', exact: true })
  await search.click()
  const firstRow = page.getByRole('cell', { name: 'IN-1-1' })
  await expect(firstRow).toBeVisible()

  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '乙仓' }).click()
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '已收货' }).click()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  const error = page.getByRole('alert')
  await expect(error).toHaveText('入库查询暂不可用')
  await expect(firstRow).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认收货' })).toHaveCount(0)
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await retry.click()
  await expect(error).toHaveText('入库单加载失败')
  await retry.click()
  const secondRow = page.getByRole('row').filter({ hasText: 'IN-1-2' })
  await expect(secondRow).toBeVisible()

  await secondRow.getByRole('button', { name: '确认收货' }).click()
  await page.getByRole('dialog', { name: '确认收货' }).getByRole('button', { name: '确定' }).click()
  await expect(firstRow).toBeVisible()
  await expect(secondRow).toHaveCount(0)
  const expectedQuery = { page: '2', size: '20', warehouseId: '1', status: '0' }
  expect(pageTwoQueries).toEqual([expectedQuery, expectedQuery, expectedQuery, expectedQuery])
  expect(listQueries.slice(-2)).toEqual([expectedQuery, { ...expectedQuery, page: '1' }])

  const submitted = page.waitForRequest(listUrl)
  await search.click()
  expect(Object.fromEntries(new URL((await submitted).url()).searchParams)).toEqual({
    page: '1', size: '20', warehouseId: '2', status: '1',
  })
  await expect(page.getByRole('cell', { name: 'IN-2-1' })).toBeVisible()
})

test('出库列表处理业务和 HTTP 失败，按已提交筛选与当前页重试', async ({ page }) => {
  const warehouses = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: warehouses } },
  }))
  const pageTwoQueries: Record<string, string>[] = []
  await page.route('**/api/v1/admin/warehouse/outbounds?*', route => {
    const params = new URL(route.request().url()).searchParams
    const number = params.get('page')
    const warehouse = params.get('warehouseId')
    if (number === '2') {
      pageTwoQueries.push(Object.fromEntries(params))
      if (pageTwoQueries.length === 1) {
        return route.fulfill({ json: { code: 503, message: '出库查询暂不可用' } })
      }
      if (pageTwoQueries.length === 2) return route.fulfill({ status: 503 })
    }
    const records = warehouse ? [{ id: number, outboundNo: `OUT-${warehouse}-${number}`, status: 0 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: warehouse ? '21' : '0' } } })
  })

  await page.goto('/warehouse/outbound')
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '甲仓' }).click()
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '待拣货' }).click()
  const search = page.getByRole('button', { name: '查询', exact: true })
  await search.click()
  await expect(page.getByRole('cell', { name: 'OUT-1-1' })).toBeVisible()
  const pager = page.locator('.el-pager')
  await pager.getByText('2', { exact: true }).click()

  const error = page.getByRole('alert')
  await expect(error).toHaveText('出库查询暂不可用')
  await expect(page.getByRole('cell', { name: 'OUT-1-1' })).toHaveCount(0)
  await expect(page.getByText('暂无数据', { exact: true })).toHaveCount(0)
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await page.getByRole('option', { name: '乙仓' }).click()
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '拣货中' }).click()
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await retry.click()
  await expect(error).toHaveText('出库单查询失败')
  await retry.click()
  await expect(page.getByRole('cell', { name: 'OUT-1-2' })).toBeVisible()
  await expect(pager.locator('.is-active')).toHaveText('2')
  await expect(error).toHaveCount(0)
  expect(pageTwoQueries).toEqual(Array(3).fill({ page: '2', size: '20', warehouseId: '1', status: '0' }))

  await search.click()
  await expect(page.getByRole('cell', { name: 'OUT-2-1' })).toBeVisible()
})

for (const { endpoint, path, numberField, status, nextStatus, action, label } of [
  { endpoint: 'outbounds', path: 'outbound', numberField: 'outboundNo', status: '待拣货',
    nextStatus: '拣货中', action: 'pick', label: '开始拣货' },
  { endpoint: 'checks', path: 'check', numberField: 'checkNo', status: '盘点中',
    nextStatus: '已完成', action: 'complete', label: '提交盘点' },
]) {
  test(`${label}移出末页唯一记录后按已提交状态回到有效页`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
      json: { code: 200, data: { records: [] } },
    }))
    const listPath = `**/api/v1/admin/warehouse/${endpoint}`
    const listQueries: Record<string, string>[] = []
    let records = Array.from({ length: 21 }, (_, index) => ({
      id: String(index + 1), [numberField]: `单号-${index + 1}`, status: 0,
    }))
    await page.route(`${listPath}?*`, route => {
      const params = new URL(route.request().url()).searchParams
      listQueries.push(Object.fromEntries(params))
      const offset = (Number(params.get('page')) - 1) * Number(params.get('size'))
      const filtered = params.get('status') === '1' ? [] : records
      return route.fulfill({
        json: { code: 200, data: { records: filtered.slice(offset, offset + 20), total: String(filtered.length) } },
      })
    })
    await page.route(`${listPath}/21/${action}`, route => {
      records = records.filter(record => record.id !== '21')
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto(`/warehouse/${path}`)
    const statusSelect = page.getByRole('combobox', { name: '状态' })
    const search = page.getByRole('button', { name: '查询', exact: true })
    await statusSelect.press('Enter')
    await page.getByRole('option', { name: status, exact: true }).click()
    const filtered = page.waitForResponse(response => new URL(response.url()).searchParams.get('status') === '0')
    await search.click()
    await filtered
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    const lastRow = page.getByRole('row').filter({ hasText: '单号-21' })
    await expect(lastRow).toBeVisible()

    await statusSelect.press('Enter')
    await page.getByRole('option', { name: nextStatus, exact: true }).click()
    await lastRow.getByRole('button', { name: label, exact: true }).click()
    await page.getByRole('dialog', { name: label }).getByRole('button', { name: '确定' }).click()

    await expect(page.getByRole('cell', { name: '单号-1', exact: true })).toBeVisible()
    await expect(lastRow).toHaveCount(0)
    expect(listQueries.slice(-2)).toEqual([
      { page: '2', size: '20', status: '0' },
      { page: '1', size: '20', status: '0' },
    ])
  })
}

test('仓储操作同步拦截相同 ID，列表刷新不解锁仍在提交的单据', async () => {
  let writes = 0
  let refreshes = 0
  const actions = useWarehouseActions(() => { refreshes++ })
  const submit = () => { writes++; return true }
  let release!: () => void
  const waiting = new Promise<void>(resolve => { release = resolve })
  const pending = actions.run(1, async () => {
    await waiting
    return submit()
  })
  await actions.run('1', submit)
  await actions.run('2', submit)
  await actions.run(2, submit)
  expect([writes, refreshes]).toEqual([1, 1])
  actions.finishRefresh()
  expect(actions.isPending('1')).toBe(true)
  expect(actions.isPending('2')).toBe(false)
  release()
  await pending
  expect([writes, refreshes]).toEqual([2, 2])
  actions.finishRefresh()
  expect(actions.isPending(1)).toBe(false)
})

for (const { path, numberField, status, action, label } of [
  { path: 'check', numberField: 'checkNo', status: 0, action: 'complete', label: '提交盘点' },
  { path: 'check', numberField: 'checkNo', status: 2, action: 'approve-difference', label: '确认差异' },
  { path: 'outbound', numberField: 'outboundNo', status: 0, action: 'pick', label: '开始拣货' },
  { path: 'outbound', numberField: 'outboundNo', status: 1, action: 'ship', label: '确认发货' },
]) {
  test(`${label}按单据 ID 锁定至刷新完成，取消和失败后可重试`, async ({ page }) => {
    const list = `**/api/v1/admin/warehouse/${path}s`
    const id = '9223372036854775806'
    let attempts = 0
    let refreshing = false
    let releasePut!: () => void
    let releaseRefresh!: () => void
    const pendingPut = new Promise<void>(resolve => { releasePut = resolve })
    const pendingRefresh = new Promise<void>(resolve => { releaseRefresh = resolve })
    await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
      json: { code: 200, data: { records: [] } },
    }))
    await page.route(`${list}?*`, async route => {
      const records = [{ id: '9223372036854775807', [numberField]: '单据乙', status }]
      if (attempts === 2) {
        refreshing = true
        await pendingRefresh
      } else {
        records.unshift({ id, [numberField]: '单据甲', status })
      }
      return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })
    await page.route(`${list}/${id}/${action}`, async route => {
      expect(route.request().method()).toBe('PUT')
      if (++attempts === 1) {
        await pendingPut
        return route.fulfill({ json: { code: 500, message: '单据处理失败' } })
      }
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto(`/warehouse/${path}`)
    const button = (name: string) => page.getByRole('row').filter({ hasText: name }).getByRole('button', { name: label })
    const first = button('单据甲')
    const other = button('单据乙')
    const dialog = page.getByRole('dialog', { name: label })
    const confirm = dialog.getByRole('button', { name: '确定' })
    await first.click()
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(first).toBeEnabled()
    expect(attempts).toBe(0)
    try {
      await first.click()
      await confirm.click()
      await expect.poll(() => attempts).toBe(1)
      await expect(first).toBeDisabled()
      await expect(other).toBeEnabled()
      await page.getByRole('button', { name: '查询', exact: true }).click()
      await expect(page.locator('.el-loading-mask')).toBeHidden()
      await expect(first).toBeDisabled()
      await first.dispatchEvent('click')
      await expect(dialog).toBeHidden()
      releasePut()
      await expect(page.getByText('单据处理失败')).toBeVisible()
      await first.click()
      await confirm.click()
      await expect.poll(() => refreshing).toBe(true)
      await expect(first).toBeDisabled()
      await other.click()
      await dialog.getByRole('button', { name: '取消' }).click()
      await expect(other).toBeEnabled()
      await expect(first).toBeDisabled()
    } finally {
      releasePut()
      releaseRefresh()
    }
    await expect(first).toHaveCount(0)
    expect(attempts).toBe(2)
  })
}

test('两张出库单先后拣货，最新列表生效即可确认发货，无需等待旧刷新', async ({ page }) => {
  const list = '**/api/v1/admin/warehouse/outbounds'
  const picked = new Set<string>()
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  await page.route(`${list}?*`, async route => {
    const records = ['1', '2'].map(id => ({ id, outboundNo: `OUT-${id}`, status: picked.has(id) ? 1 : 0 }))
    if (picked.size === 1) await delayed
    return route.fulfill({ json: { code: 200, data: { records, total: 2 } } })
  })
  await page.route(`${list}/*/pick`, route => {
    picked.add(route.request().url().split('/').at(-2)!)
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/warehouse/outbound')
  const pick = async (id: string) => {
    const row = page.getByRole('row').filter({ hasText: `OUT-${id}` })
    await row.getByRole('button', { name: '开始拣货' }).click()
    const refresh = page.waitForRequest(`${list}?*`)
    await page.getByRole('dialog', { name: '开始拣货' }).getByRole('button', { name: '确定' }).click()
    await refresh
  }
  try {
    await pick('1')
    await pick('2')
    const ship = page.getByRole('button', { name: '确认发货' })
    await expect(ship).toHaveCount(2)
    await expect(ship.first()).toBeEnabled()
    await expect(ship.last()).toBeEnabled()
  } finally {
    release()
  }
})

test('出库状态 2 的筛选与列表均为已出库', async ({ page }) => {
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [] } },
  }))
  await page.route('**/api/v1/admin/warehouse/outbounds?*', route => {
    const records = new URL(route.request().url()).searchParams.get('status') === '2'
      ? [{ id: '1', outboundNo: 'OUT-1', status: 2, statusText: '已出库' }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.goto('/warehouse/outbound')
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '已出库' }).click()
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByRole('cell', { name: '已出库' })).toBeVisible()
})

test('停用仓仅可筛选，盘点创建保留启用轻仓、托管仓及缺失状态的仓库', async ({ page }) => {
  const records = [
    { id: '1', warehouseName: '停用仓', stockMode: 1, status: 0 },
    { id: '2', warehouseName: '轻仓', stockMode: 0, status: 1 },
    { id: '3', warehouseName: '托管仓', stockMode: 1, status: 1 },
    { id: '4', warehouseName: '历史仓' },
    { id: '5', warehouseName: '未标状态仓', status: null },
  ]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records } },
  }))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: records.slice(0, 1) } },
  }), { times: 1 })
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/warehouse/checks**', route => {
    if (route.request().method() === 'POST') writes.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  await page.goto('/warehouse/check')
  await page.getByRole('button', { name: '新增盘点单' }).click()
  const dialog = page.getByRole('dialog', { name: '新增盘点单' })
  await expect(dialog.getByText('暂无可盘点的仓库')).toBeVisible()
  await dialog.getByRole('button', { name: '确认创建' }).click()
  await expect(page.locator('.el-message')).toHaveText('请选择仓库')
  expect(writes).toEqual([])
  await dialog.getByRole('button', { name: '刷新仓库' }).click()
  await dialog.getByRole('combobox').press('Enter')
  await expect(page.getByRole('option')).toHaveText(['轻仓', '托管仓', '历史仓', '未标状态仓'])
  await page.getByRole('option', { name: '轻仓' }).click()
  await dialog.getByRole('button', { name: '确认创建' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ warehouseId: '2' }])
  await page.getByRole('combobox', { name: '仓库' }).press('Enter')
  await expect(page.getByRole('option')).toHaveText(records.map(w => w.warehouseName))
})

test('创建盘点单时只填写仓库', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '1', warehouseName: '盘点仓' }] } },
  }))
  await page.route('**/api/v1/admin/warehouse/checks**', route => route.fulfill({
    json: { code: 200, data: { records: [], total: 0 } },
  }))
  await page.goto('/warehouse/check')
  await page.getByRole('button', { name: '新增盘点单' }).click()
  const dialog = page.getByRole('dialog', { name: '新增盘点单' })
  await expect(dialog.getByPlaceholder('盘点备注')).toHaveCount(0)
  await dialog.getByRole('combobox').press('Enter')
  await page.getByRole('option', { name: '盘点仓' }).click()
  const request = page.waitForRequest(request => request.method() === 'POST'
    && new URL(request.url()).pathname === '/api/v1/admin/warehouse/checks')
  await dialog.getByRole('button', { name: '确认创建' }).click()
  expect((await request).postDataJSON()).toEqual({ warehouseId: '1' })
  await expect(dialog).toBeHidden()
})

test('入库单重试已提交状态并从真实网关加载 @live', async ({ page }) => {
  const headers = await signInAdmin(page)
  const permission = await page.request.get('/api/v1/admin/warehouse/inbounds?size=1', { headers })
  test.skip(permission.status() === 403, '当前网关测试账号缺少入库单权限')
  const listUrl = (url: URL) => url.pathname === '/api/v1/admin/warehouse/inbounds'
    && url.searchParams.has('status')
  await page.route(listUrl, route => route.fulfill({ status: 503 }), { times: 1 })
  await page.goto('/warehouse/inbound')
  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '待收货' }).click()
  await page.getByRole('button', { name: '查询', exact: true }).click()
  const error = page.getByRole('alert')
  await expect(error).toHaveText('入库单加载失败')

  await page.getByRole('combobox', { name: '状态' }).press('Enter')
  await page.getByRole('option', { name: '已收货' }).click()
  const response = page.waitForResponse(response => listUrl(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(Object.fromEntries(new URL(listing.url()).searchParams)).toEqual({ page: '1', size: '20', status: '0' })
  const data = await gatewayData<{ records: { inboundNo: string }[] }>(listing)
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-table__body tr td:first-child')).toHaveText(data.records.map(record => record.inboundNo))
})

test('创建入库单时校验 SKU 和数量，保留完整的 SKU ID', async ({ page }) => {
  const submitted: unknown[] = []
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '1', warehouseName: '上海托管仓', stockMode: 1, status: 1 }] } },
  }))
  await page.route('**/api/v1/admin/warehouse/inbounds**', route => {
    if (route.request().method() === 'POST') submitted.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })

  await page.goto('/warehouse/inbound')
  await page.getByRole('button', { name: '创建入库单' }).click()
  const dialog = page.getByRole('dialog', { name: '创建入库单' })
  await dialog.getByText('请选择仓库', { exact: true }).click()
  await page.getByRole('option', { name: '上海托管仓' }).click()
  const sku = dialog.getByPlaceholder('SKU ID')
  const quantity = dialog.getByPlaceholder('数量')
  const confirm = dialog.getByRole('button', { name: '确认创建' })
  await sku.fill('9223372036854775808')
  await confirm.click()
  await expect(page.getByText(/第 1 行.*SKU ID/)).toBeVisible()
  expect(submitted).toHaveLength(0)

  await sku.fill(' 9223372036854775807 ')
  for (const invalid of ['0', '-1', '1.5', '', '1e2', '2147483648']) {
    await quantity.fill(invalid)
    await confirm.click()
    await expect(quantity).toHaveValue(invalid)
    await expect(page.getByText(/第 1 行.*数量/).last()).toBeVisible()
  }
  expect(submitted).toHaveLength(0)

  await quantity.fill('2147483647')
  await dialog.getByRole('button', { name: '添加明细' }).click()
  await sku.last().fill('101')
  await quantity.last().fill('0')
  await confirm.click()
  await expect(page.getByText(/第 2 行.*数量/)).toBeVisible()
  expect(submitted).toHaveLength(0)
  await quantity.last().fill('1')
  await confirm.click()
  await expect(dialog).toBeHidden()
  expect(submitted).toMatchObject([{ items: [
    { skuId: '9223372036854775807', quantity: 2147483647 },
    { skuId: '101', quantity: 1 },
  ] }])
})

for (const label of ['库区', '库位']) {
  test(`${label}拦截空白必填项，修正后新增，编辑兼容无编码的历史数据`, async ({ page }) => {
    const isBin = label === '库位'
    const writes: unknown[] = []
    const zoneId = '1987654321098765432'
    await page.route('**/api/v1/admin/warehouses**', route => {
      const request = route.request()
      if (request.method() !== 'GET') writes.push(request.postDataJSON())
      const data = request.url().endsWith('/zones') ? [{ id: zoneId, zoneName: '存储区一', zoneType: 0, capacity: 5 }]
        : request.url().endsWith('/bins') ? [{ id: '3', binName: '旧库位', zoneId, capacity: 5 }]
          : { records: [{ id: '1', warehouseName: '测试仓' }], total: 1 }
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/warehouse/list')
    await page.getByRole('tab', { name: label + '管理' }).click()
    const panel = page.getByRole('tabpanel')
    await panel.getByText('选择仓库').click()
    await page.getByRole('option', { name: '测试仓' }).click()
    await panel.getByRole('button', { name: '新增' + label }).click()
    const dialog = page.getByRole('dialog')
    const name = dialog.getByPlaceholder(isBin ? '如 A-01-01' : '如 A区')
    const code = dialog.getByPlaceholder(isBin ? '如 BIN-A-0101' : '如 Z-A-001')
    const save = dialog.getByRole('button', { name: '确认' })
    await name.fill('   ')
    await save.click()
    await expect(page.getByText('请输入' + label + '名称')).toBeVisible()
    await name.fill(' 新名称 ')
    await code.fill('   ')
    await save.click()
    await expect(page.getByText('请输入' + label + '编码')).toBeVisible()
    await code.fill(' A-1 ')
    if (isBin) {
      await save.click()
      await expect(page.locator('.el-message').getByText('请选择库区')).toBeVisible()
      await dialog.getByText('请选择库区').click()
      await page.getByRole('option', { name: '存储区一' }).click()
    }
    expect(writes).toEqual([])
    await save.click()
    await expect(dialog).toBeHidden()
    expect(writes).toEqual([isBin ? { binName: '新名称', binCode: 'A-1', zoneId, capacity: 0 }
      : { zoneName: '新名称', zoneCode: 'A-1', zoneType: 0, capacity: 0 }])

    await panel.getByRole('button', { name: '编辑' }).click()
    await expect(code).toBeDisabled()
    await name.fill('   ')
    await save.click()
    await expect(dialog).toBeVisible()
    await name.fill(' 修改名称 ')
    await save.click()
    await expect(dialog).toBeHidden()
    expect(writes).toHaveLength(2)
    expect(writes[1]).toEqual(isBin ? { binName: '修改名称', capacity: 5 }
      : { zoneName: '修改名称', zoneType: 0, capacity: 5 })
  })
}

test('单仓库可分别重试库区表格、库位的库区选项和库位列表', async ({ page }) => {
  let zones = 0
  let bins = 0
  await page.route('**/api/v1/admin/warehouses**', route => {
    const url = route.request().url()
    if (url.endsWith('/zones') && ++zones % 2 === 1) {
      return route.fulfill({ json: { code: 503, message: '库区查询失败' } })
    }
    if (url.endsWith('/bins') && ++bins === 1) {
      return route.fulfill({ status: 503, json: { message: '库位查询失败' } })
    }
    const data = url.endsWith('/zones') ? [{ id: '2', zoneName: '恢复库区' }]
      : url.endsWith('/bins') ? [{ id: '3', binName: '恢复库位', zoneId: '2' }]
        : { records: [{ id: '1', warehouseName: '测试仓' }], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/warehouse/list')
  const panel = page.getByRole('tabpanel')
  for (const tab of ['库区管理', '库位管理']) {
    await page.getByRole('tab', { name: tab }).click()
    await panel.getByText('选择仓库').click()
    await page.getByRole('option', { name: '测试仓' }).click()
    await expect(page.getByRole('option')).toHaveCount(0)
    await expect(panel.getByRole('alert').filter({ hasText: '库区查询失败' })).toBeVisible()
    if (tab === '库区管理') {
      await panel.getByRole('button', { name: '重试加载库区' }).click()
      await expect(panel.getByRole('cell', { name: '恢复库区' })).toBeVisible()
    }
  }
  await expect(panel.getByRole('alert').filter({ hasText: '库位查询失败' })).toBeVisible()
  await panel.getByRole('button', { name: '重试加载库位' }).click()
  await expect(panel.getByRole('cell', { name: '恢复库位' })).toBeVisible()
  await expect(panel.getByRole('button', { name: '新增库位' })).toBeDisabled()
  await panel.getByRole('button', { name: '重试加载库区' }).click()
  await expect(panel.getByRole('cell', { name: '恢复库区' })).toBeVisible()
  await expect(panel.getByRole('button', { name: '新增库位' })).toBeEnabled()
  await expect(panel.getByRole('alert')).toHaveCount(0)
  await page.getByRole('tab', { name: '库区管理' }).click()
  await expect(panel.getByRole('cell', { name: '恢复库区' })).toBeVisible()
  expect([zones, bins]).toEqual([4, 2])
})

test('库区类型按服务端编码回显，增删改同步更新库位的库区选项', async ({ page }) => {
  test.slow()
  const labels = ['存储区', '拣货区', '退货区']
  const warehouse = { id: '1', warehouseName: '测试仓' }
  let zones: { id: string; zoneName: string; zoneCode: string; zoneType: number }[] = []
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/warehouses**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() === 'POST' || request.method() === 'PUT') {
      const body = request.postDataJSON()
      writes.push(body)
      zones = [{ ...zones[0], ...body, id: '11' }]
    } else if (request.method() === 'DELETE') {
      zones = []
    }
    const data = path.endsWith('/zones') ? zones.map(zone => ({ ...zone, zoneTypeText: labels[zone.zoneType] }))
      : path.endsWith('/bins') ? [] : { records: [warehouse], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/warehouse/list')
  const zoneTab = page.getByRole('tab', { name: '库区管理' })
  const binTab = page.getByRole('tab', { name: '库位管理' })
  const panel = page.getByRole('tabpanel', { name: '库区管理' })
  const addBin = page.getByRole('button', { name: '新增库位' })
  const dialog = page.getByRole('dialog')
  for (const tab of [binTab, zoneTab]) {
    await tab.click()
    await page.getByText('选择仓库', { exact: true }).filter({ visible: true }).click()
    await page.getByRole('option', { name: '测试仓' }).click()
    await expect(page.getByRole('option')).toHaveCount(0)
  }

  for (const [type, label] of labels.entries()) {
    const name = 'A区-' + type
    await panel.getByRole('button', { name: type === 0 ? '新增库区' : '编辑' }).click()
    await dialog.getByPlaceholder('如 A区').fill(name)
    if (type === 0) {
      await dialog.getByPlaceholder('如 Z-A-001').fill('Z-A')
      await expect(dialog.getByText('存储区', { exact: true })).toBeVisible()
    } else {
      await dialog.getByText(labels[type - 1], { exact: true }).click()
      await expect(page.getByRole('option')).toHaveText(labels)
      await page.getByRole('option', { name: label }).click()
    }
    await dialog.getByRole('button', { name: '确认' }).click()
    await expect(dialog).toBeHidden()
    await expect(panel.getByRole('cell', { name: label, exact: true })).toBeVisible()
    expect(writes[type]).toMatchObject({ zoneName: name, zoneType: type })

    await binTab.click()
    await addBin.click()
    await dialog.getByText('请选择库区', { exact: true }).click()
    await expect(page.getByRole('option')).toHaveText([name])
    await page.getByRole('option', { name }).click()
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
    await zoneTab.click()
  }
  await panel.getByRole('button', { name: '删除' }).click()
  await dialog.getByRole('button', { name: '确定' }).click()
  await expect(panel.getByRole('button', { name: '删除' })).toHaveCount(0)
  await binTab.click()
  await expect(addBin).toBeDisabled()
})

test('历史库区仅改名称时不重新提交或替换未定义的类型', async ({ page }) => {
  const warehouse = { id: '1', warehouseName: '测试仓' }
  const zone = { id: '11', zoneCode: 'OLD', zoneName: '旧库区', zoneType: 4, zoneTypeText: '4', capacity: 10 }
  let update: unknown
  await page.route('**/api/v1/admin/warehouses**', route => {
    const request = route.request()
    if (request.method() === 'PUT') {
      update = request.postDataJSON()
      return route.fulfill({ json: { code: 200 } })
    }
    const data = request.url().endsWith('/zones') ? [zone] : { records: [warehouse], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/warehouse/list')
  await page.getByRole('tab', { name: '库区管理' }).click()
  const panel = page.getByRole('tabpanel', { name: '库区管理' })
  await panel.getByText('选择仓库', { exact: true }).click()
  await page.getByRole('option', { name: '测试仓' }).click()
  await panel.getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByPlaceholder('如 A区').fill('新名称')
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(dialog).toBeHidden()
  expect(update).toEqual({ zoneName: '新名称', capacity: 10 })
})

test('库区修改后的刷新迟到时不能覆盖库位页签新选的仓库', async ({ page }) => {
  const warehouses = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
  let changed = false
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/warehouses**', async route => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'PUT') {
      changed = true
      return route.fulfill({ json: { code: 200 } })
    }
    if (path.endsWith('/1/zones') && changed) await delayed
    const data = path.endsWith('/1/zones') ? [{ id: '11', zoneName: changed ? '甲新区' : '甲库区', zoneType: 0 }]
      : path.endsWith('/2/zones') ? [{ id: '22', zoneName: '乙库区' }]
        : path.endsWith('/bins') ? [{ id: '33', zoneId: path.endsWith('/1/bins') ? '11' : '22' }]
          : { records: warehouses, total: 2 }
    return route.fulfill({ json: { code: 200, data } })
  })
  try {
    await page.goto('/warehouse/list')
    for (const tab of ['库位管理', '库区管理']) {
      await page.getByRole('tab', { name: tab }).click()
      const panel = page.getByRole('tabpanel', { name: tab })
      await panel.getByText('选择仓库', { exact: true }).click()
      await page.getByRole('option', { name: '甲仓' }).click()
      await expect(page.getByRole('option')).toHaveCount(0)
      await expect(panel.getByRole('cell', { name: '甲库区' })).toBeVisible()
    }
    await page.getByRole('button', { name: '编辑', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('如 A区').fill('甲新区')
    const refresh = page.waitForRequest('**/api/v1/admin/warehouses/1/zones')
    await dialog.getByRole('button', { name: '确认' }).click()
    await refresh
    await page.getByRole('tab', { name: '库位管理' }).click()
    const bins = page.getByRole('tabpanel', { name: '库位管理' })
    await bins.getByText('甲仓', { exact: true }).click()
    await page.getByRole('option', { name: '乙仓' }).click()
    await expect(bins.getByRole('cell', { name: '乙库区' })).toBeVisible()
    release()
    await page.getByRole('tab', { name: '库区管理' }).click()
    await expect(page.getByRole('cell', { name: '甲新区' })).toBeVisible()
    await page.getByRole('tab', { name: '库位管理' }).click()
    await expect(bins.getByRole('cell', { name: '乙库区' })).toBeVisible()
  } finally {
    release()
  }
})

test('切换库区所属仓库后，旧请求不能覆盖当前仓库的库区', async ({ page }) => {
  const warehouses = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
  await page.route('**/api/v1/admin/warehouses?*', route => route.fulfill({
    json: { code: 200, data: { records: warehouses, total: 2 } },
  }))
  let releaseFirst!: () => void
  const delayed = new Promise<void>(resolve => { releaseFirst = resolve })
  await page.route('**/api/v1/admin/warehouses/*/zones', async route => {
    const first = route.request().url().endsWith('/1/zones')
    if (first) await delayed
    return route.fulfill({ json: { code: 200, data: [{ id: first ? '11' : '22', zoneName: first ? '甲库区' : '乙库区' }] } })
  })

  try {
    await page.goto('/warehouse/list')
    await page.getByRole('tab', { name: '库区管理' }).click()
    const panel = page.getByRole('tabpanel', { name: '库区管理' })
    await panel.getByText('选择仓库', { exact: true }).click()
    const firstRequest = page.waitForRequest('**/api/v1/admin/warehouses/1/zones')
    await page.getByRole('option', { name: '甲仓' }).click()
    await firstRequest
    await panel.getByText('甲仓', { exact: true }).click()
    await page.getByRole('option', { name: '乙仓' }).click()
    await expect(panel.getByRole('cell', { name: '乙库区' })).toBeVisible()

    const firstResponse = page.waitForResponse('**/api/v1/admin/warehouses/1/zones')
    releaseFirst()
    await (await firstResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(panel.getByRole('cell', { name: '乙库区' })).toBeVisible()
    await expect(panel.getByRole('cell', { name: '甲库区' })).toHaveCount(0)
  } finally {
    releaseFirst()
  }
})

for (const sameWarehouse of [true, false]) {
  test(`删除仓库后清除关联选择，${sameWarehouse ? '忽略迟到的库区和库位响应' : '保留其他仓库的库位和选项'}`, async ({ page }) => {
    let records = [{ id: '1', warehouseName: '甲仓' }, { id: '2', warehouseName: '乙仓' }]
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    let zoneLoads = 0
    await page.route('**/api/v1/admin/warehouses**', async route => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      if (request.method() === 'DELETE') {
        records = records.slice(1)
        return route.fulfill({ json: { code: 200 } })
      }
      if (path.endsWith('/1/bins') || (path.endsWith('/1/zones') && ++zoneLoads > 1)) await delayed
      const prefix = path.includes('/warehouses/1/') ? '甲' : '乙'
      const data = path.endsWith('/zones') ? [{ id: '11', zoneName: prefix + '库区' }]
        : path.endsWith('/bins') ? [{ id: '22', zoneId: '11', binName: prefix + '库位' }]
          : { records, total: records.length }
      return route.fulfill({ json: { code: 200, data } })
    })
    try {
      await page.goto('/warehouse/list')
      const panel = page.getByRole('tabpanel')
      await page.getByRole('tab', { name: '库区管理' }).click()
      await panel.getByText('选择仓库').click()
      await page.getByRole('option', { name: '甲仓' }).click()
      await expect(page.getByRole('option')).toHaveCount(0)
      await expect(panel.getByRole('cell', { name: '甲库区' })).toBeVisible()
      await page.getByRole('tab', { name: '库位管理' }).click()
      await panel.getByText('选择仓库').click()
      const pending = sameWarehouse ? ['zones', 'bins'].map(path =>
        page.waitForResponse('**/api/v1/admin/warehouses/1/' + path)) : []
      await page.getByRole('option', { name: sameWarehouse ? '甲仓' : '乙仓' }).click()
      if (sameWarehouse) await expect.poll(() => zoneLoads).toBe(2)
      else await expect(panel.getByRole('cell', { name: '乙库区' })).toBeVisible()

      await page.getByRole('tab', { name: '仓库管理' }).click()
      await panel.getByRole('row').filter({ hasText: '甲仓' }).getByRole('button', { name: '删除' }).click()
      await page.getByRole('dialog').getByRole('button', { name: '确定' }).click()
      await expect(panel.getByRole('cell', { name: '甲仓' })).toHaveCount(0)
      release()
      await Promise.all(pending.map(async response => (await response).finished()))
      await page.getByRole('tab', { name: '库区管理' }).click()
      await expect(panel.getByText('选择仓库')).toBeVisible()
      await expect(panel.getByRole('button', { name: '新增库区' })).toBeDisabled()
      await expect(panel.getByRole('cell', { name: '甲库区' })).toHaveCount(0)
      await page.getByRole('tab', { name: '库位管理' }).click()
      await expect(panel.getByText(sameWarehouse ? '选择仓库' : '乙仓', { exact: true })).toBeVisible()
      await expect(panel.getByRole('button', { name: '新增库位' })).toBeEnabled({ enabled: !sameWarehouse })
      await expect(panel.getByRole('cell', { name: '甲库位' })).toHaveCount(0)
      if (!sameWarehouse) await expect(panel.getByRole('cell', { name: '乙库区' })).toBeVisible()
    } finally {
      release()
    }
  })
}

test('仓库、库区和库位操作被业务拒绝时显示服务端错误', async ({ page }) => {
  const warehouse = { id: '1', warehouseName: '测试仓', status: 1 }
  await page.route('**/api/v1/admin/warehouses**', route => {
    const { pathname } = new URL(route.request().url())
    if (route.request().method() !== 'GET') {
      const message = pathname.endsWith('/status') ? '仓库停用失败'
        : pathname.includes('/zones/') ? '库区包含库位'
          : pathname.includes('/bins/') ? '库位仍有库存' : '仓库仍有库存'
      return route.fulfill({ json: { code: 50030004, message } })
    }
    const data = pathname.endsWith('/zones') ? [{ id: '2', zoneName: '测试库区' }]
      : pathname.endsWith('/bins') ? [{ id: '3', zoneId: '2', binName: '测试库位' }]
        : { records: [warehouse], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/warehouse/list')
  await page.getByRole('button', { name: '停用', exact: true }).click()
  await expect(page.getByText('仓库停用失败', { exact: true })).toBeVisible()
  await expect(page.getByText('已停用', { exact: true })).toHaveCount(0)

  for (const [tab, message] of [['仓库管理', '仓库仍有库存'], ['库区管理', '库区包含库位'], ['库位管理', '库位仍有库存']]) {
    await page.getByRole('tab', { name: tab }).click()
    const panel = page.getByRole('tabpanel', { name: tab })
    if (tab !== '仓库管理') {
      await panel.getByText('选择仓库', { exact: true }).click()
      await page.getByRole('option', { name: '测试仓' }).click()
    }
    await panel.getByRole('button', { name: '删除' }).click()
    await page.getByRole('dialog', { name: '确认删除' }).getByRole('button', { name: '确定' }).click()
    await expect(page.getByText(message, { exact: true })).toBeVisible()
    await expect(page.getByText('已删除', { exact: true })).toHaveCount(0)
    await expect(panel.getByRole('button', { name: '删除' })).toBeVisible()
  }
})

test('编辑仓库保存期间锁定表单，失败后保留草稿并可修改重试', async ({ page }) => {
  const warehouse = { id: '1', warehouseName: '测试仓', warehouseCode: 'WH-1', warehouseType: 0, stockMode: 1 }
  const names: string[] = []
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/warehouses**', async route => {
    const request = route.request()
    if (request.method() === 'GET') {
      return route.fulfill({ json: { code: 200, data: { records: [warehouse], total: 1 } } })
    }
    names.push(request.postDataJSON().warehouseName)
    if (names.length === 1) {
      await pending
      return route.fulfill({ status: 503, json: { message: '仓库服务繁忙' } })
    }
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/warehouse/list')
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑仓库' })
  const name = dialog.getByPlaceholder('如 上海中心仓')
  const save = dialog.getByRole('button', { name: '确认' })
  await name.fill('中心仓')
  try {
    await save.click()
    await expect.poll(() => names).toEqual(['中心仓'])
    await expect(name).toBeDisabled()
    await expect(dialog.getByPlaceholder('仓库详细地址')).toBeDisabled()
    await expect(dialog.getByRole('combobox', { name: '库存模式' })).toBeDisabled()
    await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeVisible()
  } finally {
    release()
  }
  await expect(page.getByText('仓库服务繁忙')).toBeVisible()
  await expect(name).toHaveValue('中心仓')
  await expect(dialog.getByPlaceholder('如 WH-SH-001')).toBeDisabled()
  await name.fill('上海中心仓')
  await save.click()
  await expect(dialog).toBeHidden()
  expect(names).toEqual(['中心仓', '上海中心仓'])
})

test('仓库取消编辑后新增不带旧地址，提交整数枚举且业务拒绝时保留表单', async ({ page }) => {
  const warehouse = {
    id: '1', warehouseName: '测试仓', warehouseCode: 'TEST-WH',
    warehouseType: 0, warehouseTypeText: '平台仓', stockMode: 0, stockModeText: '轻仓', status: 1,
    province: '江苏省', city: '南京市', district: '鼓楼区', address: '一号路',
    contactName: '张三', contactPhone: '13800000000',
  }
  const requests: { method: string; body: unknown }[] = []
  await page.route('**/api/v1/admin/warehouses**', route => {
    const request = route.request()
    if (request.method() === 'GET') {
      return route.fulfill({ json: { code: 200, data: { records: [warehouse], total: 1 } } })
    }
    requests.push({ method: request.method(), body: request.postDataJSON() })
    return route.fulfill({
      json: requests.length === 1 ? { code: 50030002, message: '仓库编码已存在' } : { code: 200 },
    })
  })

  await page.goto('/warehouse/list')
  const dialog = page.getByRole('dialog')
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await expect(dialog.getByPlaceholder('仓库详细地址')).toHaveValue('一号路')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: '新增仓库' }).click()
  await expect(dialog.getByPlaceholder('仓库详细地址')).toHaveValue('')
  await dialog.getByPlaceholder('如 上海中心仓').fill('中心仓')
  await dialog.getByPlaceholder('如 WH-SH-001').fill('TEST-WH')
  await dialog.locator('.el-select').first().click()
  await page.getByRole('option', { name: '平台仓' }).click()
  await dialog.locator('.el-select').nth(1).click()
  await page.getByRole('option', { name: '轻仓' }).click()
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(page.getByText('仓库编码已存在')).toBeVisible()
  await expect(dialog.getByPlaceholder('如 上海中心仓')).toHaveValue('中心仓')
  await dialog.getByPlaceholder('如 WH-SH-001').fill('TEST-WH-2')
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(dialog).toBeHidden()

  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await expect(dialog.getByText('平台仓', { exact: true })).toBeVisible()
  await expect(dialog.getByText('轻仓', { exact: true })).toBeVisible()
  await dialog.locator('.el-select').nth(1).click()
  await page.getByRole('option', { name: '托管' }).click()
  await dialog.getByRole('button', { name: '确认' }).click()
  await expect(dialog).toBeHidden()
  const created = {
    warehouseName: '中心仓', warehouseType: 0, stockMode: 0,
    merchantId: '', address: '', contactName: '', contactPhone: '',
  }
  expect(requests).toEqual([
    { method: 'POST', body: { ...created, warehouseCode: 'TEST-WH' } },
    { method: 'POST', body: { ...created, warehouseCode: 'TEST-WH-2' } },
    { method: 'PUT', body: {
      warehouseName: '测试仓', warehouseType: 0, stockMode: 1, merchantId: '',
      address: '一号路', contactName: '张三', contactPhone: '13800000000',
    } },
  ])
})

test('新建秒杀场次拒绝空白名称、缺失时间及非递增时间，修正后可保存', async ({ page }) => {
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/seckill/**', route => {
    if (route.request().method() === 'POST') writes.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '新建场次' }).click()
  const dialog = page.getByRole('dialog', { name: '新建秒杀场次' })
  const name = dialog.getByLabel('场次名称')
  const dates = dialog.locator('.el-date-editor input')
  const save = dialog.getByRole('button', { name: '保存' })
  const startTime = '2030-01-01 12:00:00'
  const endTime = '2030-01-01 12:00:01'
  await name.fill('   ')
  await save.click()
  await expect(page.getByText('请输入场次名称')).toBeVisible()
  await name.fill(' 午间场 ')
  await save.click()
  await expect(page.getByText('请选择开始时间')).toBeVisible()
  await dates.first().fill(startTime)
  await dates.first().press('Enter')
  await save.click()
  await expect(page.getByText('请选择结束时间')).toBeVisible()
  for (const invalidEnd of ['2030-01-01 11:59:59', startTime]) {
    await dates.last().fill(invalidEnd)
    await dates.last().press('Enter')
    await save.click()
    await expect(page.getByText('结束时间必须晚于开始时间').last()).toBeVisible()
    await expect(dates.last()).toHaveValue(invalidEnd)
  }
  expect(writes).toEqual([])
  await dates.last().fill(endTime)
  await dates.last().press('Enter')
  await save.click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ name: '午间场', startTime, endTime, status: 0 }])
})

test('平台秒杀场次保存期间锁定弹窗，失败后保留输入供修改重试', async ({ page }) => {
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/seckill/**', async route => {
    const request = route.request()
    if (request.method() === 'POST') {
      writes.push({ path: new URL(request.url()).pathname, body: request.postDataJSON() })
      if (writes.length === 1) {
        await delayed
        return route.fulfill({ json: { code: 400, message: '场次名称已存在' } })
      }
      return route.fulfill({ json: { code: 200 } })
    }
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })

  await page.goto('/seckill')
  const open = page.getByRole('button', { name: '新建场次' })
  await open.click()
  const dialog = page.getByRole('dialog', { name: '新建秒杀场次' })
  const name = dialog.getByLabel('场次名称')
  const dates = dialog.locator('.el-date-editor input')
  const draft = { name: '午间场', startTime: '2030-01-01 12:00:00', endTime: '2030-01-01 13:00:00', status: 0 }
  const save = dialog.getByRole('button', { name: '保存' })
  const cancel = dialog.getByRole('button', { name: '取消' })
  try {
    await name.fill(draft.name)
    await dates.first().fill(draft.startTime)
    await dates.first().press('Enter')
    await dates.last().fill(draft.endTime)
    await dates.last().press('Enter')
    await save.click()
    await expect.poll(() => writes.length).toBe(1)
    await expect(name).toBeDisabled()
    await expect(dates.first()).toBeDisabled()
    await expect(dates.last()).toBeDisabled()
    await expect(cancel).toBeDisabled()
    await expect(dialog.locator('.el-dialog__headerbtn')).toBeHidden()
    await page.keyboard.press('Escape')
    await page.mouse.click(10, 10)
    await expect(dialog).toBeVisible()
  } finally {
    release()
  }
  await expect(page.getByText('场次名称已存在')).toBeVisible()
  await expect(cancel).toBeEnabled()
  await expect(dialog.locator('.el-dialog__headerbtn')).toBeVisible()
  await expect(name).toHaveValue(draft.name)
  await expect(dates.first()).toHaveValue(draft.startTime)
  await expect(dates.last()).toHaveValue(draft.endTime)
  await name.fill('午间加场')
  await save.click()
  await expect(dialog).toBeHidden()
  const path = '/api/v1/admin/seckill/sessions'
  expect(writes).toEqual([{ path, body: draft }, { path, body: { ...draft, name: '午间加场' } }])
  await open.click()
  await expect(name).toHaveValue('')
})

test('秒杀商品可选择场次列表第二页的数据并保留完整的 SPU 和 SKU ID', async ({ page }) => {
  let submitted: unknown
  await page.route('**/api/v1/admin/seckill/**', route => {
    const request = route.request()
    if (request.method() === 'POST') {
      submitted = request.postDataJSON()
      return route.fulfill({ json: { code: 200 } })
    }
    const url = new URL(request.url())
    if (!url.pathname.endsWith('/sessions')) {
      return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
    }
    const pageNumber = Number(url.searchParams.get('page'))
    const records = pageNumber === 1
      ? Array.from({ length: 10 }, (_, index) => ({ id: String(index + 1), name: `场次-${index + 1}` }))
      : [{ id: '1987654321098765431', name: '第二页场次' }]
    return route.fulfill({ json: { code: 200, data: { records, total: '11' } } })
  })

  await page.goto('/seckill')
  await page.getByRole('button', { name: '添加商品' }).click()
  const dialog = page.getByRole('dialog', { name: '添加秒杀商品' })
  await dialog.locator('.el-pager').getByText('2', { exact: true }).click()
  await dialog.getByRole('combobox', { name: '场次' }).press('Enter')
  await page.getByRole('option', { name: '第二页场次' }).click()
  await dialog.locator('.el-pager').getByText('1', { exact: true }).click()
  await expect(dialog.getByText('第二页场次', { exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: '场次-1', exact: true })).toBeVisible()
  await dialog.getByRole('textbox', { name: '商品名称' }).fill('测试商品')
  await dialog.getByRole('textbox', { name: 'SPU ID' }).fill('1987654321098765432')
  const sku = dialog.getByRole('textbox', { name: 'SKU ID' })
  await sku.fill('9223372036854775808')
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(page.getByText('请输入有效的 SPU ID 和 SKU ID')).toBeVisible()
  expect(submitted).toBeUndefined()
  await sku.fill('9223372036854775807')
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(dialog).toBeHidden()
  expect(submitted).toMatchObject({
    sessionId: '1987654321098765431', spuId: '1987654321098765432', skuId: '9223372036854775807',
  })
})

test('平台秒杀商品拦截空白名称、缺失价格和非法库存，允许零元和最大库存', async ({ page }) => {
  const writes: unknown[] = []
  await page.route('**/api/v1/admin/seckill/**', route => {
    const request = route.request()
    if (request.method() === 'POST') writes.push(request.postDataJSON())
    const records = request.url().includes('/sessions') ? [{ id: '1', name: '限时场' }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '添加商品' }).click()
  const dialog = page.getByRole('dialog', { name: '添加秒杀商品' })
  const save = dialog.getByRole('button', { name: '保存' })
  const name = dialog.getByLabel('商品名称')
  await dialog.getByRole('combobox', { name: '场次' }).press('Enter')
  await page.getByRole('option', { name: '限时场' }).click()
  await dialog.getByLabel('SPU ID').fill('1987654321098765432')
  await dialog.getByLabel('SKU ID').fill('9223372036854775807')
  await name.fill('   ')
  await save.click()
  await expect(page.getByText('请输入商品名称')).toBeVisible()
  await name.fill('  赠品  ')
  for (const label of ['原价', '秒杀价']) {
    const price = dialog.getByLabel(label)
    for (const value of ['', '-0.01']) {
      await price.fill(value)
      await save.click()
      await expect(page.getByText(`请输入有效的${label}`).last()).toBeVisible()
      await expect(price).toHaveValue(value)
    }
    await price.fill('0')
  }
  const stock = dialog.getByLabel('库存')
  for (const value of ['1.5', '2147483648', '0', '-1', '']) {
    await stock.fill(value)
    await save.click()
    await expect(page.getByText('库存必须为 1 到 2147483647 的整数').last()).toBeVisible()
    await expect(stock).toHaveValue(value)
    expect(writes).toEqual([])
  }
  await stock.fill('2147483647')
  await save.click()
  await expect(dialog).toBeHidden()
  expect(writes).toMatchObject([{
    sessionId: '1', name: '赠品', spuId: '1987654321098765432', skuId: '9223372036854775807',
    originalPrice: 0, seckillPrice: 0, stockCount: 2147483647, remainingCount: 2147483647,
  }])
})

test('秒杀商品保存期间锁定表单和场次分页，失败后保留草稿并按新库存重试', async ({ page }) => {
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  const writes: unknown[] = []
  const draft = {
    sessionId: '1987654321098765431', name: '测试商品', spuId: '1987654321098765432',
    skuId: '9223372036854775807', originalPrice: 99, seckillPrice: 39, stockCount: 20,
  }
  await page.route('**/api/v1/admin/seckill/sessions?*', route => route.fulfill({ json: {
    code: 200, data: { records: [{ id: draft.sessionId, name: '午间场' }], total: 11 },
  } }))
  await page.route('**/api/v1/admin/seckill/items*', async route => {
    if (route.request().method() === 'POST') {
      writes.push(route.request().postDataJSON())
      if (writes.length === 1) {
        await delayed
        return route.fulfill({ json: { code: 400, message: '可用库存不足' } })
      }
    }
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '添加商品' }).click()
  const dialog = page.getByRole('dialog', { name: '添加秒杀商品' })
  const session = dialog.getByRole('combobox', { name: '场次' })
  const next = dialog.locator('.btn-next')
  const save = dialog.getByRole('button', { name: '保存' })
  const stock = dialog.getByRole('spinbutton', { name: '库存' })
  await session.press('Enter')
  await page.getByRole('option', { name: '午间场' }).click()
  await dialog.getByLabel('商品名称').fill(draft.name)
  await dialog.getByLabel('SPU ID').fill(draft.spuId)
  await dialog.getByLabel('SKU ID').fill(draft.skuId)
  await dialog.getByRole('spinbutton', { name: '原价' }).fill(String(draft.originalPrice))
  await dialog.getByRole('spinbutton', { name: '秒杀价' }).fill(String(draft.seckillPrice))
  await stock.fill(String(draft.stockCount))
  await expect(next).toBeEnabled()
  try {
    await save.click()
    await expect.poll(() => writes.length).toBe(1)
    await expect(session).toBeDisabled()
    await expect(dialog.locator('form input:enabled')).toHaveCount(0)
    await expect(next).toBeDisabled()
  } finally {
    release()
  }
  await expect(page.getByText('可用库存不足')).toBeVisible()
  await expect(session).toBeEnabled()
  await expect(next).toBeEnabled()
  await expect(stock).toHaveValue('20')
  await stock.fill('10')
  await save.click()
  await expect(dialog).toBeHidden()
  expect(writes).toMatchObject([
    { ...draft, remainingCount: 20 },
    { ...draft, stockCount: 10, remainingCount: 10 },
  ])
})

test('秒杀场次和商品分页分别使用各自的页码和每页条数', async ({ page }) => {
  let releaseSessions!: () => void
  const delayedSessions = new Promise<void>(resolve => { releaseSessions = resolve })
  await page.route('**/api/v1/admin/seckill/**', async route => {
    const url = new URL(route.request().url())
    const pageNumber = Number(url.searchParams.get('page'))
    const size = Number(url.searchParams.get('size'))
    const start = (pageNumber - 1) * size
    const isSession = url.pathname.endsWith('/sessions')
    if (isSession && pageNumber === 1 && size === 20) await delayedSessions
    const label = isSession ? '场次' : '商品'
    const total = 45
    const records = Array.from({ length: Math.min(size, total - start) }, (_, index) => {
      const id = start + index + 1
      return { id, name: `${label}-${id}` }
    })
    return route.fulfill({ json: { code: 200, data: { records, total } } })
  })

  try {
    await page.goto('/seckill')
    const sessions = page.getByRole('tabpanel', { name: '秒杀场次' })
    await expect(sessions.getByRole('cell', { name: '场次-10', exact: true })).toBeVisible()
    const sessionSize = sessions.locator('.el-pagination__sizes').getByRole('combobox')
    await sessionSize.press('Enter')
    await page.locator(`[id="${await sessionSize.getAttribute('aria-controls')}"]`)
      .getByRole('option', { name: /20\s*条\/页/ }).click()
    await expect(sessions.locator('.el-loading-mask')).toBeVisible()

    await page.getByRole('tab', { name: '秒杀商品' }).click()
    const items = page.getByRole('tabpanel', { name: '秒杀商品' })
    await items.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(items.getByRole('cell', { name: '商品-11', exact: true })).toBeVisible()
    await expect(items.locator('.el-loading-mask')).toBeHidden()
    const itemSize = items.locator('.el-pagination__sizes').getByRole('combobox')
    await itemSize.press('Enter')
    await page.locator(`[id="${await itemSize.getAttribute('aria-controls')}"]`)
      .getByRole('option', { name: /50\s*条\/页/ }).click()
    await expect(items.getByRole('cell', { name: '商品-45', exact: true })).toBeVisible()

    await page.getByRole('tab', { name: '秒杀场次' }).click()
    await expect(sessions.locator('.el-loading-mask')).toBeVisible()
    releaseSessions()
    await expect(sessions.getByRole('cell', { name: '场次-20', exact: true })).toBeVisible()
    await sessions.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(sessions.getByRole('cell', { name: '场次-21', exact: true })).toBeVisible()
  } finally {
    releaseSessions()
  }
})

test('后台加载秒杀商品失败后切换标签仍可重试，场次列表不受影响', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/admin/seckill/**', route => {
    const url = new URL(route.request().url())
    const isItem = url.pathname.endsWith('/items')
    if (isItem) {
      queries.push(Object.fromEntries(url.searchParams))
      if (queries.length === 1) return route.fulfill({ status: 503 })
    }
    return route.fulfill({ json: { code: 200, data: {
      records: [{ id: '1', name: isItem ? '恢复商品' : '正常场次' }], total: 1,
    } } })
  })
  await page.goto('/seckill')
  const row = page.getByRole('cell', { name: '正常场次' })
  await expect(row).toBeVisible()
  await expect.poll(() => queries.length).toBe(1)
  await page.getByRole('tab', { name: '秒杀商品' }).click()
  const items = page.getByRole('tabpanel', { name: '秒杀商品' })
  await expect(items.getByRole('alert')).toHaveText('秒杀商品加载失败')
  await expect(items.locator('.el-pagination, .el-table')).toHaveCount(0)
  await items.getByRole('button', { name: '重试' }).click()
  await expect(items.getByRole('cell', { name: '恢复商品' })).toBeVisible()
  await expect(items.getByRole('alert')).toHaveCount(0)
  expect(queries).toEqual(Array(2).fill({ page: '1', size: '10' }))
  await page.getByRole('tab', { name: '秒杀场次' }).click()
  await expect(row).toBeVisible()
})

test('秒杀场次翻页失败时隐藏旧分页，连续重试只请求一次原页', async ({ page }) => {
  let release!: () => void
  const delayed = new Promise<void>(resolve => { release = resolve })
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/admin/seckill/**', async route => {
    const url = new URL(route.request().url())
    const current = url.searchParams.get('page')
    if (url.pathname.endsWith('/sessions')) {
      queries.push(Object.fromEntries(url.searchParams))
      if (queries.length === 2) return route.fulfill({ json: { code: 503, message: '场次查询暂不可用' } })
      if (queries.length === 3) await delayed
    }
    return route.fulfill({ json: { code: 200, data: {
      records: [{ id: current, name: `场次-${current}` }], total: 21,
    } } })
  })
  await page.goto('/seckill')
  const sessions = page.getByRole('tabpanel', { name: '秒杀场次' })
  await sessions.locator('.el-pager').getByText('2', { exact: true }).click()
  await expect(sessions.getByRole('alert')).toHaveText('场次查询暂不可用')
  await expect(sessions.locator('.el-pagination, .el-table')).toHaveCount(0)
  const retry = sessions.getByRole('button', { name: '重试' })
  try {
    await retry.evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    await expect.poll(() => queries.length).toBe(3)
    await expect(retry).toBeDisabled()
    await expect(sessions.locator('.el-pagination')).toHaveCount(0)
  } finally {
    release()
  }
  await expect(sessions.getByRole('cell', { name: '场次-2' })).toBeVisible()
  await expect(sessions.locator('.el-pager .is-active')).toHaveText('2')
  await expect(sessions.getByRole('alert')).toHaveCount(0)
  expect(queries).toEqual(['1', '2', '2'].map(page => ({ page, size: '10' })))
})

for (const lateFailure of [false, true]) {
  test(`秒杀商品迟到的${lateFailure ? '失败' : '成功'}响应不会覆盖当前页`, async ({ page }) => {
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    const secondPage = (url: URL) => url.pathname.endsWith('/items') && url.searchParams.get('page') === '2'
    await page.route('**/api/v1/admin/seckill/**', async route => {
      const url = new URL(route.request().url())
      const current = url.searchParams.get('page')
      if (secondPage(url)) {
        await delayed
        if (lateFailure) return route.fulfill({ status: 503 })
      }
      if (!lateFailure && current === '3') return route.fulfill({ json: { code: 503, message: '第三页不可用' } })
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: current, name: `商品-${current}` }], total: 21,
      } } })
    })
    try {
      await page.goto('/seckill')
      await page.getByRole('tab', { name: '秒杀商品' }).click()
      const items = page.getByRole('tabpanel', { name: '秒杀商品' })
      const pager = items.locator('.el-pager')
      const request = page.waitForRequest(req => secondPage(new URL(req.url())))
      await pager.getByText('2', { exact: true }).click()
      await request
      await pager.getByText('3', { exact: true }).click()
      const current = lateFailure ? items.getByRole('cell', { name: '商品-3' }) : items.getByRole('alert')
      const text = lateFailure ? '商品-3' : '第三页不可用'
      await expect(current).toHaveText(text)
      const response = page.waitForResponse(res => secondPage(new URL(res.url())))
      release()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(current).toHaveText(text)
    } finally {
      release()
    }
  })
}

test('秒杀列表按开放时间展示未开始、进行中和已结束', async ({ page }) => {
  const now = Date.now()
  const session = (id: number, name: string, start: number, end: number) => ({
    id, name, status: 0, startTime: new Date(now + start).toISOString(), endTime: new Date(now + end).toISOString()
  })
  await page.route('**/api/v1/admin/seckill/**', route => {
    const records = new URL(route.request().url()).pathname.endsWith('/sessions') ? [
      session(1, '未来场次', 60000, 120000),
      session(2, '开放场次', -60000, 60000),
      session(3, '历史场次', -120000, -60000)
    ] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.goto('/seckill')
  await expect(page.getByRole('row', { name: /未来场次/ })).toContainText('未开始')
  await expect(page.getByRole('row', { name: /开放场次/ })).toContainText('进行中')
  await expect(page.getByRole('row', { name: /历史场次/ })).toContainText('已结束')
})
