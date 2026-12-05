import { expect, test } from '@playwright/test'

test('游客领券会跳转登录并保留返回地址', async ({ page }) => {
  await page.route('**/api/v1/coupons/available?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '14', name: '访客可见券', type: 'FLAT', discountAmount: 5 }], total: 1 } },
  }))
  await page.goto('/coupon?source=home')
  await page.getByRole('button', { name: '立即领取' }).click()
  await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('returnTo') === '/coupon?source=home')
})

test('signed-in shoppers can claim a public coupon and see it in their personal list', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])

  const coupon = { id: '14', name: '测试优惠券', type: 'FLAT', discountAmount: 5 }
  let claimed = false

  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ ...coupon, claimLimitReached: claimed }], total: 1 } },
  }))
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: {
      code: 200,
      data: { records: claimed ? [{ ...coupon, userCouponId: '29', status: 0 }] : [], total: Number(claimed) },
    },
  }))
  await page.route('**/api/v1/coupons/claim?templateId=14', route => {
    claimed = true
    return route.fulfill({ json: { code: 200 } })
  })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/coupon')
  const available = page.locator('section').filter({ has: page.getByRole('heading', { name: '可领取优惠券' }) })
  const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })

  await expect(mine.getByText('暂无优惠券')).toBeVisible()
  await available.getByRole('button', { name: '立即领取' }).click()
  await expect(mine.getByText(coupon.name, { exact: true })).toBeVisible()
  await expect(available.getByText(coupon.name, { exact: true })).toBeVisible()
  await expect(available.getByRole('button', { name: '已达领取上限' })).toBeDisabled()
})

test('优惠券分页只显示最新请求，两组列表独立设置每页条数', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  let releasePageTwo!: () => void
  const delayPageTwo = new Promise<void>(resolve => { releasePageTwo = resolve })
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', async route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = params.get('page')
    if (pageNumber === '2') await delayPageTwo
    const record = { id: pageNumber, name: `可领券第 ${pageNumber} 页，每页 ${params.get('size')} 条`, type: 'FLAT', discountAmount: 5 }
    await route.fulfill({ json: { code: 200, data: { records: [record], total: 40 } } })
  })
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ userCouponId: '29', name: '我的测试券', status: 0 }], total: 21 } },
  }))

  await page.goto('/coupon')
  const available = page.locator('section').filter({ has: page.getByRole('heading', { name: '可领取优惠券' }) })
  const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })
  const pageTwoRequest = page.waitForRequest('**/api/v1/coupons/available/me?page=2&size=10')
  await available.getByRole('button', { name: '2', exact: true }).click()
  await pageTwoRequest
  await available.getByRole('button', { name: '3', exact: true }).click()
  await expect(available.getByText('可领券第 3 页，每页 10 条')).toBeVisible()
  const pageTwoResponse = page.waitForResponse('**/api/v1/coupons/available/me?page=2&size=10')
  releasePageTwo()
  await (await pageTwoResponse).finished()
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  await expect(available.getByText('可领券第 3 页，每页 10 条')).toBeVisible()

  await expect(mine.getByText('我的测试券')).toBeVisible()
  await available.getByRole('combobox').selectOption('20')
  await expect(available.getByText('可领券第 1 页，每页 20 条')).toBeVisible()
  await expect(mine.getByRole('combobox')).toHaveValue('10')
})

for (const [code, message] of [
  [70010001, '优惠券模板不存在'],
  [70010002, '优惠券已领完'],
  [70010003, '用户领取优惠券次数已达上限'],
  [70010004, '优惠券已过期'],
  [70010005, '优惠券不可用'],
] as const) {
  test(`领取接口提示「${message}」后刷新可领取列表`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
    const coupon = { id: '14', name: '待领取优惠券', type: 'FLAT', discountAmount: 5 }
    let reads = 0
    await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/available/me?*', route => {
      const records = ++reads === 1 ? [coupon] : code === 70010003 ? [{ ...coupon, claimLimitReached: true }] : []
      return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })
    await page.route('**/api/v1/coupons/claim?templateId=14', route => route.fulfill({
      status: code === 70010002 ? 409 : 200,
      json: { code, message },
    }))
    page.on('dialog', dialog => dialog.accept())

    await page.goto('/coupon')
    const claim = page.getByRole('button', { name: '立即领取' })
    await claim.click()
    if (code === 70010003) {
      await expect(page.getByRole('button', { name: '已达领取上限' })).toBeDisabled()
    } else {
      await expect(page.getByText('暂无可领取的优惠券')).toBeVisible()
    }
    await expect(claim).toHaveCount(0)
    expect(reads).toBe(2)
  })
}

test('领取末页最后一张券后按原页大小回到最后有效页', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  let claimed = false
  const queries: string[] = []
  await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => {
    const { search, searchParams } = new URL(route.request().url())
    queries.push(search)
    const pageNumber = searchParams.get('page')
    const pageSize = searchParams.get('size')
    const coupon = { id: pageNumber, name: `第 ${pageNumber} 页可领券，每页 ${pageSize} 条`, type: 'FLAT', discountAmount: 5 }
    return route.fulfill({
      json: { code: 200, data: { records: claimed && pageNumber === '3' ? [] : [coupon], total: claimed ? '40' : '41' } },
    })
  })
  await page.route('**/api/v1/coupons/claim?templateId=3', route => {
    claimed = true
    return route.fulfill({ json: { code: 200 } })
  })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/coupon')
  await page.getByRole('combobox').selectOption('20')
  await expect(page.getByText('第 1 页可领券，每页 20 条')).toBeVisible()
  await page.getByRole('button', { name: '3', exact: true }).click()
  await expect(page.getByText('第 3 页可领券，每页 20 条')).toBeVisible()
  await page.getByRole('button', { name: '立即领取' }).click()
  await expect(page.getByText('第 2 页可领券，每页 20 条')).toBeVisible()
  await expect(page.getByText('暂无可领取的优惠券')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '2', exact: true })).toHaveClass(/\bactive\b/)
  expect(queries).toEqual(['?page=1&size=10', '?page=1&size=20', '?page=3&size=20', '?page=3&size=20', '?page=2&size=20'])
})

test('领取已失效的券后从真实网关刷新可领取列表 @live', async ({ page, baseURL, request }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  const login = await request.post('/api/v1/auth/login', { data: {
    username: process.env.DEMO_GATEWAY_USERNAME || 'testuser',
    password: process.env.DEMO_GATEWAY_PASSWORD || 'test123',
  } })
  const session = await login.json()
  expect(session.code).toBe(200)
  await page.context().addCookies([{ name: 'token', value: session.data.token, url: baseURL! }])

  const availablePath = '**/api/v1/coupons/available/me?page=1&size=10'
  const staleCoupon = { id: '-1', name: '已经下架的测试券', type: 'FLAT', discountAmount: 5 }
  await page.route(availablePath, route => route.fulfill({
    json: { code: 200, data: { records: [staleCoupon], total: 1 } },
  }), { times: 1 })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/coupon')
  await expect(page.getByText(staleCoupon.name)).toBeVisible()
  const claim = page.waitForResponse('**/api/v1/coupons/claim?templateId=-1')
  const refresh = page.waitForResponse(availablePath)
  await page.getByRole('button', { name: '立即领取' }).click()
  expect((await (await claim).json()).code).toBe(70010001)
  expect((await (await refresh).json()).code).toBe(200)
  const available = page.locator('section').filter({ has: page.getByRole('heading', { name: '可领取优惠券' }) })
  await expect(available.getByText('加载中...')).toHaveCount(0)
  await expect(available.getByRole('alert')).toHaveCount(0)
  await expect(available.getByText(staleCoupon.name)).toHaveCount(0)
})
