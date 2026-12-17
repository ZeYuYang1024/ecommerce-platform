import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { App } from 'vue'
import { gatewayData, signInAdmin } from './liveGateway'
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

async function selectCategory(page: Page) {
  await page.locator('.el-form-item').filter({ hasText: '商品分类' }).locator('.el-select__wrapper').click()
  await page.locator('.el-tree-node__content').first().click()
}

test.describe('Product Form', () => {
  test.beforeEach(async ({ page }) => {
    await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
    await page.route('https://picsum.photos/200', route => route.fulfill({ path: 'public/favicon.svg' }))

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

  test('创建前校验商品名称、分类和每个 SKU 售价，允许零元商品', async ({ page }) => {
    const submissions: unknown[] = []
    page.on('request', request => {
      if (request.method() === 'POST' && request.url().endsWith('/admin/products')) {
        submissions.push(request.postDataJSON())
      }
    })
    await gotoCreateForm(page)
    const name = page.getByPlaceholder('请输入商品名称')
    const save = page.getByRole('button', { name: '创建商品' })
    const warnings = page.locator('.el-message--warning')
    await name.fill('   ')
    await save.click()
    await expect(warnings.filter({ hasText: '请输入商品名称' })).toBeVisible()
    await name.fill('零元商品')
    await save.click()
    await expect(warnings.filter({ hasText: '请选择商品分类' })).toBeVisible()
    await selectCategory(page)
    await save.click()
    await expect(warnings.filter({ hasText: '请输入 SKU #1 的售价' })).toBeVisible()
    await page.getByPlaceholder('售价', { exact: true }).fill('0')
    await page.getByRole('button', { name: '添加 SKU' }).click()
    await save.click()
    await expect(warnings.filter({ hasText: '请输入 SKU #2 的售价' })).toBeVisible()
    const secondPrice = page.getByPlaceholder('售价', { exact: true }).last()
    await secondPrice.fill('-1.25')
    await save.click()
    await expect(warnings.filter({ hasText: 'SKU #2 的售价不能为负数' })).toBeVisible()
    expect(submissions).toHaveLength(0)
    await secondPrice.fill('1.25')
    await save.click()
    await page.waitForURL('**/products')
    expect(submissions).toMatchObject([{
      spu: { name: '零元商品', categoryId: 1 },
      skus: [{ price: '0' }, { price: '1.25' }],
    }])
  })

  test('逐 SKU 检查重复和缺名的属性，修正后保留草稿并忽略空白行', async ({ page }) => {
    const submissions: { skus: { spec: string }[] }[] = []
    page.on('request', request => {
      if (request.method() === 'POST' && request.url().endsWith('/admin/products')) {
        submissions.push(request.postDataJSON())
      }
    })
    await gotoCreateForm(page)
    await page.getByPlaceholder('请输入商品名称').fill('多规格商品')
    await selectCategory(page)
    await page.getByRole('button', { name: '添加 SKU' }).click()
    const blocks = page.locator('.sku-block')
    for (const [index, color] of ['红色', '蓝色'].entries()) {
      const block = blocks.nth(index)
      await block.getByPlaceholder('售价', { exact: true }).fill('10')
      await block.getByPlaceholder('属性名').fill('颜色')
      await block.getByPlaceholder('属性值').fill(color)
    }
    const second = blocks.last()
    const add = second.getByRole('button', { name: '添加属性' })
    await add.click()
    const key = second.getByPlaceholder('属性名').nth(1)
    const value = second.getByPlaceholder('属性值').nth(1)
    const save = page.getByRole('button', { name: '创建商品' })
    await key.fill(' 颜色 ')
    await value.fill(' 大号 ')
    await save.click()
    await expect(page.getByText('SKU #2 第 2 行属性名“颜色”重复')).toBeVisible()
    await expect(key).toHaveValue(' 颜色 ')
    await key.fill('   ')
    await save.click()
    await expect(page.getByText('请输入 SKU #2 第 2 行的属性名')).toBeVisible()
    await expect(value).toHaveValue(' 大号 ')
    expect(submissions).toHaveLength(0)
    await key.fill(' 尺码 ')
    await add.click()
    await second.getByPlaceholder('属性值').last().fill('  ')
    await save.click()
    await page.waitForURL('**/products')
    expect(submissions).toHaveLength(1)
    expect(submissions[0].skus.map(sku => JSON.parse(sku.spec))).toEqual([
      { 颜色: '红色' }, { 颜色: '蓝色', 尺码: '大号' },
    ])
  })

  test('shows business save errors and preserves the product form', async ({ page }) => {
    await page.route('**/api/v1/admin/products', route =>
      route.fulfill({ json: { code: 30010001, message: '商品规格价格格式不正确' } })
    )
    await gotoCreateForm(page)
    const name = page.locator('.form-card .el-input input').first()
    await name.fill('待保存商品')
    await selectCategory(page)
    await page.getByPlaceholder('售价', { exact: true }).fill('12.50')
    await page.locator('.submit-bar .el-button--primary').click()
    await expect(page.locator('.el-message--error')).toHaveText('商品规格价格格式不正确')
    await expect(page).toHaveURL(/\/products\/create$/)
    await expect(name).toHaveValue('待保存商品')
  })

  test('P1: category select shows options', async ({ page }) => {
    await gotoCreateForm(page)

    await page.locator('.el-select__wrapper').first().click()
    await expect(page.locator('.el-tree-node__content').first()).toBeVisible()
  })

  for (const merchant of [false, true]) {
    for (const edit of [false, true]) {
      test(`${merchant ? '商家' : '平台'}${edit ? '编辑' : '新增'}商品时校验售价和原价的精度与上限`, async ({ page }) => {
        const path = merchant ? '/merchant/products' : '/products'
        const api = `/api/v1/admin${path}`
        const submissions: unknown[] = []
        if (merchant) await page.addInitScript(() => localStorage.setItem('type', 'merchant'))
        await page.route(url => url.pathname === api || url.pathname === `${api}/1`, route => {
          if (route.request().method() === 'GET') {
            const data = new URL(route.request().url()).pathname === api
              ? { records: [], total: 0 } : MOCK_PRODUCT_DETAIL
            return route.fulfill({ json: { code: 200, data } })
          }
          submissions.push(route.request().postDataJSON())
          return route.fulfill({ json: { code: 200 } })
        })
        await page.goto(`${path}/${edit ? '1/edit' : 'create'}`)
        if (!edit) {
          await page.getByPlaceholder('请输入商品名称').fill('金额校验商品')
          await selectCategory(page)
        }
        const price = page.getByPlaceholder('售价', { exact: true }).first()
        const original = page.getByPlaceholder('原价').first()
        const save = page.getByRole('button', { name: edit ? '保存修改' : '创建商品' })
        for (const [field, label, invalid] of [
          [price, '售价', edit ? '100000000' : '0.001'],
          [original, '原价', edit ? '99999999.990000001' : '100000000'],
        ] as const) {
          await field.fill(invalid)
          await save.click()
          await expect(page.locator('.el-message--warning').filter({ hasText: `SKU #1 的${label}` })).toContainText('99999999.99')
          await expect(field).toHaveValue(invalid)
          await field.fill(field === price ? '99999999.99' : '')
        }
        expect(submissions).toHaveLength(0)
        await save.click()
        await page.waitForURL(`**${path}`)
        expect(submissions).toHaveLength(1)
        expect(submissions[0]).toMatchObject({ skus: expect.arrayContaining([
          expect.objectContaining({ price: '99999999.99', originalPrice: null }),
        ]) })
      })
    }

    test(`${merchant ? '商家' : '平台'}编辑 SKU 时原样保留历史规格，填写属性可替换旧规格`, async ({ page }) => {
      const path = merchant ? '/merchant/products' : '/products'
      const api = `/api/v1/admin${path}/1`
      if (merchant) await page.addInitScript(() => localStorage.setItem('type', 'merchant'))
      const originals = [
        '[ "红色", 128 ]', '128', '"黑色"', 'false', 'null', '历史文本', '',
        '{ "容量": 128 }', '{ "": "", "颜色": " 红色 " }',
      ]
      const specs = [...originals, '["旧规格"]']
      const skus = specs.map((spec, index) => ({ ...MOCK_PRODUCT_DETAIL.skus[0], id: index + 1, spec }))
      await page.route(`**${api}`, route => route.fulfill({
        json: route.request().method() === 'PUT' ? { code: 200 } : { code: 200, data: { ...MOCK_PRODUCT_DETAIL, skus } },
      }))
      await page.goto(`${path}/1/edit`)
      const blocks = page.locator('.sku-block')
      await expect(blocks).toHaveCount(specs.length)
      await expect(blocks.first().getByPlaceholder('属性名')).toHaveValue('')
      await blocks.first().getByPlaceholder('售价', { exact: true }).fill('123')
      await blocks.first().getByRole('button', { name: '添加属性' }).click()
      await blocks.last().getByPlaceholder('属性名').fill('颜色')
      await blocks.last().getByPlaceholder('属性值').fill('蓝色')
      const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith(api))
      await page.getByRole('button', { name: '保存修改' }).click()
      const saved: { spec: string }[] = (await update).postDataJSON().skus
      expect(saved.map(sku => sku.spec)).toEqual([...originals, '{"颜色":"蓝色"}'])
    })

    test(`${merchant ? '商家' : '平台'}编辑商品时品牌搜索失败清除旧候选，按原关键词重试并保留草稿`, async ({ page }) => {
      const path = merchant ? '/merchant/products' : '/products'
      const api = `/api/v1/admin${path}`
      const brandId = '9223372036854775807'
      if (merchant) await page.addInitScript(() => localStorage.setItem('type', 'merchant'))
      await page.route(url => url.pathname === api, route => route.fulfill({
        json: { code: 200, data: { records: [], total: 0 } },
      }))
      await page.route(`**${api}/1`, route => route.fulfill({ json: { code: 200, data: {
        ...MOCK_PRODUCT_DETAIL, spu: { ...MOCK_PRODUCT_DETAIL.spu, brandId },
      } } }))
      const keywords: string[] = []
      await page.route(url => url.pathname === `${api}/brand-options`, route => {
        const keyword = new URL(route.request().url()).searchParams.get('keyword') || ''
        if (keyword) keywords.push(keyword)
        if (keyword === '乙' && keywords.length === 2) {
          return route.fulfill(merchant ? { status: 503 } : { json: { code: 500, message: '品牌服务暂不可用' } })
        }
        const data = keyword ? [{ id: keyword === '甲' ? '21' : '22', name: `${keyword}品牌` }] : []
        return route.fulfill({ json: { code: 200, data } })
      })

      await page.goto(`${path}/1/edit`)
      const name = page.getByPlaceholder('请输入商品名称')
      await name.fill('品牌重试草稿')
      const brand = page.getByRole('combobox', { name: '品牌' })
      await page.locator('.product-form').getByText(`原关联品牌 ${brandId}`, { exact: true }).click()
      await brand.fill('甲')
      await expect(page.getByRole('option', { name: '甲品牌' })).toBeVisible()
      await brand.fill('乙')
      await expect(page.getByRole('alert')).toHaveText(merchant ? '品牌加载失败' : '品牌服务暂不可用')
      await expect(page.getByRole('option', { name: '甲品牌' })).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载品牌' }).click()
      const option = page.getByRole('option', { name: '乙品牌' })
      await expect(option).toBeVisible()
      expect(keywords).toEqual(['甲', '乙', '乙'])
      await expect(name).toHaveValue('品牌重试草稿')
      if (merchant) await option.click()
      else await brand.press('Escape')
      const update = page.waitForRequest(request => request.method() === 'PUT' && new URL(request.url()).pathname === `${api}/1`)
      await page.getByRole('button', { name: '保存修改' }).click()
      expect((await update).postDataJSON()).toMatchObject({
        name: '品牌重试草稿', brandId: merchant ? '22' : brandId, clearBrand: false,
      })
    })

    test(`${merchant ? '商家' : '平台'}新增商品时可重试加载分类并保留草稿`, async ({ page }) => {
      const productsPath = merchant ? '/merchant/products' : '/products'
      const productsApi = merchant ? '/api/v1/admin/merchant/products' : '/api/v1/admin/products'
      if (merchant) {
        await page.addInitScript(() => localStorage.setItem('type', 'merchant'))
        await page.route(url => url.pathname === productsApi, route => route.fulfill({
          json: { code: 200, data: { records: [], total: 0 } },
        }))
      }
      await page.route('**/api/v1/categories', route => route.fulfill(merchant
        ? { json: { code: 500, message: '分类服务暂不可用' } }
        : { status: 503 }), { times: 1 })

      await page.goto(`${productsPath}/create`)
      const category = page.locator('.el-form-item').filter({ hasText: '商品分类' })
      const name = page.getByPlaceholder('请输入商品名称')
      const price = page.getByPlaceholder('售价', { exact: true })
      await expect(category.getByRole('alert')).toHaveText('商品分类加载失败')
      await expect(category.getByRole('combobox')).toBeDisabled()
      await name.fill('分类重试草稿')
      await price.fill('12.50')
      await category.getByRole('button', { name: '重试加载分类' }).click()
      await expect(category.getByRole('alert')).toHaveCount(0)
      await expect(category.getByRole('combobox')).toBeEnabled()
      await expect(name).toHaveValue('分类重试草稿')
      await expect(price).toHaveValue('12.50')
      await selectCategory(page)

      const create = page.waitForRequest(request => request.method() === 'POST'
        && new URL(request.url()).pathname === productsApi)
      await page.getByRole('button', { name: '创建商品' }).click()
      expect((await create).postDataJSON()).toMatchObject({
        spu: { name: '分类重试草稿', categoryId: 1 },
        skus: [{ price: '12.50' }],
      })
      await page.waitForURL(`**${productsPath}`)
    })
  }

  test('迟到的品牌搜索结果不能覆盖新关键词的错误', async ({ page }) => {
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    const oldSearch = (url: URL) => url.pathname.endsWith('/brand-options') && url.searchParams.get('keyword') === 'old'
    await page.route('**/api/v1/admin/products/brand-options?*', async route => {
      const url = new URL(route.request().url())
      if (oldSearch(url)) {
        await delayed
        return route.fulfill({ json: { code: 200, data: [{ id: '2', name: '过期品牌' }] } })
      }
      if (url.searchParams.get('keyword') === 'new') return route.abort()
      return route.fulfill({ json: { code: 200, data: [] } })
    })

    try {
      await gotoCreateForm(page)
      const brand = page.getByRole('combobox', { name: '品牌' })
      const request = page.waitForRequest(req => oldSearch(new URL(req.url())))
      await brand.fill('old')
      await request
      await brand.fill('new')
      await expect(page.getByRole('alert')).toHaveText('品牌加载失败')
      const response = page.waitForResponse(res => oldSearch(new URL(res.url())))
      release()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.getByRole('alert')).toHaveText('品牌加载失败')
      await expect(page.getByRole('option', { name: '过期品牌' })).toHaveCount(0)
    } finally {
      release()
    }
  })

  test('编辑商品时分类加载失败仍可保留原分类并保存', async ({ page }) => {
    await page.route('**/api/v1/categories', route => route.fulfill({ status: 503 }))
    await page.route('**/api/v1/admin/products/1', route => route.fulfill({
      json: { code: 200, data: MOCK_PRODUCT_DETAIL },
    }))
    await gotoEditForm(page)
    const category = page.locator('.el-form-item').filter({ hasText: '商品分类' })
    await expect(category.getByRole('alert')).toHaveText('商品分类加载失败')
    await expect(category.getByRole('combobox')).toBeDisabled()
    await page.getByPlaceholder('请输入商品名称').fill('保留原分类')
    const update = page.waitForRequest(request => request.method() === 'PUT'
      && new URL(request.url()).pathname === '/api/v1/admin/products/1')
    await page.getByRole('button', { name: '保存修改' }).click()
    expect((await update).postDataJSON()).toMatchObject({
      name: '保留原分类', categoryId: MOCK_PRODUCT_DETAIL.spu.categoryId,
    })
    await page.waitForURL('**/products')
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

  test('编辑时校验售价，保留已有零元价格并显式清空原价', async ({ page }) => {
    const [firstSku, secondSku] = MOCK_PRODUCT_DETAIL.skus
    await page.route('**/api/v1/admin/products/1', route => route.fulfill({
      json: route.request().method() === 'PUT' ? { code: 200 } : { code: 200, data: {
        ...MOCK_PRODUCT_DETAIL,
        skus: [firstSku, { ...secondSku, price: 0, originalPrice: 0 }],
      } }
    }))
    await gotoEditForm(page)
    const originalPrice = page.getByPlaceholder('原价').first()
    const price = page.getByPlaceholder('售价', { exact: true }).first()
    const save = page.getByRole('button', { name: '保存修改' })
    await expect(originalPrice).toHaveValue('7999.00')
    await originalPrice.fill('')
    await price.fill('')
    await save.click()
    await expect(page.locator('.el-message--warning')).toHaveText('请输入 SKU #1 的售价')
    await expect(page).toHaveURL(/\/products\/1\/edit$/)
    await price.fill('6999.00')

    const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/products/1'))
    await save.click()
    expect((await update).postDataJSON().skus).toMatchObject([
      { id: 101, originalPrice: null },
      { id: 102, price: 0, originalPrice: 0 },
    ])
    await page.waitForURL('**/products')
  })

  test('编辑 SKU 文本规格时保留历史规格的数值类型', async ({ page }) => {
    const [sku] = MOCK_PRODUCT_DETAIL.skus
    await page.route('**/api/v1/admin/products/1', route => route.fulfill({
      json: route.request().method() === 'PUT' ? { code: 200 } : { code: 200, data: {
        ...MOCK_PRODUCT_DETAIL,
        skus: [{ ...sku, spec: JSON.stringify({ storage: 128, color: '黑色', ' storage ': 0 }) }],
      } },
    }))
    await gotoEditForm(page)
    const values = page.getByPlaceholder('属性值')
    await expect(values.first()).toHaveValue('128')
    const save = page.getByRole('button', { name: '保存修改' })
    await save.click()
    await expect(page.getByText('SKU #1 第 3 行属性名“storage”重复')).toBeVisible()
    await page.getByPlaceholder('属性名').last().fill('   ')
    await save.click()
    await expect(page.getByText('请输入 SKU #1 第 3 行的属性名')).toBeVisible()
    await page.getByPlaceholder('属性名').last().fill('stock')
    await values.nth(1).fill(' 蓝色 ')
    const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/products/1'))
    await save.click()
    expect(JSON.parse((await update).postDataJSON().skus[0].spec)).toEqual({ storage: 128, color: '蓝色', stock: 0 })
  })

  for (const [label, upload, preview] of [
    ['主图', '.upload-box', '.upload-preview'],
    ['SKU 图', '.sku-upload-box', '.sku-img-preview'],
  ]) {
    test(`${label}允许恰好 10MB 的图片，超出 1 字节则阻止上传`, async ({ page }) => {
      let uploads = 0
      await page.route('**/api/v1/files/upload', route => {
        uploads++
        return route.fallback()
      })
      await gotoCreateForm(page)
      const input = page.locator(`${upload} input[type=file]`)
      const limit = 10 * 1024 * 1024
      await input.setInputFiles({ ...testImage('large.png'), buffer: Buffer.alloc(limit + 1) })
      await expect(page.getByText('图片大小不能超过 10MB')).toBeVisible()
      expect(uploads).toBe(0)
      await input.setInputFiles({ ...testImage('limit.png'), buffer: Buffer.alloc(limit) })
      await expect(page.locator(`${preview} img`)).toBeVisible()
      expect(uploads).toBe(1)
    })
  }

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
      await page.getByPlaceholder('请输入商品名称').fill('图片上传回归商品')
      await selectCategory(page)
      await page.getByRole('button', { name: '添加 SKU' }).click()
      const secondSku = page.locator('.sku-block').last()
      await secondSku.getByPlaceholder('SKU 名称，例如 128GB 黑色').fill('保留的 SKU')
      await secondSku.getByPlaceholder('售价', { exact: true }).fill('10')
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

test('通过真实网关创建并编辑零元 SKU，提交清空原价的请求 @live', async ({ page }) => {
  const headers = await signInAdmin(page)
  const name = `管理端商品表单回归 ${Date.now()}-${process.pid}`
  const categories = waitForCategories(page)
  await page.goto('/products/create')
  await gatewayData(await categories)
  await page.getByPlaceholder('请输入商品名称').fill(name)
  await selectCategory(page)
  await page.getByPlaceholder('SKU 名称，例如 128GB 黑色').fill('回归规格')
  await page.getByPlaceholder('售价', { exact: true }).fill('0')
  await page.getByPlaceholder('原价', { exact: true }).fill('0')

  const create = page.waitForResponse(response => response.request().method() === 'POST'
    && new URL(response.url()).pathname === '/api/v1/admin/products')
  await page.getByRole('button', { name: '创建商品' }).click()
  const { id } = await gatewayData<{ id: string }>(await create)
  const detailUrl = `/api/v1/admin/products/${id}`
  try {
    await page.waitForURL('**/products')
    await page.goto(`/products/${id}/edit`)
    const price = page.getByPlaceholder('售价', { exact: true })
    const originalPrice = page.getByPlaceholder('原价', { exact: true })
    await expect(price).toHaveValue(/^0(?:\.0+)?$/)
    await expect(originalPrice).toHaveValue(/^0(?:\.0+)?$/)
    const updatedSkuName = '回归规格（已编辑）'
    await page.getByPlaceholder('SKU 名称，例如 128GB 黑色').fill(updatedSkuName)
    await originalPrice.fill('')
    const update = page.waitForResponse(response => response.request().method() === 'PUT'
      && new URL(response.url()).pathname === detailUrl)
    await page.getByRole('button', { name: '保存修改' }).click()
    const updated = await update
    expect(updated.request().postDataJSON().skus).toMatchObject([{ originalPrice: null }])
    await gatewayData(updated)
    const detail = await gatewayData<{ skus: { name: string; price: string | number }[] }>(
      await page.request.get(detailUrl, { headers }),
    )
    expect(detail.skus).toHaveLength(1)
    expect(detail.skus[0].name).toBe(updatedSkuName)
    expect(String(detail.skus[0].price)).toMatch(/^0(?:\.0+)?$/)
  } finally {
    await gatewayData(await page.request.delete(detailUrl, { headers }))
  }
})
