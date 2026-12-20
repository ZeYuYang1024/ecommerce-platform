import { expect, test } from '@playwright/test'
import { normalizeCategoryId } from '../utils/catalogQuery'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
})

test('分类 ID 保留 Java Long 范围内的十进制精度', () => {
  expect(normalizeCategoryId(' 0009007199254740993 ')).toBe('9007199254740993')
  expect(normalizeCategoryId('9223372036854775807')).toBe('9223372036854775807')
  for (const invalid of [undefined, null, '000', '-1', '+1', '1e2', '1.1', '0x10', '9223372036854775808', ['1', '2']]) {
    expect(normalizeCategoryId(invalid)).toBe('')
  }
})

for (const path of ['/products', '/search']) {
  for (const { invalidId, submitAgain } of [
    { invalidId: 'invalid', submitAgain: true },
    { invalidId: '9223372036854775808', submitAgain: false },
  ]) {
    test(`${path} 忽略无效分类 ${invalidId}，重试保留已提交的查询条件`, async ({ page }) => {
      const queries: Record<string, string>[] = []
      await page.route('**/api/v1/categories', route => route.fulfill({
        json: { code: 200, data: [{ id: '2', name: '可选分类' }] },
      }))
      await page.route(`**/api/v1${path}?*`, route => {
        queries.push(Object.fromEntries(new URL(route.request().url()).searchParams))
        if (queries.length === 1) return route.fulfill({ status: 503, json: { message: '商品服务暂不可用' } })
        const records = [{ id: '31', name: '可浏览的商品', minPrice: 10 }]
        return route.fulfill({ json: { code: 200, data: { records, total: 60 } } })
      })

      const filters = { keyword: '已提交', size: '20', ...(path === '/search' ? { sort: 'price_asc' } : {}) }
      const query = { ...filters, categoryId: invalidId, ...(submitAgain ? {} : { page: '2' }) }
      await page.goto(path + '?' + new URLSearchParams(query))
      const category = page.getByRole('combobox', { name: '商品分类' })
      await expect(category.getByRole('option', { name: '可选分类' })).toBeAttached()
      await expect(category).toHaveValue('')
      await expect(page.getByRole('alert')).toHaveText('商品服务暂不可用')
      const keyword = page.getByPlaceholder('搜索商品...')
      if (submitAgain) {
        await keyword.press('Enter')
      } else {
        await keyword.fill('尚未提交')
        await page.getByRole('button', { name: '重试', exact: true }).click()
      }
      await expect(page.getByText('可浏览的商品')).toBeVisible()
      const requestFilters = { ...filters, page: submitAgain ? '1' : '2' }
      expect(queries).toEqual([requestFilters, requestFilters])
    })
  }

  test(`${path} 规范化带前导零的长分类 ID，翻页保留筛选条件`, async ({ page }) => {
    const parentId = '9007199254740993'
    const childId = '9223372036854775807'
    const queries: Record<string, string>[] = []
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 200, data: [{ id: parentId, name: '父分类', children: [{ id: childId, name: '子分类' }] }] },
    }))
    await page.route(`**/api/v1${path}?*`, route => {
      const params = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(params)
      const records = [{ id: '31', name: `分类商品 第 ${params.page} 页`, minPrice: 10 }]
      return route.fulfill({ json: { code: 200, data: { records, total: 60 } } })
    })

    const filters = { keyword: '已提交', size: '20', ...(path === '/search' ? { sort: 'price_asc' } : {}) }
    await page.goto(path + '?' + new URLSearchParams({ ...filters, categoryId: `000${parentId}`, page: '2' }))
    const category = page.getByRole('combobox', { name: '商品分类' })
    await expect(category).toHaveValue(parentId)
    await expect(page.getByText('分类商品 第 2 页')).toBeVisible()
    const keyword = page.getByPlaceholder('搜索商品...')
    await keyword.fill('尚未提交')
    await page.getByRole('button', { name: '3', exact: true }).click()
    await expect(page.getByText('分类商品 第 3 页')).toBeVisible()
    await expect(keyword).toHaveValue('尚未提交')
    expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, categoryId: parentId, page: '3' })
    const categoryFilter = path === '/search' ? { categoryIds: `${parentId},${childId}` } : { categoryId: parentId }
    expect(queries).toEqual([
      { ...filters, ...categoryFilter, page: '2' },
      { ...filters, ...categoryFilter, page: '3' },
    ])
  })
}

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

test('商品目录从 URL 恢复分页，翻页保留已提交的筛选条件', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/**', route => {
    const url = new URL(route.request().url())
    let data: unknown = []
    if (url.pathname === '/api/v1/categories') {
      data = [{ id: '2', name: '测试分类' }, { id: '3', name: '其他分类' }]
    } else if (url.pathname === '/api/v1/products') {
      const params = Object.fromEntries(url.searchParams)
      queries.push(params)
      data = {
        records: [{ id: '31', name: `${params.keyword} 第 ${params.page} 页`, minPrice: 10 }],
        total: '60',
      }
    } else if (url.pathname === '/api/v1/products/31') {
      data = { spu: { id: '31', name: '商品详情', status: 1 }, skus: [] }
    }
    return route.fulfill({ json: { code: 200, data } })
  })

  const filters = { keyword: '已提交', categoryId: '2' }
  const secondPage = { ...filters, page: '2', size: '20' }
  const thirdPage = { ...secondPage, page: '3' }
  await page.goto('/products?' + new URLSearchParams(secondPage))
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  const keyword = page.getByPlaceholder('搜索商品...')
  const category = page.getByRole('combobox', { name: '商品分类' })
  const pageSize = page.getByRole('combobox').filter({ has: page.getByRole('option', { name: '20 条/页' }) })
  await expect(pageSize).toHaveValue('20')
  await expect(category).toHaveValue('2')
  await keyword.fill('尚未提交')
  await page.getByRole('button', { name: '3', exact: true }).click()
  await expect(page.getByText('已提交 第 3 页')).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual(thirdPage)
  await expect(keyword).toHaveValue('尚未提交')

  await page.getByText('已提交 第 3 页').click()
  await expect(page.getByRole('heading', { name: '商品详情' })).toBeVisible()
  await page.goBack()
  await expect(page.getByText('已提交 第 3 页')).toBeVisible()
  await page.reload()
  await expect(page.getByText('已提交 第 3 页')).toBeVisible()

  await pageSize.selectOption('10')
  await expect(page.getByText('已提交 第 1 页')).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, size: '10' })
  await page.getByRole('button', { name: '2', exact: true }).click()
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  await keyword.fill('新关键词')
  await keyword.press('Enter')
  await expect(page.getByText('新关键词 第 1 页')).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, keyword: '新关键词', size: '10' })
  await page.getByRole('button', { name: '2', exact: true }).click()
  await expect(page.getByText('新关键词 第 2 页')).toBeVisible()
  await category.selectOption('3')
  await expect(page.getByText('新关键词 第 1 页')).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ keyword: '新关键词', categoryId: '3', size: '10' })
  await keyword.fill('尚未提交')
  await page.goBack()
  await expect(page.getByText('新关键词 第 2 页')).toBeVisible()
  await expect(keyword).toHaveValue('新关键词')
  await expect(category).toHaveValue('2')

  const firstPage = { ...filters, page: '1', size: '10' }
  const newKeyword = { ...firstPage, keyword: '新关键词' }
  const newKeywordSecondPage = { ...newKeyword, page: '2' }
  expect(queries).toEqual([
    secondPage, thirdPage, thirdPage, thirdPage, firstPage, { ...firstPage, page: '2' },
    newKeyword, newKeywordSecondPage, { ...newKeyword, categoryId: '3' }, newKeywordSecondPage,
  ])
})

test('分页跳转忽略小数和越界输入，仅请求有效整数页', async ({ page }) => {
  const pages: string[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/products?*', route => {
    const number = new URL(route.request().url()).searchParams.get('page')!
    pages.push(number)
    const records = [{ id: '31', name: '商品页' + number, minPrice: 10 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 36 } } })
  })
  await page.goto('/products?size=12')
  const input = page.getByRole('spinbutton')
  for (const value of ['2.9', '0', '4', '']) {
    await input.fill(value)
    await input.press('Enter')
    await expect(page.locator('.page-btn.active')).toHaveText('1')
  }
  await input.fill('3')
  await input.press('Enter')
  await expect(page.getByText('商品页3')).toBeVisible()
  expect(pages).toEqual(['1', '3'])
})

test('商品目录页码越界时返回最后一页，没有匹配商品时显示空结果', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '2', name: '测试分类' }] },
  }))
  await page.route('**/api/v1/products?*', route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(params)
    const total = params.keyword === '没有结果' ? '0' : '21'
    const records = params.page === '2' ? [{ id: '31', name: '最后一页的商品', minPrice: 10 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total } } })
  })

  await page.goto('/products?keyword=已提交&categoryId=2&page=3&size=20')
  const recover = page.getByRole('link', { name: '返回第 2 页' })
  await expect(recover).toBeVisible()
  await expect(page.getByText('未找到相关商品')).toHaveCount(0)
  await page.getByPlaceholder('搜索商品...').fill('尚未提交')
  await recover.click()
  await expect(page.getByText('最后一页的商品')).toBeVisible()
  const filters = { keyword: '已提交', categoryId: '2', size: '20' }
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, page: '2' })

  await page.goto('/products?keyword=没有结果&categoryId=2&page=3&size=20')
  await expect(page.getByText('未找到相关商品')).toBeVisible()
  await expect(page.getByRole('link', { name: /返回第/ })).toHaveCount(0)
  expect(queries).toEqual([{ ...filters, page: '3' }, { ...filters, page: '2' }, { ...filters, keyword: '没有结果', page: '3' }])
})

for (const query of ['page=0&size=0', 'page=1.5&size=15', 'page=2147483648&size=-20', 'page=2&page=3&size=20&size=50']) {
  test(`商品目录忽略无效分页参数 ${query}`, async ({ page }) => {
    await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/products?*', route => route.fulfill({
      json: { code: 200, data: { records: [], total: 0 } },
    }))
    const productsRequest = page.waitForRequest('**/api/v1/products?*')
    await page.goto(`/products?${query}`)
    const params = new URL((await productsRequest).url()).searchParams
    expect(Object.fromEntries(params)).toEqual({ page: '1', size: '12' })
  })
}

test('搜索旧销量链接回退到综合排序并保留分类、关键词和分页', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '2', name: '测试分类' }] },
  }))
  await page.route('**/api/v1/search?*', route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(params)
    const records = [{ id: '1', name: params.sort || '综合结果', minPrice: 10 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 30 } } })
  })
  await page.goto('/search?keyword=book&categoryId=2&sort=sales&page=2&size=20')
  await expect(page.getByText('综合结果')).toBeVisible()
  expect(new URL(page.url()).searchParams.has('sort')).toBe(false)
  const sort = page.getByRole('combobox', { name: '商品排序' })
  await expect(sort).toHaveValue('')
  await expect(sort.getByRole('option', { name: /销量.*暂不可用/ })).toBeDisabled()
  for (const value of ['rating', 'price_desc']) {
    await sort.selectOption(value)
    await expect(page.getByText(value, { exact: true })).toBeVisible()
  }
  const filters = { keyword: 'book', categoryId: '2', size: '20' }
  expect(queries).toEqual([
    { ...filters, page: '2' },
    { ...filters, page: '1', sort: 'rating' },
    { ...filters, page: '1', sort: 'price_desc' },
  ])
})

test('搜索翻页和更改每页条数时保留关键词草稿，提交和历史导航恢复对应的搜索', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '2', name: '测试分类' }] },
  }))
  await page.route('**/api/v1/search?*', route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(params)
    const records = [{ id: '31', name: `${params.keyword} 第 ${params.page} 页`, minPrice: 10 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 60 } } })
  })

  const filters = { keyword: '已提交', categoryId: '2', sort: 'price_asc' }
  const secondPage = { ...filters, page: '2', size: '20' }
  const thirdPage = { ...secondPage, page: '3' }
  await page.goto('/search?' + new URLSearchParams({ ...secondPage, keyword: ' 已提交 ' }))
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  const keyword = page.getByPlaceholder('搜索商品...')
  await keyword.fill('尚未提交')
  await page.getByRole('button', { name: '3', exact: true }).click()
  await expect(page.getByText('已提交 第 3 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')

  await page.goBack()
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')
  await page.goForward()
  await expect(page.getByText('已提交 第 3 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')

  const pageSize = page.getByRole('combobox').filter({ has: page.getByRole('option', { name: '10 条/页' }) })
  await pageSize.selectOption('10')
  await expect(page.getByText('已提交 第 1 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')
  await page.getByRole('button', { name: '2', exact: true }).click()
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')

  await keyword.press('Enter')
  await expect(page.getByText('尚未提交 第 1 页')).toBeVisible()
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, keyword: '尚未提交', size: '10' })
  await page.goBack()
  await expect(page.getByText('已提交 第 2 页')).toBeVisible()
  await expect(keyword).toHaveValue('已提交')
  await page.goForward()
  await expect(page.getByText('尚未提交 第 1 页')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')

  const smallerPage = { ...filters, page: '1', size: '10' }
  const smallerSecondPage = { ...smallerPage, page: '2' }
  const submittedDraft = { ...smallerPage, keyword: '尚未提交' }
  expect(queries).toEqual([
    secondPage, thirdPage, secondPage, thirdPage, smallerPage, smallerSecondPage,
    submittedDraft, smallerSecondPage, submittedDraft,
  ])
})

test('搜索页码越界时可以返回有效页并保留筛选条件和关键词草稿', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '2', name: '测试分类' }] },
  }))
  await page.route('**/api/v1/search?*', route => {
    const params = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(params)
    const records = params.page === '2' ? [{ id: '31', name: '筛选后的商品', minPrice: 10 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: '21' } } })
  })

  await page.goto('/search?keyword=已提交&categoryId=2&sort=price_asc&page=3&size=20')
  const recover = page.getByRole('link', { name: '返回第 2 页' })
  await expect(recover).toBeVisible()
  await expect(page.getByText('未找到相关商品')).toHaveCount(0)
  const keyword = page.getByPlaceholder('搜索商品...')
  await keyword.fill('尚未提交')
  await recover.click()
  await expect(page.getByText('筛选后的商品')).toBeVisible()
  await expect(keyword).toHaveValue('尚未提交')
  const filters = { keyword: '已提交', categoryId: '2', sort: 'price_asc', size: '20' }
  expect(queries).toEqual([{ ...filters, page: '3' }, { ...filters, page: '2' }])
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({ ...filters, page: '2' })
})

test('搜索窗口外的 URL 恢复到最后一页，重试使用恢复后的分页和筛选条件', async ({ page }) => {
  const queries: Record<string, string>[] = []
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, data: [{ id: '2', name: '测试分类' }] },
  }))
  await page.route('**/api/v1/search?*', route => {
    queries.push(Object.fromEntries(new URL(route.request().url()).searchParams))
    if (queries.length === 1) return route.fulfill({ status: 503, json: { message: '搜索服务暂不可用' } })
    return route.fulfill({
      json: { code: 200, data: { records: [{ id: '31', name: '窗口末页商品', minPrice: 10 }], total: 10001 } },
    })
  })

  await page.goto('/search?keyword=已提交&categoryId=2&sort=price_asc&page=835&size=12')
  await expect(page.getByRole('alert')).toHaveText('搜索服务暂不可用')
  const recovered = { keyword: '已提交', categoryId: '2', sort: 'price_asc', page: '834', size: '12' }
  expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual(recovered)
  await page.getByPlaceholder('搜索商品...').fill('尚未提交')
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByText('窗口末页商品')).toBeVisible()
  await expect(page.getByText('找到 10000 件商品')).toBeVisible()
  await expect(page.getByRole('button', { name: '834', exact: true })).toHaveClass(/\bactive\b/)
  await expect(page.getByRole('button', { name: '>', exact: true })).toBeDisabled()
  expect(queries).toEqual([recovered, recovered])
})

test('搜索没有匹配商品时显示空结果', async ({ page }) => {
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/search?*', route => route.fulfill({
    json: { code: 200, data: { records: [], total: 0 } },
  }))

  await page.goto('/search?keyword=没有结果&page=2')
  await expect(page.getByText('未找到相关商品')).toBeVisible()
  await expect(page.getByRole('link', { name: /浏览全部商品/ })).toBeVisible()
  await expect(page.getByRole('link', { name: /返回第/ })).toHaveCount(0)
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

for (const path of ['/products', '/search']) {
  test(`${path} 分页响应异常时允许重试，仅有效空数组显示空态，长商品 ID 保持精度`, async ({ page }) => {
    const invalid = [null, {}, { records: {} }, { records: [null] }, { records: [{}] },
      ...['  ', false, {}, 0, -1, 1.5, '../cart'].map(id => ({ records: [{ id }] }))]
    const id = '9007199254740993'
    const responses = [...invalid, { records: [], total: 0 }, { records: [{ id, name: '长编号商品' }], total: 1 }]
    let calls = 0
    await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route(`**/api/v1${path}?*`, route => route.fulfill({
      json: { code: 200, message: '成功', data: responses[calls++] },
    }))

    await page.goto(path)
    const empty = page.getByText('未找到相关商品')
    for (let index = 0; index < invalid.length; index++) {
      await expect(page.getByRole('alert')).toHaveText(path === '/products' ? '商品加载失败，请重试' : '搜索失败，请重试')
      await expect(empty).toHaveCount(0)
      expect(calls).toBe(index + 1)
      await page.getByRole('button', { name: '重试', exact: true }).click()
    }
    await expect(empty).toBeVisible()
    await page.getByPlaceholder('搜索商品...').press('Enter')
    await expect(page.getByRole('link', { name: /长编号商品/ })).toHaveAttribute('href', '/products/' + id)
  })

  test(`${path} 新查询取消旧商品请求，离开页面取消剩余请求`, async ({ page }) => {
    const categoryPath = '**/api/v1/categories'
    const productPath = `**/api/v1${path}?*`
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    for (const pattern of [categoryPath, productPath]) {
      await page.route(pattern, async route => {
        await pending
        return route.abort()
      })
    }
    try {
      const [category, old] = await Promise.all([
        page.waitForRequest(categoryPath),
        page.waitForRequest(productPath),
        page.goto(path + '?keyword=old', { waitUntil: 'domcontentloaded' }),
      ])
      const input = page.getByPlaceholder('搜索商品...')
      await input.fill('new')
      const [current] = await Promise.all([
        page.waitForRequest(productPath),
        page.waitForEvent('requestfailed', { predicate: request => request === old, timeout: 3000 }),
        input.press('Enter'),
      ])
      expect(new URL(current.url()).searchParams.get('keyword')).toBe('new')
      await Promise.all([
        ...[category, current].map(target =>
          page.waitForEvent('requestfailed', { predicate: request => request === target, timeout: 3000 })),
        page.getByRole('banner').getByRole('link', { name: '登录' }).click(),
      ])
      await page.waitForURL(url => url.pathname === '/login', { waitUntil: 'domcontentloaded' })
    } finally {
      release()
    }
  })

  test(`${path} 分类和商品请求超时后分别取消并重试，保留筛选、分页和草稿`, async ({ page }) => {
    test.setTimeout(25000)
    const search = path === '/search'
    const common = { keyword: '已提交', page: '2', size: '20' }
    const filters = { ...common, categoryId: '2', ...(search ? { sort: 'rating' } : {}) }
    const categoryPath = '**/api/v1/categories'
    const productPath = `**/api/v1${path}?*`
    const queries: Record<string, string>[] = []
    let categories = 0
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    await page.route(categoryPath, async route => {
      if (++categories === 1) {
        await pending
        return route.abort()
      }
      return route.fulfill({ json: { code: 200, data: [{ id: '2', name: '父分类', children: [{ id: '3', name: '子分类' }] }] } })
    })
    await page.route(productPath, async route => {
      queries.push(Object.fromEntries(new URL(route.request().url()).searchParams))
      if (queries.length === 1) {
        await pending
        return route.abort()
      }
      return route.fulfill({ json: { code: 200, data: { records: [{ id: 31, name: '恢复商品' }], total: 21 } } })
    })
    const cancelled: string[] = []
    page.on('requestfailed', request => cancelled.push(new URL(request.url()).pathname))
    try {
      await Promise.all([
        page.waitForRequest(categoryPath),
        page.goto(path + '?' + new URLSearchParams(filters)),
      ])
      const input = page.getByPlaceholder('搜索商品...')
      await expect(input).toHaveValue('已提交')
      await input.fill('尚未提交')
      await expect(page.getByText('分类加载超时，请重试')).toBeVisible({ timeout: 8000 })
      await expect.poll(() => cancelled).toContain('/api/v1/categories')
      if (search) expect(queries).toHaveLength(0)
      await expect(page.getByText('未找到相关商品')).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载分类' }).click()
      await expect(page.getByRole('combobox', { name: '商品分类' })).toHaveValue('2')
      await expect(page.getByRole('alert')).toHaveText(search ? '搜索超时，请重试' : '商品加载超时，请重试', { timeout: 8000 })
      await expect.poll(() => cancelled).toContain('/api/v1' + path)
      await page.getByRole('button', { name: '重试', exact: true }).click()
      await expect(page.getByText('恢复商品')).toBeVisible()
      await expect(input).toHaveValue('尚未提交')
      const expected = search ? { ...common, sort: 'rating', categoryIds: '2,3' } : filters
      expect(queries).toEqual([expected, expected])
      expect(categories).toBe(2)
      expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual(filters)
    } finally {
      release()
    }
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

test('首页访客登录后返回秒杀活动并加载场次和商品', async ({ page }) => {
  const requests: { path: string; token?: string }[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/auth/login')) {
      return route.fulfill({ json: { code: 200, data: { token: 'buyer-token', username: 'buyer' } } })
    }
    if (!pathname.includes('/seckill/')) return route.fulfill({ json: { code: 200, data: [] } })
    const token = request.headers().authorization
    requests.push({ path: pathname.split('/').at(-1)!, token })
    if (!token) return route.fulfill({ status: 401 })
    const records = pathname.endsWith('/sessions')
      ? [{ id: '1', name: '登录后场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
        endTime: new Date(Date.now() + 60000).toISOString() }]
      : [{ id: '2', name: '登录后商品', seckillPrice: 5, originalPrice: 10, remainingCount: 1 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })

  await page.goto('/')
  await page.getByRole('navigation', { name: '商城活动' }).getByRole('link', { name: '限时秒杀' }).click()
  await expect(page.getByText('请先登录后查看秒杀活动')).toBeVisible()
  const login = page.getByRole('link', { name: '去登录' })
  await expect(login).toHaveAttribute('href', '/login?returnTo=/seckill')
  await login.click()
  await page.getByPlaceholder('用户名').fill('buyer')
  await page.getByPlaceholder('密码').fill('mock-password')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/seckill$/)
  await expect(page.getByRole('heading', { name: '登录后场次' })).toBeVisible()
  await expect(page.getByText('登录后商品')).toBeVisible()
  expect(requests).toEqual([
    { path: 'sessions', token: 'Bearer buyer-token' },
    { path: 'items', token: 'Bearer buyer-token' },
  ])
})

test('秒杀商品请求遇到 401 时清空场次并保留登录返回地址', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'expired', url: baseURL! }])
  const sessions = [{ id: '1', name: '已失效场次' }, { id: '2', name: '第二场次' }]
  let releaseOldItems!: () => void
  const oldItems = new Promise<void>(resolve => { releaseOldItems = resolve })
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/seckill/sessions?*', route => route.fulfill({
    json: { code: 200, data: { records: sessions, total: 22 } },
  }))
  await page.route('**/api/v1/seckill/items?*', async route => {
    if (new URL(route.request().url()).searchParams.get('sessionId') === '2') {
      return route.fulfill({ status: 401, json: { message: '会话已失效' } })
    }
    await oldItems
    return route.fulfill({ json: { code: 200, data: { records: [{ id: '3', name: '迟到的商品' }], total: 1 } } })
  })

  const lateResponse = page.waitForResponse(response =>
    new URL(response.url()).searchParams.get('sessionId') === '1')
  try {
    await page.goto('/seckill?from=home')
    await expect(page.getByText('请先登录后查看秒杀活动')).toBeVisible()
    const href = await page.getByRole('link', { name: '去登录' }).getAttribute('href')
    expect(new URL(href!, baseURL).searchParams.get('returnTo')).toBe('/seckill?from=home')
  } finally {
    releaseOldItems()
  }
  await (await lateResponse).finished()
  await expect(page.getByRole('heading', { name: '已失效场次' })).toHaveCount(0)
  await expect(page.getByText('迟到的商品')).toHaveCount(0)
  await expect(page.getByText('共 22 条')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '重试', exact: true })).toHaveCount(0)
})

test('秒杀切换账号后重新加载场次并丢弃迟到的旧场次响应', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  let releaseOldSessions!: () => void
  const oldSessions = new Promise<void>(resolve => { releaseOldSessions = resolve })
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/seckill/sessions?*', async route => {
    const oldAccount = route.request().headers().authorization === 'Bearer buyer-a'
    if (oldAccount) await oldSessions
    const records = [{ id: oldAccount ? '1' : '2', name: oldAccount ? '旧账号场次' : '当前账号场次' }]
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })
  const itemSessions: string[] = []
  await page.route('**/api/v1/seckill/items?*', route => {
    const sessionId = new URL(route.request().url()).searchParams.get('sessionId')!
    itemSessions.push(sessionId)
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })

  const oldRequest = page.waitForRequest('**/api/v1/seckill/sessions?*')
  try {
    await page.goto('/seckill')
    await oldRequest
    await page.evaluate(() => {
      const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
      auth.token = 'buyer-b'
    })
    await expect(page.getByRole('heading', { name: '当前账号场次' })).toBeVisible()
    await expect(page.getByText('暂无秒杀商品')).toBeVisible()
  } finally {
    releaseOldSessions()
  }
  await (await (await oldRequest).response())?.finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(page.getByRole('heading', { name: '当前账号场次' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '旧账号场次' })).toHaveCount(0)
  expect(itemSessions).toEqual(['2'])
})

test('秒杀场次超时或数据异常后重试原页，不显示空列表', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const pages: number[] = []
  await page.route('**/api/v1/**', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/seckill/sessions')) {
      const current = Number(url.searchParams.get('page'))
      pages.push(current)
      if (pages.length === 2) return
      const records = pages.length === 3 ? null : [{ id: current, name: `场次 ${current}` }]
      return route.fulfill({ json: { code: 200, data: { records, total: 21 } } })
    }
    const data = url.pathname.endsWith('/seckill/items') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '2', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('秒杀场次加载超时', { timeout: 8000 })
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await retry.click()
  await expect(page.getByRole('alert')).toHaveText('秒杀场次加载失败')
  await expect(page.getByText('暂无秒杀活动')).toHaveCount(0)
  await retry.click()
  await expect(page.getByRole('heading', { name: '场次 2' })).toBeVisible()
  expect(pages).toEqual([1, 2, 2, 2])
})

test('秒杀商品第二页超时后保留已加载商品，重试可加载第 21 件商品', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/seckill/sessions?*', route => route.fulfill({
    json: { code: 200, data: { records: [{
      id: '1', name: '秒杀场次', startTime: new Date(Date.now() - 3600000).toISOString(),
      endTime: new Date(Date.now() + 3600000).toISOString(), status: 1,
    }], total: 1 } },
  }))
  const items = Array.from({ length: 21 }, (_, index) => ({
    id: String(index + 1), name: `商品 ${index + 1}`, seckillPrice: 5, originalPrice: 10, remainingCount: 1,
  }))
  const itemPages: number[] = []
  await page.route('**/api/v1/seckill/items?*', route => {
    const params = new URL(route.request().url()).searchParams
    const page = Number(params.get('page'))
    itemPages.push(page)
    if (itemPages.length === 2) return route.fulfill({ status: 503 })
    if (itemPages.length === 3) return
    const start = (page - 1) * 20
    return route.fulfill({ json: { code: 200, data: { records: items.slice(start, start + 20), total: 21 } } })
  })

  await page.goto('/seckill')
  await expect(page.getByText('商品 21', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '加载更多商品' }).click()
  await page.getByRole('button', { name: '重试加载商品' }).click()
  await expect(page.getByRole('alert')).toHaveText('秒杀商品加载超时', { timeout: 8000 })
  await expect(page.getByText('商品 1', { exact: true })).toBeVisible()
  await expect(page.getByText('商品 21', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '重试加载商品' }).click()
  await expect(page.getByText('商品 1', { exact: true })).toHaveCount(1)
  await expect(page.getByText('商品 21', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '加载更多商品' })).toHaveCount(0)
  expect(itemPages).toEqual([1, 2, 2, 2])
})

test('秒杀翻页插入商品时同步已加载范围，失败重试后无重复或遗漏', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const items = Array.from({ length: 21 }, (_, index) => ({
    id: String(index + 1), name: `活动商品 ${index + 1}`, remainingCount: 1,
  }))
  let failRefresh = false
  await page.route('**/api/v1/**', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/seckill/items')) {
      const size = Number(url.searchParams.get('size'))
      const start = (Number(url.searchParams.get('page')) - 1) * size
      if (start === 0 && failRefresh) {
        failRefresh = false
        return route.fulfill({ status: 503 })
      }
      const records = items.slice(start, start + size).map(item => start ? { ...item, id: Number(item.id) } : item)
      return route.fulfill({ json: { code: 200, data: { records, total: items.length } } })
    }
    const data = url.pathname.endsWith('/seckill/sessions') ? { records: [{ id: '1', name: '秒杀场次' }], total: 1 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  const cards = page.getByText(/^活动商品 \d+$/)
  await expect(cards).toHaveCount(20)
  items.unshift({ id: '9007199254740993', name: '活动商品 22', remainingCount: 1 })
  failRefresh = true
  await page.getByRole('button', { name: '加载更多商品' }).click()
  const retry = page.getByRole('button', { name: '重试加载商品' })
  await expect(retry).toBeVisible()
  await expect(cards).toHaveCount(20)
  // The total is back to 21, but page two now starts with numeric ID 20 from page one.
  items.pop()
  await retry.click()
  await expect(cards).toHaveText(items.map(item => item.name))
  await expect(page.getByRole('button', { name: '加载更多商品' })).toHaveCount(0)
})

test('商品分类收到无效数据时允许重试，成功返回空数组后显示空状态', async ({ page }) => {
  const responses = [null, {}, []]
  await page.route('**/api/v1/categories', route => route.fulfill({
    json: { code: 200, message: 'success', data: responses.shift() },
  }))
  await page.goto('/categories')
  const retry = page.getByRole('button', { name: '重试' })
  for (let i = 0; i < 2; i++) {
    await expect(page.getByRole('alert')).toHaveText('分类加载失败')
    await expect(page.getByText('暂无商品分类')).toHaveCount(0)
    await retry.click()
  }
  await expect(page.getByRole('status')).toHaveText('暂无商品分类')
  await expect(page.getByRole('alert')).toHaveCount(0)
  await expect(retry).toHaveCount(0)
})

test('商品分类超时取消请求后可重试，离页时取消未完成的请求', async ({ page }) => {
  const path = '**/api/v1/categories'
  let calls = 0
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route(path, async route => {
    if (++calls === 2) return route.fulfill({ json: { code: 200, data: [{ id: 2, name: '恢复分类' }] } })
    await pending
    return route.abort()
  })
  try {
    const failed = page.waitForEvent('requestfailed', request => request.url().endsWith('/api/v1/categories'))
    await page.goto('/categories')
    await expect(page.getByRole('alert')).toHaveText('分类加载超时，请重试', { timeout: 8000 })
    await failed
    await page.getByRole('button', { name: '重试' }).click()
    await expect(page.getByRole('link', { name: '恢复分类' })).toBeVisible()

    const [request] = await Promise.all([page.waitForRequest(path), page.reload()])
    await Promise.all([
      page.waitForEvent('requestfailed', { predicate: req => req === request, timeout: 3000 }),
      page.getByRole('banner').getByRole('link', { name: '登录' }).click(),
    ])
    await expect(page).toHaveURL(/\/login/)
  } finally {
    release()
  }
})

test('商品分类子类直接打开自己的商品目录', async ({ page }) => {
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

test('秒杀提交前校验默认收货信息及拼接后的地址长度，不保存无效请求', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const valid = { receiverName: '买'.repeat(64), receiverPhone: '+(1) 2-3', province: '广东省', detail: '路'.repeat(251) + '🏠' }
  let address = valid
  const posts: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/seckill/order')) {
      posts.push(route.request().postDataJSON())
      return route.fulfill({ json: { code: 95010004, message: '已提交' } })
    }
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '秒杀商品', remainingCount: 1 }] }
      : path.endsWith('/users/addresses') ? [valid, { ...address, isDefault: 1 }] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/seckill')
  const buy = page.getByRole('button', { name: '立即秒杀' })
  const edit = page.getByRole('link', { name: '前往结算页修改收货地址' })
  for (const [fields, error] of [
    [{ receiverName: '  ' }, '收货人'],
    [{ receiverName: valid.receiverName + '家' }, '收货人'],
    [{ receiverPhone: '12345' }, '电话'],
    [{ receiverPhone: '12345x' }, '电话'],
    [{ receiverPhone: '      ' }, '电话'],
    [{ receiverPhone: '1'.repeat(21) }, '电话'],
    [{ province: '', detail: '  ' }, '完整收货地址'],
    [{ detail: valid.detail + '号' }, '完整收货地址'],
  ] as const) {
    address = { ...valid, ...fields }
    await buy.click()
    await expect(buy).toBeEnabled()
    await expect(page.getByRole('alert')).toContainText(error)
    await expect(edit).toHaveAttribute('href', '/checkout')
    expect(await page.evaluate(() => sessionStorage.getItem('seckill-request:name:buyer:42'))).toBeNull()
  }
  expect(posts).toEqual([])
  address = valid
  await buy.click()
  await expect(page.getByRole('alert')).toHaveText('已提交')
  await expect(edit).toHaveCount(0)
  expect(posts).toMatchObject([{
    receiverName: valid.receiverName, receiverPhone: valid.receiverPhone, receiverAddress: valid.province + valid.detail,
  }])
})

test('秒杀地址校验拒绝后从最新地址创建新请求', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const submissions: { clientRequestId: string; receiverPhone: string; receiverAddress: string }[] = []
  const orderNo = 'SK-UPDATED-ADDRESS'
  const message = '收货信息校验失败，请重新提交'
  let address = { receiverName: '买家', receiverPhone: '123456', detail: '旧地址' }
  let addressReads = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/seckill/order')) {
      submissions.push(request.postDataJSON())
      return submissions.length === 1
        ? route.fulfill({ status: 400, json: { code: 400, message } })
        : route.fulfill({ json: { code: 200, data: orderNo } })
    }
    if (path.endsWith('/users/addresses')) {
      addressReads++
      return route.fulfill({ json: { code: 200, data: [address] } })
    }
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '秒杀商品', remainingCount: 1 }] }
      : path.endsWith(`/orders/no/${orderNo}`) ? { orderNo, status: 0, totalAmount: 5, items: [] } : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/seckill')
  const buy = page.getByRole('button', { name: '立即秒杀' })
  await buy.click()
  await expect(page.getByRole('alert')).toHaveText(message)
  await expect(page.getByRole('button', { name: '查询提交结果' })).toHaveCount(0)
  expect(await page.evaluate(() => sessionStorage.getItem('seckill-request:name:buyer:42'))).toBeNull()

  address = { ...address, receiverPhone: '13800000000', detail: '新地址' }
  await buy.click()
  await expect(page).toHaveURL(`/payment/${orderNo}`)
  expect(addressReads).toBe(2)
  expect(submissions).toMatchObject([
    { receiverPhone: '123456', receiverAddress: '旧地址' },
    { receiverPhone: '13800000000', receiverAddress: '新地址' },
  ])
  expect(submissions[1].clientRequestId).not.toBe(submissions[0].clientRequestId)
})

for (const remainingCount of [3, null]) {
  test(`秒杀库存不足后更新已加载的商品（${remainingCount === null ? '详情查询失败' : '库存恢复'}）`, async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'buyer', url: baseURL! },
    ])
    const items = Array.from({ length: 21 }, (_, index) => ({
      id: String(index + 1), name: `商品 ${index + 1}`, seckillPrice: 5, originalPrice: 10, remainingCount: 1,
    }))
    const itemPages: number[] = []
    const detailPath = '/api/v1/seckill/sessions/41/items/21'
    let releaseDetail!: () => void
    const detail = new Promise<void>(resolve => { releaseDetail = resolve })
    await page.route('**/api/v1/**', async route => {
      const url = new URL(route.request().url())
      if (url.pathname === detailPath) {
        await detail
        return remainingCount === null ? route.fulfill({ status: 503 }) : route.fulfill({
          json: { code: 200, data: { item: { ...items[20], remainingCount } } },
        })
      }
      if (url.pathname.endsWith('/seckill/order')) {
        return route.fulfill({ json: { code: 95010003, message: '秒杀库存不足' } })
      }
      if (url.pathname.endsWith('/seckill/items')) {
        const itemPage = Number(url.searchParams.get('page'))
        itemPages.push(itemPage)
        return route.fulfill({ json: { code: 200, data: {
          total: items.length, records: items.slice((itemPage - 1) * 20, itemPage * 20),
        } } })
      }
      const data = url.pathname.endsWith('/seckill/sessions') ? { total: 1, records: [{
        id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
        endTime: new Date(Date.now() + 60000).toISOString(),
      }] } : url.pathname.endsWith('/users/addresses') ? [{ receiverName: '买家', receiverPhone: '12345678', detail: '模拟地址' }]
        : []
      await route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/seckill')
    await page.getByRole('button', { name: '加载更多商品' }).click()
    const rejected = page.locator('.grid > div').filter({ has: page.getByText('商品 21', { exact: true }) })
    const other = page.locator('.grid > div').filter({ has: page.getByText('商品 1', { exact: true }) })
    const detailResponse = page.waitForResponse(`**${detailPath}`)
    try {
      await rejected.getByRole('button', { name: '立即秒杀' }).click()
      await expect(page.getByRole('alert')).toHaveText('秒杀库存不足')
      await expect(rejected.getByText('剩余 0 件')).toBeVisible()
      await expect(rejected.getByRole('button', { name: '已售罄' })).toBeDisabled()
      await expect(other.getByRole('button', { name: '立即秒杀' })).toBeEnabled()
      await expect(page.getByRole('button', { name: '查询提交结果' })).toHaveCount(0)
      expect(await page.evaluate(() => sessionStorage.getItem('seckill-request:name:buyer:21'))).toBeNull()
    } finally {
      releaseDetail()
    }
    await (await detailResponse).finished()
    if (remainingCount === null) {
      await expect(rejected.getByText('剩余 0 件')).toBeVisible()
      await expect(rejected.getByRole('button', { name: '已售罄' })).toBeDisabled()
    } else {
      await expect(rejected.getByText(`剩余 ${remainingCount} 件`)).toBeVisible()
      await expect(rejected.getByRole('button', { name: '立即秒杀' })).toBeEnabled()
    }
    await expect(other.getByText('剩余 1 件')).toBeVisible()
    expect(itemPages).toEqual([1, 2])
  })
}

test('秒杀提交返回 503 后，售罄时仍可查询已受理的原请求', async ({ page, baseURL }) => {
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
      return route.fulfill({ status: 503, json: { code: 400, message: '暂时无法确认提交结果' } })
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
  await expect(page.getByRole('alert')).toHaveText('暂时无法确认提交结果')
  await page.reload()
  await page.getByRole('button', { name: '查询提交结果' }).first().click()
  await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
  expect(posts).toBe(1)
})

test('秒杀预留撤销后仍可查询原请求，并按服务端状态重试原载荷', async ({ page, baseURL }) => {
  test.setTimeout(25000)
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const orderNo = 'SK-ROLLED-BACK'
  const submissions: { clientRequestId: string }[] = []
  const statusQueries: { id: string; itemId: string | null }[] = []
  let reserved = true
  let canRetry = false
  let orderLookupCode = 40010001
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname: path, searchParams } = new URL(request.url())
    if (path.endsWith('/seckill/order')) {
      submissions.push(request.postDataJSON())
      return submissions.length === 1
        ? route.fulfill({ status: 503, json: { message: '暂时无法确认提交结果' } })
        : route.fulfill({ json: { code: 200, data: orderNo } })
    }
    if (path.includes('/seckill/order-requests/')) {
      statusQueries.push({ id: path.split('/').at(-1)!, itemId: searchParams.get('itemId') })
      return route.fulfill({ json: { code: 200, data: { orderNo, reserved, canRetry } } })
    }
    if (path.endsWith(`/orders/no/${orderNo}`)) return route.fulfill({ json: submissions.length === 1
      ? { code: orderLookupCode }
      : { code: 200, data: { orderNo, status: 0, totalAmount: 5, items: [] } }
    })
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '秒杀商品', remainingCount: 1 }] }
      : path.endsWith('/users/addresses') ? [{ receiverName: '原收货人', receiverPhone: '12345678', detail: '原地址' }]
      : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/seckill')
  await page.getByRole('button', { name: '立即秒杀' }).click()
  const alert = page.getByRole('alert')
  await expect(alert).toHaveText('暂时无法确认提交结果')
  const query = page.getByRole('button', { name: '查询提交结果' }).first()
  const retry = page.getByRole('button', { name: '重试原请求' })
  await query.click()
  await expect(alert).toHaveText('秒杀订单已受理，请继续查询订单。', { timeout: 10000 })
  await expect(retry).toHaveCount(0)

  reserved = false
  await page.reload()
  await page.getByRole('button', { name: '继续查询订单' }).click()
  await expect(alert).toHaveText('暂未查到订单，当前无法重试原请求。', { timeout: 8000 })
  await expect(page.getByText(`秒杀已受理，订单号 ${orderNo}`)).toHaveCount(0)
  await expect(retry).toHaveCount(0)

  canRetry = true
  orderLookupCode = 500
  await query.click()
  await expect(alert).toHaveText('暂时无法确认秒杀订单')
  await expect(retry).toHaveCount(0)

  orderLookupCode = 40010001
  await query.click()
  await expect(retry).toBeVisible()
  expect(submissions).toHaveLength(1)
  await retry.click()
  await expect(page).toHaveURL(`/payment/${orderNo}`)
  expect(submissions).toEqual([submissions[0], submissions[0]])
  expect(statusQueries).toEqual(Array(5).fill({ id: submissions[0].clientRequestId, itemId: '42' }))
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('seckill-request:name:buyer:42'))).toBeNull()
})

test('秒杀地址变化时展示原收货信息并在用户确认后重试同一请求', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! }
  ])
  await page.addInitScript(() => sessionStorage.setItem('seckill-request:name:buyer:42', JSON.stringify({
    id: 'original-request', signature: JSON.stringify(['42', '3', '原收货人', '12345678', null, null, null, '原地址'])
  })))
  const orderNo = 'SK-UNCONFIRMED'
  const submissions: unknown[] = []
  let addressReads = 0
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
    if (path.endsWith('/users/addresses') && ++addressReads === 1) {
      return route.fulfill({ status: 503, json: { message: '收货地址读取失败' } })
    }
    const data = path.endsWith('/order-requests/original-request') ? { orderNo, reserved: false, canRetry: true }
      : path.endsWith('/users/addresses') ? [{ receiverName: '原收货人', receiverPhone: '12345678', detail: '新地址' }]
      : path.endsWith('/seckill/sessions') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '查询提交结果' }).click()
  const retry = page.getByRole('button', { name: '重试原请求' })
  await expect(retry).toBeVisible()
  await expect(page.getByText(/原收货人.*12345678.*原地址/)).toBeVisible()
  await retry.click()
  await expect(page.getByRole('alert')).toHaveText('收货地址读取失败')
  expect(submissions).toHaveLength(0)
  await page.getByRole('button', { name: '查询提交结果' }).click()
  const dialogs: string[] = []
  page.on('dialog', async dialog => {
    dialogs.push(dialog.message())
    if (dialogs.length === 1) await dialog.dismiss()
    else await dialog.accept()
  })
  await retry.click()
  await expect(retry).toBeEnabled()
  expect(dialogs).toEqual([expect.stringMatching(/原收货人.*12345678.*原地址/)])
  expect(submissions).toHaveLength(0)
  await retry.click()
  await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
  expect(addressReads).toBe(3)
  expect(dialogs).toHaveLength(2)
  expect(submissions).toEqual([{ itemId: '42', clientRequestId: 'original-request', receiverName: '原收货人', receiverPhone: '12345678', receiverAddress: '原地址' }])
})

test('秒杀提交和两次恢复查询超时后仍能用原请求重试', async ({ page, baseURL }) => {
  test.setTimeout(30000)
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const orderNo = 'SK-TIMEOUT'
  const submissions: { clientRequestId: string }[] = []
  const requestIds: string[] = []
  let orderLookups = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/seckill/order')) {
      submissions.push(request.postDataJSON())
      if (submissions.length === 1) return
      return route.fulfill({ json: { code: 200, data: orderNo } })
    }
    if (path.includes('/seckill/order-requests/')) {
      requestIds.push(path.split('/').at(-1)!)
      if (requestIds.length === 1) return
      return route.fulfill({ json: { code: 200, data: { orderNo, reserved: false, canRetry: true } } })
    }
    if (path.endsWith(`/orders/no/${orderNo}`)) {
      if (++orderLookups === 1) return
      return route.fulfill({ json: submissions.length === 1
        ? { code: 40010001 }
        : { code: 200, data: { orderNo, status: 0, totalAmount: 5, items: [] } } })
    }
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '秒杀商品', remainingCount: 1 }] }
      : path.endsWith('/users/addresses') ? [{ id: '1', receiverName: '买家', receiverPhone: '12345678', detail: '模拟地址' }]
      : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/seckill')
  await page.getByRole('button', { name: '立即秒杀' }).click()
  const query = page.getByRole('button', { name: '查询提交结果' }).first()
  await expect(query).toBeEnabled({ timeout: 7000 })
  await expect(page.getByRole('alert')).toHaveText('秒杀提交超时，请查询原请求')
  for (let attempt = 0; attempt < 2; attempt++) {
    await query.click()
    await expect(query).toBeDisabled()
    await expect(query).toBeEnabled({ timeout: 7000 })
    await expect(page.getByRole('alert')).toHaveText('查询失败，请重试')
    await expect(page.getByRole('button', { name: '重试原请求' })).toHaveCount(0)
  }
  await query.click()
  await page.getByRole('button', { name: '重试原请求' }).click()
  await expect(page).toHaveURL(new RegExp(`/payment/${orderNo}$`))
  expect(submissions).toEqual([submissions[0], submissions[0]])
  expect(requestIds).toEqual(Array(4).fill(submissions[0].clientRequestId))
})

test('秒杀切换会话时释放旧请求并保留原幂等键', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-a', url: baseURL! },
    { name: 'username', value: 'user-a', url: baseURL! },
  ])
  let releaseOldRequest!: () => void
  const oldRequest = new Promise<void>(resolve => { releaseOldRequest = resolve })
  const submissions: { clientRequestId: string; token: string }[] = []
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const token = request.headers().authorization
    if (path.endsWith('/seckill/order')) {
      submissions.push({ ...request.postDataJSON(), token })
      if (token === 'Bearer buyer-a') {
        await oldRequest
        return route.fulfill({ json: { code: 200, data: 'SK-OLD-SESSION' } })
      }
      return route.fulfill({ json: { code: 95010003, message: '新账号查到库存不足' } })
    }
    if (path.endsWith('/orders/no/SK-OLD-SESSION')) {
      return route.fulfill({ json: { code: 200, data: { orderNo: 'SK-OLD-SESSION', status: 0, items: [] } } })
    }
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '秒杀商品', remainingCount: 1 }] }
      : path.endsWith('/users/addresses') ? [{ id: '1', receiverName: '买家', receiverPhone: '12345678', detail: '模拟地址' }]
      : []
    await route.fulfill({ json: { code: 200, data } })
  })

  try {
    await page.goto('/seckill')
    const buy = page.getByRole('button', { name: '立即秒杀' })
    await buy.click()
    await expect.poll(() => submissions.length).toBe(1)
    await page.evaluate(() => {
      const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
      auth.username = 'user-b'
      auth.token = 'buyer-b'
    })
    await expect(buy).toBeEnabled({ timeout: 2000 })
    await buy.click()
    await expect(page.getByRole('alert')).toHaveText('新账号查到库存不足')
    expect(submissions.map(body => body.token)).toEqual(['Bearer buyer-a', 'Bearer buyer-b'])
    expect(submissions[1].clientRequestId).not.toBe(submissions[0].clientRequestId)
    expect(await page.evaluate(() => JSON.parse(sessionStorage.getItem('seckill-request:name:user-a:42') || 'null')?.id))
      .toBe(submissions[0].clientRequestId)
  } finally {
    releaseOldRequest()
  }
  await expect(page).toHaveURL(/\/seckill$/)
})

for (const order of ['分页先返回', '库存先返回', '切换账号'] as const) {
  test(`秒杀分页重建时按场次和商品合并库存核验结果（${order}）`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
    const items = Array.from({ length: 22 }, (_, index) => ({
      id: String(index + 1), name: `商品 ${index + 1}`, remainingCount: 1, seckillPrice: 5, originalPrice: 10,
    }))
    const detailPath = '/api/v1/seckill/sessions/41/items/1'
    let releaseDetail!: () => void
    let releasePage!: () => void
    const detail = new Promise<void>(resolve => { releaseDetail = resolve })
    const rebuild = new Promise<void>(resolve => { releasePage = resolve })
    await page.route('**/api/v1/**', async route => {
      const url = new URL(route.request().url())
      const otherAccount = route.request().headers().authorization === 'Bearer buyer-b'
      if (url.pathname === detailPath) {
        await detail
        return route.fulfill({ json: { code: 200, data: { item: { id: 1, remainingCount: order === '库存先返回' ? 0 : 3 } } } })
      }
      if (url.pathname.endsWith('/seckill/order')) {
        return route.fulfill({ json: { code: 95010003, message: '库存不足' } })
      }
      if (url.pathname.endsWith('/seckill/items')) {
        const size = Number(url.searchParams.get('size'))
        const offset = (Number(url.searchParams.get('page')) - 1) * size
        if (size === 40) await rebuild
        const total = size === 20 && !offset ? 21 : 22
        const records = items.slice(offset, offset + size)
        if (otherAccount) records[0] = { ...items[0], remainingCount: 7 }
        return route.fulfill({ json: { code: 200, data: { records, total } } })
      }
      const data = url.pathname.endsWith('/seckill/sessions') ? { total: 1, records: [{
        id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
        endTime: new Date(Date.now() + 60000).toISOString(),
      }] } : url.pathname.endsWith('/users/addresses') ? [{ receiverName: '买家', receiverPhone: '12345678', detail: '模拟地址' }]
        : []
      await route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/seckill')
    const card = page.locator('.grid > div').filter({ has: page.getByText('商品 1', { exact: true }) })
    const last = page.getByText('商品 22', { exact: true })
    const rebuilding = page.waitForRequest('**/seckill/items?*size=40')
    const checking = page.waitForRequest(`**${detailPath}`)
    try {
      await page.getByRole('button', { name: '加载更多商品' }).click()
      const listRequest = await rebuilding
      await card.getByRole('button', { name: '立即秒杀' }).click()
      const detailRequest = await checking
      await expect(card.getByRole('button', { name: '已售罄' })).toBeDisabled()
      if (order === '切换账号') {
        await page.evaluate(() => {
          const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
          auth.token = 'buyer-b'
        })
        await expect(card.getByText('剩余 7 件')).toBeVisible()
      }
      if (order === '分页先返回') {
        releasePage()
        await expect(last).toBeVisible()
        await expect(card.getByRole('button', { name: '已售罄' })).toBeDisabled()
      }
      releaseDetail()
      await (await detailRequest.response())?.finished()
      releasePage()
      await (await listRequest.response())?.finished()
      if (order !== '切换账号') await expect(last).toBeVisible()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      const count = order === '切换账号' ? 7 : order === '库存先返回' ? 0 : 3
      await expect(card.getByText(`剩余 ${count} 件`)).toBeVisible()
      await expect(card.getByRole('button')).toBeEnabled({ enabled: count > 0 })
      if (order === '切换账号') await expect(last).toHaveCount(0)
    } finally {
      releaseDetail()
      releasePage()
    }
  })
}

test('秒杀异常回执保留原请求和收货信息，查询取得有效订单号后才轮询', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const orderNo = 'SK-RECOVERED'
  const statuses = [
    { orderNo: { id: orderNo }, reserved: true, canRetry: false },
    { orderNo: '   ', reserved: false, canRetry: true },
    { orderNo, reserved: 'false', canRetry: true },
    { orderNo, reserved: false, canRetry: 'true' },
    { orderNo, reserved: true, canRetry: false },
  ]
  const submissions: { clientRequestId: string }[] = []
  const queries: string[] = []
  const lookups: string[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/seckill/order')) {
      submissions.push(request.postDataJSON())
      return route.fulfill({ json: { code: 200, message: '成功', data: { orderNo } } })
    }
    if (path.includes('/seckill/order-requests/')) {
      queries.push(path.split('/').pop()!)
      return route.fulfill({ json: { code: 200, data: statuses[queries.length - 1] } })
    }
    if (path.includes('/orders/no/')) lookups.push(path)
    const data = path.endsWith('/seckill/sessions') ? { total: 1, records: [{
      id: '41', name: '模拟场次', status: 1, startTime: new Date(Date.now() - 60000).toISOString(),
      endTime: new Date(Date.now() + 60000).toISOString(),
    }] } : path.endsWith('/seckill/items') ? { total: 1, records: [{ id: '42', name: '模拟商品', remainingCount: 1 }] }
      : path.endsWith('/users/addresses') ? [{ receiverName: '买家', receiverPhone: '12345678', detail: '原地址' }]
      : path.endsWith(`/orders/no/${orderNo}`) ? { orderNo, status: 0, totalAmount: 5, items: [] } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.getByRole('button', { name: '立即秒杀' }).click()
  await expect(page.getByRole('alert')).toContainText('请查询原请求')
  const readPending = () => page.evaluate(() => sessionStorage.getItem('seckill-request:name:buyer:42'))
  const original = await readPending()
  expect(JSON.parse(original!)).toMatchObject({
    id: submissions[0].clientRequestId,
    payload: { itemId: '42', receiverName: '买家', receiverPhone: '12345678', receiverAddress: '原地址' },
  })
  await page.reload()
  const query = page.getByRole('button', { name: '查询提交结果' }).first()
  for (let i = 1; i < statuses.length; i++) {
    await query.click()
    await expect(query).toBeEnabled()
    await expect(page.getByRole('alert')).toContainText('重新查询原请求')
    await expect(page.getByRole('button', { name: '重试原请求' })).toHaveCount(0)
    expect(await readPending()).toBe(original)
    expect(await page.evaluate(() => sessionStorage.getItem('seckill-orders:name:buyer'))).toBeNull()
    expect(lookups).toEqual([])
  }
  await query.click()
  await expect(page).toHaveURL(`/payment/${orderNo}`)
  expect(queries).toEqual(statuses.map(() => submissions[0].clientRequestId))
  expect(submissions).toHaveLength(1)
})

test('秒杀场次结束且原请求无预留无订单，只有主动确认才移除当前买家的原记录', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-a', url: baseURL! },
    { name: 'username', value: 'user-a', url: baseURL! },
  ])
  const key = 'seckill-request:name:user-a:42'
  let posts = 0
  let orderCode = 500
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/seckill/order')) posts++
    if (path.endsWith('/orders/no/SK-42')) return route.fulfill({ json: { code: orderCode } })
    const data = path.includes('/seckill/order-requests/') ? { orderNo: 'SK-42', reserved: false, canRetry: false }
      : path.endsWith('/seckill/sessions') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/seckill')
  await page.evaluate(key => {
    sessionStorage.setItem(key, JSON.stringify({ id: 'original' }))
    sessionStorage.setItem('seckill-request:name:user-b:42', JSON.stringify({ id: 'other' }))
  }, key)
  await page.reload()
  const query = page.getByRole('button', { name: '查询提交结果' })
  const finish = page.getByRole('button', { name: '结束核对' })
  await query.click()
  await expect(page.getByRole('alert')).toContainText('暂时无法确认秒杀订单')
  await expect(finish).toHaveCount(0)
  orderCode = 40010001
  await query.click()
  await expect(page.getByText(/原请求仍可能成功/)).toBeVisible()
  await finish.click()
  await expect(query).toBeEnabled()
  const savedId = () => page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || 'null')?.id, key)
  expect(await savedId()).toBe('original')
  await page.evaluate(key => sessionStorage.setItem(key, JSON.stringify({ id: 'newer' })), key)
  page.on('dialog', dialog => dialog.accept())
  await finish.click()
  await expect(finish).toHaveCount(0)
  expect(await savedId()).toBe('newer')
  await query.click()
  await finish.click()
  await expect(query).toHaveCount(0)
  expect(await savedId()).toBeUndefined()
  expect(await page.evaluate(() => JSON.parse(sessionStorage.getItem('seckill-request:name:user-b:42')!).id)).toBe('other')
  await page.reload()
  await expect(page.getByText('暂无秒杀活动')).toBeVisible()
  await expect(query).toHaveCount(0)
  expect(posts).toBe(0)
})
