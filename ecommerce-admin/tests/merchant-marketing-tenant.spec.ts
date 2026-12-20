import { expect, test } from '@playwright/test'

test.describe('Merchant marketing tenant routes', () => {
  test.beforeEach(async ({ page }) => {
    await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    })
  })

  test('商家编辑立减券时拦截空金额，修正后只请求商家接口', async ({ page }) => {
    const endpoint = '/api/v1/admin/merchant/coupons'
    const coupon = { id: '71', name: '店铺立减券', type: 'FLAT', discountAmount: 5 }
    const requests: string[] = []
    await page.route(/\/api\/v1\/admin\/(merchant\/)?coupons/, route => {
      const request = route.request()
      requests.push(`${request.method()} ${new URL(request.url()).pathname}`)
      if (request.method() === 'PUT') {
        coupon.discountAmount = request.postDataJSON().discountAmount
        return route.fulfill({ json: { code: 200 } })
      }
      return route.fulfill({ json: { code: 200, data: { records: [coupon], total: 1 } } })
    })

    await page.goto('/merchant/coupons')
    await page.getByRole('button', { name: '编辑' }).click()
    const dialog = page.getByRole('dialog')
    const amount = dialog.getByLabel('减免金额')
    const save = dialog.getByRole('button', { name: '保存' })
    await amount.clear()
    await save.click()
    await expect(page.getByText('减免金额必须大于 0')).toBeVisible()
    expect(requests).toEqual([`GET ${endpoint}`])
    await amount.fill('0.01')
    await save.click()
    await expect(page.getByText('立减 0.01 元')).toBeVisible()
    expect(requests).toEqual([`GET ${endpoint}`, `PUT ${endpoint}/71`, `GET ${endpoint}`])
  })

  test('商家秒杀场次保存期间禁止关闭，成功后只刷新商家场次', async ({ page }) => {
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    const requests: string[] = []
    const sessions = '/api/v1/admin/merchant/seckill/sessions'
    let saved = false
    await page.route(/\/api\/v1\/admin\/(merchant\/)?seckill\//, async route => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      requests.push(`${request.method()} ${path}`)
      if (request.method() === 'POST') {
        await delayed
        saved = true
        return route.fulfill({ json: { code: 200 } })
      }
      const records = saved && path === sessions ? [{ id: '1', name: '商家专场' }] : []
      return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })

    await page.goto('/merchant/seckill')
    await page.getByRole('button', { name: '新建场次' }).click()
    const dialog = page.getByRole('dialog', { name: '新建秒杀场次' })
    const name = dialog.getByLabel('场次名称')
    const dates = dialog.locator('.el-date-editor input')
    try {
      await name.fill('商家专场')
      await dates.first().fill('2030-01-01 12:00:00')
      await dates.first().press('Enter')
      await dates.last().fill('2030-01-01 13:00:00')
      await dates.last().press('Enter')
      await dialog.getByRole('button', { name: '保存' }).click()
      await expect.poll(() => requests).toContain(`POST ${sessions}`)
      await expect(name).toBeDisabled()
      await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
      await page.keyboard.press('Escape')
      await expect(dialog).toBeVisible()
    } finally {
      release()
    }
    await expect(dialog).toBeHidden()
    await expect(page.getByRole('cell', { name: '商家专场' })).toBeVisible()
    expect(requests.sort()).toEqual([
      'GET /api/v1/admin/merchant/seckill/items', `GET ${sessions}`, `GET ${sessions}`, `POST ${sessions}`,
    ])
  })

  test('商家秒杀商品拒绝小数库存，最小库存保存失败后保留草稿并只向商家接口重试', async ({ page }) => {
    const writes: unknown[] = []
    const sessionId = '1987654321098765431'
    await page.route(/\/api\/v1\/admin\/(merchant\/)?seckill\//, route => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      if (request.method() === 'POST') {
        writes.push({ path, ...request.postDataJSON() })
        if (writes.length === 1) return route.fulfill({ status: 503, json: { message: '商品保存暂不可用' } })
        return route.fulfill({ json: { code: 200 } })
      }
      const records = path.endsWith('/sessions') ? [{ id: sessionId, name: '商家专场' }] : []
      return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })
    await page.goto('/merchant/seckill')
    await page.getByRole('button', { name: '添加商品' }).click()
    const dialog = page.getByRole('dialog', { name: '添加秒杀商品' })
    const save = dialog.getByRole('button', { name: '保存' })
    const stock = dialog.getByLabel('库存')
    await dialog.getByRole('combobox', { name: '场次' }).press('Enter')
    await page.getByRole('option', { name: '商家专场' }).click()
    await dialog.getByLabel('商品名称').fill('商家赠品')
    await dialog.getByLabel('SPU ID').fill('1987654321098765432')
    await dialog.getByLabel('SKU ID').fill('9223372036854775807')
    await stock.fill('1.5')
    await save.click()
    await expect(page.getByText('库存必须为 1 到 2147483647 的整数')).toBeVisible()
    expect(writes).toEqual([])
    await stock.fill('1')
    await save.click()
    await expect(page.getByText('商品保存暂不可用')).toBeVisible()
    await expect(stock).toHaveValue('1')
    await save.click()
    await expect(dialog).toBeHidden()
    const item = {
      path: '/api/v1/admin/merchant/seckill/items', sessionId, name: '商家赠品',
      spuId: '1987654321098765432', skuId: '9223372036854775807',
      originalPrice: 0, seckillPrice: 0, stockCount: 1, remainingCount: 1,
    }
    expect(writes).toMatchObject([item, item])
  })

  test('商家秒杀场次列表和商品弹窗独立分页，选项重试保留商品草稿并只请求商家接口', async ({ page }) => {
    const merchantSessionPages: number[] = []
    let merchantItemsHit = 0
    let platformSessionsHit = 0
    let platformItemsHit = 0

    await page.route('**/api/v1/admin/merchant/seckill/sessions*', async (route) => {
      const pageNumber = Number(new URL(route.request().url()).searchParams.get('page'))
      merchantSessionPages.push(pageNumber)
      if (pageNumber === 2 && merchantSessionPages.length === 3) {
        return route.fulfill({ status: 503, json: { message: '商家场次暂不可用' } })
      }
      await route.fulfill({ json: { code: 200, data: {
        records: [{ id: String(pageNumber), name: `商家场次-${pageNumber}` }], total: 11,
      } } })
    })

    await page.route('**/api/v1/admin/merchant/seckill/items*', async (route) => {
      merchantItemsHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.route('**/api/v1/admin/seckill/sessions*', async (route) => {
      platformSessionsHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.route('**/api/v1/admin/seckill/items*', async (route) => {
      platformItemsHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.goto('/merchant/seckill')
    await expect(page.getByRole('cell', { name: '商家场次-1', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '添加商品' }).click()
    const dialog = page.getByRole('dialog', { name: '添加秒杀商品' })
    const name = dialog.getByLabel('商品名称')
    const session = dialog.getByRole('combobox', { name: '场次' })
    await name.fill('未保存的商品')
    await dialog.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(dialog.getByRole('alert')).toHaveText('商家场次暂不可用')
    await expect(session).toBeDisabled()
    await expect(dialog.locator('.el-pagination')).toHaveCount(0)
    await expect(page.getByRole('cell', { name: '商家场次-1', exact: true })).toBeVisible()
    await dialog.getByRole('button', { name: '重试' }).click()
    await expect(dialog.getByRole('alert')).toHaveCount(0)
    await expect(name).toHaveValue('未保存的商品')
    await expect(session).toBeEnabled()
    await session.press('Enter')
    await page.getByRole('option', { name: '商家场次-2' }).click()
    await expect(dialog.getByText('商家场次-2', { exact: true })).toBeVisible()
    await expect(page.getByRole('cell', { name: '商家场次-1', exact: true })).toBeVisible()

    expect(merchantSessionPages).toEqual([1, 1, 2, 2])
    expect(merchantItemsHit).toBeGreaterThan(0)
    expect(platformSessionsHit).toBe(0)
    expect(platformItemsHit).toBe(0)
  })
})
