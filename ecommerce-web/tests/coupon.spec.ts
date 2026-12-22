import { expect, test, type Page, type Route } from '@playwright/test'
import { couponTerms } from '../utils/couponDisplay'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
})

test('优惠信息兼容无门槛、缺失模板和不完整的优惠数值', () => {
  expect(couponTerms({ type: 'FLAT', discountAmount: '5.00', minAmount: null })).toBe('平台券 · 无门槛 立减 ¥5')
  expect(couponTerms({ type: 'FULL_REDUCTION', discountAmount: 8, minAmount: 60 })).toBe('平台券 · 满 ¥60 减 ¥8')
  for (const type of ['', 'DISCOUNT', 'FLAT', 'FULL_REDUCTION']) {
    expect(couponTerms({ type, minAmount: null, discountAmount: null, discountRate: null })).toBe('优惠信息暂不可用')
  }
})

test('可领券和我的优惠券显示折扣、立减门槛及适用店铺，缺失模板和截止日期时安全展示', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const records = [
    { id: 1, name: '本店折扣', type: 'DISCOUNT', merchantId: '1987654321098765001', discountRate: '0.85', minAmount: '30.00', endTime: '2027-01-31T23:59:59' },
    { id: 2, name: '平台立减', type: 'FLAT', merchantId: null, discountAmount: 5, minAmount: 10, endTime: null },
  ]
  const owned = [
    ...records.map(c => ({ ...c, userCouponId: c.id, status: 0 })),
    { userCouponId: 3, name: '', type: '', status: 3, minAmount: null, discountAmount: null },
  ]
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records, total: records.length } },
  }))
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: { code: 200, data: { records: owned, total: owned.length } },
  }))
  await page.goto('/coupon')
  for (const title of ['可领取优惠券', '我的优惠券']) {
    const section = page.locator('section').filter({ has: page.getByRole('heading', { name: title }) })
    await expect(section.getByText('店铺券（店铺 ID 1987654321098765001） · 满 ¥30 享 8.5 折')).toBeVisible()
    await expect(section.getByText('平台券 · 满 ¥10 立减 ¥5')).toBeVisible()
    await expect(section.getByText(/有效期至/)).toHaveText('有效期至 2027-01-31')
  }
  await expect(page.getByText('优惠信息暂不可用')).toBeVisible()
  await expect(page.getByText('不可使用')).toBeVisible()
  await expect(page.getByRole('main')).not.toContainText(/null|undefined|NaN/)
})

async function mockExpiringCoupons(page: Page, baseURL: string) {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL }])
  const coupon = { id: '14', name: '限时券', endTime: '2026-06-01 08:01:00' }
  const owned = [
    ...[0, 1, 3].map(status => ({ ...coupon, userCouponId: status, status })),
    { id: '15', userCouponId: 4, name: '长期券', endTime: null, status: 0 },
  ]
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records: [coupon], total: 1 } },
  }))
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: { code: 200, data: { records: owned, total: owned.length } },
  }))
}

test('优惠券在平台截止时刻失效，仅未使用的限时券变为已过期', async ({ page, baseURL }) => {
  await page.clock.install({ time: new Date('2026-05-31T23:59:00Z') })
  await page.clock.pauseAt(new Date('2026-06-01T00:00:00Z'))
  await mockExpiringCoupons(page, baseURL!)
  await page.goto('/coupon')
  const usable = page.getByText('可使用', { exact: true })
  await expect(usable).toHaveCount(2)
  await page.clock.fastForward(59999)
  await expect(page.getByRole('button', { name: '立即领取' })).toBeEnabled()
  await page.clock.fastForward(1)
  await expect(page.getByRole('button', { name: '已过期' })).toBeDisabled()
  await expect(page.locator('section').last().getByText('已过期')).toHaveCount(1)
  await expect(usable).toHaveCount(1)
  await expect(page.getByText('已使用', { exact: true })).toBeVisible()
  await expect(page.getByText('不可使用', { exact: true })).toBeVisible()
})

test('领取前查询持券期间跨过截止时刻，不提交领取', async ({ page, baseURL }) => {
  await page.clock.setFixedTime(new Date('2026-06-01T00:00:00Z'))
  await mockExpiringCoupons(page, baseURL!)
  let writes = 0
  await page.route('**/api/v1/coupons/mine/summaries', async route => {
    await page.clock.setFixedTime(new Date('2026-06-01T00:01:00Z'))
    await route.fulfill({ json: { code: 200, data: [] } })
  })
  await page.route('**/api/v1/coupons/claim?*', route => {
    writes++
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/coupon')
  await page.getByRole('button', { name: '立即领取' }).click()
  await expect(page.getByRole('button', { name: '已过期' })).toBeDisabled()
  expect(writes).toBe(0)
})

test('恢复可见时过期的待确认券保留核对入口，不能另领一张', async ({ page, baseURL }) => {
  await page.clock.setFixedTime(new Date('2026-06-01T00:00:00Z'))
  await mockExpiringCoupons(page, baseURL!)
  await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/claim?*', route => route.abort())
  await page.goto('/coupon')
  await page.getByRole('button', { name: '立即领取' }).click()
  const another = page.getByRole('button', { name: '结束核对并另领一张' })
  await expect(another).toBeEnabled()
  await page.clock.setFixedTime(new Date('2026-06-01T00:01:00Z'))
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await expect(another).toHaveCount(0)
  await expect(page.getByRole('button', { name: '结束核对', exact: true })).toBeEnabled()
  await expect(page.getByRole('button', { name: '查询领取结果' })).toBeEnabled()
  await expect(page.getByRole('status')).toContainText('领取结果待确认')
})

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
  await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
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
  expect(await page.evaluate(() => Object.keys(sessionStorage).some(key => key.startsWith('coupon-claims:')))).toBe(false)
})

const uncertainClaimResponses: [string, (route: Route) => Promise<void>][] = [
  ['网络中断', route => route.abort()],
  ['网关超时', route => route.fulfill({ status: 504, json: { code: 504, message: 'Gateway Timeout' } })],
  ['响应缺少业务状态', route => route.fulfill({ json: {} })],
]

for (const code of [200, 499]) {
  test(`离开再返回后收到领券响应 ${code}，当前页面刷新两张列表`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
    const coupon = { id: '14', name: '跨页面领取优惠券', type: 'FLAT', discountAmount: 5 }
    let releaseClaim!: () => void
    const delayedClaim = new Promise<void>(resolve => { releaseClaim = resolve })
    let claimed = false
    let submissions = 0
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/products?*', route => route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } }))
    await page.route('**/api/v1/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
      json: { code: 200, data: { records: [{ ...coupon, claimLimitReached: claimed }], total: 1 } },
    }))
    await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
      json: { code: 200, data: { records: claimed ? [{ ...coupon, userCouponId: '29', status: 0 }] : [], total: Number(claimed) } },
    }))
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({
      json: { code: 200, data: claimed ? [{ id: '14', userCouponId: '29' }] : [] },
    }))
    await page.route('**/api/v1/coupons/claim?templateId=14', async route => {
      submissions++
      await delayedClaim
      claimed = true
      return route.fulfill({ json: { code } })
    })

    await page.goto('/coupon')
    const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })
    const claimRequest = page.waitForRequest('**/api/v1/coupons/claim?templateId=14')
    try {
      await page.getByRole('button', { name: '立即领取' }).click()
      await claimRequest
      await page.getByRole('link', { name: '全部商品', exact: true }).click()
      await expect(page).toHaveURL(/\/products$/)
      await expect(mine).toHaveCount(0)
      await page.goBack()
      await expect(mine.getByText('暂无优惠券')).toBeVisible()
      await expect(page.getByRole('button', { name: '领取中…' })).toBeDisabled()
    } finally {
      releaseClaim()
    }
    await expect(page.getByRole('button', { name: '已达领取上限' })).toBeDisabled()
    await expect(mine.getByText(coupon.name, { exact: true })).toBeVisible()
    if (code === 200) {
      await expect(page.getByRole('button', { name: '查询领取结果' })).toHaveCount(0)
    } else {
      await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 已查到新券，本次领取结果待确认`)
      await expect(page.getByRole('button', { name: '结束核对', exact: true })).toBeEnabled()
    }
    expect(submissions).toBe(1)
  })
}

for (const [description, loseResponse] of uncertainClaimResponses) {
  test(`领取后遇到${description}时刷新两个列表并等待核对结束`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
    const coupon = { id: '14', name: '待核对优惠券', type: 'FLAT', discountAmount: 5 }
    let claims = 0
    let availableReads = 0
    let myReads = 0
    let holdingsReads = 0
    let releaseMyRefresh!: () => void
    const myRefresh = new Promise<void>(resolve => { releaseMyRefresh = resolve })
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/available/me?*', route => {
      availableReads++
      const records = [{ ...coupon, name: claims ? '已刷新可领券' : coupon.name }]
      return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
    })
    await page.route('**/api/v1/coupons/mine?*', async route => {
      myReads++
      const claimed = claims > 0
      if (claimed) await myRefresh
      const records = claimed ? [{ ...coupon, userCouponId: '29', status: 0 }] : []
      await route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })
    await page.route('**/api/v1/coupons/mine/summaries', async route => {
      holdingsReads++
      const claimed = claims > 0
      if (claimed) await myRefresh
      return route.fulfill({ json: { code: 200, data: claimed ? [{ id: '14', userCouponId: '29' }] : [] } })
    })
    await page.route('**/api/v1/coupons/claim?templateId=14', route => {
      claims++
      return loseResponse(route)
    })
    const dialogs: string[] = []
    page.on('dialog', async dialog => {
      dialogs.push(dialog.message())
      await dialog.accept()
    })

    await page.goto('/coupon')
    await expect(page.getByText('暂无优惠券')).toBeVisible()
    await page.getByRole('button', { name: '立即领取' }).click()
    try {
      await expect(page.getByRole('status')).toContainText('正在刷新优惠券')
      await expect(page.getByText('已刷新可领券')).toBeVisible()
      await expect(page.getByRole('button', { name: '核对中…' })).toBeDisabled()
    } finally {
      releaseMyRefresh()
    }
    const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })
    await expect(mine.getByText(coupon.name, { exact: true })).toBeVisible()
    await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 已查到新券，本次领取结果待确认`)
    await expect(page.getByRole('button', { name: '领取结果待确认', exact: true })).toBeDisabled()
    await expect(page.getByRole('button', { name: '结束核对并另领一张' })).toBeEnabled()
    expect([claims, availableReads, myReads, holdingsReads]).toEqual([1, 2, 2, 2])
    expect(dialogs).toEqual([])
  })
}

test('领券提交和列表核对超时后重新查询结果不会再提交领取', async ({ page, baseURL }) => {
  test.setTimeout(25000)
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  const coupon = { id: '14', name: '超时测试券', type: 'FLAT', discountAmount: 5 }
  const claimMethods: string[] = []
  const availableMethods: string[] = []
  const mineMethods: string[] = []
  let holdingsReads = 0
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/claim?templateId=14', route => {
    claimMethods.push(route.request().method())
  })
  await page.route('**/api/v1/coupons/available/me?*', route => {
    availableMethods.push(route.request().method())
    if (availableMethods.length === 2) return
    const records = [{ ...coupon, claimLimitReached: availableMethods.length === 3 }]
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })
  await page.route('**/api/v1/coupons/mine?*', route => {
    mineMethods.push(route.request().method())
    if (mineMethods.length === 2) return
    const records = mineMethods.length === 3 ? [{ ...coupon, userCouponId: '29', status: 0 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.route('**/api/v1/coupons/mine/summaries', route => {
    const records = ++holdingsReads === 3 ? [{ id: '14', userCouponId: '29' }] : []
    return route.fulfill({ json: { code: 200, data: records } })
  })

  await page.goto('/coupon')
  const available = page.locator('section').filter({ has: page.getByRole('heading', { name: '可领取优惠券' }) })
  const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })
  await expect(mine.getByText('暂无优惠券')).toBeVisible()
  await available.getByRole('button', { name: '立即领取' }).click()
  await expect(available.getByRole('button', { name: '领取中…' })).toBeDisabled()
  await expect(page.getByRole('status')).toContainText('正在刷新优惠券', { timeout: 7000 })
  await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 领取结果待确认`, { timeout: 7000 })
  await expect(available.getByRole('alert')).toHaveText('可领取优惠券加载超时')
  await expect(mine.getByRole('alert')).toHaveText('我的优惠券加载超时')
  await page.getByRole('button', { name: '查询领取结果' }).click()
  await expect(available.getByRole('button', { name: '已达领取上限' })).toBeDisabled()
  await expect(mine.getByText(coupon.name, { exact: true })).toBeVisible()
  await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 已查到新券，本次领取结果待确认`)
  await page.getByRole('button', { name: '结束核对', exact: true }).click()
  await expect(page.getByRole('button', { name: '查询领取结果' })).toHaveCount(0)
  expect(claimMethods).toEqual(['POST'])
  expect(availableMethods).toEqual(['GET', 'GET', 'GET'])
  expect(mineMethods).toEqual(['GET', 'GET', 'GET'])
})

test('另一标签页领取同模板时，本页超时的请求仍待确认', async ({ page, context, baseURL }) => {
  await context.addCookies([{ name: 'token', value: 'shared-buyer', url: baseURL! }])
  const coupon = { id: '14', name: '双标签页优惠券', type: 'FLAT', discountAmount: 5 }
  const otherTab = await context.newPage()
  let claimedInOtherTab = false
  let originalSubmissions = 0
  await context.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await context.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records: [coupon], total: 1 } },
  }))
  await context.route('**/api/v1/coupons/mine?*', route => {
    const records = claimedInOtherTab ? [{ ...coupon, userCouponId: '29', status: 0 }] : []
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await context.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({
    json: { code: 200, data: claimedInOtherTab ? [{ id: '14', userCouponId: '29' }] : [] },
  }))

  const claimPath = '**/api/v1/coupons/claim?templateId=14'
  let returnTimeout!: () => Promise<void>
  await page.route(claimPath, route => {
    originalSubmissions++
    returnTimeout = () => route.fulfill({ status: 504, json: { code: 504 } })
  })
  await otherTab.route(claimPath, route => {
    claimedInOtherTab = true
    return route.fulfill({ json: { code: 200 } })
  })

  await Promise.all([page.goto('/coupon'), otherTab.goto('/coupon')])
  await page.getByRole('button', { name: '立即领取' }).click()
  await expect.poll(() => originalSubmissions).toBe(1)
  await otherTab.getByRole('button', { name: '立即领取' }).click()
  await expect(otherTab.getByRole('button', { name: '再领一张' })).toBeEnabled()
  await returnTimeout()

  await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 已查到新券，本次领取结果待确认`)
  const mine = page.locator('section').filter({ has: page.getByRole('heading', { name: '我的优惠券' }) })
  await expect(mine.getByText(coupon.name)).toBeVisible()
  await expect(page.getByRole('button', { name: '领取结果待确认', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '查询领取结果' }).click()
  await expect(page.getByRole('status')).toHaveText(`${coupon.name} · 已查到新券，本次领取结果待确认`)
  expect(originalSubmissions).toBe(1)
})

test('持券快照不完整时禁止领取或结束核对，恢复后只读重查', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const coupon = { id: '14', name: '待核对优惠券' }
  const existing = { id: 14, userCouponId: '9007199254740993' }
  const invalid = [null, { id: '14' }, { userCouponId: 29 }, { id: '15', userCouponId: '' },
    { id: false, userCouponId: 29 }, { id: 14, userCouponId: 0 }]
  let holdings: unknown[] = []
  let claims = 0
  const dialogs: string[] = []
  const errors: Error[] = []
  page.on('pageerror', error => errors.push(error))
  page.on('dialog', dialog => {
    dialogs.push(dialog.message())
    return dialog.accept()
  })
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records: [coupon], total: 1 } },
  }))
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: { code: 200, data: { records: [], total: 0 } },
  }))
  await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: holdings } }))
  await page.route('**/api/v1/coupons/claim?templateId=14', route => {
    claims++
    holdings = [existing, { id: 14 }]
    return route.abort()
  })

  await page.goto('/coupon')
  const claim = page.getByRole('button', { name: '立即领取' })
  for (const entry of invalid) {
    holdings = [existing, entry]
    await claim.click()
    await expect(claim).toBeEnabled()
    expect(claims).toBe(0)
  }
  expect(dialogs).toEqual(Array(invalid.length).fill('暂时无法核对已持有的优惠券，请重试'))
  holdings = [existing]
  await claim.click()
  const query = page.getByRole('button', { name: '查询领取结果' })
  const finish = page.getByRole('button', { name: /结束核对/ })
  await expect(query).toBeEnabled()
  await expect(finish).toHaveCount(0)
  holdings = [existing, { id: '14', userCouponId: '9007199254740992' }, null]
  await query.click()
  await expect(query).toBeEnabled()
  await expect(finish).toHaveCount(0)
  await expect(page.getByRole('status')).not.toContainText('已查到新券')
  holdings.pop()
  await query.click()
  await expect(finish).toBeEnabled()
  await expect(page.getByRole('status')).toContainText('已查到新券')
  expect(claims).toBe(1)
  expect(errors).toEqual([])
})

test('首笔领取未写入时继续核对，只有明确另领才发出第二笔请求', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const coupon = { id: '14', name: '可重复领取券', type: 'FLAT', discountAmount: 5 }
  const existing = { ...coupon, userCouponId: '28', status: 1 }
  const anotherTemplate = { ...coupon, id: '15', name: '另一种优惠券', userCouponId: '29', status: 0 }
  let claims = 0
  let baselineAvailable = false
  let requestedBaseline = 0
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => route.fulfill({
    json: { code: 200, data: { records: [coupon], total: 1 } },
  }))
  await page.route('**/api/v1/coupons/mine?*', route => route.fulfill({
    json: { code: 200, data: { records: [existing], total: 1 } },
  }))
  await page.route('**/api/v1/coupons/mine/summaries', route => {
    const records = claims > 0 ? [existing, anotherTemplate] : [existing]
    requestedBaseline++
    return baselineAvailable ? route.fulfill({ json: { code: 200, data: records } }) : route.fulfill({ status: 503 })
  })
  await page.route('**/api/v1/coupons/claim?templateId=14', route => {
    return ++claims === 1 ? route.abort() : route.fulfill({ json: { code: 200 } })
  })
  const dialogs: string[] = []
  let acceptAnother = false
  page.on('dialog', dialog => {
    dialogs.push(dialog.message())
    return dialog.type() === 'confirm' && !acceptAnother ? dialog.dismiss() : dialog.accept()
  })

  await page.goto('/coupon')
  const claim = page.getByRole('button', { name: '立即领取' })
  await claim.click()
  await expect(claim).toBeEnabled()
  expect(claims).toBe(0)
  await expect.poll(() => dialogs).toEqual(['暂时无法核对已持有的优惠券，请重试'])
  baselineAvailable = true
  await claim.click()
  const query = page.getByRole('button', { name: '查询领取结果' })
  await expect(query).toBeEnabled()
  await expect(page.getByRole('button', { name: '领取结果待确认', exact: true })).toBeDisabled()
  await query.click()
  await expect(query).toBeEnabled()
  expect(claims).toBe(1)
  expect(requestedBaseline).toBe(4)

  const another = page.getByRole('button', { name: '结束核对并另领一张' })
  await another.click()
  expect(claims).toBe(1)
  acceptAnother = true
  await another.click()
  await expect(page.getByRole('button', { name: '再领一张', exact: true })).toBeEnabled()
  expect(claims).toBe(2)
})

test('切换账号再切回后恢复原领取核对，忽略旧会话迟到的成功回执', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  let releaseOldClaim!: () => void
  const oldClaim = new Promise<void>(resolve => { releaseOldClaim = resolve })
  const reads: string[] = []
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/coupons/available/me?*', route => {
    const isOldAccount = route.request().headers().authorization === 'Bearer buyer-a'
    const records = [{ id: '14', name: isOldAccount ? '旧账号可领券' : '当前账号可领券', type: 'FLAT', discountAmount: 5 }]
    reads.push(isOldAccount ? 'available-a' : 'available-b')
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })
  await page.route('**/api/v1/coupons/mine?*', route => {
    const isOldAccount = route.request().headers().authorization === 'Bearer buyer-a'
    const records = [{ userCouponId: '29', name: isOldAccount ? '旧账号的券' : '当前账号的券', status: 0 }]
    reads.push(isOldAccount ? 'mine-a' : 'mine-b')
    return route.fulfill({ json: { code: 200, data: { records, total: 1 } } })
  })
  const claimPath = '**/api/v1/coupons/claim?templateId=14'
  await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route(claimPath, async route => {
    await oldClaim
    await route.fulfill({ json: { code: 200 } })
  })
  async function switchAccount(token: string) {
    await page.evaluate(token => {
      const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
      auth.token = token
    }, token)
  }
  const dialogs: string[] = []
  page.on('dialog', async dialog => {
    dialogs.push(dialog.message())
    await dialog.accept()
  })

  await page.goto('/coupon')
  await expect(page.getByText('旧账号的券')).toBeVisible()
  const request = page.waitForRequest(claimPath)
  const response = page.waitForResponse(claimPath)
  try {
    await page.getByRole('button', { name: '立即领取' }).click()
    await request
    await switchAccount('buyer-b')
    await expect(page.getByText('当前账号的券')).toBeVisible()
    await expect(page.getByText('当前账号可领券')).toBeVisible()
    await expect(page.getByText('旧账号的券')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '立即领取' })).toBeEnabled()
    await expect(page.getByRole('status')).toHaveCount(0)
    await switchAccount('buyer-a')
    await expect(page.getByText('旧账号的券')).toBeVisible()
    await expect(page.getByText('旧账号可领券', { exact: true })).toBeVisible()
  } finally {
    releaseOldClaim()
  }
  await (await response).finished()
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  await expect(page.getByRole('status')).toHaveText('旧账号可领券 · 领取结果待确认')
  await expect(page.getByRole('button', { name: '领取结果待确认' })).toBeDisabled()
  expect(reads.sort()).toEqual(['available-a', 'available-a', 'available-b', 'mine-a', 'mine-a', 'mine-b'])
  expect(dialogs).toEqual([])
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
    const dialogs: string[] = []
    page.on('dialog', async dialog => {
      dialogs.push(dialog.message())
      await dialog.accept()
    })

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
    await expect.poll(() => dialogs).toEqual([message])
    expect(await page.evaluate(() => Object.keys(sessionStorage).some(key => key.startsWith('coupon-claims:')))).toBe(false)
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

test('领券响应返回前刷新，按原基线只读核对延迟发券，主动结束后清理记录', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'mock-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const coupon = { id: '14', name: '可重复领取券' }
  const holdings = [{ id: '14', userCouponId: '9007199254740993' }]
  let posts = 0
  let reached = false
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/coupons/claim')) {
      posts++
      return
    }
    const data = path.endsWith('/coupons/available/me') ? { records: [{ ...coupon, claimLimitReached: reached }], total: 1 }
      : path.endsWith('/coupons/mine/summaries') ? holdings
      : path.endsWith('/coupons/mine') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/coupon')
  await page.getByRole('button', { name: '立即领取' }).click()
  await expect.poll(() => posts).toBe(1)
  const saved = () => page.evaluate(() => JSON.parse(sessionStorage.getItem('coupon-claims:name:buyer') || 'null'))
  const record = await saved()
  expect(record['14']).toMatchObject({ requestId: expect.any(String), baseline: ['9007199254740993'] })
  await page.reload()
  const query = page.getByRole('button', { name: '查询领取结果' })
  await expect(page.getByRole('button', { name: '领取结果待确认' })).toBeDisabled()
  await query.click()
  await expect(page.getByRole('button', { name: '结束核对并另领一张' })).toBeEnabled()
  await expect(page.getByRole('status')).not.toContainText('已查到新券')
  holdings.push({ id: '14', userCouponId: '9007199254740994' })
  reached = true
  await query.click()
  await expect(page.getByRole('status')).toContainText('已查到新券')
  expect(await saved()).toEqual(record)
  await page.getByRole('button', { name: '结束核对', exact: true }).click()
  await expect(query).toHaveCount(0)
  expect(await saved()).toBeNull()
  await page.reload()
  await expect(page.getByRole('button', { name: '已达领取上限' })).toBeDisabled()
  await expect(query).toHaveCount(0)
  expect(posts).toBe(1)
})

test('无法保存领取基线时禁止提交，存储恢复后允许领取', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let posts = 0
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/coupons/claim')) posts++
    const data = path.endsWith('/coupons/available/me') ? { records: [{ id: '14', name: '测试券' }], total: 1 }
      : path.endsWith('/coupons/mine') ? { records: [], total: 0 } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/coupon')
  await page.evaluate(() => {
    const set = Storage.prototype.setItem
    Storage.prototype.setItem = function (key, value) {
      if (key.startsWith('coupon-claims:')) {
        Storage.prototype.setItem = set
        throw new DOMException('Storage full', 'QuotaExceededError')
      }
      set.call(this, key, value)
    }
  })
  const messages: string[] = []
  page.on('dialog', dialog => {
    messages.push(dialog.message())
    return dialog.accept()
  })
  const claim = page.getByRole('button', { name: '立即领取' })
  await claim.click()
  await expect.poll(() => messages).toEqual(['无法保存领取核对记录，请检查浏览器存储后重试'])
  expect(posts).toBe(0)
  await claim.click()
  await expect(page.getByRole('button', { name: '再领一张' })).toBeEnabled()
  expect(posts).toBe(1)
})

test('优惠券分页异常不当作空列表，两个列表均重试原页', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
  for (const endpoint of ['available/me', 'mine']) {
    const invalid = [{ total: 0 }, { records: [null], total: 0 }, { records: [[]], total: 0 },
      { records: [], total: -1 }, { records: [], total: '1.5' }, { records: [], total: '9007199254740992' }]
    await page.route(`**/api/v1/coupons/${endpoint}?*`, route => {
      const current = new URL(route.request().url()).searchParams.get('page')
      const data = (current === '2' && invalid.shift()) || {
        records: [{ id: 1, userCouponId: 2, name: '优惠券第' + current + '页' }], total: '35',
      }
      return route.fulfill({ json: { code: 200, data } })
    })
  }
  await page.goto('/coupon')
  for (const title of ['可领取优惠券', '我的优惠券']) {
    const section = page.locator('section').filter({ has: page.getByRole('heading', { name: title }) })
    await section.getByRole('button', { name: '2', exact: true }).click()
    for (let attempt = 0; attempt < 6; attempt++) {
      await expect(section.getByRole('alert')).toBeVisible()
      await section.getByRole('button', { name: '重试' }).click()
    }
    await expect(section.getByText('优惠券第2页')).toBeVisible()
  }
})
