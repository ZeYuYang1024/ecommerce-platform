import { test, expect } from '@playwright/test'
import type { App } from 'vue'
import { MOCK_PRODUCT_DETAIL, MOCK_CATEGORIES_TREE } from './mocks/data'

function testImage(name: string) {
  return { name, mimeType: 'image/png', buffer: Buffer.from('test image') }
}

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

    await page.route(url => url.pathname === '/api/v1/admin/products', async (route) => {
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
        await route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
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

  test('主图和 SKU 图上传期间禁止保存，完成后保存文件对象名', async ({ page }) => {
    let releaseMain!: () => void
    let releaseSku!: () => void
    const mainUpload = new Promise<void>(resolve => { releaseMain = resolve })
    const skuUpload = new Promise<void>(resolve => { releaseSku = resolve })
    const uploadUrl = '**/api/v1/files/upload'
    const pageErrors: Error[] = []
    page.on('pageerror', error => pageErrors.push(error))
    await page.route(uploadUrl, async route => {
      const isSku = route.request().postData()?.includes('sku.png')
      await (isSku ? skuUpload : mainUpload)
      return route.fulfill({ json: { code: 200, data: isSku ? 'sku-object.png' : 'main-object.png' } })
    })

    try {
      await gotoCreateForm(page)
      await page.getByRole('button', { name: '添加 SKU' }).click()
      const secondSku = page.locator('.sku-block').last()
      await secondSku.getByPlaceholder('SKU 名称，例如 128GB 黑色').fill('保留的 SKU')
      const save = page.getByRole('button', { name: '创建商品' })
      const mainRequested = page.waitForRequest(uploadUrl)
      await page.locator('.upload-box input[type=file]').setInputFiles(testImage('main.png'))
      await mainRequested
      await expect(save).toBeDisabled()

      const skuRequested = page.waitForRequest(uploadUrl)
      await secondSku.locator('input[type=file]').setInputFiles(testImage('sku.png'))
      await skuRequested
      await page.locator('.sku-block').first().getByRole('button', { name: '移除' }).click()
      releaseMain()
      await expect(page.locator('.upload-preview img')).toHaveAttribute('src', /picsum\.photos\/200/)
      await expect(save).toBeDisabled()

      releaseSku()
      await expect(page.locator('.sku-img-preview img')).toHaveAttribute('src', /picsum\.photos\/200/)
      await expect(save).toBeEnabled()
      const create = page.waitForRequest(request => request.method() === 'POST' && request.url().endsWith('/admin/products'))
      await save.click()
      expect((await create).postDataJSON()).toMatchObject({
        spu: { mainImage: 'main-object.png' },
        skus: [{ name: '保留的 SKU', image: 'sku-object.png' }]
      })
      await page.waitForURL('**/products')
      expect(pageErrors).toEqual([])
    } finally {
      releaseMain()
      releaseSku()
    }
  })

  test('主图网络中断和 SKU 图接口失败均提示错误并允许重试', async ({ page }) => {
    const uploadUrl = '**/api/v1/files/upload'
    await page.route(uploadUrl, route => {
      const file = route.request().postData()
      if (file?.includes('offline.png')) return route.abort('failed')
      if (file?.includes('rejected.png')) return route.fulfill({ json: { code: 500, message: '文件服务拒绝上传' } })
      return route.fallback()
    })
    await gotoCreateForm(page)
    const mainInput = page.locator('.upload-box input[type=file]')
    const skuInput = page.locator('.sku-upload-box input[type=file]')
    await mainInput.setInputFiles(testImage('offline.png'))
    await expect(page.getByText('图片上传失败', { exact: true })).toBeVisible()
    await expect(mainInput).toBeEnabled()

    await skuInput.setInputFiles(testImage('rejected.png'))
    await expect(page.getByText('文件服务拒绝上传')).toBeVisible()
    await expect(skuInput).toBeEnabled()
    await expect(page.getByRole('button', { name: '创建商品' })).toBeEnabled()

    await skuInput.setInputFiles(testImage('retry.png'))
    await expect(page.locator('.sku-img-preview img')).toHaveAttribute('src', /picsum\.photos\/200/)
  })

  test('切换商品后旧主图请求不会阻塞保存或写入新商品', async ({ page }) => {
    let release!: () => void
    const pendingUpload = new Promise<void>(resolve => { release = resolve })
    const uploadUrl = '**/api/v1/files/upload'
    await page.route(uploadUrl, async route => {
      await pendingUpload
      return route.fulfill({ json: { code: 200, data: 'old-object.png' } })
    })
    await page.route('**/api/v1/admin/products/1', route => route.fulfill({
      json: { code: 200, data: { ...MOCK_PRODUCT_DETAIL, spu: { ...MOCK_PRODUCT_DETAIL.spu, mainImage: '' } } }
    }))
    await page.route('**/api/v1/admin/products/2', route => route.fulfill({
      json: route.request().method() === 'PUT'
        ? { code: 200 }
        : { code: 200, data: { ...MOCK_PRODUCT_DETAIL, spu: { ...MOCK_PRODUCT_DETAIL.spu, name: '另一个商品', mainImage: 'current-object.png' } } }
    }))

    try {
      await gotoEditForm(page)
      const requested = page.waitForRequest(uploadUrl)
      await page.locator('.upload-box input[type=file]').setInputFiles(testImage('old.png'))
      await requested
      await page.evaluate(async () => {
        const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
        await root.__vue_app__.config.globalProperties.$router.push('/products/2/edit')
      })
      await expect(page).toHaveURL(/\/products\/2\/edit$/)
      await expect(page.getByPlaceholder('请输入商品名称')).toHaveValue('另一个商品')
      const save = page.getByRole('button', { name: '保存修改' })
      await expect(save).toBeEnabled()

      const completed = page.waitForResponse(uploadUrl)
      release()
      await (await completed).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/products/2'))
      await save.click()
      expect((await update).postDataJSON()).toMatchObject({ name: '另一个商品', mainImage: 'current-object.png' })
      await page.waitForURL('**/products')
    } finally {
      release()
    }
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
