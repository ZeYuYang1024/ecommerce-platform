import { test, expect, type Page } from '@playwright/test'
import { authDestination, authDestinationQuery } from '../utils/authDestination'

test.describe('PC Login', () => {

  test.beforeEach(async ({ page }) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.route('**/api/v1/auth/login', async (route, req) => {
      const body = JSON.parse(req.postData() || '{}')
      if (body.username === 'testuser' && body.password === '123456') {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: { token: 'mock-token', userId: 1, username: 'testuser' } })
        })
      } else {
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 10001003, message: '密码错误' })
        })
      }
    })
    await page.goto('/login')
  })

  test('P1: login success redirects to home', async ({ page }) => {
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(new URL('/', page.url()).href)
  })

  for (const username of ['Null', 'undefined']) {
    test(`用户名 ${username} 在刷新和跨标签页登录后保留原文，退出时清除`, async ({ page, context }) => {
      await context.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
      await page.route('**/api/v1/auth/login', route => route.fulfill({
        json: { code: 200, data: { token: 'mock-token', username } },
      }))
      const other = await context.newPage()
      await other.route('https://fonts.googleapis.com/**', route => route.abort())
      await other.goto('/login')
      await expect(other.getByRole('button', { name: '登录' })).toBeEnabled()

      await page.getByPlaceholder('用户名', { exact: true }).fill(username)
      await page.getByPlaceholder('密码', { exact: true }).fill('123456')
      await page.getByRole('button', { name: '登录', exact: true }).click()
      await expect(page).toHaveURL(new URL('/', page.url()).href)
      await expect(other.getByRole('banner').getByRole('link', { name: username, exact: true })).toHaveAttribute('href', '/user')
      expect((await context.cookies()).find(cookie => cookie.name === 'username')?.value).toBe(username)
      await page.reload()
      await expect(page.getByRole('banner').getByRole('link', { name: username, exact: true })).toHaveAttribute('href', '/user')

      await page.getByRole('button', { name: '退出' }).click()
      await expect(other.getByRole('banner').getByRole('link', { name: '登录' })).toBeVisible()
      expect((await context.cookies()).some(cookie => cookie.name === 'username')).toBe(false)
    })
  }

  test('login returns to a safe same-site intended destination', async ({ page }) => {
    const queries: string[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/orders?*', route => {
      queries.push(new URL(route.request().url()).search)
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: '21', orderNo: 'RETURN-21', items: [], status: 1 }], total: 21,
      } } })
    })
    await page.goto('/login?returnTo=%2Fuser%2Forders%3Fpage%3D2%26size%3D20')
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(/\/user\/orders\?page=2&size=20$/)
    await expect(page.getByText('订单号: RETURN-21')).toBeVisible()
    expect(queries).toEqual(['?page=2&size=20'])
  })

  test('从页头登录后恢复搜索条件、分页和锚点', async ({ page }) => {
    await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/search?*', route => route.fulfill({
      json: { code: 200, data: { records: [{ id: '1', name: '测试商品' }], total: 13 } },
    }))
    const destination = '/search?keyword=A%26B&sort=price_asc&page=2#results'
    await page.goto(destination)
    await expect(page.getByText('测试商品')).toBeVisible()
    await page.getByRole('banner').getByRole('link', { name: '登录' }).click()
    await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('returnTo') === destination)
    await page.getByPlaceholder('用户名', { exact: true }).fill('testuser')
    await page.getByPlaceholder('密码', { exact: true }).fill('123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(new URL(destination, page.url()).href)
    await expect(page.getByPlaceholder('搜索商品...')).toHaveValue('A&B')
  })

  test('登录和注册页的页头仅沿用安全的原始回跳地址', async ({ page }) => {
    const login = page.getByRole('banner').getByRole('link', { name: '登录' })
    await expect(login).toHaveAttribute('href', '/login')
    const destination = '/products/31?sku=9007199254740993#detail'
    await page.goto('/register?returnTo=' + encodeURIComponent(destination))
    await login.click()
    await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('returnTo') === destination)
    await page.goto('/register?returnTo=%2Flogin')
    await expect(login).toHaveAttribute('href', '/login')
  })

  test('login rejects external intended destinations', async ({ page }) => {
    await page.goto('/login?returnTo=https%3A%2F%2Fevil.example')
    await page.fill('input[placeholder="用户名"]', 'testuser')
    await page.fill('input[placeholder="密码"]', '123456')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(new URL('/', page.url()).href)
  })

  test('登录拒绝空白凭据且保持有效凭据的原始内容', async ({ page }) => {
    const submissions: unknown[] = []
    await page.route('**/api/v1/auth/login', route => {
      submissions.push(route.request().postDataJSON())
      return route.fulfill({ json: { code: 200, data: { token: 'mock-token', username: 'testuser' } } })
    })
    const username = page.getByPlaceholder('用户名', { exact: true })
    const password = page.getByPlaceholder('密码', { exact: true })
    const login = page.getByRole('button', { name: '登录', exact: true })

    await username.fill('   ')
    await password.fill('123456')
    await login.click()
    await expect(page.getByRole('alert')).toHaveText('请输入用户名和密码')

    await username.fill(' testuser ')
    await password.fill('   ')
    await login.click()
    await expect(page.getByRole('alert')).toHaveText('请输入用户名和密码')
    expect(submissions).toEqual([])

    await password.fill(' 123456 ')
    await login.click()
    await expect(page).toHaveURL(new URL('/', page.url()).href)
    expect(submissions).toEqual([{ username: ' testuser ', password: ' 123456 ' }])
  })

  test('登录区分账号禁用和凭据错误，不透出用户名或密码的具体错误', async ({ page, context }) => {
    const failures = [
      { status: 200, code: 10001006, message: '用户已被禁用' },
      { status: 200, code: 10001003, message: '密码错误' },
      { status: 401, code: 10001001, message: '用户不存在' },
      { status: 403, code: 10001006, message: '用户已被禁用' },
    ]
    let attempt = 0
    await page.route('**/api/v1/auth/login', route => {
      const { status, ...json } = failures[attempt++]
      return route.fulfill({ status, json })
    })
    await page.getByPlaceholder('用户名', { exact: true }).fill('testuser')
    await page.getByPlaceholder('密码', { exact: true }).fill('123456')
    const login = page.getByRole('button', { name: '登录', exact: true })
    for (const { code } of failures) {
      await login.click()
      await expect(login).toBeEnabled()
      await expect(page.getByRole('alert')).toHaveText(code === 10001006
        ? '账号已被禁用，请联系管理员' : '登录失败，请检查用户名和密码')
    }
    expect(attempt).toBe(failures.length)
    expect((await context.cookies()).some(cookie => cookie.name === 'token')).toBe(false)
    await expect(page).toHaveURL(/\/login$/)
  })

  for (const { status, message, expected } of [
    { status: 400, message: 'username: 用户名不能为空', expected: 'username: 用户名不能为空' },
    { status: 503, message: 'Service Unavailable', expected: '登录服务暂不可用，请稍后重试' },
    { status: null, message: '', expected: '网络错误，请稍后重试' },
  ]) {
    test(`登录显示对应的 ${status ?? '网络中断'} 错误提示`, async ({ page }) => {
      await page.route('**/api/v1/auth/login', route => status === null
        ? route.abort()
        : route.fulfill({ status, json: { code: status, message } }))
      await page.getByPlaceholder('用户名', { exact: true }).fill('testuser')
      await page.getByPlaceholder('密码', { exact: true }).fill('123456')
      const login = page.getByRole('button', { name: '登录', exact: true })
      await login.click()
      await expect(page.getByRole('alert')).toHaveText(expected)
      await expect(login).toBeEnabled()
      await expect(page).toHaveURL(/\/login$/)
    })
  }

  test('P1: login shows register link', async ({ page }) => {
    await expect(page.locator('a:has-text("立即注册")')).toBeVisible()
  })

  test('P1: register link navigates', async ({ page }) => {
    await page.click('a:has-text("立即注册")')
    await page.waitForURL('**/register')
  })
})

test('登录和注册仅保留有效的站内回跳地址和商品规格', () => {
  for (const returnTo of [
    'https://example.com', '//example.com', '/\\example.com', '/\t/example.com',
    '/a/..//example.com', '/login?next=1', '/REGISTER/', ['/coupon'],
  ]) {
    expect(authDestination({ returnTo })).toBe('/')
    expect(authDestinationQuery({ returnTo }).returnTo).toBeUndefined()
  }
  expect(authDestination({ returnTo: '/coupon?source=home#available', product: '31', sku: '42' }))
    .toBe('/coupon?source=home#available')
  expect(authDestination({ returnTo: '//example.com', product: '31', sku: '42' }))
    .toEqual({ path: '/products/31', query: { sku: '42' } })
  expect(authDestinationQuery({ product: '31', sku: ['42'] })).toEqual({ product: '31' })
  expect(authDestination({ product: '../coupon', sku: '42' })).toBe('/')
})

for (const action of ['login', 'register']) {
  test(`${action} 成功响应缺少有效会话时保留原会话和回跳地址，重试成功才跳转`, async ({ page, context, baseURL }) => {
    const invalid = [
      { token: '', username: 'newbuyer' }, { token: '  ', username: 'newbuyer' },
      { token: 123, username: 'newbuyer' }, { token: 'new-token', username: '  ' },
      { token: 'new-token', username: 123 }, { token: 'new-token' }, null,
    ]
    const responses = [...invalid, { token: 'new-token', username: 'newbuyer' }]
    let calls = 0
    await context.addCookies([
      { name: 'token', value: 'old-token', url: baseURL! },
      { name: 'username', value: 'oldbuyer', url: baseURL! },
    ])
    await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route(`**/api/v1/auth/${action}`, route => route.fulfill({ json: { code: 200, data: responses[calls++] } }))
    const destination = '/cart?source=product'
    await page.goto(`/${action}?returnTo=${encodeURIComponent(destination)}`)
    const original = page.url()
    await page.getByPlaceholder(/^用户名/).fill('newbuyer')
    await page.getByPlaceholder(/^密码/).fill('123456')
    const submit = page.getByRole('button', { name: action === 'login' ? '登录' : '注 册', exact: true })
    const session = () => page.evaluate(() => {
      const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
      return [auth.token, auth.username, auth.user, auth.sessionVersion]
    })
    const before = await session()
    for (let index = 0; index < invalid.length; index++) {
      await submit.click()
      await expect(submit).toBeEnabled()
      await expect(page.getByRole('alert')).toHaveText(action === 'login' ? '登录失败，请重试' : '注册失败，请重试')
      await expect(page).toHaveURL(original)
      expect(await session()).toEqual(before)
      expect(calls).toBe(index + 1)
    }
    await submit.click()
    await expect(page).toHaveURL(new URL(destination, original).href)
    await expect(page.getByRole('banner').getByRole('link', { name: 'newbuyer' })).toBeVisible()
  })
}

async function register(page: Page) {
  await page.getByPlaceholder('用户名（3-32位）').fill('newbuyer')
  await page.getByPlaceholder('密码（6-32位）').fill('test-password')
  await page.getByRole('button', { name: '注 册' }).click()
}

for (const { first, next, link, submitNext } of [
  { first: 'login', next: 'register', link: '立即注册', submitNext: true },
  { first: 'register', next: 'login', link: '去登录', submitNext: true },
  { first: 'register', next: 'login', link: '去登录', submitNext: false },
] as const) {
  const title = submitNext
    ? `离开 ${first} 后的迟到响应保留 ${next} 建立的会话和回跳地址`
    : '离开注册页后，迟到响应无法建立会话或发起回跳'
  test(title, async ({ page }) => {
    const staleEndpoint = `/api/v1/auth/${first}`
    // Deliver the delayed response even if the page has already aborted the request.
    await page.addInitScript(endpoint => {
      const fetchResponse = window.fetch.bind(window)
      window.fetch = (input, options) => fetchResponse(input,
        String(input) === endpoint ? { ...options, signal: undefined } : options)
    }, staleEndpoint)
    await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
    let releaseOldResponse!: () => void
    const oldResponse = new Promise<void>(resolve => { releaseOldResponse = resolve })
    await page.route(`**${staleEndpoint}`, async route => {
      await oldResponse
      return route.fulfill({ json: { code: 200, data: { token: 'old-token', username: 'old-buyer' } } })
    })
    const currentUsername = next === 'register' ? 'newbuyer' : 'current-buyer'
    await page.route(`**/api/v1/auth/${next}`, route => route.fulfill({
      json: { code: 200, data: { token: 'current-token', username: currentUsername } },
    }))
    async function login(username: string) {
      await page.getByPlaceholder('用户名', { exact: true }).fill(username)
      await page.getByPlaceholder('密码', { exact: true }).fill('test-password')
      await page.getByRole('button', { name: '登录', exact: true }).click()
    }

    const destination = '/user/points?source=profile'
    await page.goto(`/${first}?returnTo=${encodeURIComponent(destination)}`)
    const pendingRequest = page.waitForRequest(`**${staleEndpoint}`)
    const lateResponse = page.waitForResponse(`**${staleEndpoint}`)
    let expectedUrl: string
    try {
      if (first === 'register') await register(page)
      else await login('old-buyer')
      await pendingRequest
      await page.getByRole('link', { name: link }).click()
      await expect(page).toHaveURL(url => url.pathname === `/${next}` && url.searchParams.get('returnTo') === destination)
      expectedUrl = page.url()
      if (submitNext) {
        if (next === 'register') await register(page)
        else await login(currentUsername)
        expectedUrl = new URL(destination, page.url()).href
        await expect(page).toHaveURL(expectedUrl)
      }
    } finally {
      releaseOldResponse()
    }
    await (await lateResponse).finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    const cookies = await page.context().cookies()
    expect(cookies.find(cookie => cookie.name === 'token')?.value).toBe(submitNext ? 'current-token' : undefined)
    expect(cookies.find(cookie => cookie.name === 'username')?.value).toBe(submitNext ? currentUsername : undefined)
    await expect(page).toHaveURL(expectedUrl)
  })
}

const protectedPages = [
  { heading: '购物车', destination: '/cart?source=product' },
  { heading: '确认订单', destination: '/checkout?source=cart' },
  { heading: '积分明细', destination: '/user/points?source=profile' },
]

for (const { heading, destination } of protectedPages) {
  test(`从${heading}登录后返回原页面 @live`, async ({ page }) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.goto(destination)
    await page.getByRole('main').getByRole('link', { name: '去登录' }).click()
    await page.getByPlaceholder('用户名', { exact: true }).fill(process.env.DEMO_GATEWAY_USERNAME || 'testuser')
    await page.getByPlaceholder('密码', { exact: true }).fill(process.env.DEMO_GATEWAY_PASSWORD || 'test123')
    const loginResponse = page.waitForResponse('**/api/v1/auth/login')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    expect((await (await loginResponse).json()).code).toBe(200)
    await expect(page).toHaveURL(new URL(destination, page.url()).href)
    await expect(page.getByRole('heading', { name: heading, exact: true })).toBeVisible()
  })
}

test.describe('注册后的返回地址', () => {
  test.beforeEach(async ({ page }) => {
    await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/auth/register', route => route.fulfill({
      json: { code: 200, data: { token: 'new-buyer-token', username: 'newbuyer' } },
    }))
  })

  for (const { heading, destination } of protectedPages) {
    test(`从${heading}切换到注册后返回原页面`, async ({ page }) => {
      await page.goto(destination)
      await page.getByRole('main').getByRole('link', { name: '去登录' }).click()
      await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('returnTo') === destination)
      await page.getByRole('link', { name: '立即注册' }).click()
      await expect(page).toHaveURL(url => url.pathname === '/register' && url.searchParams.get('returnTo') === destination)
      await register(page)
      await expect(page).toHaveURL(new URL(destination, page.url()).href)
      await expect(page.getByRole('heading', { name: heading, exact: true })).toBeVisible()
    })
  }

  test('从领券入口转到注册后返回原优惠券页面', async ({ page }) => {
    await page.route('**/api/v1/coupons/available?*', route => route.fulfill({
      json: { code: 200, data: { records: [{ id: '14', name: '新人券', type: 'FLAT', discountAmount: 5 }], total: 1 } },
    }))
    const destination = '/coupon?source=home#available'
    await page.goto(destination)
    await page.getByRole('button', { name: '立即领取' }).click()
    await page.getByRole('link', { name: '立即注册' }).click()
    await expect(page).toHaveURL(url => url.pathname === '/register' && url.searchParams.get('returnTo') === destination)
    const login = await page.getByRole('link', { name: '去登录' }).getAttribute('href')
    expect(new URL(login!, page.url()).searchParams.get('returnTo')).toBe(destination)
    await register(page)
    await expect(page).toHaveURL(new URL(destination, page.url()).href)
    await expect(page.getByRole('heading', { name: '优惠券中心' })).toBeVisible()
  })

  test('从商品入口转到注册后恢复选中的规格', async ({ page }) => {
    await page.route('**/api/v1/products/31', route => route.fulfill({
      json: { code: 200, data: {
        spu: { id: '31', name: '陶瓷杯', status: 1 },
        skus: [{ id: '41', name: '墨黑款', price: 20 }, { id: '42', name: '米白款', price: 20, spec: { 颜色: '米白' } }],
      } },
    }))
    await page.goto('/products/31')
    await page.getByRole('button', { name: /米白款/ }).click()
    const destination = '/products/31?sku=42'
    await expect(page).toHaveURL(destination)
    const headerLogin = page.getByRole('banner').getByRole('link', { name: '登录' })
    await expect(headerLogin).toHaveAttribute('href', '/login?returnTo=' + destination)
    await page.getByRole('button', { name: '加入购物车' }).click()
    await page.getByRole('link', { name: '立即注册' }).click()
    await expect(page).toHaveURL(url => url.pathname === '/register' && url.searchParams.get('returnTo') === destination)
    await register(page)
    await expect(page).toHaveURL(destination)
    await expect(page.getByText('已选规格', { exact: true }).locator('..').getByText('米白', { exact: true })).toBeVisible()
  })
})

for (const action of ['login', 'register']) {
  test(`${action} 超时恢复按钮，忽略迟到成功响应，手动登录后保留回跳地址`, async ({ page, context }) => {
    const endpoint = `/api/v1/auth/${action}`
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
    // Simulate a transport that delivers the first response despite cancellation.
    await page.addInitScript(endpoint => {
      const originalFetch = window.fetch
      window.fetch = (input, init) => originalFetch(input, String(input) === endpoint ? { ...init, signal: null } : init)
    }, endpoint)
    let release!: () => void
    const delayed = new Promise<void>(resolve => { release = resolve })
    let calls = 0
    await page.route('**/api/v1/auth/*', async route => {
      const first = ++calls === 1
      if (first) await delayed
      const username = first ? 'late' : 'buyer'
      await route.fulfill({ json: { code: 200, data: { username, token: username + '-token' } } })
    })
    const destination = '/cart?source=product#items'
    await page.goto(`/${action}?returnTo=${encodeURIComponent(destination)}`)
    const original = (url: URL) => url.pathname === `/${action}` && url.searchParams.get('returnTo') === destination
    const submit = page.getByRole('button', { name: action === 'login' ? '登录' : '注 册', exact: true })
    const response = page.waitForResponse(`**${endpoint}`)
    try {
      await page.getByPlaceholder(/^用户名/).fill('buyer')
      await page.getByPlaceholder(/^密码/).fill('123456')
      await submit.click()
      await expect(page.getByRole('alert')).toContainText(action === 'login' ? /登录超时.*重试/ : /注册超时.*核对.*登录/, { timeout: 8000 })
      await expect(submit).toBeEnabled()
      await expect(page).toHaveURL(original)
      expect(calls).toBe(1)
    } finally {
      release()
    }
    await (await response).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    expect((await context.cookies()).find(cookie => cookie.name === 'token')).toBeUndefined()
    await expect(page).toHaveURL(original)
    if (action === 'register') {
      await page.getByRole('link', { name: '去登录' }).click()
      await page.getByPlaceholder('用户名', { exact: true }).fill('buyer')
      await page.getByPlaceholder('密码', { exact: true }).fill('123456')
    }
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(destination)
    expect(calls).toBe(2)
  })
}
