import { expect, test } from '@playwright/test'

test('父分类搜索包含子分类，也可以单独选择子分类', async ({ page }) => {
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '1', name: '父分类', children: [{ id: '2', name: '子分类' }] }] },
  }))
  await page.route('**/api/v1/search?*', route => {
    const params = new URL(route.request().url()).searchParams
    const matches = params.get('categoryIds') === '1,2' || params.get('categoryId') === '2'
    const records = matches ? [{ id: '3', name: '子分类商品', minPrice: 10 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })

  await page.goto('/search?categoryId=1')
  await expect(page.getByText('子分类商品')).toBeVisible()
  const category = page.getByRole('combobox').first()
  await expect(category).toHaveValue('1')
  const childSearch = page.waitForRequest(request => new URL(request.url()).searchParams.get('categoryId') === '2')
  await category.selectOption('2')
  await childSearch
  await expect(page.getByText('子分类商品')).toBeVisible()
})

test('秒杀场次可以加载第 21 件商品', async ({ page }) => {
  await page.route('**/api/v1/seckill/sessions?*', route => route.fulfill({
    json: { code: 200, data: { records: [{
      id: '1', name: '秒杀场次', startTime: new Date(Date.now() - 3600000).toISOString(),
      endTime: new Date(Date.now() + 3600000).toISOString(), status: 1,
    }], total: 1 } },
  }))
  const items = Array.from({ length: 21 }, (_, index) => ({
    id: String(index + 1), name: `商品 ${index + 1}`, seckillPrice: 5, originalPrice: 10, remainingCount: 1,
  }))
  await page.route('**/api/v1/seckill/items?*', route => {
    const params = new URL(route.request().url()).searchParams
    const start = (Number(params.get('page')) - 1) * 20
    return route.fulfill({ json: { code: 200, data: { records: items.slice(start, start + 20), total: 21 } } })
  })

  await page.goto('/seckill')
  await expect(page.getByText('商品 21', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '加载更多商品' }).click()
  await expect(page.getByText('商品 1', { exact: true })).toBeVisible()
  await expect(page.getByText('商品 21', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '加载更多商品' })).toHaveCount(0)
})

test('商品分类子类直接打开自己的商品目录', async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '10', name: '家电', children: [{ id: '11', name: '电视' }] }] }
  }))
  await page.route('**/api/v1/products?*', route => {
    const selected = new URL(route.request().url()).searchParams.get('categoryId')
    const records = selected === '11' ? [{ id:'21', name:'测试电视', minPrice:1000 }] : []
    return route.fulfill({ json: { code: 200, data: { total: records.length, records } } })
  })
  await page.goto('/categories')
  await page.getByRole('link', { name: '电视', exact: true }).click()
  await expect(page).toHaveURL(/\/products\?categoryId=11$/)
  await expect(page.getByText('测试电视')).toBeVisible()
  await expect(page.getByRole('combobox').first()).toHaveValue('11')
})
