import { expect, test } from '@playwright/test'

test.describe('Merchant marketing tenant routes', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    })
  })

  test('merchant coupon page should use merchant coupon endpoint', async ({ page }) => {
    let merchantCouponsHit = 0
    let platformCouponsHit = 0

    await page.route('**/api/v1/admin/merchant/coupons*', async (route) => {
      merchantCouponsHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.route('**/api/v1/admin/coupons*', async (route) => {
      platformCouponsHit += 1
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.goto('/merchant/coupons')
    await page.waitForTimeout(300)

    expect(merchantCouponsHit).toBeGreaterThan(0)
    expect(platformCouponsHit).toBe(0)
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

  test('商家秒杀场次列表和商品弹窗分别从商家接口分页', async ({ page }) => {
    const merchantSessionPages: number[] = []
    let merchantItemsHit = 0
    let platformSessionsHit = 0
    let platformItemsHit = 0

    await page.route('**/api/v1/admin/merchant/seckill/sessions*', async (route) => {
      const pageNumber = Number(new URL(route.request().url()).searchParams.get('page'))
      merchantSessionPages.push(pageNumber)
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
    await dialog.locator('.el-pager').getByText('2', { exact: true }).click()
    await dialog.getByRole('combobox', { name: '场次' }).press('Enter')
    await page.getByRole('option', { name: '商家场次-2' }).click()
    await expect(dialog.getByText('商家场次-2', { exact: true })).toBeVisible()
    await expect(page.getByRole('cell', { name: '商家场次-1', exact: true })).toBeVisible()

    expect(merchantSessionPages).toEqual([1, 1, 2])
    expect(merchantItemsHit).toBeGreaterThan(0)
    expect(platformSessionsHit).toBe(0)
    expect(platformItemsHit).toBe(0)
  })
})
