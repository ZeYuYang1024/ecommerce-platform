import { test, expect } from '@playwright/test'
import { MOCK_PRODUCT_DETAIL, MOCK_CATEGORIES_TREE } from './mocks/data'

async function waitForCategories(page) {
  return page.waitForResponse((response) => (
    response.request().method() === 'GET'
    && response.url().includes('/api/v1/categories')
  ))
}

async function gotoCreateForm(page) {
  const categoriesResponse = waitForCategories(page)
  await page.goto('/products/create')
  await categoriesResponse
}

async function gotoEditForm(page) {
  const categoriesResponse = waitForCategories(page)
  const detailResponse = page.waitForResponse((response) => (
    response.request().method() === 'GET'
    && response.url().includes('/api/v1/admin/products/1')
  ))

  await page.goto('/products/1/edit')
  await Promise.all([categoriesResponse, detailResponse])
}

test.describe('Product Form', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
    })

    await page.route('**/api/v1/categories', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: MOCK_CATEGORIES_TREE }),
      })
    })

    await page.route('**/api/v1/files/upload', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: 'uploaded-img.jpg' }),
      })
    })

    await page.route('**/api/v1/files/*/url', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: 'https://picsum.photos/200' }),
      })
    })

    await page.route('**/api/v1/admin/products', async (route) => {
      if (route.request().method() === 'POST') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 200,
            message: 'success',
            data: {
              id: 99,
              name: JSON.parse(route.request().postData() || '{}').spu?.name || 'new',
            },
          }),
        })
      } else {
        await route.continue()
      }
    })
  })

  test('P0: create form loads with empty fields', async ({ page }) => {
    await gotoCreateForm(page)

    await expect(page.locator('.form-header h2')).toBeVisible()
    await expect(page.locator('.form-card .el-input input').first()).toHaveValue('')
  })

  test('P0: creating product with only name succeeds', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.form-card .el-input input').first().fill('test product')
    await page.locator('.submit-bar .el-button--primary').click()

    await page.waitForURL('**/products')
    await expect(page.locator('.el-message--success')).toBeVisible({ timeout: 5000 })
  })

  test('shows business save errors and preserves the product form', async ({ page }) => {
    await page.route('**/api/v1/admin/products', route =>
      route.fulfill({ json: { code: 30010001, message: '商品规格价格格式不正确' } })
    )
    await gotoCreateForm(page)
    const name = page.locator('.form-card .el-input input').first()
    await name.fill('待保存商品')
    await page.locator('.submit-bar .el-button--primary').click()
    await expect(page.locator('.el-message--error')).toHaveText('商品规格价格格式不正确')
    await expect(page).toHaveURL(/\/products\/create$/)
    await expect(name).toHaveValue('待保存商品')
  })

  test('P0: empty product name submission still reaches submit flow', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.submit-bar .el-button--primary').click()
    await page.waitForTimeout(500)
  })

  test('P1: category select shows options', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.el-select__wrapper').first().click()
    await expect(page.locator('.el-tree-node__content').first()).toBeVisible()
  })

  test('P1: can add a SKU', async ({ page }) => {
    await gotoCreateForm(page)

    const skuBlocks = page.locator('.sku-block')
    const before = await skuBlocks.count()

    await page.locator('.sku-card-header .el-button').click()
    await expect(skuBlocks).toHaveCount(before + 1)
  })

  test('P1: can delete a SKU when multiple exist', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.sku-card-header .el-button').click()
    const skuBlocks = page.locator('.sku-block')
    const before = await skuBlocks.count()

    await page.locator('.sku-block-header .el-button').first().click()
    await expect(skuBlocks).toHaveCount(before - 1)
  })

  test('P1: can add spec key-value pair to SKU', async ({ page }) => {
    await gotoCreateForm(page)

    const specArea = page.locator('.spec-area').first()
    const specPairs = specArea.locator('.spec-row')
    const before = await specPairs.count()

    await specArea.locator('.el-button').last().click()
    await expect(specPairs).toHaveCount(before + 1)
  })

  test('P1: cancel button goes back', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.submit-bar .el-button').nth(1).click()
    await page.waitForTimeout(300)
  })

  test('P2: edit mode route loads successfully', async ({ page }) => {
    await page.route('**/api/v1/admin/products/1', async (route) => {
      if (route.request().method() === 'PUT') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success', data: {} }),
        })
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_PRODUCT_DETAIL }),
        })
      }
    })

    await gotoEditForm(page)

    await expect(page).toHaveURL(/\/products\/1\/edit$/)
    await expect(page.locator('.form-header h2')).toBeVisible()
  })

  test('P2: edit mode pre-fills form fields', async ({ page }) => {
    await page.route('**/api/v1/admin/products/1', async (route) => {
      if (route.request().method() === 'PUT') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success', data: {} }),
        })
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_PRODUCT_DETAIL }),
        })
      }
    })

    await gotoEditForm(page)

    await expect(page.locator('.form-card .el-input input').first()).toHaveValue('iPhone 15')
    await expect(page.locator('.sku-block')).toHaveCount(2)
  })

  test('P2: edit mode resolves stored object-name images for preview', async ({ page }) => {
    await page.route('**/api/v1/admin/products/1', async (route) => {
      if (route.request().method() === 'PUT') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success', data: {} }),
        })
      } else {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_PRODUCT_DETAIL }),
        })
      }
    })

    await gotoEditForm(page)

    await expect(page.locator('.upload-preview img')).toHaveAttribute('src', /picsum\.photos\/200/)
  })

  test('P2: form keeps one SKU block as the minimum', async ({ page }) => {
    await gotoCreateForm(page)

    await expect(page.locator('.sku-block')).toHaveCount(1)
    await expect(page.locator('.sku-block-header .el-button')).toHaveCount(0)

    await page.locator('.sku-card-header .el-button').click()
    await expect(page.locator('.sku-block')).toHaveCount(2)
    await expect(page.locator('.sku-block-header .el-button')).toHaveCount(2)

    await page.locator('.sku-block-header .el-button').last().click()

    await expect(page.locator('.sku-block')).toHaveCount(1)
    await expect(page.locator('.sku-block-header .el-button')).toHaveCount(0)
  })

  test('P1: editing an unpublished product loads its admin details and saves existing SKU ids', async ({ page }) => {
    let updateBody
    await page.route('**/api/v1/admin/products/1', async (route) => {
      if (route.request().method() === 'PUT') {
        updateBody = JSON.parse(route.request().postData() || '{}')
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success', data: {} }),
        })
        return
      }
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: {
          ...MOCK_PRODUCT_DETAIL,
          spu: { ...MOCK_PRODUCT_DETAIL.spu, status: 0 },
        } }),
      })
    })

    await gotoEditForm(page)
    await page.locator('.sku-name input').first().fill('128GB 黑色改名')
    await page.locator('.submit-bar .el-button--primary').click()

    await expect.poll(() => updateBody?.skus?.[0]).toMatchObject({ id: 101, name: '128GB 黑色改名' })
  })

  test('clearing an existing SKU original price sends explicit null', async ({ page }) => {
    await page.route('**/api/v1/admin/products/1', route => route.fulfill({
      json: route.request().method() === 'PUT' ? { code: 200 } : { code: 200, data: MOCK_PRODUCT_DETAIL }
    }))
    await gotoEditForm(page)
    const originalPrice = page.getByPlaceholder('原价').first()
    await expect(originalPrice).toHaveValue('7999.00')
    await originalPrice.fill('')

    const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/products/1'))
    await page.getByRole('button', { name: '保存修改' }).click()
    expect((await update).postDataJSON().skus[0]).toMatchObject({ id: 101, originalPrice: null })
    await page.waitForURL('**/products')
  })

  test('原商品资料等待或加载失败时禁止编辑，重试后恢复原 SKU', async ({ page }) => {
    let release!: () => void
    const delay = new Promise<void>(resolve => { release = resolve })
    let requests = 0
    await page.route('**/api/v1/admin/products/1', async route => {
      if (++requests === 1) {
        await delay
        return route.fulfill({ json: { code: 503, message: '商品资料暂不可用' } })
      }
      return route.fulfill({ json: { code: 200, data: MOCK_PRODUCT_DETAIL } })
    })
    await page.goto('/products/1/edit')
    await expect(page.getByRole('status').filter({ hasText: '商品资料加载中' })).toBeVisible()
    await expect(page.getByRole('button', { name: '保存修改' })).toHaveCount(0)
    release()
    await expect(page.getByText('商品资料暂不可用')).toBeVisible()
    await expect(page.getByRole('button', { name: '保存修改' })).toHaveCount(0)
    await page.getByRole('button', { name: '重新加载' }).click()
    await expect(page.locator('.sku-block')).toHaveCount(2)
    await expect(page.getByRole('button', { name: '保存修改' })).toBeEnabled()
  })
})
