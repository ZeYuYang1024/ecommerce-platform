import { expect, test } from '@playwright/test'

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
        body: JSON.stringify({ code: 200, data: [] })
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
    let merchantCreateHit = 0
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

      merchantCreateHit += 1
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
    await page.getByRole('button', { name: '创建商品' }).click()

    expect(merchantCreateHit).toBeGreaterThan(0)
    expect(platformCreateHit).toBe(0)
    await expect(page).toHaveURL(/\/merchant\/products$/)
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
})
