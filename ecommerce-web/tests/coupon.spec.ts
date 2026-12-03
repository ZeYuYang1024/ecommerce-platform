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
