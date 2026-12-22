import { test, expect } from '@playwright/test'
import { isCompensationRefundPending } from '../composables/useApi'
import { orderItemName, orderItemsForDisplay } from '../utils/orderItemDisplay'
import { gatewayData, registerBuyer } from './liveGateway'
import { MOCK_ORDERS } from './mocks/data'

test('订单商品优先保留规格名称，缺失时显示原始 SKU 编号或通用名称', () => {
  expect(orderItemName({ name: '  衬衫 · 颜色：蓝色  ', skuId: 42 })).toBe('衬衫 · 颜色：蓝色')
  for (const name of ['', ' \t ', null, undefined]) {
    expect(orderItemName({ name, skuId: '9007199254740993' })).toBe('SKU 9007199254740993')
    expect(orderItemName({ name, skuId: 42 })).toBe('SKU 42')
    expect(orderItemName({ name })).toBe('商品规格')
  }
  expect(orderItemName({ skuId: ' ' })).toBe('商品规格')
})

test('订单商品只为同一订单内同名不同规格追加完整 SKU 编号', () => {
  const items = [
    { name: ' 上衣 ', skuId: '1987654321098765402' },
    { name: '上衣', skuId: '1987654321098765406' },
    { name: '帽子', skuId: 42 },
    { name: '帽子', skuId: '42' },
    { name: '', skuId: '43' },
    { name: null, skuId: '44' },
  ]
  expect(orderItemsForDisplay(items).map(row => row.displayName)).toEqual([
    '上衣 - SKU 1987654321098765402', '上衣 - SKU 1987654321098765406',
    '帽子', '帽子', 'SKU 43', 'SKU 44',
  ])
  expect(orderItemsForDisplay([items[0]])[0].displayName).toBe('上衣')
})

test('仅已取消订单且明确标记待补偿退款时显示退款进度', () => {
  expect(isCompensationRefundPending({ status: 4, compensationRefundPending: true })).toBe(true)
  expect(isCompensationRefundPending({ status: 4 })).toBe(false)
  expect(isCompensationRefundPending({ status: 4, compensationRefundPending: false })).toBe(false)
  for (const status of [0, 1, 2, 3, 5]) {
    expect(isCompensationRefundPending({ status, compensationRefundPending: true })).toBe(false)
  }
})

test.describe('PC User Orders', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'testuser', url: baseURL! }
    ])
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    let orders = MOCK_ORDERS.map(order => ({ ...order, statusText: order.status === 0 ? 'PENDING' : 'PAID' }))
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, route => route.fulfill({
      json: { code: 200, data: { records: orders, total: orders.length } }
    }))
    await page.route('**/api/v1/orders/*/cancel', async (route) => {
      const orderId = Number(new URL(route.request().url()).pathname.split('/').at(-2))
      orders = orders.map(order => order.id === orderId ? { ...order, status: 4, statusText: 'CANCELLED' } : order)
      await route.fulfill({ json: { code: 200 } })
    })
  })

  test('列表按各订单的支付截止时间更新，可核对过期订单，缺失或无效时间不阻断支付', async ({ page }) => {
    await page.clock.install({ time: new Date('2026-06-01T00:00:00Z') })
    const records = ['2026-06-01 08:00:00', '2026-06-01T08:01:00', '2026-06-01T00:02:00Z', null, 'invalid']
      .map((paymentExpiresAt, id) => ({ ...MOCK_ORDERS[0], id, orderNo: `TEST-${id}`, paymentExpiresAt }))
    await page.route('**/api/v1/orders?*', route => route.fulfill({
      json: { code: 200, data: { records, total: records.length } },
    }))
    await page.goto('/user/orders')
    const pay = page.getByRole('link', { name: '去支付' })
    const check = page.getByRole('link', { name: '查询支付结果' })
    await expect(pay).toHaveCount(4)
    await expect(check).toHaveAttribute('href', '/payment/TEST-0')
    await page.clock.pauseAt(new Date('2026-06-01T00:01:00Z'))
    await expect(pay).toHaveCount(3)
    await expect(check.nth(1)).toHaveAttribute('href', '/payment/TEST-1')
    await page.clock.fastForward(60000)
    await expect(check.nth(2)).toHaveAttribute('href', '/payment/TEST-2')
    await expect(pay).toHaveCount(2)
    await expect(page.getByRole('button', { name: '取消订单' })).toHaveCount(5)
  })

  test('P1: order list loads while product images resolve', async ({ page }) => {
    let releaseImage!: () => void
    const imagePending = new Promise<void>(resolve => { releaseImage = resolve })
    const imagePath = '**/api/v1/files/macbook.jpg/url'
    await page.route(imagePath, async route => {
      await imagePending
      return route.fulfill({ json: { code: 200, data: '/placeholder.svg' } })
    })

    const imageRequested = page.waitForRequest(imagePath)
    try {
      await page.goto('/user/orders')
      await expect(page.locator('h1')).toContainText('我的订单')
      await expect(page.getByText('iPhone')).toBeVisible({ timeout: 3000 })
      await imageRequested
    } finally {
      releaseImage()
    }
  })

  for (const [view, path] of [['订单列表', '/user/orders'], ['订单详情', `/user/orders/${MOCK_ORDERS[1].orderNo}`]]) {
    test(`${view}显示重新签名后的商品图片`, async ({ page }) => {
      const order = MOCK_ORDERS[1]
      await page.route(`**/api/v1/orders/no/${order.orderNo}`, route => route.fulfill({ json: { code: 200, data: order } }))
      await page.route(`**/api/v1/orders/no/${order.orderNo}/after-sale`, route => route.fulfill({ json: { code: 200, data: [] } }))
      let signatures = 0
      const renewed = '/placeholder.svg?signature=renewed'
      await page.route('**/api/v1/files/macbook.jpg/url', route => route.fulfill({
        json: { code: 200, data: ++signatures === 1 ? '/expired-order.svg' : renewed },
      }))
      await page.route('**/expired-order.svg', route => route.fulfill({ status: 403 }))

      await page.goto(path)
      const image = page.getByRole('img', { name: order.items[0].name })
      await expect(image).toHaveAttribute('src', renewed)
      await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBeGreaterThan(0)
      expect(signatures).toBe(2)
    })
  }

  test('首次加载订单遇到 503 后可以重试，成功后才显示空列表', async ({ page }) => {
    let releaseRetry!: () => void
    const holdRetry = new Promise<void>(resolve => { releaseRetry = resolve })
    let requests = 0
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, async route => {
      const params = new URL(route.request().url()).searchParams
      expect(Object.fromEntries(params)).toEqual({ page: '1', size: '10' })
      if (++requests === 1) return route.fulfill({ status: 503, json: { message: '订单服务暂不可用' } })
      await holdRetry
      return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
    })

    await page.goto('/user/orders')
    try {
      await expect(page.getByRole('alert')).toHaveText('订单服务暂不可用')
      await expect(page.getByText('暂无订单')).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载订单' }).click()
      await expect(page.getByRole('status')).toHaveText('正在加载订单…')
      await expect(page.getByText('暂无订单')).toHaveCount(0)
    } finally {
      releaseRetry()
    }
    await expect(page.getByText('暂无订单')).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(requests).toBe(2)
  })

  test('订单分页在刷新、前进后退和详情返回时按地址各加载一次', async ({ page }) => {
    const queries: string[] = []
    await page.route('**/api/v1/orders?*', route => {
      const url = new URL(route.request().url())
      queries.push(url.search)
      const order = { ...MOCK_ORDERS[0], orderNo: 'PAGE-' + url.searchParams.get('page'), items: [] }
      return route.fulfill({ json: { code: 200, data: { records: [order], total: 61 } } })
    })
    await page.route('**/api/v1/orders/no/PAGE-3', route => route.fulfill({
      json: { code: 200, data: { ...MOCK_ORDERS[0], orderNo: 'PAGE-3', items: [] } },
    }))
    await page.route('**/api/v1/orders/no/PAGE-3/after-sale', route => route.fulfill({ json: { code: 200, data: [] } }))
    const verifyPage = async (number: number) => {
      await expect(page.getByText('订单号: PAGE-' + number)).toBeVisible()
      await expect(page.getByRole('combobox')).toHaveValue('20')
      await expect(page.locator('.page-btn.active')).toHaveText(String(number))
      expect(new URL(page.url()).searchParams.get('page')).toBe(String(number))
      expect(new URL(page.url()).searchParams.get('size')).toBe('20')
    }
    await page.goto('/user/orders?page=2&size=20')
    await verifyPage(2)
    await page.reload()
    await verifyPage(2)
    await page.getByRole('button', { name: '3', exact: true }).click()
    await verifyPage(3)
    await page.goBack()
    await verifyPage(2)
    await page.goForward()
    await verifyPage(3)
    await page.getByRole('link', { name: /订单号: PAGE-3/ }).click()
    await expect(page.getByRole('heading', { name: '订单详情' })).toBeVisible()
    await page.getByRole('link', { name: '返回订单列表' }).click()
    await verifyPage(3)
    expect(queries).toEqual([2, 2, 3, 2, 3, 3].map(number => `?page=${number}&size=20`))
    await page.getByRole('combobox').selectOption('10')
    await expect(page.getByText('订单号: PAGE-1')).toBeVisible()
    await expect(page).toHaveURL(/\/user\/orders$/)
    expect(queries.slice(6)).toEqual(['?page=1&size=10'])
  })

  test('翻页请求未完成时后退，迟到的越界响应不能改写已恢复的页码', async ({ page }) => {
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    const queries: string[] = []
    await page.route('**/api/v1/orders?*', async route => {
      const number = new URL(route.request().url()).searchParams.get('page')!
      queries.push(number)
      if (number === '4') {
        await pending
        return route.fulfill({ json: { code: 200, data: { records: [], total: 1 } } })
      }
      const order = { ...MOCK_ORDERS[0], orderNo: 'RESULT-' + queries.length, items: [] }
      return route.fulfill({ json: { code: 200, data: { records: [order], total: 40 } } })
    })
    await page.goto('/user/orders?page=2')
    const slow = page.waitForRequest('**/api/v1/orders?page=4&size=10')
    const lateResponse = page.waitForResponse('**/api/v1/orders?page=4&size=10')
    try {
      await page.getByRole('button', { name: '4', exact: true }).click()
      await slow
      await page.goBack()
      await expect(page.getByText('RESULT-3')).toBeVisible()
    } finally {
      release()
    }
    await (await lateResponse).finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(page).toHaveURL(/orders\?page=2$/)
    await expect(page.getByText('RESULT-3')).toBeVisible()
    expect(queries).toEqual(['2', '4', '2'])
  })

  test('订单分页拒绝溢出、重复和非整数字段，保留独立的合法参数', async ({ page }) => {
    const queries: string[] = []
    await page.route('**/api/v1/orders?*', route => {
      queries.push(new URL(route.request().url()).search)
      return route.fulfill({ json: { code: 200, data: { records: [MOCK_ORDERS[0]], total: 61 } } })
    })
    for (const query of ['page=2147483648&size=30', 'page=2&page=3&size=12', 'page=2&size=2e1']) {
      await page.goto('/user/orders?' + query)
      await expect(page.getByRole('article')).toBeVisible()
    }
    expect(queries).toEqual(['?page=1&size=10', '?page=1&size=12', '?page=2&size=10'])
  })

  test('订单分页响应异常时原页重试，接受数字字符串总数', async ({ page }) => {
    const invalid = [
      undefined, { total: 0 }, { records: {}, total: 41 }, { records: [null], total: 41 },
      ...[undefined, null, false, '', ' ', 'abc', -1, 1.5, '2.9', '1e2'].map(total => ({ records: [], total })),
    ]
    const order = { ...MOCK_ORDERS[0], items: [] }
    const responses = [...invalid, { records: [order], total: '41' }]
    const queries: string[] = []
    await page.route('**/api/v1/orders?*', route => {
      queries.push(new URL(route.request().url()).search)
      return route.fulfill({ json: { code: 200, data: responses.shift() } })
    })

    await page.goto('/user/orders?page=3&size=20')
    for (const _ of invalid) {
      await expect(page.getByRole('alert')).toHaveText('订单加载失败，请重试')
      await expect(page).toHaveURL(/orders\?page=3&size=20$/)
      await expect(page.getByText('暂无订单')).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载订单' }).click()
    }
    await expect(page.getByRole('article')).toContainText(order.orderNo)
    await expect(page.locator('.page-btn.active')).toHaveText('3')
    await expect(page.getByText('共 41 条')).toBeVisible()
    expect(queries).toEqual(Array(invalid.length + 1).fill('?page=3&size=20'))
  })

  test('订单分页请求遇到业务失败后按原页码和页大小重试', async ({ page }) => {
    const queries: Record<string, string>[] = []
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, route => {
      const params = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(params)
      if (queries.length === 3) return route.fulfill({ json: { code: 500, message: '订单查询失败' } })
      const order = { ...MOCK_ORDERS[0], orderNo: `PAGE-${params.page}-SIZE-${params.size}` }
      return route.fulfill({ json: { code: 200, data: { records: [order], total: 21 } } })
    })

    await page.goto('/user/orders')
    await expect(page.getByText('PAGE-1-SIZE-10')).toBeVisible()
    await page.getByRole('combobox').selectOption('20')
    await expect(page.getByText('PAGE-1-SIZE-20')).toBeVisible()
    await page.getByRole('button', { name: '2', exact: true }).click()
    await expect(page.getByRole('alert')).toHaveText('订单查询失败')
    await expect(page.getByText('PAGE-1')).toHaveCount(0)
    await page.getByRole('button', { name: '重试加载订单' }).click()
    await expect(page.getByText('PAGE-2-SIZE-20')).toBeVisible()
    expect(queries).toEqual([
      { page: '1', size: '10' },
      { page: '1', size: '20' },
      { page: '2', size: '20' },
      { page: '2', size: '20' },
    ])
  })

  test('订单列表翻页超时后按原页码和页大小重试，忽略迟到响应', async ({ page }) => {
    test.setTimeout(20000)
    const queries: Record<string, string>[] = []
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, async route => {
      const params = Object.fromEntries(new URL(route.request().url()).searchParams)
      const attempt = queries.push(params)
      if (attempt === 3) await delayed
      const order = { ...MOCK_ORDERS[0], orderNo: `RESULT-${attempt}`, items: [] }
      return route.fulfill({ json: { code: 200, data: { records: [order], total: 21 } } })
    })

    await page.goto('/user/orders')
    await page.getByRole('combobox').selectOption('20')
    await expect(page.getByText('RESULT-2')).toBeVisible()
    const timedOut = page.waitForRequest(/\/api\/v1\/orders\?page=2&size=20$/)
    try {
      await page.getByRole('button', { name: '2', exact: true }).click()
      await expect(page.getByRole('alert')).toContainText('超时', { timeout: 8000 })
      await expect(page.getByText('暂无订单')).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载订单' }).click()
      await expect(page.getByText('RESULT-4')).toBeVisible()
    } finally {
      release()
    }
    expect(await (await timedOut).response()).toBeNull()
    expect(queries.slice(2)).toEqual([{ page: '2', size: '20' }, { page: '2', size: '20' }])
    await expect(page.getByRole('combobox')).toHaveValue('20')
    await expect(page.getByText('RESULT-3')).toHaveCount(0)
    await expect(page.getByText('RESULT-4')).toBeVisible()
  })

  for (const remainingTotal of [21, 0]) {
    test(`订单越界页返回总数 ${remainingTotal} 时恢复分页`, async ({ page }) => {
      const queries: Record<string, string>[] = []
      let total = 61
      await page.route(/\/api\/v1\/orders(?:\?.*)?$/, route => {
        const params = Object.fromEntries(new URL(route.request().url()).searchParams)
        queries.push(params)
        const order = { ...MOCK_ORDERS[0], orderNo: `PAGE-${params.page}-SIZE-${params.size}`, items: [] }
        const records = (Number(params.page) - 1) * Number(params.size) < total ? [order] : []
        return route.fulfill({ json: { code: 200, data: { records, total } } })
      })

      await page.goto('/user/orders')
      await expect(page.getByText('PAGE-1-SIZE-10')).toBeVisible()
      await page.getByRole('combobox').selectOption('20')
      await expect(page.getByText('PAGE-1-SIZE-20')).toBeVisible()
      total = remainingTotal
      await page.getByRole('button', { name: '4', exact: true }).click()

      await expect(page).toHaveURL(remainingTotal > 0 ? /orders\?size=20&page=2$/ : /orders\?size=20$/)
      if (remainingTotal > 0) {
        await expect(page.getByText('PAGE-2-SIZE-20')).toBeVisible()
        await expect(page.getByText('共 21 条')).toBeVisible()
        await expect(page.getByRole('combobox')).toHaveValue('20')
        await expect(page.getByRole('button', { name: '>', exact: true })).toBeDisabled()
        await expect(page.getByText('暂无订单')).toHaveCount(0)
      } else {
        await expect(page.getByText('暂无订单')).toBeVisible()
        await expect(page.getByRole('combobox')).toHaveCount(0)
      }
      expect(queries).toEqual([
        { page: '1', size: '10' },
        { page: '1', size: '20' },
        { page: '4', size: '20' },
        ...(remainingTotal > 0 ? [{ page: '2', size: '20' }] : []),
      ])
    })
  }

  test('订单列表收到 401 后提示登录并保留返回地址', async ({ page }) => {
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, route => route.fulfill({ status: 401, json: { message: '会话过期' } }))
    await page.goto('/user/orders?from=profile')
    await expect(page.getByText('登录后查看订单')).toBeVisible()
    const login = await page.getByRole('link', { name: '去登录' }).getAttribute('href')
    expect(new URL(login!, page.url()).searchParams.get('returnTo')).toBe('/user/orders?from=profile')
    await expect(page.getByRole('button', { name: '重试加载订单' })).toHaveCount(0)
    await expect(page.getByText('暂无订单')).toHaveCount(0)
  })

  test('切换账号后旧账号的越界响应不会修改当前分页', async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'account-a', url: baseURL! }])
    let releaseOldResponse!: () => void
    const holdOldResponse = new Promise<void>(resolve => { releaseOldResponse = resolve })
    const accountBQueries: Record<string, string>[] = []
    const orderListPath = /\/api\/v1\/orders(?:\?.*)?$/
    const isOldPage = (url: string) => orderListPath.test(url) && new URL(url).searchParams.get('page') === '4'
    await page.route(orderListPath, async route => {
      const request = route.request()
      const accountA = request.headers().authorization === 'Bearer account-a'
      if (accountA && isOldPage(request.url())) {
        await holdOldResponse
        return route.fulfill({ json: { code: 200, data: { records: [], total: 21 } } })
      }
      if (!accountA) accountBQueries.push(Object.fromEntries(new URL(request.url()).searchParams))
      const order = { ...MOCK_ORDERS[0], orderNo: accountA ? 'ACCOUNT-A-ORDER' : 'ACCOUNT-B-ORDER', items: [] }
      return route.fulfill({ json: { code: 200, data: { records: [order], total: accountA ? 61 : 1 } } })
    })
    await page.goto('/user/orders')
    await expect(page.getByText('ACCOUNT-A-ORDER')).toBeVisible()
    const oldRequest = page.waitForRequest(request => isOldPage(request.url()))
    const oldResponse = page.waitForResponse(response => isOldPage(response.url()))
    try {
      await page.getByRole('button', { name: '4', exact: true }).click()
      await oldRequest
      await page.evaluate(() => {
        const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
        auth.token = 'account-b'
      })
      await expect(page.getByText('ACCOUNT-B-ORDER')).toBeVisible()
    } finally {
      releaseOldResponse()
    }
    await oldResponse
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(page.getByText('ACCOUNT-A-ORDER')).toHaveCount(0)
    await expect(page.getByText('ACCOUNT-B-ORDER')).toBeVisible()
    await expect(page.getByRole('button', { name: '<', exact: true })).toBeDisabled()
    await expect(page).toHaveURL(/\/user\/orders$/)
    expect(accountBQueries).toEqual([{ page: '1', size: '10' }])
  })

  test('P1: pending order shows cancel button', async ({ page }) => {
    await page.goto('/user/orders')
    await expect(page.getByRole('button', { name: '取消订单' })).toBeVisible()
  })

  test('P1: cancel updates the order and stays on the list', async ({ page }) => {
    await page.goto('/user/orders')
    const order = page.getByRole('article').filter({ hasText: MOCK_ORDERS[0].orderNo })
    const cancelButton = order.getByRole('button', { name: '取消订单' })
    await expect(cancelButton).toBeVisible()
    const refresh = page.waitForResponse(response =>
      /\/api\/v1\/orders\?/.test(response.url()) && response.request().method() === 'GET'
    )
    await cancelButton.click()
    await refresh
    await expect(order.getByText('已取消')).toBeVisible()
    await expect(cancelButton).toHaveCount(0)
    await expect(page).toHaveURL(/\/user\/orders$/)

    await page.reload()
    await expect(order.getByText('已取消', { exact: true })).toBeVisible()
    await expect(order.getByText('CANCELLED', { exact: true })).toHaveCount(0)
    await expect(cancelButton).toHaveCount(0)
    await expect(order.getByRole('link', { name: '去支付' })).toHaveCount(0)
  })

  test('取消返回 503 后只冻结该笔订单，查单失败时可以重查', async ({ page }) => {
    const order = MOCK_ORDERS[0]
    const other = { ...order, id: 91, orderNo: 'OTHER-PENDING' }
    let submissions = 0
    let lookups = 0
    let releaseLookup!: () => void
    const pendingLookup = new Promise<void>(resolve => { releaseLookup = resolve })
    await page.route(/\/api\/v1\/orders(?:\?.*)?$/, route => route.fulfill({
      json: { code: 200, data: { records: [order, other], total: 2 } },
    }))
    await page.route(`**/api/v1/orders/${order.id}/cancel`, route => {
      expect(route.request().method()).toBe('PUT')
      submissions++
      return route.fulfill({ status: 503, json: { code: 40010002, message: '订单服务暂不可用' } })
    })
    await page.route(`**/api/v1/orders/no/${order.orderNo}`, async route => {
      if (++lookups === 1) {
        await pendingLookup
        return route.fulfill({ status: 503 })
      }
      return route.fulfill({ json: { code: 200, data: { ...order, status: 1, statusText: '已支付' } } })
    })

    await page.goto('/user/orders')
    const target = page.getByRole('article').filter({ hasText: order.orderNo })
    const otherOrder = page.getByRole('article').filter({ hasText: other.orderNo })
    const cancel = target.getByRole('button', { name: '取消订单' })
    const pay = target.getByRole('link', { name: '去支付' })
    try {
      await cancel.click()
      await expect(target.getByRole('status')).toHaveText('正在确认取消结果…')
      await expect(cancel).toHaveCount(0)
      await expect(pay).toHaveCount(0)
      await expect(otherOrder.getByRole('button', { name: '取消订单' })).toBeEnabled()
      await expect(otherOrder.getByRole('link', { name: '去支付' })).toBeVisible()
    } finally {
      releaseLookup()
    }
    const retry = target.getByRole('button', { name: '重新查询订单' })
    await expect(target.getByText('取消结果待确认')).toBeVisible()
    await expect(cancel).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    await retry.click()
    await expect(target.getByText('已支付', { exact: true })).toBeVisible()
    await expect(retry).toHaveCount(0)
    await expect(pay).toHaveCount(0)
    expect({ submissions, lookups }).toEqual({ submissions: 1, lookups: 2 })
  })

  for (const httpStatus of [200, 409]) {
    test(`订单详情收到取消冲突后只查当前订单（HTTP ${httpStatus}）`, async ({ page }) => {
      const order = MOCK_ORDERS[0]
      let lookups = 0
      let eligibilityChecks = 0
      await page.route(`**/api/v1/orders/no/${order.orderNo}`, route => {
        const data = ++lookups < 3 ? order : { ...order, status: 1, statusText: '已支付' }
        return route.fulfill({ json: { code: 200, data } })
      })
      await page.route(`**/api/v1/orders/no/${order.orderNo}/after-sale`, route => {
        eligibilityChecks++
        return route.fulfill({ json: { code: 200, data: { canApply: lookups === 3 } } })
      })
      await page.route(`**/api/v1/orders/${order.id}/cancel`, route => route.fulfill({
        status: httpStatus, json: { code: 40010002, message: '当前订单状态不允许取消' }
      }))
      await page.goto(`/user/orders/${order.orderNo}`)
      await page.getByRole('button', { name: '取消订单' }).click()
      await expect(page.getByText('取消结果待确认')).toBeVisible()
      await expect(page.getByRole('button', { name: '取消订单' })).toHaveCount(0)
      await expect(page.getByRole('link', { name: '去支付' })).toHaveCount(0)
      expect(lookups).toBe(2)
      await expect.poll(() => eligibilityChecks).toBe(1)
      const apply = page.getByRole('button', { name: '申请全额退款' })
      await expect(apply).toHaveCount(0)
      await page.getByRole('button', { name: '重新查询订单' }).click()
      await expect(page.getByText('已支付', { exact: true })).toBeVisible()
      await expect(apply).toBeEnabled()
      expect(eligibilityChecks).toBe(2)
      await expect(page.getByRole('link', { name: '去支付' })).toHaveCount(0)
      expect(lookups).toBe(3)
    })
  }

  test('首次加载订单详情超时后可以在原页重试', async ({ page }) => {
    const order = MOCK_ORDERS[0]
    const orderPath = `**/api/v1/orders/no/${order.orderNo}`
    const destination = `/user/orders/${order.orderNo}?source=profile`
    let releaseFirst!: () => void
    const holdFirst = new Promise<void>(resolve => { releaseFirst = resolve })
    let requests = 0
    await page.route(orderPath, async route => {
      if (++requests === 1) {
        await holdFirst
        return route.abort()
      }
      return route.fulfill({ json: { code: 200, data: order } })
    })
    await page.route(`${orderPath}/after-sale`, route => route.fulfill({ json: { code: 200, data: { canApply: false } } }))

    try {
      await page.goto(destination)
      await expect(page.getByRole('status')).toHaveText('正在加载订单…')
      await expect(page.getByRole('alert')).toHaveText('订单加载失败，请重试', { timeout: 8000 })
      await page.getByRole('button', { name: '重试加载订单' }).click()
      await expect(page.getByText(order.orderNo)).toBeVisible()
      await expect(page).toHaveURL(new URL(destination, page.url()).href)
      expect(requests).toBe(2)
    } finally {
      releaseFirst()
    }
  })

  test('订单详情明确返回订单不存在时显示对应提示', async ({ page }) => {
    await page.route('**/api/v1/orders/no/MISSING', route => route.fulfill({ json: { code: 40010001 } }))
    await page.goto('/user/orders/MISSING')
    await expect(page.getByRole('alert')).toHaveText('订单不存在')
    await expect(page.getByRole('button', { name: '重试加载订单' })).toHaveCount(0)
  })

  test('售后请求使会话失效时立即清空已展示的订单资料', async ({ page }) => {
    const order = { ...MOCK_ORDERS[0], receiverAddress: '模拟私有收货地址' }
    let release!: () => void
    const wait = new Promise<void>(resolve => { release = resolve })
    await page.route(`**/api/v1/orders/no/${order.orderNo}`, route => route.fulfill({ json: { code: 200, data: order } }))
    await page.route(`**/api/v1/orders/no/${order.orderNo}/after-sale`, async route => {
      await wait
      return route.fulfill({ status: 401, json: { message: '会话失效' } })
    })
    await page.goto(`/user/orders/${order.orderNo}`)
    try { await expect(page.getByText(/模拟私有收货地址/)).toBeVisible() } finally { release() }
    await expect(page.getByText('请登录后查看订单详情')).toBeVisible()
    await expect(page.getByText(/模拟私有收货地址/)).toHaveCount(0)
  })

  test('订单详情与售后拒绝串单，异常刷新保留已确认申请并只读重查', async ({ page }) => {
    const order = MOCK_ORDERS[1]
    const path = `**/api/v1/orders/no/${order.orderNo}`
    const pending = { orderNo: order.orderNo, status: 'PENDING', reason: '本单退款' }
    const other = { orderNo: 'OTHER', status: 'REFUNDED', reason: '其他订单' }
    const results = [
      { canApply: true, application: other }, { canApply: true },
      { canApply: true }, { canApply: false, application: { ...pending, orderNo: undefined } },
      { canApply: false, application: pending }, { canApply: true }, { canApply: false, application: other },
      { canApply: false, application: { ...pending, status: 'UNKNOWN' } },
      { canApply: false, application: { ...pending, status: 'REFUNDING' } },
    ]
    let reads = 0
    let posts = 0
    await page.route(path, route => route.fulfill({ json: { code: 200,
      data: ++reads === 1 ? { ...order, orderNo: 'OTHER', status: 0 } : order } }))
    await page.route(`${path}/after-sale`, route => {
      if (route.request().method() === 'POST') {
        posts++
        return route.fulfill({ json: { code: 200, data: other } })
      }
      return route.fulfill({ json: { code: 200, data: results.shift() } })
    })
    await page.goto(`/user/orders/${order.orderNo}`)
    const retry = page.getByRole('button', { name: '重试售后查询' })
    await expect(page.getByRole('button', { name: '重试加载订单' })).toBeVisible()
    await expect(page.getByRole('button', { name: '取消订单' })).toHaveCount(0)
    await page.getByRole('button', { name: '重试加载订单' }).click()
    await retry.click()
    await page.getByRole('button', { name: '申请全额退款' }).click()
    await page.getByLabel('退款原因').fill(pending.reason)
    const submit = page.getByRole('button', { name: '提交退款申请' })
    await submit.click()
    for (let i = 0; i < 2; i++) {
      await expect(retry).toBeEnabled()
      await expect(submit).toBeDisabled()
      await retry.click()
    }
    await page.getByRole('button', { name: '刷新进度' }).click()
    for (let i = 0; i < 3; i++) {
      await expect(retry).toBeVisible()
      await expect(page.getByText('待审核', { exact: true })).toBeVisible()
      await expect(page.getByText(/其他订单/)).toHaveCount(0)
      await retry.click()
    }
    await expect(page.getByText('退款处理中', { exact: true })).toBeVisible()
    expect(posts).toBe(1)
    expect(reads).toBe(2)
  })

  test('售后刷新失败后可重试，迟到的进度不会覆盖已退款状态', async ({ page }) => {
    const order = MOCK_ORDERS[1]
    const afterSalePath = `**/api/v1/orders/no/${order.orderNo}/after-sale`
    const pending = { orderNo: order.orderNo, status: 'PENDING', reason: '测试退款原因' }
    let releaseOld!: () => void
    const oldStatus = new Promise<void>(resolve => { releaseOld = resolve })
    let queries = 0
    await page.route(`**/api/v1/orders/no/${order.orderNo}`, route =>
      route.fulfill({ json: { code: 200, data: order } }))
    await page.route(afterSalePath, async route => {
      const query = ++queries
      if (query === 2) return route.fulfill({ status: 503 })
      if (query === 4) await oldStatus
      const application = query === 5 ? { ...pending, status: 'REFUNDED', refundNo: 'REFUND-41' }
        : query === 3 ? { ...pending, status: 'REFUNDING' } : pending
      return route.fulfill({ json: { code: 200, data: { canApply: false, application } } })
    })

    await page.goto(`/user/orders/${order.orderNo}`)
    const refresh = page.getByRole('button', { name: '刷新进度' })
    await expect(page.getByText('待审核', { exact: true })).toBeVisible()
    await refresh.click()
    await expect(page.getByText('暂时无法查询售后进度')).toBeVisible()
    await page.getByRole('button', { name: '重试售后查询' }).click()
    await expect(page.getByText('退款处理中', { exact: true })).toBeVisible()
    await expect(page.getByText('暂时无法查询售后进度')).toHaveCount(0)

    const [oldRequest] = await Promise.all([page.waitForRequest(afterSalePath), refresh.click()])
    const refundNumber = page.getByText('退款单号 REFUND-41')
    try {
      await refresh.click()
      await expect(refundNumber).toBeVisible()
    } finally {
      releaseOld()
    }
    await (await oldRequest.response())?.finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(refundNumber).toBeVisible()
    await expect(page.getByText('待审核', { exact: true })).toHaveCount(0)
    await expect(refresh).toHaveCount(0)
  })

  test('退款失败后只读刷新至已退款，订单核对超时、串单或状态滞后时可独立重试', async ({ page }) => {
    const order = MOCK_ORDERS[1]
    const path = `**/api/v1/orders/no/${order.orderNo}`
    let orderQueries = 0
    const methods: string[] = []
    await page.route(path, route => {
      orderQueries++
      if (orderQueries === 2) return
      const data = orderQueries === 3 ? { ...order, orderNo: 'OTHER', status: 5 }
        : orderQueries === 5 ? { ...order, status: 5 } : order
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.route(`${path}/after-sale`, route => {
      const status = ['FAILED', 'REFUNDING', 'REFUNDED'][methods.length]
      methods.push(route.request().method())
      const application = { orderNo: order.orderNo, status, reason: '退款测试', refundNo: 'REFUND-42' }
      return route.fulfill({ json: { code: 200, data: { canApply: false, application } } })
    })

    await page.goto(`/user/orders/${order.orderNo}`)
    const refresh = page.getByRole('button', { name: '刷新进度' })
    await expect(page.getByText('退款失败', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '申请全额退款' })).toHaveCount(0)
    await refresh.click()
    await expect(page.getByText('退款处理中')).toBeVisible()
    await refresh.click()
    await expect(page.getByText('正在核对订单状态…')).toBeVisible()
    await expect(refresh).toHaveCount(0)
    const retry = page.getByRole('button', { name: '重试查询订单状态' })
    const refunded = page.getByText('已退款', { exact: true })
    for (const attempt of [2, 3, 4]) {
      await expect(page.getByRole('alert')).toHaveText('暂未确认订单状态', { timeout: 8000 })
      expect(orderQueries).toBe(attempt)
      await expect(page.getByText('已支付', { exact: true })).toHaveCount(0)
      await expect(refunded).toHaveCount(1)
      await expect(page.getByText('退款单号 REFUND-42')).toBeVisible()
      await retry.click()
    }
    await expect(refunded).toHaveCount(2)
    await expect(retry).toHaveCount(0)
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(orderQueries).toBe(5)
    expect(methods).toEqual(['GET', 'GET', 'GET'])
  })

  test('退款提交与自动查询超时后保留原因，手动查询到申请后清除提交错误', async ({ page }) => {
    test.setTimeout(25_000)
    const order = MOCK_ORDERS[1]
    const orderPath = `**/api/v1/orders/no/${order.orderNo}`
    const reason = '规格买错'
    let submissions = 0
    let queries = 0
    await page.route(orderPath, route => route.fulfill({ json: { code: 200, data: order } }))
    await page.route(`${orderPath}/after-sale`, route => {
      if (route.request().method() === 'POST') {
        submissions++
        expect(route.request().postDataJSON()).toEqual({ reason })
        return // Leave the response pending so the client must time out.
      }
      if (++queries === 2) return
      const data = queries === 1 ? { canApply: true }
        : { canApply: false, application: { orderNo: order.orderNo, status: 'PENDING', reason } }
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto(`/user/orders/${order.orderNo}`)
    await page.getByRole('button', { name: '申请全额退款' }).click()
    const draft = page.getByLabel('退款原因')
    await draft.fill(reason)
    const submit = page.getByRole('button', { name: '提交退款申请' })
    await submit.click()
    await expect(submit).toBeDisabled()
    const retry = page.getByRole('button', { name: '重试售后查询' })
    await expect(retry).toBeEnabled({ timeout: 13_000 })
    await expect(page.getByRole('status')).toHaveText('退款申请结果待确认')
    await expect(draft).toHaveValue(reason)
    await expect(draft).not.toBeEditable()
    await expect(submit).toBeDisabled()
    await retry.click()
    await expect(page.getByText('待审核', { exact: true })).toBeVisible()
    await expect(page.getByText(`申请原因 ${reason}`)).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(submit).toHaveCount(0)
    expect({ submissions, queries }).toEqual({ submissions: 1, queries: 3 })
  })

  test('退款自动查询失败后由最新可申请状态恢复提交', async ({ page }) => {
    const order = MOCK_ORDERS[1]
    const orderPath = `**/api/v1/orders/no/${order.orderNo}`
    const reason = '重复购买'
    let attempts = 0
    let queries = 0
    await page.route(orderPath, route => route.fulfill({ json: { code: 200, data: order } }))
    await page.route(`${orderPath}/after-sale`, route => {
      if (route.request().method() === 'POST') {
        if (++attempts === 1) return route.abort()
        expect(route.request().postDataJSON()).toEqual({ reason })
        return route.fulfill({ json: { code: 200, data: { orderNo: order.orderNo, status: 'PENDING', reason } } })
      }
      if (++queries === 2) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: { canApply: true } } })
    })
    await page.goto(`/user/orders/${order.orderNo}`)
    await page.getByRole('button', { name: '申请全额退款' }).click()
    await page.getByLabel('退款原因').fill(reason)
    const submit = page.getByRole('button', { name: '提交退款申请' })
    await submit.click()
    await expect(page.getByText('退款申请结果待确认')).toBeVisible()
    await expect(submit).toBeDisabled()
    await page.getByRole('button', { name: '重试售后查询' }).click()
    await expect(submit).toBeEnabled()
    await expect(page.getByLabel('退款原因')).toHaveValue(reason)
    await submit.click()
    await expect(page.getByText('待审核', { exact: true })).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(attempts).toBe(2)
  })

  test('P2: order status text shown correctly', async ({ page }) => {
    await page.goto('/user/orders')
    await expect(page.getByText('待支付')).toBeVisible({ timeout: 5000 })
    await expect(page.getByText('已支付')).toBeVisible({ timeout: 5000 })
    await expect(page.getByText(/^(PENDING|PAID)$/)).toHaveCount(0)
  })

  test('shipped orders show carrier, tracking number and history', async ({ page }) => {
    const order = { ...MOCK_ORDERS[0], status: 2, statusText: 'SHIPPED' }
    await page.route(`**/api/v1/orders/no/${order.orderNo}`, route => route.fulfill({ json: { code: 200, data: order } }))
    await page.route(`**/api/v1/orders/no/${order.orderNo}/after-sale`, route =>
      route.fulfill({ json: { code: 200, data: { canApply: false } } }))
    await page.route(`**/api/v1/orders/no/${order.orderNo}/logistics`, route => route.fulfill({
      json: { code: 200, data: {
        providerName: '测试快递', trackingNo: 'TRACK-41', shippingStatusText: '运输中',
        tracks: [{ time: '2026-06-01T10:30:00', desc: '快件已揽收' }]
      } }
    }))
    await page.goto(`/user/orders/${order.orderNo}`)
    await expect(page.getByText('已发货', { exact: true })).toBeVisible()
    await expect(page.getByText('SHIPPED', { exact: true })).toHaveCount(0)
    await page.getByRole('button', { name: '查看物流' }).click()
    await expect(page.getByText(/测试快递.*TRACK-41/)).toBeVisible()
    await expect(page.getByText(/快件已揽收/)).toBeVisible()
  })

  test('物流刷新失败和超时标记历史轨迹，查无运单后清空并可重新查询', async ({ page }) => {
    const order = { ...MOCK_ORDERS[0], status: 2, statusText: 'SHIPPED' }
    const path = `**/api/v1/orders/no/${order.orderNo}`
    await page.route(path, route => route.fulfill({ json: { code: 200, data: order } }))
    await page.route(`${path}/after-sale`, route => route.fulfill({ json: { code: 200, data: { canApply: false } } }))
    let attempt = 0
    await page.route(`${path}/logistics`, route => {
      attempt++
      if (attempt === 2) return route.fulfill({ json: { code: 503, message: '服务暂不可用' } })
      if (attempt === 3) return
      if (attempt === 4) return route.fulfill({ json: { code: 404, message: '运单不存在' } })
      const data = attempt === 1
        ? { trackingNo: 'TRACK-OLD', tracks: [{ desc: '快件已揽收' }] }
        : { trackingNo: 'TRACK-NEW', tracks: [{ desc: '正在派送' }] }
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto(`/user/orders/${order.orderNo}`)
    const view = page.getByRole('button', { name: '查看物流' })
    const refresh = page.getByRole('button', { name: '刷新物流' })
    const error = page.getByRole('alert')
    await view.click()
    await expect(page.getByText('TRACK-OLD')).toBeVisible()
    await refresh.click()
    await expect(error).toHaveText(/服务暂不可用.*上次查询结果/)
    await expect(page.getByText('快件已揽收')).toBeVisible()
    await refresh.click()
    await expect(page.getByRole('button', { name: '查询物流中…' })).toBeDisabled()
    await expect(error).toHaveText(/物流查询超时.*上次查询结果/, { timeout: 8000 })
    await expect(page.getByText('TRACK-OLD')).toBeVisible()
    await refresh.click()
    await expect(error).toHaveText('运单不存在')
    await expect(page.getByText(/TRACK-OLD|快件已揽收/)).toHaveCount(0)
    await view.click()
    await expect(page.getByText('TRACK-NEW')).toBeVisible()
    await expect(page.getByText('正在派送')).toBeVisible()
    await expect(error).toHaveCount(0)
  })
})

test('退款申请真实写入且响应丢失后可以查询原申请', { tag: '@live' }, async ({ page, baseURL }) => {
  test.setTimeout(45_000)
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  const { headers } = await registerBuyer(page, baseURL!)
  const order = await gatewayData<{ id: string; orderNo: string; totalAmount: number }>(
    await page.request.post('/api/v1/orders', {
      headers,
      data: {
        items: [{ skuId: '1', quantity: 1 }],
        receiverName: '退款查询测试买家',
        receiverPhone: '13800000001',
        receiverAddress: '退款查询测试地址',
      },
    }),
  )
  await gatewayData(await page.request.post('/api/v1/payment/pay', {
    headers, data: { orderNo: order.orderNo, orderId: order.id, amount: order.totalAmount, payMethod: 'wx_jsapi' },
  }))
  const afterSalePath = `/api/v1/orders/no/${order.orderNo}/after-sale`
  await expect.poll(async () => {
    const status = await gatewayData<{ canApply: boolean }>(await page.request.get(afterSalePath, { headers }))
    return status.canApply
  }, { timeout: 15_000 }).toBe(true)

  const reason = '退款查询集成测试'
  let submissions = 0
  let queries = 0
  await page.route(`**${afterSalePath}`, async route => {
    if (route.request().method() === 'POST') {
      submissions++
      const response = await route.fetch({ maxRetries: 0 })
      await gatewayData(response)
      return route.abort()
    }
    if (++queries === 2) return route.fulfill({ status: 503 })
    return route.continue()
  })
  await page.goto(`/user/orders/${order.orderNo}`)
  await page.getByRole('button', { name: '申请全额退款' }).click()
  await page.getByLabel('退款原因').fill(reason)
  const submit = page.getByRole('button', { name: '提交退款申请' })
  await submit.click()
  await expect(page.getByText('退款申请结果待确认')).toBeVisible()
  await expect(submit).toBeDisabled()
  await page.getByRole('button', { name: '重试售后查询' }).click()
  await expect(page.getByText('待审核', { exact: true })).toBeVisible()
  await expect(page.getByText(`申请原因 ${reason}`)).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
  expect({ submissions, queries }).toEqual({ submissions: 1, queries: 3 })
})
