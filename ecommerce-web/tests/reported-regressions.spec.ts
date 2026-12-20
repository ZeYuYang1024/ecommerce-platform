import { randomInt } from 'node:crypto'
import { expect, test as liveTest } from '@playwright/test'
import { MOCK_ORDERS } from './mocks/data'
import { gatewayData, registerBuyer } from './liveGateway'

liveTest('真实网关允许两个账号依次绑定并清空手机号 @live', async ({ page, baseURL }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  const phone = page.getByPlaceholder('输入手机号')
  const save = page.getByRole('button', { name: '保存', exact: true })
  const saved = page.getByText('保存成功')
  const profilePath = '/api/v1/auth/me'
  // The second buyer must be able to claim the number released by the first.
  const number = `139${randomInt(10000000, 100000000)}`
  for (let i = 0; i < 2; i++) {
    const { headers, username } = await registerBuyer(page, baseURL!)
    const saveAndVerify = async (expectedPhone: string | null) => {
      const expected = { username, phone: expectedPhone }
      const response = page.waitForResponse(res =>
        new URL(res.url()).pathname === profilePath && res.request().method() === 'PUT')
      await save.click()
      expect(await gatewayData(await response)).toMatchObject(expected)
      await expect(saved).toBeVisible()
      expect(await gatewayData(await page.request.get(profilePath, { headers }))).toMatchObject(expected)
    }
    await page.goto('/user/settings')
    await expect(page.getByRole('heading', { name: username })).toBeVisible()
    await phone.fill(number)
    await saveAndVerify(number)

    await phone.clear()
    await expect(saved).toHaveCount(0)
    await saveAndVerify(null)
  }
})

liveTest('真实网关注册时空手机号不占用唯一索引 @live', async ({ page, baseURL }) => {
  for (const phone of ['', ' \u00a0\uFEFF']) {
    const { headers, username } = await registerBuyer(page, baseURL!, phone)
    const profile = await gatewayData(await page.request.get('/api/v1/auth/me', { headers }))
    expect(profile).toMatchObject({ username, phone: null })
  }
})

liveTest('C 端真实网关会话失效后清空旧资料和登录状态', async ({ page, baseURL }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  const { username } = await registerBuyer(page, baseURL!)
  const profilePath = '/api/v1/auth/me'
  await page.route(`**${profilePath}`, async route => {
    const request = route.request()
    if (request.method() !== 'PUT') return route.continue()
    // Invalidate the credential at the gateway while the original profile is still visible.
    return route.continue({ headers: { ...await request.allHeaders(), authorization: 'Bearer invalid-session' } })
  })

  await page.goto('/user/settings')
  await expect(page.getByRole('heading', { name: username })).toBeVisible()
  const phone = page.getByPlaceholder('输入手机号')
  await phone.fill('13900000000')
  const rejected = page.waitForResponse(response =>
    new URL(response.url()).pathname === profilePath && response.request().method() === 'PUT')
  await page.getByRole('button', { name: '保存', exact: true }).click()

  expect((await rejected).status()).toBe(401)
  await expect(page.getByText('请先登录后查看个人资料')).toBeVisible()
  await expect(page.getByRole('heading', { name: username })).toHaveCount(0)
  await expect(phone).toHaveCount(0)
  await expect.poll(async () => (await page.context().cookies(baseURL!))
    .filter(cookie => cookie.name === 'token' || cookie.name === 'username')).toEqual([])
})

const test = liveTest.extend({
  page: async ({ page }, use) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await use(page)
  },
})

test('分类加载失败显示错误并可重试', async ({ page }) => {
  let attempts = 0
  await page.route('**/api/v1/categories', route => {
    attempts++
    return attempts === 1
      ? route.fulfill({ status: 503, json: { code: 500, message: '分类服务不可用' } })
      : route.fulfill({ json: { code: 200, data: [{ id: '1', name: '重试分类' }] } })
  })
  await page.goto('/categories')
  await expect(page.getByRole('alert')).toContainText('分类服务不可用')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('link', { name: '重试分类' })).toBeVisible()
  expect(attempts).toBe(2)
})

test('订单详情响应按路由 id 更新且旧响应不能覆盖新订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const first = { ...MOCK_ORDERS[0], orderNo: 'ROUTE-ORDER-1', items: [] }
  const second = { ...MOCK_ORDERS[1], orderNo: 'ROUTE-ORDER-2', items: [] }
  await page.route('**/api/v1/orders/no/*/after-sale', route => route.fulfill({
    json: { code: 200, data: { canApply: false } }
  }))
  let releaseFirst: (() => Promise<void>) | undefined
  await page.route('**/api/v1/orders/no/*', route => {
    if (route.request().url().endsWith('/ROUTE-ORDER-1')) {
      return new Promise<void>(resolve => { releaseFirst = async () => { await route.fulfill({ json: { code: 200, data: first } }); resolve() } })
    }
    return route.fulfill({ json: { code: 200, data: second } })
  })
  await page.goto('/user/orders/ROUTE-ORDER-1')
  await expect.poll(() => Boolean(releaseFirst)).toBe(true)
  await page.evaluate(() => (document.getElementById('__nuxt') as any).__vue_app__
    .config.globalProperties.$router.push('/user/orders/ROUTE-ORDER-2'))
  await expect(page.getByText('ROUTE-ORDER-2')).toBeVisible()
  await releaseFirst!()
  await expect(page.getByText('ROUTE-ORDER-1')).toHaveCount(0)
  await expect(page.getByText('ROUTE-ORDER-2')).toBeVisible()
})

test('个人资料加载失败显示错误并可重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  let attempts = 0
  await page.route('**/api/v1/auth/me', route => {
    attempts++
    return attempts === 1
      ? route.fulfill({ status: 503, json: { code: 500, message: '资料服务不可用' } })
      : route.fulfill({ json: { code: 200, data: { username: '测试用户', phone: '', avatar: '' } } })
  })
  await page.goto('/user/settings')
  await expect(page.getByRole('alert')).toContainText('资料服务不可用')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('heading', { name: '测试用户' })).toBeVisible()
  expect(attempts).toBe(2)
})

test('个人资料加载超时后可重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  let attempts = 0
  await page.route('**/api/v1/auth/me', route => {
    if (++attempts === 1) return // Hold the first request until the browser cancels it.
    return route.fulfill({ json: { code: 200, data: { username: '账号 A' } } })
  })
  await page.goto('/user/settings')
  await expect(page.getByText('加载中...', { exact: true })).toBeVisible()
  await expect(page.getByRole('alert')).toContainText('加载超时', { timeout: 8000 })
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByRole('heading', { name: '账号 A' })).toBeVisible()
  expect(attempts).toBe(2)
})

test('离开账号设置页立即取消未完成的资料读取', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.route('**/api/v1/auth/me', () => {})
  await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  const pending = page.waitForRequest('**/api/v1/auth/me')
  await page.goto('/user/settings')
  const load = await pending
  const cancelled = page.waitForEvent('requestfailed', { predicate: req => req === load, timeout: 3000 })
  await page.evaluate(() => (document.getElementById('__nuxt') as any).__vue_app__
    .config.globalProperties.$router.push('/categories'))
  await cancelled
  await expect(page).toHaveURL(/\/categories$/)
})

test('个人资料保存超时保留最新草稿，提示核对且不自动重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  let saves = 0
  await page.route('**/api/v1/auth/me', route => {
    if (route.request().method() === 'GET') return route.fulfill({ json: { code: 200, data: { username: '账号 A' } } })
    if (++saves === 1) return
    return route.fulfill({ json: { code: 200, data: route.request().postDataJSON() } })
  })
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  const avatar = page.getByPlaceholder('输入头像链接')
  const save = page.getByRole('button', { name: '保存', exact: true })
  await phone.fill('13900000000')
  await save.click()
  await expect(page.getByRole('button', { name: '保存中...' })).toBeDisabled()
  await avatar.fill('/draft.png')
  await expect(page.getByRole('alert')).toContainText(/保存超时.*核对/, { timeout: 8000 })
  await expect(phone).toHaveValue('13900000000')
  await expect(avatar).toHaveValue('/draft.png')
  await expect(page.getByText('保存成功')).toHaveCount(0)
  await expect(save).toBeEnabled()
  expect(saves).toBe(1)
  await save.click()
  await expect(page.getByText('保存成功')).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
  expect(saves).toBe(2)
})

test('保存资料收到 401 后立即清空旧资料和表单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  await page.route('**/api/v1/auth/me', route => route.request().method() === 'PUT'
    ? route.fulfill({ status: 401, json: { code: 401 } })
    : route.fulfill({ json: { code: 200, data: { username: '原账号', phone: '13800000000' } } }))
  await page.goto('/user/settings')
  await expect(page.getByRole('heading', { name: '原账号' })).toBeVisible()
  await page.getByPlaceholder('输入手机号').fill('13900000000')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByText('请先登录后查看个人资料')).toBeVisible()
  await expect(page.getByRole('heading', { name: '原账号' })).toHaveCount(0)
  await expect(page.getByPlaceholder('输入手机号')).toHaveCount(0)
})

test('个人资料切回相同令牌后仅当前会话的 401 清除登录', async ({ page, baseURL }) => {
  // Simulate a transport that still delivers the old 401 after cancellation.
  await page.addInitScript(() => {
    const originalFetch = window.fetch
    window.fetch = (input, init) => originalFetch(input,
      init?.method === 'PUT' && String(input).endsWith('/auth/me') ? { ...init, signal: null } : init)
  })
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  let saves = 0
  let releaseOldSave!: () => void
  const pendingSave = new Promise<void>(resolve => { releaseOldSave = resolve })
  await page.route('**/api/v1/auth/me', async route => {
    const request = route.request()
    if (request.method() === 'PUT') {
      if (++saves === 1) await pendingSave
      return route.fulfill({ status: 401, json: { code: 401 } })
    }
    const username = request.headers().authorization === 'Bearer buyer-a' ? '账号 A' : '账号 B'
    return route.fulfill({ json: { code: 200, data: { username } } })
  })

  await page.goto('/user/settings')
  const save = page.getByRole('button', { name: '保存', exact: true })
  const oldResponse = page.waitForResponse(response =>
    response.url().endsWith('/auth/me') && response.request().method() === 'PUT')
  const switchAccount = (token: string) => page.evaluate(token => {
    const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
    auth.token = token
  }, token)
  try {
    await expect(page.getByRole('heading', { name: '账号 A' })).toBeVisible()
    await page.getByPlaceholder('输入头像链接').fill('/first.png')
    await save.click()
    await expect.poll(() => saves).toBe(1)
    await switchAccount('buyer-b')
    await expect(page.getByRole('heading', { name: '账号 B' })).toBeVisible()
    await switchAccount('buyer-a')
    await expect(page.getByRole('heading', { name: '账号 A' })).toBeVisible()
  } finally {
    releaseOldSave()
  }
  await (await oldResponse).finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(page.getByRole('heading', { name: '账号 A' })).toBeVisible()

  await page.getByPlaceholder('输入头像链接').fill('/second.png')
  await save.click()
  await expect(page.getByText('请先登录后查看个人资料')).toBeVisible()
  await expect(page.getByRole('heading', { name: '账号 A' })).toHaveCount(0)
  expect(saves).toBe(2)
})

test('两名未绑定手机号的用户分别保存头像时省略空手机号', async ({ page, baseURL }) => {
  const saves: unknown[] = []
  await page.route('**/api/v1/auth/me', route => {
    const request = route.request()
    const username = request.headers().authorization.slice('Bearer '.length)
    const fields = request.method() === 'PUT' ? request.postDataJSON() : {}
    if (request.method() === 'PUT') saves.push({ username, ...fields })
    return route.fulfill({ json: { code: 200, data: { username, phone: null, ...fields } } })
  })
  for (const username of ['buyer-a', 'buyer-b']) {
    await page.context().addCookies([{ name: 'token', value: username, url: baseURL! }])
    await page.goto('/user/settings')
    await expect(page.getByRole('heading', { name: username })).toBeVisible()
    await expect(page.getByPlaceholder('输入手机号')).toHaveValue('')
    await page.getByPlaceholder('输入手机号').fill('   ')
    await page.getByPlaceholder('输入头像链接').fill(`/${username}.png`)
    await page.getByRole('button', { name: '保存', exact: true }).click()
    await expect(page.getByText('保存成功')).toBeVisible()
  }
  expect(saves).toEqual([
    { username: 'buyer-a', avatar: '/buyer-a.png' },
    { username: 'buyer-b', avatar: '/buyer-b.png' },
  ])
})

test('其他页面解绑后，仅保存头像不会重新绑定旧手机号', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  const saves: unknown[] = []
  await page.route('**/api/v1/auth/me', route => {
    const request = route.request()
    if (request.method() === 'GET') return route.fulfill({ json: { code: 200, data: { phone: '13800000000' } } })
    const fields = request.postDataJSON()
    saves.push(fields)
    return route.fulfill({ json: { code: 200, data: { phone: null, ...fields } } })
  })
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  await expect(phone).toHaveValue('13800000000')
  await page.getByPlaceholder('输入头像链接').fill('/new.png')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByText('保存成功')).toBeVisible()
  expect(saves).toEqual([{ avatar: '/new.png' }])
  await expect(phone).toHaveValue('')
})

test('仅修改或解绑手机号时保留其他页面更新的头像，主动清空头像时只提交头像', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  const profile = { phone: '13800000000' as string | null, avatar: '/old.png' }
  const saves: unknown[] = []
  await page.route('**/api/v1/auth/me', route => {
    if (route.request().method() === 'PUT') {
      const fields = route.request().postDataJSON()
      saves.push(fields)
      Object.assign(profile, fields)
      if (profile.phone === '') profile.phone = null
    }
    return route.fulfill({ json: { code: 200, data: profile } })
  })
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  const avatar = page.getByPlaceholder('输入头像链接')
  const save = page.getByRole('button', { name: '保存', exact: true })
  await expect(avatar).toHaveValue('/old.png')
  await expect(save).toBeDisabled()
  for (const number of ['13900000000', '']) {
    profile.avatar = number ? '/new.png' : '/latest.png'
    await phone.fill(number)
    await save.click()
    await expect(page.getByText('保存成功')).toBeVisible()
    await expect(avatar).toHaveValue(profile.avatar)
  }
  await avatar.clear()
  await save.click()
  await expect(page.getByText('保存成功')).toBeVisible()
  expect(saves).toEqual([{ phone: '13900000000' }, { phone: '' }, { avatar: '' }])
})

test('仅含分隔符和换行符的手机号按解绑提交', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: { phone: route.request().method() === 'GET' ? '13800000000' : null, avatar: '' } },
  }))
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  await phone.fill('\u001c\u0085')
  const update = page.waitForRequest(req => req.url().endsWith('/api/v1/auth/me') && req.method() === 'PUT')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  expect((await update).postDataJSON().phone).toBe('')
  await expect(page.getByText('保存成功')).toBeVisible()
  await expect(phone).toHaveValue('')
})

test('清空已绑定的手机号时规范空白，服务端返回 null 后再次保存头像不重复解绑', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  const saves: unknown[] = []
  await page.route('**/api/v1/auth/me', route => {
    const request = route.request()
    if (request.method() === 'GET') return route.fulfill({ json: { code: 200, data: { phone: '13800000000' } } })
    const fields = request.postDataJSON()
    saves.push(fields)
    return route.fulfill({ json: { code: 200, data: { phone: null, avatar: fields.avatar } } })
  })
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  const save = page.getByRole('button', { name: '保存', exact: true })
  await phone.fill('   ')
  await save.click()
  await expect(page.getByText('保存成功')).toBeVisible()
  await expect(phone).toHaveValue('')
  await page.getByPlaceholder('输入头像链接').fill('/new.png')
  await save.click()
  await expect(page.getByText('保存成功')).toBeVisible()
  expect(saves).toEqual([{ phone: '' }, { avatar: '/new.png' }])
})

test('解绑返回 500 时保留草稿并提示核对手机号', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.route('**/api/v1/auth/me', route => route.request().method() === 'GET'
    ? route.fulfill({ json: { code: 200, data: { phone: '13800000000' } } })
    : route.fulfill({ status: 500, json: { code: 500, message: 'Internal server error' } }))
  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  const avatar = page.getByPlaceholder('输入头像链接')
  await phone.clear()
  await avatar.fill('/draft.png')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('未确认手机号已解绑')
  await expect(page.getByText('保存成功')).toHaveCount(0)
  await expect(phone).toHaveValue('')
  await expect(avatar).toHaveValue('/draft.png')
})

test('解绑回执缺少手机号或仍返回空字符串时不提示保存成功', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  const responses = [{ avatar: '' }, { avatar: '', phone: '' }]
  await page.route('**/api/v1/auth/me', route => route.fulfill({
    json: { code: 200, data: route.request().method() === 'GET' ? { phone: '13800000000' } : responses.shift() },
  }))
  await page.goto('/user/settings')
  await page.getByPlaceholder('输入手机号').clear()
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('未收到完整保存结果')
  await expect(page.getByText('保存成功')).toHaveCount(0)
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('未确认手机号已解绑')
  await expect(page.getByText('保存成功')).toHaveCount(0)
})

test('个人资料保存成功仅在当前草稿与确认值一致时显示', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  const initial = { username: '账号 A', phone: '13800000000', avatar: '' }
  const first = { phone: '13900000000' }
  const second = { phone: '13700000000', avatar: '/avatar.png' }
  const saves: Array<typeof first> = []
  let releaseFirstSave!: () => void
  const pendingSave = new Promise<void>(resolve => { releaseFirstSave = resolve })
  await page.route('**/api/v1/auth/me', async route => {
    if (route.request().method() !== 'PUT') return route.fulfill({ json: { code: 200, data: initial } })
    const fields = route.request().postDataJSON()
    saves.push(fields)
    if (saves.length === 1) await pendingSave
    return route.fulfill({ json: { code: 200, data: { username: initial.username, ...fields } } })
  })

  await page.goto('/user/settings')
  const phone = page.getByPlaceholder('输入手机号')
  const avatar = page.getByPlaceholder('输入头像链接')
  const save = page.getByRole('button', { name: '保存', exact: true })
  const saved = page.getByText('保存成功')
  try {
    await phone.fill(` ${first.phone} `)
    await save.click()
    await expect.poll(() => saves).toEqual([first])
    await phone.fill(second.phone)
    await avatar.fill(second.avatar)
  } finally {
    releaseFirstSave()
  }
  await expect(save).toBeEnabled()
  await expect(phone).toHaveValue(second.phone)
  await expect(avatar).toHaveValue(second.avatar)
  await expect(saved).toHaveCount(0)

  await save.click()
  await expect(saved).toBeVisible()
  expect(saves).toEqual([first, second])
  await avatar.fill('')
  await expect(saved).toHaveCount(0)
})

test('切换账号取消旧资料保存且不影响当前表单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.route('**/api/v1/auth/me', route => {
    if (route.request().method() === 'PUT') return
    const isBuyerA = route.request().headers().authorization === 'Bearer buyer-a'
    return route.fulfill({ json: { code: 200, data: {
      username: isBuyerA ? '原账号' : '新账号',
      phone: isBuyerA ? '13800000000' : '13700000000',
    } } })
  })
  await page.goto('/user/settings')
  await expect(page.getByRole('heading', { name: '原账号' })).toBeVisible()
  await page.getByPlaceholder('输入头像链接').fill('/first.png')
  const pending = page.waitForRequest(req => req.url().endsWith('/auth/me') && req.method() === 'PUT')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  const oldSave = await pending
  const cancelled = page.waitForEvent('requestfailed', { predicate: req => req === oldSave, timeout: 3000 })
  await page.evaluate(() => {
    const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
    auth.token = 'buyer-b'
  })
  await expect(page.getByRole('heading', { name: '新账号' })).toBeVisible()
  await cancelled
  await expect(page.getByPlaceholder('输入手机号')).toHaveValue('13700000000')
  await expect(page.getByText('保存成功')).toHaveCount(0)
})
