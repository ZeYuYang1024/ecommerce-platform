import { expect, test } from '@playwright/test'

test('修改搜索词后，浏览器返回和刷新恢复最新提交的搜索', async ({ page }) => {
  await page.route('**/api/v1/**', route => {
    const url = new URL(route.request().url())
    const keyword = url.searchParams.get('keyword')
    const data = url.pathname.endsWith('/search')
      ? { records: [{ id: '31', name: `搜索结果 ${keyword}`, minPrice: 10 }], total: 1 }
      : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/search?keyword=old')
  await expect(page.getByText('搜索结果 old')).toBeVisible()
  const query = page.getByPlaceholder('搜索商品...')
  await query.fill('new')
  await query.press('Enter')
  await expect(page).toHaveURL(/\/search\?keyword=new$/)
  await page.getByText('搜索结果 new').click()
  await expect(page).toHaveURL(/\/products\/31$/)
  await page.goBack()
  await expect(query).toHaveValue('new')
  await page.reload()
  await expect(page.getByText('搜索结果 new')).toBeVisible()
})

for (const { path, failure, message } of [
  { path: '/products', failure: { json: { code: 503, message: '分类服务暂不可用' } }, message: '分类服务暂不可用' },
  { path: '/search', failure: { status: 503, json: { message: '分类服务暂不可用' } }, message: '分类服务暂不可用' },
  { path: '/search', failure: { json: { code: 200, data: null } }, message: '分类加载失败' },
]) {
  test(`${path} 显示“${message}”后可以独立重试分类加载并保留商品结果`, async ({ page }) => {
    let categoryRequests = 0
    const productFilters: (string | null)[] = []
    await page.route('**/api/v1/categories', route => {
      if (++categoryRequests === 1) return route.fulfill(failure)
      return route.fulfill({ json: { code: 200, data: [{ id: '2', name: '可选分类' }] } })
    })
    await page.route(`**/api/v1${path}?*`, route => {
      const filter = new URL(route.request().url()).searchParams.get('categoryId')
      productFilters.push(filter)
      const records = [{ id: '31', name: filter ? '分类商品' : '现有商品', minPrice: 10 }]
      return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
    })

    await page.goto(path + '?keyword=test')
    await expect(page.getByText('现有商品', { exact: true })).toBeVisible()
    const alert = page.getByRole('alert')
    await expect(alert).toHaveText(message)
    await page.getByRole('button', { name: '重试加载分类' }).click()
    const category = page.getByRole('combobox', { name: '商品分类' })
    await expect(category.locator('option[value="2"]')).toHaveText('可选分类')
    await expect(alert).toHaveCount(0)
    await expect(page.getByText('现有商品', { exact: true })).toBeVisible()
    expect(productFilters).toEqual([null])
    expect(categoryRequests).toBe(2)

    await category.selectOption('2')
    await expect(page.getByText('分类商品', { exact: true })).toBeVisible()
    expect(productFilters).toEqual([null, '2'])
  })
}

test('父分类搜索可以重试分类加载，并支持选择子分类', async ({ page }) => {
  let categoryRequests = 0
  await page.route('**/api/v1/categories', route => {
    if (++categoryRequests === 1) return route.abort()
    return route.fulfill({
      json: { code: 200, data: [{ id: '1', name: '父分类', children: [{ id: '2', name: '子分类' }] }] },
    })
  })
  await page.route('**/api/v1/search?*', route => {
    const params = new URL(route.request().url()).searchParams
    const matches = params.get('categoryIds') === '1,2' || params.get('categoryId') === '2'
    const records = matches ? [{ id: '3', name: '子分类商品', minPrice: 10 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })

  await page.goto('/search?categoryId=1')
  await expect(page.getByRole('alert')).toHaveText('分类加载失败')
  await page.getByRole('button', { name: '重试加载分类' }).click()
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
    const records = selected === '11' ? [{ id:'21', name:'测试电视', minPrice:1000 }] : [{ id:'22', name:'其他商品', minPrice:20 }]
    return route.fulfill({ json: { code: 200, data: { total: records.length, records } } })
  })
  await page.goto('/categories')
  await page.getByRole('link', { name: '电视', exact: true }).click()
  await expect(page).toHaveURL(/\/products\?categoryId=11$/)
  await expect(page.getByText('测试电视')).toBeVisible()
  await expect(page.getByRole('combobox').first()).toHaveValue('11')
  await page.getByRole('link', { name: '全部商品', exact: true }).click()
  await expect(page.getByRole('combobox').first()).toHaveValue('')
  await expect(page.getByText('其他商品', { exact: true })).toBeVisible()
  await expect(page.getByText('测试电视', { exact: true })).toHaveCount(0)
  await page.goBack()
  await expect(page.getByRole('combobox').first()).toHaveValue('11')
  await expect(page.getByText('测试电视', { exact: true })).toBeVisible()
})

test('售罄后可查询已受理的秒杀请求，查询不再提交订单', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! }
  ])
  const orderNo = 'SK-RECOVERED'
  let requestId = ''
  let posts = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/seckill/order') && request.method() === 'POST') {
      posts++
      requestId = request.postDataJSON().clientRequestId
      return route.abort()
    }
    if (path.endsWith(`/order-requests/${requestId}`)) {
      return route.fulfill({ json: { code: 200, data: { orderNo, reserved: true, canRetry: false } } })
    }
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString()
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{
      id: '42', name: '最后一件', remainingCount: posts ? 0 : 1, seckillPrice: 5
    }] } : path.endsWith('/users/addresses') ? [{
      id: '1', receiverName: '买家', receiverPhone: '12345678', detail: '模拟地址', isDefault: 1
    }] : path.endsWith(`/orders/no/${orderNo}`) ? { orderNo, status: 0, totalAmount: 5, items: [] } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '立即秒杀' }).click()
  await expect.poll(() => posts).toBe(1)
  await page.reload()
  await page.getByRole('button', { name: '查询提交结果' }).first().click()
  await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
  expect(posts).toBe(1)
})

test('没有受理记录时只在用户确认后重试同一秒杀请求', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! }
  ])
  await page.addInitScript(() => sessionStorage.setItem('seckill-request:name:buyer:42', JSON.stringify({
    id: 'original-request', signature: JSON.stringify(['42', '3', '原收货人', '12345678', null, null, null, '原地址'])
  })))
  const orderNo = 'SK-UNCONFIRMED'
  const submissions: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/seckill/order')) {
      submissions.push(request.postDataJSON())
      return route.fulfill({ json: { code: 200, data: orderNo } })
    }
    if (path.endsWith(`/orders/no/${orderNo}`)) return route.fulfill({ json: submissions.length
      ? { code: 200, data: { orderNo, status: 0, totalAmount: 5, items: [] } } : { code: 40010001 }
    })
    const data = path.endsWith('/order-requests/original-request') ? { orderNo, reserved: false, canRetry: true }
      : path.endsWith('/seckill/sessions') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '查询提交结果' }).click()
  const retry = page.getByRole('button', { name: '重试原请求' })
  await expect(retry).toBeVisible()
  expect(submissions).toHaveLength(0)
  await retry.click()
  await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
  expect(submissions).toEqual([{ itemId: '42', clientRequestId: 'original-request', receiverName: '原收货人', receiverPhone: '12345678', receiverAddress: '原地址' }])
})
