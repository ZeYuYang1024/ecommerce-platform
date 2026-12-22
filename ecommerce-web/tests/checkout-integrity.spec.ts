import { expect, test as baseTest } from '@playwright/test'
import { acceptedCartSnapshot, amountCents, retainCartSnapshots } from '../utils/checkoutSnapshot'
import { checkoutCouponOptions } from '../utils/couponDisplay'
import { gatewayData, registerBuyer } from './liveGateway'

const test = baseTest.extend({
  page: async ({ page }, use) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await use(page)
  },
})

test('C 端真实网关结算校验拒绝无效地址后可以重新提交', async ({ page, baseURL }) => {
  test.setTimeout(45_000)
  const { headers, username } = await registerBuyer(page, baseURL!)
  const addressPath = '/api/v1/users/addresses'
  const orderPath = '/api/v1/orders'
  const addressIds: string[] = []
  let cartSeeded = false
  let orderId: string | undefined
  try {
    for (const [isDefault, receiverName] of [[1, '校验默认收货人'], [0, '校验备用收货人']] as const) {
      const address = await gatewayData<{ id: string }>(await page.request.post(addressPath, {
        headers, data: { receiverName, receiverPhone: '13800000001', detail: '结算校验测试地址', isDefault },
      }))
      addressIds.push(address.id)
    }
    await gatewayData(await page.request.post('/api/v1/cart/items', {
      headers, data: { skuId: '1', quantity: 1, checked: true },
    }))
    cartSeeded = true

    // Exercise order-service validation with an invalid field in only the first submission.
    let rejectedRequestId: string | undefined
    await page.route(`**${orderPath}`, route => {
      const request = route.request()
      if (request.method() !== 'POST' || rejectedRequestId) return route.continue()
      const payload = request.postDataJSON()
      rejectedRequestId = payload.clientRequestId
      return route.continue({ postData: { ...payload, receiverName: '' } })
    })
    const submittedOrder = () => page.waitForResponse(response =>
      new URL(response.url()).pathname === orderPath && response.request().method() === 'POST')
    await page.goto('/checkout')
    await expect(page.getByText('校验默认收货人')).toBeVisible()
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    const rejected = submittedOrder()
    await submit.click()
    const validation = await rejected
    expect(validation.status()).toBe(400)
    const validationBody = await validation.json()
    expect(validationBody).toMatchObject({ code: 400, message: expect.stringContaining('receiverName') })
    await expect(page.getByText(validationBody.message)).toBeVisible()
    await expect(page.getByRole('button', { name: '查询上次订单' })).toHaveCount(0)
    expect(await page.evaluate(key => sessionStorage.getItem(key), `pending-checkout:${username}`)).toBeNull()

    await page.getByRole('button', { name: '管理地址' }).click()
    await page.getByRole('radio', { name: /校验备用收货人/ }).click()
    const submitted = submittedOrder()
    await submit.click()
    const response = await submitted
    const order = await gatewayData<{ id: string; orderNo: string }>(response)
    orderId = order.id
    const payload = response.request().postDataJSON()
    expect(payload).toMatchObject({ receiverName: '校验备用收货人', userCouponId: null })
    expect(payload.clientRequestId).toBeTruthy()
    expect(rejectedRequestId).toBeTruthy()
    expect(payload.clientRequestId).not.toBe(rejectedRequestId)
    const paymentHeading = page.getByRole('heading', { name: '确认支付' })
    const confirmed = page.getByRole('link', { name: '查看已生成的订单' })
    await expect(paymentHeading.or(confirmed)).toBeVisible()
    if (await confirmed.isVisible()) {
      await expect(submit).toBeDisabled()
      await confirmed.click()
    }
    await expect(page).toHaveURL(`/payment/${order.orderNo}`)
    await expect(paymentHeading).toBeVisible()
  } finally {
    if (orderId) await gatewayData(await page.request.put(`${orderPath}/${orderId}/cancel`, { headers }))
    if (cartSeeded) await gatewayData(await page.request.delete('/api/v1/cart/items/1', { headers }))
    for (const id of addressIds) await gatewayData(await page.request.delete(`${addressPath}/${id}`, { headers }))
  }
})

const cartRow = (skuId: number, name: string, available = true) => ({
  skuId, spuId: skuId, name, quantity: 1, checked: true, available, price: 20
})
const addresses = Array.from({ length: 20 }, (_, index) => ({
  id: index + 1, receiverName: `收货人 ${index + 1}`, receiverPhone: '13800000000',
  province: '北京市', city: '北京市', district: '朝阳区', detail: `测试地址 ${index + 1}`,
  isDefault: Number(index === 0)
}))

test('按分校验订单金额，保留零金额并拒绝无效或超精度数值', () => {
  for (const value of [undefined, null, false, [], {}, '', ' ', -1, '-0.01', NaN, Infinity, '1.001', '90071992547409.92']) {
    expect(amountCents(value)).toBeUndefined()
  }
  expect(amountCents(0)).toBe(0)
  expect(amountCents('0.00')).toBe(0)
  expect(amountCents('8.0500')).toBe(805)
  expect(amountCents(0.29)).toBe(29)
})

test('missing legacy cart lines are not attached to the old checkout payload', () => {
  const stalePayload = {
    receiverName: '收货人 1', receiverPhone: '13800000000', receiverAddress: '旧地址',
    userCouponId: null, items: [{ skuId: 41, quantity: 1 }]
  }
  const currentPayload = { ...stalePayload, receiverAddress: '新地址' }
  const currentLines = [{ skuId: 41, quantity: 2, lineId: 'current-line', addedCount: 1 }]
  const retained = retainCartSnapshots({ cartSnapshots: [], cartLines: undefined }, stalePayload, currentPayload, currentLines)

  expect(retained.cartSnapshots).toEqual([{ signature: JSON.stringify(['收货人 1', '13800000000', '新地址', '', [['41', 1]]]), lines: undefined }])
  expect(retained.cartLines).toBeUndefined()
  expect(acceptedCartSnapshot({ ...retained, cartLines: currentLines }, stalePayload, false).lines).toBeUndefined()
})

test('查询到原带券订单时只匹配原购物车快照', () => {
  const originalPayload = {
    receiverName: '收货人 1', receiverPhone: '13800000000', receiverAddress: '测试地址',
    userCouponId: '1987654321098765432', items: [{ skuId: 41, quantity: 1 }]
  }
  const originalLines = [{ skuId: 41, quantity: 1, lineId: 'original-line', addedCount: '3' }]
  const original = retainCartSnapshots(null, undefined, originalPayload, originalLines, 1500)
  const updatedPayload = { ...originalPayload, userCouponId: null }
  const updatedLines = [{ skuId: 41, quantity: 1, lineId: 'new-line', addedCount: '1' }]
  const pending = retainCartSnapshots(original, originalPayload, updatedPayload, updatedLines, 2000)

  expect(acceptedCartSnapshot(pending, originalPayload, false)).toEqual({ lines: originalLines, expectedCents: 1500 })
  expect(acceptedCartSnapshot(pending, updatedPayload, false)).toEqual({ lines: updatedLines, expectedCents: 2000 })
})

for (const failure of [
  { name: '业务错误', response: { json: { code: 503, message: '优惠券服务暂不可用' } }, alert: '优惠券服务暂不可用' },
  { name: 'HTTP 503', response: { status: 503, body: 'Service Unavailable' }, alert: 'HTTP 503' },
]) {
  test(`优惠券查询返回${failure.name}时暂停结算，重试后保留完整券 ID`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const userCouponId = '1987654321098765432'
    let couponQueries = 0
    let submittedCoupon: unknown
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith('/coupons/mine/summaries')) {
        if (++couponQueries === 1) return route.fulfill(failure.response)
        return route.fulfill({
          json: { code: 200, data: [{ userCouponId, name: '新人券', status: 0, type: 'FLAT', discountAmount: 5 }] }
        })
      }
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        submittedCoupon = request.postDataJSON().userCouponId
        return route.fulfill({ json: { code: 200, data: { orderNo: 'TEST-COUPON', status: 0, totalAmount: 15 } } })
      }
      const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : pathname.endsWith('/addresses') ? addresses : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    const submit = page.getByRole('button', { name: '提交订单' })
    await expect(page.getByRole('alert')).toHaveText(failure.alert)
    await expect(page.getByText('当前订单没有可用优惠券')).toBeHidden()
    await expect(submit).toBeDisabled()
    expect(submittedCoupon).toBeUndefined()
    await page.getByRole('button', { name: '不使用优惠券，继续结算' }).click()
    await expect(submit).toBeEnabled()
    await page.getByRole('button', { name: '重试优惠券查询' }).click()
    await page.getByLabel('优惠券', { exact: true }).selectOption(userCouponId)
    await submit.click()
    await expect(page).toHaveURL(/\/payment\/TEST-COUPON$/)
    expect(submittedCoupon).toBe(userCouponId)
    expect(couponQueries).toBe(2)
  })
}

test('优惠券查询返回空响应时，明确选择无券后才以 null 下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const submittedCoupons: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/coupons/mine/summaries')) {
      return route.fulfill({ status: 200, body: '' })
    }
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submittedCoupons.push(request.postDataJSON().userCouponId)
      return route.fulfill({ json: { code: 200, data: { orderNo: 'NO-COUPON-EMPTY', status: 0, totalAmount: 20 } } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单' })
  await expect(page.getByRole('alert')).toHaveText('优惠券加载失败')
  await expect(page.getByText('当前订单没有可用优惠券')).toBeHidden()
  await expect(submit).toBeDisabled()
  expect(submittedCoupons).toEqual([])
  await page.getByRole('button', { name: '不使用优惠券，继续结算' }).click()
  await expect(page.getByText('本次结算不使用优惠券')).toBeVisible()
  await submit.click()
  await expect(page).toHaveURL(/\/payment\/NO-COUPON-EMPTY$/)
  expect(submittedCoupons).toEqual([null])
})

test('优惠券查询超时后可明确选择无券下单', async ({ page, baseURL }) => {
  await page.clock.install()
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const couponPath = '/api/v1/coupons/mine/summaries'
  let submittedCoupon: unknown
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    // Keep the coupon request pending to reproduce an unresponsive service.
    if (pathname === couponPath) return
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submittedCoupon = request.postDataJSON().userCouponId
      return route.fulfill({ json: { code: 200, data: { orderNo: 'NO-COUPON-TIMEOUT', status: 0, totalAmount: 20 } } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  const [couponRequest] = await Promise.all([
    page.waitForRequest(request => new URL(request.url()).pathname === couponPath),
    page.goto('/checkout'),
  ])
  const submit = page.getByRole('button', { name: '提交订单' })
  await expect(page.getByText('正在加载优惠券…')).toBeVisible()
  await expect(submit).toBeDisabled()
  await Promise.all([
    page.waitForEvent('requestfailed', request => request === couponRequest),
    page.clock.fastForward(5000),
  ])
  await expect(page.getByRole('alert')).toHaveText('优惠券查询超时')
  await expect(page.getByText('正在加载优惠券…')).toBeHidden()
  await expect(page.getByRole('button', { name: '重试优惠券查询' })).toBeVisible()
  await expect(submit).toBeDisabled()
  await page.getByRole('button', { name: '不使用优惠券，继续结算' }).click()
  await submit.click()
  await expect.poll(() => submittedCoupon).toBeNull()
})

test('从购物车进入结算时等待最新商品，刷新失败后可重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const item = cartRow(41, '在售商品')
  let releaseRefresh!: () => void
  const refreshPending = new Promise<void>(resolve => { releaseRefresh = resolve })
  let checkoutReads = 0
  let submittedItems: unknown
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/cart')) return route.fulfill({ json: { code: 200, data: [item] } })
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submittedItems = request.postDataJSON().items
      return route.fulfill({ json: { code: 200, data: { orderNo: 'FRESH-CART', status: 0, totalAmount: 60 } } })
    }
    return route.fulfill({ json: { code: 200, data: pathname.endsWith('/addresses') ? addresses : [] } })
  })

  await page.goto('/cart')
  const checkout = page.getByRole('button', { name: '去结算' })
  await expect(checkout).toBeEnabled()
  await page.route('**/api/v1/cart', async route => {
    if (++checkoutReads === 1) {
      await refreshPending
      return route.fulfill({ status: 503 })
    }
    return route.fulfill({ json: { code: 200, data: [{ ...item, quantity: 3 }] } })
  })

  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  try {
    await checkout.click()
    await expect(page.getByLabel('优惠券')).toBeVisible()
    await expect(page.getByLabel('优惠券')).toBeDisabled()
    await expect(page.getByText('收货人 1', { exact: true })).toBeVisible()
    await expect(page.getByText('正在加载购物车…')).toBeVisible()
    await expect(submit).toBeDisabled()
  } finally {
    releaseRefresh()
  }
  await expect(page.getByText('购物车加载失败，请重试')).toBeVisible()
  await expect(submit).toBeDisabled()
  expect(submittedItems).toBeUndefined()
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await submit.click()
  await expect.poll(() => submittedItems).toEqual([{ skuId: 41, quantity: 3 }])
})

test('结算时同名同价规格和空名称保留完整 SKU、图片替代文字和提交数量', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const items = [
    { ...cartRow(1, '衬衫'), skuId: '9007199254740993123', quantity: 2 },
    { ...cartRow(2, ' 衬衫 '), skuId: '9007199254740993124', quantity: 3 },
    { ...cartRow(3, '  '), skuId: '9007199254740993125', quantity: 4 },
  ]
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders')) return route.abort()
    const data = path.endsWith('/cart') ? items : path.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  for (const name of ['衬衫 - SKU 9007199254740993123', '衬衫 - SKU 9007199254740993124', 'SKU 9007199254740993125']) {
    await expect(page.getByText(name, { exact: true })).toBeVisible()
    await expect(page.getByRole('img', { name, exact: true })).toBeVisible()
  }
  const submission = page.waitForRequest('**/api/v1/orders')
  await page.getByRole('button', { name: '提交订单' }).click()
  expect((await submission).postDataJSON().items).toEqual(items.map(({ skuId, quantity }) => ({ skuId, quantity })))
})

test('结算商品图片重签期间可以提交订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const item = { ...cartRow(41, '结算商品'), image: 'checkout-item.jpg' }
  let releaseSigning!: () => void
  const signing = new Promise<void>(resolve => { releaseSigning = resolve })
  let signatures = 0
  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/files/checkout-item.jpg/url')) {
      if (++signatures === 1) return route.fulfill({ json: { code: 200, data: '/expired-checkout.svg' } })
      await signing
      return route.fulfill({ status: 503 })
    }
    if (pathname.endsWith('/orders') && route.request().method() === 'POST') {
      return route.fulfill({ json: { code: 200, data: { orderNo: 'IMAGE-CHECKOUT', status: 0, totalAmount: 20 } } })
    }
    const data = pathname.endsWith('/cart') ? [item] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/expired-checkout.svg', route => route.fulfill({ status: 403 }))

  try {
    await page.goto('/checkout')
    const image = page.getByRole('img', { name: item.name })
    await expect.poll(() => signatures).toBe(2)
    await expect(image).toHaveAttribute('src', '/placeholder.svg')
    const posted = page.waitForRequest(request =>
      new URL(request.url()).pathname === '/api/v1/orders' && request.method() === 'POST')
    await page.getByRole('button', { name: '提交订单', exact: true }).click()
    expect((await posted).postDataJSON().items).toEqual([{ skuId: 41, quantity: 1 }])
  } finally {
    releaseSigning()
  }
})

test('收货地址查询超时后可重试，恢复前不能提交订单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let addressQueries = 0
  await page.route('**/api/v1/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/addresses')) {
      if (++addressQueries === 1) return
      return route.fulfill({ json: { code: 200, data: addresses } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const chooseAddress = page.getByRole('button', { name: '请选择收货地址' })
  await expect(page.getByText('正在加载收货地址…')).toBeVisible()
  await expect(chooseAddress).toBeDisabled()
  await expect(page.getByRole('alert')).toHaveText('收货地址查询超时', { timeout: 8000 })
  await expect(chooseAddress).toBeDisabled()
  await page.getByRole('button', { name: '重试加载收货地址' }).click()
  await expect(page.getByRole('button', { name: '提交订单', exact: true })).toBeEnabled()
  expect(addressQueries).toBe(2)
})

test('结算购物车读取超时后可重试', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let cartAvailable = false
  let retries = 0
  await page.route('**/api/v1/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/cart')) {
      if (!cartAvailable) return
      retries++
      return route.fulfill({ json: { code: 200, data: [cartRow(42, '重试后加载的商品')] } })
    }
    return route.fulfill({ json: { code: 200, data: pathname.endsWith('/addresses') ? addresses : [] } })
  })
  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await expect(page.getByText('正在加载购物车…')).toBeVisible()
  await expect(submit).toBeDisabled()
  await expect(page.getByText('购物车加载失败，请重试')).toBeVisible({ timeout: 8000 })
  await expect(submit).toBeDisabled()

  cartAvailable = true
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByText('重试后加载的商品')).toBeVisible()
  await expect(submit).toBeEnabled()
  expect(retries).toBe(1)
})

test('新建地址逐项拦截超长字段，保留草稿并允许保存边界值', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const writes: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/addresses') && request.method() === 'POST') {
      const row = { id: 1, ...request.postDataJSON() }
      writes.push(row)
      return route.fulfill({ json: { code: 200, data: row } })
    }
    const data = path.endsWith('/addresses') ? writes : path.endsWith('/cart') ? [cartRow(41, '商品')] : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  await page.getByRole('button', { name: '+ 新建' }).click()
  await page.getByPlaceholder('收货人').fill('买家')
  await page.getByPlaceholder('手机号').fill('13800000000')
  await page.getByPlaceholder(/详细地址/).fill('门牌号')
  const save = page.getByRole('button', { name: '保存地址' })
  for (const [label, limit] of [
    ['收货人', 64], ['手机号', 20], ['省', 64], ['市', 64], ['区', 64], ['详细地址', 256],
  ] as const) {
    const field = page.getByPlaceholder(label)
    const previous = await field.inputValue()
    const value = '1'.repeat(limit + 1)
    await field.fill(value)
    await save.click()
    await expect(page.getByRole('alert')).toContainText(`${label}不能超过 ${limit} 个字符`)
    await expect(field).toHaveValue(value)
    await field.fill(previous)
  }
  expect(writes).toHaveLength(0)
  await expect(page.getByRole('alert')).toHaveCount(0)
  const name = '𠮷'.repeat(64)
  const detail = '街'.repeat(256)
  await page.getByPlaceholder('收货人').fill(name)
  await page.getByPlaceholder(/详细地址/).fill(detail)
  await save.click()
  await expect(save).toHaveCount(0)
  expect(writes).toMatchObject([{ receiverName: name, detail }])
})

test('已有地址和编辑草稿按订单拼接的完整地址校验，包含分隔空格', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const address = { ...addresses[0], province: '北京', city: '', district: '', detail: '街'.repeat(254) }
  const updates: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/addresses/1') && request.method() === 'PUT') {
      updates.push(request.postDataJSON())
      Object.assign(address, request.postDataJSON())
      return route.fulfill({ json: { code: 200, data: address } })
    }
    const data = path.endsWith('/addresses') ? [address] : path.endsWith('/cart') ? [cartRow(41, '商品')] : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单' })
  await expect(page.getByRole('alert')).toContainText('完整收货地址不能超过 256 个字符')
  await expect(submit).toBeDisabled()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '编辑' }).click()
  const save = page.getByRole('button', { name: '保存地址' })
  await save.click()
  await expect(page.getByRole('alert')).toContainText('完整收货地址不能超过 256 个字符')
  await expect(page.getByPlaceholder(/详细地址/)).toHaveValue(address.detail)
  expect(updates).toHaveLength(0)
  await page.getByPlaceholder(/详细地址/).fill('街'.repeat(253))
  await save.click()
  await expect(submit).toBeEnabled()
  expect(updates).toHaveLength(1)
})

test('编辑原默认地址时保留编辑期间设置的新默认地址', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const buyerAddresses = addresses.slice(0, 2).map(address => ({ ...address }))
  let edited: Record<string, unknown> | undefined
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    let data: unknown = []
    if (pathname.endsWith('/addresses/2/default')) {
      buyerAddresses[0].isDefault = 0
      buyerAddresses[1].isDefault = 1
    } else if (pathname.endsWith('/addresses/1') && request.method() === 'PUT') {
      const payload = request.postDataJSON()
      edited = payload
      Object.assign(buyerAddresses[0], payload)
      if (payload.isDefault === 1) buyerAddresses[1].isDefault = 0
      data = buyerAddresses[0]
    } else if (pathname.endsWith('/addresses')) {
      data = buyerAddresses
    } else if (pathname.endsWith('/cart')) {
      data = [cartRow(41, '在售商品')]
    }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '编辑', exact: true }).first().click()
  await page.getByRole('button', { name: '设为默认' }).click()
  const newDefault = page.getByRole('radio', { name: /收货人 2.*默认/ })
  await expect(newDefault).toBeVisible()
  await page.getByPlaceholder(/详细地址/).fill('更新后的地址')
  await page.getByRole('button', { name: '保存地址' }).click()
  await expect(page.getByText(/更新后的地址/)).toBeVisible()
  expect(edited).toMatchObject({ detail: '更新后的地址' })
  expect(edited).not.toHaveProperty('isDefault')
  await expect(newDefault).toBeVisible()
})

for (const { title, create, refresh, omitCreatedId } of [
  { title: '编辑备用地址后使用原选择提交订单', create: false, refresh: 'ok' },
  { title: '新增地址后选择新地址提交订单', create: true, refresh: 'ok' },
  { title: '编辑备用地址刷新失败后重试仍使用原选择提交订单', create: false, refresh: 'retry' },
  { title: '新增地址刷新失败后重试仍使用新地址提交订单', create: true, refresh: 'retry' },
  { title: '新增地址回执缺少 ID 时重试后按唯一匹配的新地址提交订单', create: true, refresh: 'retry', omitCreatedId: true },
  { title: '新增地址回读缺失后重试可选中新地址提交订单', create: true, refresh: 'delayed' },
  { title: '新增地址回读缺失时必须明确选择收货地址', create: true, refresh: 'missing' },
  { title: '新增地址刷新失败后切换账号使用新账号默认地址', create: true, refresh: 'switch' },
]) {
  test(title, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const buyerAddresses = addresses.slice(0, 3).map(address => ({ ...address, receiverPhone: `1380000000${address.id}` }))
    const newAddress = { ...addresses[3], receiverPhone: '13800000004', province: '', city: '', district: '', detail: '新地址' }
    const otherDefault = { ...addresses[4], receiverName: '另一账号', isDefault: 1 }
    let reads = 0
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      let data: unknown = []
      if (pathname.endsWith('/addresses/3') && request.method() === 'PUT') {
        Object.assign(buyerAddresses[2], request.postDataJSON())
        data = buyerAddresses[2]
      } else if (pathname.endsWith('/addresses') && request.method() === 'POST') {
        const address = { ...newAddress, ...request.postDataJSON() }
        buyerAddresses.push(address)
        data = omitCreatedId ? null : address
      } else if (pathname.endsWith('/addresses')) {
        if (++reads === 2 && (refresh === 'retry' || refresh === 'switch')) {
          return route.fulfill({ status: 503, json: { message: '地址服务暂不可用' } })
        }
        data = buyerAddresses
        if (reads === 2 && (refresh === 'missing' || refresh === 'delayed')) data = buyerAddresses.slice(0, 3)
        if (request.headers().authorization === 'Bearer other-token') data = [otherDefault, newAddress]
      } else if (pathname.endsWith('/cart')) {
        data = [cartRow(41, '在售商品')]
      } else if (pathname.endsWith('/orders') && request.method() === 'POST') {
        data = { orderNo: 'ADDRESS-CHECKOUT', status: 0, totalAmount: 20 }
      }
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    const manage = page.getByRole('button', { name: '管理地址' })
    const selected = page.getByRole('radio', { name: /收货人 2/ })
    await manage.click()
    await selected.click()
    await manage.click()
    if (create) {
      await page.getByRole('button', { name: '+ 新建地址' }).click()
      await page.getByPlaceholder('收货人').fill(newAddress.receiverName)
      await page.getByPlaceholder('手机号').fill(newAddress.receiverPhone)
    } else {
      await page.getByRole('button', { name: '编辑', exact: true }).nth(2).click()
    }
    const detail = create ? newAddress.detail : '编辑后的备用地址'
    await page.getByPlaceholder(/详细地址/).fill(detail)
    await page.getByRole('button', { name: '保存地址' }).click()
    if (refresh === 'retry' || refresh === 'switch') {
      await expect(page.getByRole('alert')).toHaveText('地址服务暂不可用')
      await expect(page.getByRole('button', { name: /提交订单|请选择收货地址/ })).toBeDisabled()
    }
    if (refresh === 'missing' || refresh === 'delayed') {
      await expect(page.getByRole('alert')).toContainText('请选择收货地址')
      await expect(page.getByRole('radio', { checked: true })).toHaveCount(0)
      await expect(page.getByRole('button', { name: '请选择收货地址' })).toBeDisabled()
    }

    let expected = create ? newAddress : buyerAddresses[1]
    if (refresh === 'switch') {
      await page.evaluate(() => {
        const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
        auth.token = 'other-token'
      })
      await expect(page.getByText(otherDefault.receiverName)).toBeVisible()
      expected = otherDefault
    } else if (refresh === 'missing') {
      await selected.click()
      expected = buyerAddresses[1]
    } else {
      if (refresh !== 'ok') await page.getByRole('button', { name: '重试加载收货地址' }).click()
      await expect(page.getByText(detail, { exact: create })).toBeVisible()
      await expect(create ? page.getByRole('radio', { name: /收货人 4/ }) : selected).toBeChecked()
    }
    await expect(page.getByRole('alert')).toHaveCount(0)

    const posted = page.waitForRequest(request =>
      new URL(request.url()).pathname === '/api/v1/orders' && request.method() === 'POST')
    await page.getByRole('button', { name: '提交订单', exact: true }).click()
    const region = `${expected.province}${expected.city}${expected.district}`
    expect((await posted).postDataJSON()).toMatchObject({
      receiverName: expected.receiverName,
      receiverPhone: expected.receiverPhone,
      receiverAddress: [region, expected.detail].filter(Boolean).join(' '),
    })
  })
}

test('地址刷新失败时不能用已删除地址提交，重试后可明确选择无券下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let deleted = false
  let addressQueries = 0
  let submitted: { receiverName: string; userCouponId: string | null } | undefined
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/addresses/1') && request.method() === 'DELETE') deleted = true
    if (pathname.endsWith('/addresses')) {
      addressQueries++
      if (deleted && addressQueries === 2) return route.fulfill({ status: 503, json: { message: '地址服务暂不可用' } })
      return route.fulfill({ json: { code: 200, data: deleted ? [addresses[1]] : addresses.slice(0, 2) } })
    }
    if (pathname.endsWith('/coupons/mine/summaries')) {
      return route.fulfill({ json: { code: 503, message: '优惠券服务暂不可用' } })
    }
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submitted = request.postDataJSON()
      return route.fulfill({ json: { code: 200, data: { orderNo: 'NO-COUPON', status: 0, totalAmount: 20 } } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  page.on('dialog', dialog => dialog.accept())
  await page.goto('/checkout')
  await page.getByRole('button', { name: '不使用优惠券，继续结算' }).click()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '删除', exact: true }).first().click()
  await expect(page.getByText('地址服务暂不可用')).toBeVisible()
  await expect(page.getByText('收货人 1', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '请选择收货地址' })).toBeDisabled()
  expect(submitted).toBeUndefined()
  await page.getByRole('button', { name: '重试加载收货地址' }).click()
  await page.getByRole('button', { name: '提交订单', exact: true }).click()
  await expect.poll(() => submitted).toMatchObject({ receiverName: '收货人 2', userCouponId: null })
})

test('新增地址超时且只查到同内容的旧地址时，禁止再次保存和下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const original = { ...addresses[0], province: '', city: '', district: '' }
  const buyerAddresses = [original]
  let submissions = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/addresses') && request.method() === 'POST') {
      submissions++
      return
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')]
      : pathname.endsWith('/addresses') ? buyerAddresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await expect(submit).toBeEnabled()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '+ 新建地址' }).click()
  await page.getByPlaceholder('收货人').fill(original.receiverName)
  await page.getByPlaceholder('手机号').fill(original.receiverPhone)
  await page.getByPlaceholder(/详细地址/).fill(original.detail)
  await page.getByRole('button', { name: '保存地址' }).click()
  await expect(submit).toBeDisabled()
  await expect(page.getByRole('alert')).toHaveText('地址操作结果待确认，请重新查询收货地址', { timeout: 8000 })
  await expect(page.getByRole('button', { name: '保存地址' })).toBeDisabled()
  await expect(submit).toBeDisabled()

  buyerAddresses.push({ ...original, id: 2, isDefault: 0 })
  await page.getByRole('button', { name: '重试加载收货地址' }).click()
  await expect(page.getByRole('radio').nth(1)).toBeChecked()
  await expect(page.getByRole('button', { name: '保存地址' })).toHaveCount(0)
  await expect(submit).toBeEnabled()
  expect(submissions).toBe(1)
})

test('新增地址响应丢失后匹配到两条新地址时，只能明确选用已确认地址下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const buyerAddresses = [addresses[0]]
  let creates = 0
  const orders: { receiverName: string; receiverAddress: string }[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/addresses') && request.method() === 'POST') {
      creates++
      const fields = request.postDataJSON()
      buyerAddresses.push({ ...fields, id: 2, isDefault: 0 }, { ...fields, id: 3, isDefault: 0 })
      return route.abort()
    }
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      orders.push(request.postDataJSON())
      return route.fulfill({ json: { code: 400, message: '结束测试' } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')]
      : pathname.endsWith('/addresses') ? buyerAddresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '+ 新建地址' }).click()
  await page.getByPlaceholder('收货人').fill('同名新收货人')
  await page.getByPlaceholder('手机号').fill('13800000001')
  await page.getByPlaceholder(/详细地址/).fill('同一门牌号')
  await page.getByRole('button', { name: '保存地址' }).click()
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  const newAddresses = page.getByRole('radio', { name: /同名新收货人/ })
  const recheck = page.getByRole('button', { name: '重试加载收货地址' })
  await expect(recheck).toBeEnabled()
  await recheck.click()
  await expect(page.getByRole('alert')).toHaveText('地址操作结果待确认，请重新查询收货地址')
  await expect(submit).toBeDisabled()
  await expect(page.getByRole('button', { name: '保存地址' })).toBeDisabled()
  await expect(newAddresses).toHaveCount(2)
  await expect(page.getByRole('button', { name: /结束核对/ })).toHaveCount(0)
  for (const address of await newAddresses.all()) {
    await expect(address).toBeDisabled()
    await expect(address).not.toBeChecked()
  }
  expect(orders).toHaveLength(0)

  await page.getByRole('button', { name: '使用已确认地址继续结算' }).click()
  await submit.click()
  await expect.poll(() => orders).toMatchObject([{ receiverName: '收货人 1', receiverAddress: '北京市北京市朝阳区 测试地址 1' }])
  expect(creates).toBe(1)
})

const missingAddressActions = [
  { label: '编辑', suffix: '', httpStatus: 200 },
  { label: '设为默认', suffix: '/default', httpStatus: 404 },
] as const

for (const { label, suffix, httpStatus } of missingAddressActions) {
  test(`${label}时地址已不存在，刷新成功前禁止下单`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let rejected = false
    let addressReads = 0
    const orders: { receiverName: string }[] = []
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith(`/addresses/2${suffix}`) && request.method() === 'PUT') {
        rejected = true
        return route.fulfill({ status: httpStatus, json: { code: 10010002, message: '地址不存在' } })
      }
      if (pathname.endsWith('/addresses')) {
        addressReads++
        if (rejected && addressReads === 2) return route.fulfill({ status: 503 })
        return route.fulfill({ json: { code: 200, data: addresses.slice(0, 2) } })
      }
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        orders.push(request.postDataJSON())
        return route.fulfill({ json: { code: 400, message: '结束测试' } })
      }
      const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    const manage = page.getByRole('button', { name: '管理地址' })
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await expect(submit).toBeEnabled()
    await manage.click()
    await page.getByRole('radio', { name: /收货人 2/ }).click()
    await manage.click()
    await page.getByRole('button', { name: label, exact: true }).last().click()
    if (label === '编辑') await page.getByRole('button', { name: '保存地址' }).click()

    await expect(page.getByRole('alert')).toHaveText(/地址不存在.*HTTP 503/)
    await expect(page.getByRole('radio', { name: /收货人 2/ })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '保存地址' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '请选择收货地址' })).toBeDisabled()
    expect(orders).toHaveLength(0)
    await page.getByRole('button', { name: '重试加载收货地址' }).click()
    await expect(page.getByRole('radio', { name: /收货人 1/ })).toBeChecked()
    await expect(page.getByRole('radio', { name: /收货人 2/ })).toHaveCount(0)
    await submit.click()
    await expect.poll(() => orders).toMatchObject([{ receiverName: '收货人 1' }])
    expect(addressReads).toBe(3)
  })
}

for (const action of ['编辑', '删除'] as const) {
  test(`唯一地址${action}断网后，成功回查到原地址才能手动结束核对`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    let reads = 0
    const writes: string[] = []
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      if (request.method() !== 'GET') {
        writes.push(`${request.method()} ${path}`)
        return route.abort()
      }
      if (path.endsWith('/addresses') && ++reads === 2) return route.fulfill({ status: 503 })
      const data = path.endsWith('/cart') ? [cartRow(41, '在售商品')]
        : path.endsWith('/addresses') ? addresses.slice(0, 1) : []
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/checkout')
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await expect(submit).toBeEnabled()
    await page.getByRole('button', { name: '管理地址' }).click()
    if (action === '删除') page.once('dialog', dialog => dialog.accept())
    await page.getByRole('button', { name: action, exact: true }).click()
    const detail = page.getByPlaceholder(/详细地址/)
    if (action === '编辑') {
      await detail.fill('修改后的门牌号')
      await page.getByRole('button', { name: '保存地址' }).click()
    }
    const retry = page.getByRole('button', { name: '重试加载收货地址' })
    const finish = page.getByRole('button', { name: /结束核对/ })
    await expect(retry).toBeEnabled()
    await expect(finish).toHaveCount(0)
    await expect(submit).toBeDisabled()
    await retry.click()
    await expect(page.getByRole('alert')).toContainText('待确认')
    await finish.click() // Dismissing the confirmation must keep the lock.
    await expect(page.getByRole('radio')).toBeDisabled()
    await expect(submit).toBeDisabled()
    page.once('dialog', dialog => dialog.accept())
    await finish.click()
    await expect(page.getByRole('alert')).toContainText('原操作仍可能生效')
    if (action === '编辑') {
      await expect(detail).toHaveValue('修改后的门牌号')
      await expect(page.getByRole('button', { name: '保存地址' })).toBeEnabled()
      await expect(submit).toBeDisabled()
      await page.getByRole('button', { name: '取消', exact: true }).click()
    }
    await expect(page.getByRole('button', { name: '+ 新建地址' })).toBeEnabled()
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toBeEnabled()
    await expect(submit).toBeEnabled()
    expect(writes).toEqual([`${action === '编辑' ? 'PUT' : 'DELETE'} /api/v1/users/addresses/1`])
  })
}

test('删除地址结果待确认时可明确选用另一条服务端地址继续下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let addressReads = 0
  let deletes = 0
  let submitted: unknown
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/addresses/1') && request.method() === 'DELETE') {
      deletes++
      return route.abort()
    }
    if (path.endsWith('/addresses')) addressReads++
    if (path.endsWith('/orders') && request.method() === 'POST') {
      submitted = request.postDataJSON()
      return route.fulfill({ json: { code: 400, message: '测试订单' } })
    }
    const data = path.endsWith('/cart') ? [cartRow(41, '在售商品')]
      : path.endsWith('/addresses') ? addresses.slice(0, 2) : []
    return route.fulfill({ json: { code: 200, data } })
  })
  page.on('dialog', dialog => dialog.accept())

  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await expect(submit).toBeEnabled()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '删除', exact: true }).first().click()
  const continueCheckout = page.getByRole('button', { name: '使用已确认地址继续结算' })
  await expect(continueCheckout).toBeEnabled()
  await expect(page.getByRole('radio').first()).toBeDisabled()
  await expect(submit).toBeDisabled()
  await continueCheckout.click()
  await expect(submit).toBeEnabled()
  await expect(page.getByText('收货人 2', { exact: true })).toBeVisible()
  const recheck = page.getByRole('button', { name: '重试加载收货地址' })
  await recheck.click()
  await expect(recheck).toBeEnabled()
  await submit.click()
  await expect.poll(() => submitted).toMatchObject({ receiverName: '收货人 2' })
  expect({ addressReads, deletes }).toEqual({ addressReads: 3, deletes: 1 })
})

test('所选地址修改未保存或校验失败时禁止下单，取消或切换地址后恢复，编辑备用地址不影响原选择', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const submissions: { receiverName: string }[] = []
  let writes = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (request.method() === 'PUT') writes++
    if (pathname.endsWith('/orders')) {
      submissions.push(request.postDataJSON())
      return route.fulfill({ json: { code: 400, message: '结束测试' } })
    }
    const data = pathname.endsWith('/addresses') ? addresses.slice(0, 2) : pathname.endsWith('/cart') ? [cartRow(41, '商品')] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const manage = page.getByRole('button', { name: '管理地址' })
  const edit = page.getByRole('button', { name: '编辑', exact: true }).first()
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  const detail = page.getByPlaceholder(/详细地址/)
  await manage.click()
  await edit.click()
  await expect(submit).toBeEnabled()
  await detail.fill('新门牌号')
  await expect(submit).toBeDisabled()
  await detail.fill('')
  await page.getByRole('button', { name: '保存地址' }).click()
  await expect(page.getByRole('alert')).toContainText('请填写收货人')
  await expect(submit).toBeDisabled()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await expect(submit).toBeEnabled()
  await edit.click()
  await expect(detail).toHaveValue(addresses[0].detail)
  await detail.fill('尚未保存')
  await page.getByRole('radio', { name: /收货人 2/ }).click()
  await expect(submit).toBeEnabled()
  await manage.click()
  await expect(detail).toHaveCount(0)
  await edit.click()
  await detail.fill('')
  await page.getByRole('button', { name: '保存地址' }).click()
  await expect(page.getByRole('alert')).toContainText('请填写收货人')
  await submit.click()
  await expect.poll(() => submissions).toMatchObject([{ receiverName: '收货人 2' }])
  expect(writes).toBe(0)
})

test('地址编辑明确被拒绝后可以修正，响应丢失时使用查询到的新地址', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const address = { ...addresses[0] }
  let writes = 0
  let receiverAddress: string | undefined
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/addresses/1') && request.method() === 'PUT') {
      if (++writes === 1) return route.fulfill({ status: 400, json: { code: 400, message: '请修正详细地址' } })
      Object.assign(address, request.postDataJSON())
      return route.abort()
    }
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      receiverAddress = request.postDataJSON().receiverAddress
      return route.fulfill({ json: { code: 400, message: '结束测试' } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')]
      : pathname.endsWith('/addresses') ? [address] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  const save = page.getByRole('button', { name: '保存地址' })
  await page.getByPlaceholder(/详细地址/).fill('待修正的门牌号')
  await save.click()
  await expect(page.getByRole('alert')).toHaveText('请修正详细地址')
  await expect(save).toBeEnabled()
  await expect(page.getByRole('button', { name: '提交订单', exact: true })).toBeDisabled()
  expect(receiverAddress).toBeUndefined()
  await page.getByPlaceholder(/详细地址/).fill('修正后的地址')
  await save.click()
  await expect(page.getByText(/修正后的地址/)).toBeVisible()
  await expect(save).toHaveCount(0)
  await page.getByRole('button', { name: '提交订单', exact: true }).click()
  await expect.poll(() => receiverAddress).toBe('北京市北京市朝阳区 修正后的地址')
  expect(writes).toBe(2)
})

test('真实删除响应丢失时重新查询并切换到有效地址', { tag: ['@live', '@live-web-address-reconcile'] }, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const path = '/api/v1/users/addresses'
  const skuPath = '/api/v1/cart/items/1'
  const addressIds: string[] = []
  let cartSeeded = false
  let deleted = false
  try {
    for (const receiverName of ['待删除收货人', '保留收货人']) {
      const address = await gatewayData<{ id: string }>(await page.request.post(path, {
        headers, data: { receiverName, receiverPhone: '13800000001', detail: '地址核对测试' },
      }))
      addressIds.push(address.id)
    }
    await gatewayData(await page.request.post('/api/v1/cart/items', { headers, data: { skuId: '1', quantity: 1 } }))
    cartSeeded = true
    await page.route(`**${path}/${addressIds[0]}`, async route => {
      expect(route.request().method()).toBe('DELETE')
      await gatewayData(await route.fetch({ maxRetries: 0 }))
      deleted = true
      return route.abort()
    })
    let failLookup = true
    await page.route(`**${path}`, route => {
      if (deleted && failLookup) {
        failLookup = false
        return route.fulfill({ status: 503 })
      }
      return route.continue()
    })

    page.on('dialog', dialog => dialog.accept())
    await page.goto('/checkout')
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await expect(submit).toBeEnabled()
    await page.getByRole('button', { name: '管理地址' }).click()
    const deleteButton = page.getByRole('button', { name: '删除', exact: true }).first()
    await deleteButton.click()
    const retry = page.getByRole('button', { name: '重试加载收货地址' })
    await expect(retry).toBeEnabled()
    await expect(submit).toBeDisabled()
    expect(deleted).toBe(true)
    await retry.click()
    await expect(page.getByRole('radio', { name: /保留收货人/ })).toBeChecked()
    await expect(page.getByText('待删除收货人')).toHaveCount(0)
    await expect(submit).toBeEnabled()
  } finally {
    if (cartSeeded) await gatewayData(await page.request.delete(skuPath, { headers }))
    for (const id of addressIds.slice(deleted ? 1 : 0)) {
      await gatewayData(await page.request.delete(`${path}/${id}`, { headers }))
    }
  }
})

test('真实新增地址回执丢失后有两个匹配项时仍待确认', { tag: ['@live', '@live-web-address-reconcile'] }, async ({ page, baseURL }) => {
  test.setTimeout(45_000)
  const { headers } = await registerBuyer(page, baseURL!)
  const path = '/api/v1/users/addresses'
  const addressIds: string[] = []
  let cartSeeded = false
  let creates = 0
  try {
    const existing = await gatewayData<{ id: string }>(await page.request.post(path, {
      headers, data: { receiverName: '已确认收货人', receiverPhone: '13800000001', detail: '已确认地址' },
    }))
    addressIds.push(existing.id)
    await gatewayData(await page.request.post('/api/v1/cart/items', { headers, data: { skuId: '1', quantity: 1 } }))
    cartSeeded = true
    await page.route(`**${path}`, async route => {
      if (route.request().method() !== 'POST') return route.continue()
      creates++
      const written = await gatewayData<{ id: string }>(await route.fetch({ maxRetries: 0 }))
      addressIds.push(written.id)
      const duplicate = await gatewayData<{ id: string }>(await page.request.post(path, {
        headers, data: route.request().postDataJSON(),
      }))
      addressIds.push(duplicate.id)
      return route.abort()
    })

    await page.goto('/checkout')
    await page.getByRole('button', { name: '管理地址' }).click()
    await page.getByRole('button', { name: '+ 新建地址' }).click()
    await page.getByPlaceholder('收货人').fill('并发新增收货人')
    await page.getByPlaceholder('手机号').fill('13800000002')
    await page.getByPlaceholder(/详细地址/).fill('并发新增地址')
    await page.getByRole('button', { name: '保存地址' }).click()
    await expect(page.getByRole('alert')).toHaveText('地址操作结果待确认，请重新查询收货地址')
    const newAddresses = page.getByRole('radio', { name: /并发新增收货人/ })
    await expect(newAddresses).toHaveCount(2)
    for (const address of await newAddresses.all()) await expect(address).toBeDisabled()
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await expect(submit).toBeDisabled()
    await page.getByRole('button', { name: '使用已确认地址继续结算' }).click()
    await expect(page.getByText('已确认收货人', { exact: true })).toBeVisible()
    await expect(submit).toBeEnabled()
    expect(creates).toBe(1)
    expect(new Set(addressIds).size).toBe(3)
  } finally {
    if (cartSeeded) await gatewayData(await page.request.delete('/api/v1/cart/items/1', { headers }))
    for (const id of addressIds) await gatewayData(await page.request.delete(`${path}/${id}`, { headers }))
  }
})

for (const { label, suffix } of missingAddressActions) {
  test(`真实地址已被其他页面删除后${label}时提示并刷新`, { tag: ['@live', '@live-web-address-reconcile'] }, async ({ page, baseURL }) => {
    test.setTimeout(45_000)
    const { headers } = await registerBuyer(page, baseURL!)
    const path = '/api/v1/users/addresses'
    const addressIds: string[] = []
    let cartSeeded = false
    let deletedId: string | undefined
    try {
      for (const receiverName of ['保留收货人', '待删除收货人']) {
        const address = await gatewayData<{ id: string }>(await page.request.post(path, {
          headers, data: { receiverName, receiverPhone: '13800000001', detail: '已删除地址核对测试' },
        }))
        addressIds.push(address.id)
      }
      await gatewayData(await page.request.post('/api/v1/cart/items', { headers, data: { skuId: '1', quantity: 1 } }))
      cartSeeded = true

      await page.goto('/checkout')
      const manage = page.getByRole('button', { name: '管理地址' })
      const submit = page.getByRole('button', { name: '提交订单', exact: true })
      await expect(submit).toBeEnabled()
      await manage.click()
      await page.getByRole('radio', { name: /待删除收货人/ }).click()
      await manage.click()
      const deletedPath = `${path}/${addressIds[1]}`
      await gatewayData(await page.request.delete(deletedPath, { headers }))
      deletedId = addressIds[1]

      const rejected = page.waitForResponse(response =>
        new URL(response.url()).pathname === `${deletedPath}${suffix}` && response.request().method() === 'PUT')
      await page.getByRole('button', { name: label, exact: true }).last().click()
      if (label === '编辑') await page.getByRole('button', { name: '保存地址' }).click()
      expect(await (await rejected).json()).toMatchObject({ code: 10010002, message: '地址不存在' })
      await expect(page.getByRole('alert')).toHaveText('地址不存在')
      await expect(page.getByText('待删除收货人', { exact: true })).toHaveCount(0)
      await expect(page.getByRole('radio', { name: /保留收货人/ })).toBeChecked()
      await expect(submit).toBeEnabled()
    } finally {
      if (cartSeeded) await gatewayData(await page.request.delete('/api/v1/cart/items/1', { headers }))
      for (const id of addressIds.filter(id => id !== deletedId)) {
        await gatewayData(await page.request.delete(`${path}/${id}`, { headers }))
      }
    }
  })
}

for (const trigger of ['停留到期', '页面恢复', '提交前复核'] as const) {
  test(`优惠券${trigger}时取消抵扣，重新确认金额前不提交`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const start = new Date('2026-06-01T00:00:00Z')
    if (trigger === '停留到期') await page.clock.install({ time: start })
    else await page.clock.setFixedTime(start)
    const submissions: { userCouponId: string | null }[] = []
    const coupon = { name: '限时券', status: 0, type: 'FLAT', discountAmount: 5 }
    await page.route('**/api/v1/**', route => {
      const { pathname } = new URL(route.request().url())
      if (pathname.endsWith('/orders')) {
        submissions.push(route.request().postDataJSON())
        return route.fulfill({ json: { code: 400, message: '结束测试' } })
      }
      const data = pathname.endsWith('/cart') ? [cartRow(41, '商品')] : pathname.endsWith('/addresses') ? [addresses[0]]
        : pathname.endsWith('/coupons/mine/summaries') ? [
          { ...coupon, userCouponId: 'past', endTime: '2026-06-01T00:00:00Z' },
          { ...coupon, userCouponId: 'selected', endTime: '2026-06-01 08:01:00' },
          { ...coupon, userCouponId: 'other', endTime: '2026-06-01T10:00:00+08:00', name: '备用券' },
        ] : []
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/checkout')
    const select = page.getByLabel('优惠券', { exact: true })
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    const total = page.getByText('商品应付金额').locator('..')
    await expect(select.locator('option')).toHaveCount(3)
    await select.selectOption('selected')
    await expect(total).toHaveText('商品应付金额¥15.00')
    if (trigger === '停留到期') {
      await page.clock.fastForward(60_000)
    } else {
      await page.clock.setFixedTime(new Date('2026-06-01T00:01:00Z'))
      if (trigger === '页面恢复') await page.evaluate(() => window.dispatchEvent(new Event('pageshow')))
      else await submit.click()
    }
    await expect(page.getByRole('alert')).toContainText('所选优惠券已过期')
    await expect(select.locator('option')).toHaveCount(2)
    await expect(select.locator('option:checked')).toHaveText('不使用优惠券')
    await expect(page.getByText('优惠券抵扣')).toHaveCount(0)
    await expect(total).toHaveText('商品应付金额¥20.00')
    await expect(submit).toBeDisabled()
    expect(submissions).toHaveLength(0)
    if (trigger === '页面恢复') await select.selectOption('other')
    else await page.getByRole('button', { name: '确认无券结算' }).click()
    await submit.click()
    await expect.poll(() => submissions).toMatchObject([{ userCouponId: trigger === '页面恢复' ? 'other' : null }])
  })
}

test('提交途中券到期且后端拒绝后刷新失败，明确选择无券后仍可提交', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.clock.setFixedTime(new Date('2026-06-01T00:00:00Z'))
  const submitted: (string | null)[] = []
  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/orders')) {
      submitted.push(route.request().postDataJSON().userCouponId)
      if (submitted.length > 1) return route.fulfill({ json: { code: 400, message: '结束测试' } })
      await page.clock.setFixedTime(new Date('2026-06-01T00:01:00Z'))
      await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
      return route.fulfill({ json: { code: 70010004, message: '优惠券已过期' } })
    }
    if (pathname.endsWith('/coupons/mine/summaries') && submitted.length) return route.fulfill({ status: 503 })
    const data = pathname.endsWith('/cart') ? [cartRow(41, '商品')] : pathname.endsWith('/addresses') ? [addresses[0]]
      : pathname.endsWith('/coupons/mine/summaries') ? [
        { userCouponId: 'original', name: '限时券', status: 0, type: 'FLAT', discountAmount: 5, endTime: '2026-06-01 08:01:00' },
      ] : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await page.getByLabel('优惠券').selectOption('original')
  await submit.click()
  await page.getByRole('button', { name: '不使用优惠券，继续结算' }).click()
  await expect(submit).toBeEnabled()
  await submit.click()
  await expect.poll(() => submitted).toEqual(['original', null])
})

test('重试上次提交时校验未保存的地址和回读期间到期的券，核对后沿用原请求 ID', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  await page.clock.setFixedTime(new Date('2026-06-01T00:00:00Z'))
  const submissions: { clientRequestId: string; userCouponId: string | null }[] = []
  let lookups = 0
  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/orders')) {
      submissions.push(route.request().postDataJSON())
      return route.abort()
    }
    if (pathname.includes('/orders/checkout/')) {
      expect(pathname).toBe(`/api/v1/orders/checkout/${submissions[0].clientRequestId}`)
      if (++lookups === 2) await page.clock.setFixedTime(new Date('2026-06-01T00:01:00Z'))
      return route.fulfill({ json: { code: 40010001 } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '商品')] : pathname.endsWith('/addresses') ? [addresses[0]]
      : pathname.endsWith('/coupons/mine/summaries') ? [
        { userCouponId: 'original', name: '限时券', status: 0, type: 'FLAT', discountAmount: 5, endTime: '2026-06-01 08:01:00' },
      ] : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  await page.getByLabel('优惠券').selectOption('original')
  await page.getByRole('button', { name: '提交订单', exact: true }).click()
  await page.getByRole('button', { name: '查询上次订单' }).click()
  const retry = page.getByRole('button', { name: '重试上次提交' })
  await expect(retry).toBeEnabled()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByPlaceholder('手机号').fill('13800000001')
  await expect(retry).toBeDisabled()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await expect(retry).toBeEnabled()
  await page.getByRole('button', { name: '+ 新建地址' }).click()
  await page.getByPlaceholder('收货人').fill('新收货人')
  await expect(retry).toBeDisabled()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await retry.click()
  await expect(page.getByText(/上次提交的优惠券已失效/)).toBeVisible()
  await expect(retry).toHaveCount(0)
  expect(submissions).toHaveLength(1)
  const saved = await page.evaluate(() => JSON.parse(sessionStorage.getItem('pending-checkout:buyer')!))
  expect(saved.payload.userCouponId).toBe('original')
  await page.getByRole('button', { name: '确认无券结算' }).click()
  await page.getByRole('button', { name: '提交修改后的订单' }).click()
  await expect.poll(() => submissions).toHaveLength(2)
  expect(submissions[1]).toEqual({ ...submissions[0], userCouponId: null })
})

test('优惠券仅在标签重复时补充有效期和完整券 ID', () => {
  const coupon = { name: '新人券', type: 'FLAT', discountAmount: 5, expiresAt: Infinity }
  const options = checkoutCouponOptions([
    { ...coupon, userCouponId: '1987654321098765011' },
    { ...coupon, userCouponId: '1987654321098765012' },
    { ...coupon, userCouponId: 42, discountAmount: 10 },
  ])
  expect(options.map(option => option.label)).toEqual([
    '新人券 · 平台券 · 无门槛 立减 ¥5 · 长期有效 · 券 ID 1987654321098765011',
    '新人券 · 平台券 · 无门槛 立减 ¥5 · 长期有效 · 券 ID 1987654321098765012',
    '新人券 · 平台券 · 无门槛 立减 ¥10',
  ])
})

test('同名店铺券按平台截止时间和券 ID 区分，结算提交所选优惠券', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const coupon = { name: '满减券', merchantId: 11, status: 0, type: 'FULL_REDUCTION', minAmount: 20, discountAmount: 5 }
  let submitted: unknown
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders') && route.request().method() === 'POST') {
      submitted = route.request().postDataJSON().userCouponId
      return route.fulfill({ json: { code: 200, data: { orderNo: 'COUPON', status: 0, totalAmount: 15 } } })
    }
    const data = path.endsWith('/cart') ? [{ ...cartRow(41, '店铺商品'), merchantId: 11 }]
      : path.endsWith('/addresses') ? addresses
      : path.endsWith('/coupons/mine/summaries') ? [
        { ...coupon, userCouponId: 'early', endTime: '2099-01-01 08:30:01' },
        { ...coupon, userCouponId: '1987654321098765011', endTime: '2099-01-01T00:30:02Z' },
        { ...coupon, userCouponId: '1987654321098765012', endTime: '2099-01-01T08:30:02+08:00' },
        { ...coupon, userCouponId: 'permanent', endTime: null },
      ] : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  const select = page.getByLabel('优惠券', { exact: true })
  const label = '满减券 · 店铺券（店铺 ID 11） · 满 ¥20 减 ¥5'
  const chosen = `${label} · 截止 2099-01-01 08:30:02 · 券 ID 1987654321098765012`
  await expect(select.locator('option')).toHaveText([
    '不使用优惠券',
    `${label} · 截止 2099-01-01 08:30:01`,
    `${label} · 截止 2099-01-01 08:30:02 · 券 ID 1987654321098765011`,
    chosen,
    `${label} · 长期有效`,
  ])
  await select.selectOption({ label: chosen })
  await expect(page.getByText('¥15.00', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect.poll(() => submitted).toBe('1987654321098765012')
})

test('店铺券只计算本店金额，空地区字段不会写入订单地址', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const merchantId = '1987654321098765001'
  let submitted: { receiverAddress: string; userCouponId: string } | undefined
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders') && route.request().method() === 'POST') {
      submitted = route.request().postDataJSON()
      return route.fulfill({ json: { code: 200, data: { orderNo: 'SHOP-COUPON-ORDER', status: 0, totalAmount: 70 } } })
    }
    const data = path.endsWith('/cart') ? [
      { ...cartRow(41, 'A 店商品'), merchantId, price: 30 },
      { ...cartRow(42, 'B 店商品'), merchantId: '1987654321098765002', price: 70 }
    ] : path.endsWith('/addresses') ? [
      { ...addresses[0], province: null, city: null, district: null, detail: '完整门牌号' }
    ] : path.endsWith('/coupons/mine/summaries') ? [
      { userCouponId: 'discount', merchantId, name: '本店打折券', status: 0, type: 'DISCOUNT', discountRate: '0.80', minAmount: 30 },
      { userCouponId: 'flat', merchantId, name: '本店抵扣券', status: 0, type: 'FLAT', discountAmount: 50, minAmount: 20 },
      { userCouponId: 'threshold', merchantId, name: '本店满减券', status: 0, type: 'FULL_REDUCTION', discountAmount: 10, minAmount: 50 },
      { userCouponId: 'unrelated', merchantId: '1987654321098765003', name: '其他店铺券', status: 0, type: 'FLAT', discountAmount: 20 },
      { userCouponId: 'platform', name: '全场通用券', status: 0, type: 'FULL_REDUCTION', discountAmount: 15, minAmount: 90 }
    ] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const select = page.getByLabel('优惠券', { exact: true })
  await expect(select.locator('option')).toHaveText([
    '不使用优惠券',
    `本店打折券 · 店铺券（店铺 ID ${merchantId}） · 满 ¥30 享 8 折`,
    `本店抵扣券 · 店铺券（店铺 ID ${merchantId}） · 满 ¥20 立减 ¥50`,
    '全场通用券 · 平台券 · 满 ¥90 减 ¥15',
  ])
  await select.selectOption('discount')
  await expect(page.getByText('¥94.00', { exact: true })).toBeVisible()
  await select.selectOption('platform')
  await expect(page.getByText('¥85.00', { exact: true })).toBeVisible()
  await select.selectOption('flat')
  await expect(page.getByText('¥70.00', { exact: true }).last()).toBeVisible()
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect.poll(() => submitted).toMatchObject({ receiverAddress: '完整门牌号', userCouponId: 'flat' })
})

test('editing a legacy pending checkout without cart snapshot does not attach the current cart to an old order', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  let cleanupCount = 0
  await page.addInitScript(() => sessionStorage.setItem('pending-checkout:buyer', JSON.stringify({
    id: 'legacy-pending', signature: JSON.stringify(['收货人 1', '13800000000', '北京市北京市朝阳区 测试地址 1', '', [['41', 1]]]),
    payload: { receiverName: '收货人 1', receiverPhone: '13800000000', receiverAddress: '北京市北京市朝阳区 测试地址 1', userCouponId: null, items: [{ skuId: 41, quantity: 1 }] }
  })))
  await page.route('**/api/v1/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.includes('/orders/checkout/')) return route.fulfill({ json: { code: 200, data: { orderNo: 'OLD-ORDER', status: 1, items: [{ skuId: 41, quantity: 1 }] } } })
    if (pathname.includes('/cart-cleanup')) { cleanupCount++; return route.fulfill({ json: { code: 200 } }) }
    const data = pathname.endsWith('/cart') ? [{ ...cartRow(41, '在售商品'), lineId: 'new-current-line', addedCount: 0 }] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  await expect(page.getByText('已找到原订单。请核对购物车里的已购商品后继续。')).toBeVisible()
  expect(cleanupCount).toBe(0)
})

test('带券订单响应丢失后按原请求查询，避免刷新后重新下单', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const userCouponId = '1987654321098765432'
  let requestId = ''
  let submittedCheckout: Record<string, unknown> = {}
  let postCount = 0
  let lookupCount = 0
  let cleanupCount = 0
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      postCount++
      const order = request.postDataJSON()
      submittedCheckout = order
      expect(order.userCouponId).toBe(userCouponId)
      requestId = order.clientRequestId
      return route.abort()
    }
    if (pathname.includes('/orders/checkout/')) {
      lookupCount++
      expect(pathname).toBe(`/api/v1/orders/checkout/${requestId}`)
      return route.fulfill({ json: { code: 200, data: { ...submittedCheckout, orderNo: 'ORDER-RECOVERED', status: 0, totalAmount: '8.05' } } })
    }
    if (pathname.endsWith('/orders/no/ORDER-RECOVERED/cart-cleanup')) {
      cleanupCount++
      expect(request.postDataJSON()).toEqual({
        lines: [{ skuId: 41, quantity: 1, lineId: 'checkout-line', addedCount: '3' }]
      })
      return route.fulfill({ json: { code: 200 } })
    }
    const data = pathname.endsWith('/cart') ? [{
      ...cartRow(41, '在售商品'), price: 8.95,
      lineId: 'checkout-line', quantity: postCount ? 2 : 1, addedCount: postCount ? '4' : '3'
    }]
      : pathname.endsWith('/addresses') ? (postCount ? [] : addresses)
      : pathname.endsWith('/coupons/mine/summaries') ? [{
        userCouponId, name: '九折券', status: postCount ? 1 : 0, type: 'DISCOUNT', discountRate: 0.9
      }] : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await page.getByLabel('优惠券', { exact: true }).selectOption(userCouponId)
  await expect(page.getByText('¥8.05', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect(page.getByText('暂未确认下单结果，请查询上次订单')).toBeVisible()
  await expect(page.getByRole('button', { name: '提交订单' })).toBeDisabled()
  await page.reload()
  await expect(page).toHaveURL(/\/payment\/ORDER-RECOVERED$/)
  expect(lookupCount).toBe(1)
  expect(postCount).toBe(1)
  expect(cleanupCount).toBe(1)
})

test('下单校验返回 HTTP 400 后可修正地址并重新提交', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const submissions: { clientRequestId: string; receiverName: string }[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submissions.push(request.postDataJSON())
      return submissions.length === 1
        ? route.fulfill({ status: 400, json: { code: 400, message: '收货地址不符合要求' } })
        : route.fulfill({ json: { code: 200, data: { orderNo: 'ORDER-CORRECTED', status: 0, totalAmount: 20 } } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await submit.click()
  await expect(page.getByText('收货地址不符合要求')).toBeVisible()
  await expect(page.getByRole('button', { name: '查询上次订单' })).toHaveCount(0)
  expect(await page.evaluate(() => sessionStorage.getItem('pending-checkout:buyer'))).toBeNull()
  await page.getByRole('button', { name: '管理地址' }).click()
  await page.getByRole('radio', { name: '收货人 213800000000', exact: true }).click()
  await submit.click()
  await expect(page).toHaveURL(/\/payment\/ORDER-CORRECTED$/)
  expect(submissions.map(body => body.receiverName)).toEqual(['收货人 1', '收货人 2'])
  expect(submissions[1].clientRequestId).not.toBe(submissions[0].clientRequestId)
})

for (const { status, code } of [
  ...[null, 408, 499, '408'].map(code => ({ status: 200, code })),
  { status: 408, code: 40010016 },
  { status: 499, code: 70010006 },
  { status: 503, code: 70010011 },
]) {
  const failure = code === null ? '网络中断' : `HTTP ${status} 及响应码 ${JSON.stringify(code)}`
  test(`下单遇到${failure}后刷新并用原请求 ID 和内容重试`, async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'buyer-token', url: baseURL! },
      { name: 'username', value: 'buyer', url: baseURL! },
    ])
    const submissions: { clientRequestId: string }[] = []
    const lookups: string[] = []
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        submissions.push(request.postDataJSON())
        if (submissions.length === 1) return code ? route.fulfill({ status, json: { code } }) : route.abort()
        return route.fulfill({ json: { code: 200, data: { orderNo: 'ORDER-RETRIED', status: 0, totalAmount: 20 } } })
      }
      if (pathname.includes('/orders/checkout/')) {
        lookups.push(pathname)
        return route.fulfill({ json: { code: 40010001 } })
      }
      const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')]
        : pathname.endsWith('/addresses') ? addresses : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    const submit = page.getByRole('button', { name: '提交订单' })
    await submit.click()
    await expect(page.getByRole('button', { name: '查询上次订单' })).toBeEnabled()
    await expect(submit).toBeDisabled()
    const pending = await page.evaluate(() => JSON.parse(sessionStorage.getItem('pending-checkout:buyer')!))
    expect(pending).toMatchObject({
      id: submissions[0].clientRequestId,
      cartSnapshots: [{ lines: [{ skuId: 41, quantity: 1 }], expectedCents: 2000 }],
    })
    await page.reload()
    await page.getByRole('button', { name: '管理地址' }).click()
    await page.getByRole('radio', { name: '收货人 213800000000', exact: true }).click()
    const snapshot = page.getByRole('region', { name: '上次提交内容' })
    await expect(snapshot).toContainText('收货人 1')
    await expect(snapshot).toContainText('13800000000')
    await expect(snapshot).toContainText('北京市北京市朝阳区 测试地址 1')
    await expect(snapshot).toContainText('在售商品 - SKU 41 × 1')
    await expect(snapshot).toContainText('不使用优惠券')
    await expect(snapshot).toContainText('当前收货地址与上次提交不同')
    const retry = page.getByRole('button', { name: '重试上次提交' })
    const dismissed = page.waitForEvent('dialog').then(async dialog => {
      await dialog.dismiss()
      return dialog.message()
    })
    await retry.click()
    expect(await dismissed).toContain('北京市北京市朝阳区 测试地址 1')
    await expect(retry).toBeEnabled()
    expect(submissions).toHaveLength(1)
    page.once('dialog', dialog => dialog.accept())
    await retry.click()
    await expect(page).toHaveURL(/\/payment\/ORDER-RETRIED$/)
    expect(submissions).toEqual([submissions[0], submissions[0]])
    const lookup = `/api/v1/orders/checkout/${submissions[0].clientRequestId}`
    expect(lookups).toEqual([lookup, lookup, lookup])
  })
}

test('重试上次提交时商品数量已变化，核对原规格数量后才可重发', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const submissions: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/orders')) {
      submissions.push(route.request().postDataJSON())
      return route.abort()
    }
    if (path.includes('/orders/checkout/')) return route.fulfill({ json: { code: 40010001 } })
    const data = path.endsWith('/cart') ? [{
      ...cartRow(1, submissions.length ? '改名商品' : '原商品'), skuId: '9007199254740993123', quantity: submissions.length ? 3 : 2,
    }] : path.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect(page.getByRole('button', { name: '查询上次订单' })).toBeEnabled()
  await page.reload()
  await expect(page.getByText('改名商品', { exact: true })).toBeVisible()
  const original = '原商品 - SKU 9007199254740993123 × 2'
  await expect(page.getByRole('region', { name: '上次提交内容' })).toContainText(original)
  let message = ''
  page.once('dialog', dialog => {
    message = dialog.message()
    return dialog.accept()
  })
  await page.getByRole('button', { name: '重试上次提交' }).click()
  await expect.poll(() => submissions).toHaveLength(2)
  expect(message).toContain(original)
  expect(submissions[1]).toEqual(submissions[0])
})

for (const change of ['删除', '编辑'] as const) {
  test(`原地址${change}后只能用相同请求 ID 提交核对后的地址`, async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'buyer-token', url: baseURL! },
      { name: 'username', value: 'buyer', url: baseURL! },
    ])
    const submissions: { clientRequestId: string; receiverName: string; receiverAddress: string }[] = []
    const lookups: string[] = []
    let currentAddresses = addresses.slice(0, 2)
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        submissions.push(request.postDataJSON())
        if (submissions.length === 1) return route.abort()
        return route.fulfill({ json: { code: 200, data: { orderNo: 'ADDRESS-CORRECTED', status: 0, totalAmount: 20 } } })
      }
      if (pathname.includes('/orders/checkout/')) {
        lookups.push(pathname)
        return route.fulfill({ json: { code: 40010001 } })
      }
      if (pathname.endsWith('/addresses/1') && request.method() === 'DELETE') {
        currentAddresses = [addresses[1]]
        return route.fulfill({ json: { code: 200 } })
      }
      const data = pathname.endsWith('/cart') ? [cartRow(41, '在售商品')]
        : pathname.endsWith('/addresses') ? currentAddresses : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    await page.getByRole('button', { name: '提交订单', exact: true }).click()
    const query = page.getByRole('button', { name: '查询上次订单' })
    const retry = page.getByRole('button', { name: '重试上次提交' })
    await query.click()
    await expect(retry).toBeEnabled()

    if (change === '删除') {
      await page.getByRole('button', { name: '管理地址' }).click()
      page.once('dialog', dialog => dialog.accept())
      await page.getByRole('button', { name: '删除', exact: true }).first().click()
    } else {
      currentAddresses = [{ ...addresses[0], detail: '更新门牌号' }, { ...addresses[0], id: 3, isDefault: 0 }]
      await retry.click()
    }
    await expect(page.getByText('上次提交的收货地址已变更或无法确认', { exact: false })).toBeVisible()
    await expect(retry).toHaveCount(0)
    expect(submissions).toHaveLength(1)
    await query.click()
    await page.getByRole('button', { name: '提交修改后的订单' }).click()
    await expect(page).toHaveURL(/\/payment\/ADDRESS-CORRECTED$/)
    expect(lookups).toEqual(Array(change === '删除' ? 2 : 3).fill(`/api/v1/orders/checkout/${submissions[0].clientRequestId}`))
    expect(submissions[1]).toMatchObject({
      clientRequestId: submissions[0].clientRequestId,
      receiverName: change === '删除' ? '收货人 2' : '收货人 1',
      receiverAddress: change === '删除' ? '北京市北京市朝阳区 测试地址 2' : '北京市北京市朝阳区 更新门牌号',
    })
  })
}

test('下单、查询和购物车清理无响应后可继续恢复同一订单', async ({ page, baseURL }) => {
  test.setTimeout(35000)
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const userCouponId = '1987654321098765432'
  const line = { skuId: 41, quantity: 1, lineId: 'checkout-line', addedCount: '3' }
  const order = { orderNo: 'ORDER-TIMEOUT', status: 0, totalAmount: 15 }
  const submissions: Record<string, unknown>[] = []
  const lookups: string[] = []
  const cleanups: unknown[] = []
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submissions.push(request.postDataJSON())
      if (submissions.length === 1) return
      return route.fulfill({ json: { code: 200, data: order } })
    }
    if (pathname.includes('/orders/checkout/')) {
      lookups.push(pathname)
      if (lookups.length === 1) return
      if (lookups.length === 4) return route.abort()
      return route.fulfill({ json: submissions.length === 1 || lookups.length === 5
        ? { code: 40010001 }
        : { code: 200, data: { ...submissions[0], ...order } } })
    }
    if (pathname.endsWith('/cart-cleanup')) {
      cleanups.push(request.postDataJSON())
      if (cleanups.length === 1) return
      return route.fulfill({ json: { code: 200 } })
    }
    const data = pathname.endsWith('/cart') ? [{ ...cartRow(41, '测试商品'), ...line }]
      : pathname.endsWith('/addresses') ? addresses
      : pathname.endsWith('/coupons/mine/summaries') ? [{ userCouponId, name: '测试券', status: 0, type: 'FLAT', discountAmount: 5 }]
      : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const coupon = page.getByLabel('优惠券', { exact: true })
  const query = page.getByRole('button', { name: '查询上次订单' })
  const retry = page.getByRole('button', { name: '重试上次提交' })
  const confirmed = page.getByRole('link', { name: '查看已生成的订单' })
  const storedCheckout = () => page.evaluate(() => sessionStorage.getItem('pending-checkout:buyer'))
  await coupon.selectOption(userCouponId)
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect(query).toBeDisabled()
  await expect(query).toBeEnabled({ timeout: 8000 })
  await expect(page.getByText('暂未确认下单结果，请查询上次订单')).toBeVisible()
  const originalCheckout = await storedCheckout()
  expect(JSON.parse(originalCheckout!)).toMatchObject({
    id: submissions[0].clientRequestId,
    payload: { userCouponId },
    cartLines: [line]
  })

  await query.click()
  await expect(query).toBeEnabled({ timeout: 8000 })
  await expect(page.getByText('订单查询失败，请重试')).toBeVisible()
  expect(await storedCheckout()).toBe(originalCheckout)
  await query.click()
  await expect(retry).toBeEnabled()
  await coupon.selectOption({ label: '不使用优惠券' })
  const snapshot = page.getByRole('region', { name: '上次提交内容' })
  await expect(snapshot).toContainText('测试券')
  await expect(snapshot).toContainText(userCouponId)
  let confirmation = ''
  page.once('dialog', dialog => {
    confirmation = dialog.message()
    return dialog.accept()
  })
  const cleanupRequest = page.waitForRequest('**/cart-cleanup')
  await retry.click()
  await cleanupRequest
  expect(confirmation).toContain(userCouponId)
  await expect(page.getByRole('button', { name: '处理中…', exact: true })).toBeDisabled()
  await expect(confirmed).toBeHidden()
  await expect(query).toBeEnabled({ timeout: 8000 })
  await expect(page.getByText('订单已生成，购物车更新失败。可重试查询或先查看订单。')).toBeVisible()
  await expect(confirmed).toHaveAttribute('href', '/payment/ORDER-TIMEOUT')
  await expect(page.getByRole('button', { name: '提交订单', exact: true })).toBeDisabled()
  const confirmedCheckout = { ...JSON.parse(originalCheckout!), confirmedOrderNo: order.orderNo }
  expect(JSON.parse((await storedCheckout())!)).toEqual(confirmedCheckout)
  const confirmedLookupError = page.getByText('订单已生成，暂时无法查询。可重试查询或先查看订单。')
  for (const lookupCount of [4, 5]) {
    if (lookupCount === 4) await query.click()
    else await page.reload()
    await expect(query).toBeEnabled()
    await expect(confirmedLookupError).toBeVisible()
    await expect(retry).toHaveCount(0)
    expect(lookups).toHaveLength(lookupCount)
    expect(JSON.parse((await storedCheckout())!)).toEqual(confirmedCheckout)
  }
  await expect(confirmed).toHaveAttribute('href', '/user/orders/ORDER-TIMEOUT')
  await query.click()
  await expect(page).toHaveURL(/\/payment\/ORDER-TIMEOUT$/)
  await expect.poll(storedCheckout).toBeNull()
  expect(lookups).toEqual(Array(6).fill('/api/v1/orders/checkout/' + submissions[0].clientRequestId))
  expect(submissions).toEqual([submissions[0], submissions[0]])
  expect(cleanups).toEqual([{ lines: [line] }, { lines: [line] }])
})

test('缺失可信购物车快照的待处理订单不清理当前购物车商品', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  let cleanupCount = 0
  await page.addInitScript(() => {
    sessionStorage.setItem('pending-checkout:buyer', JSON.stringify({
      id: 'legacy-request',
      payload: {
        receiverName: '收货人 1', receiverPhone: '13800000000', receiverAddress: '北京市北京市朝阳区 测试地址 1',
        items: [{ skuId: 41, quantity: 1 }], userCouponId: null
      }
    }))
  })
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.includes('/orders/checkout/')) {
      return route.fulfill({ json: { code: 200, data: { orderNo: 'ORDER-LEGACY', status: 0, totalAmount: 20, items: [{ skuId: 41, quantity: 1 }] } } })
    }
    if (pathname.endsWith('/cart-cleanup')) cleanupCount++
    const data = pathname.endsWith('/cart')
      ? [{ ...cartRow(41, '当前购物车商品'), lineId: 'new-line', addedCount: 0 }]
      : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await expect(page.getByText('已找到原订单。请核对购物车里的已购商品后继续。')).toBeVisible()
  await expect(page.getByRole('link', { name: '核对购物车' })).toBeVisible()
  await page.getByRole('button', { name: '已核对购物车' }).click()
  await expect(page).toHaveURL(/\/payment\/ORDER-LEGACY$/)
  expect(cleanupCount).toBe(0)
})

test('切换账号后丢弃旧购物车响应，结算使用当前账号', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-a-token', url: baseURL! },
    { name: 'username', value: 'buyer-a', url: baseURL! },
  ])
  let seenA = false
  let releaseOldCart!: () => void
  const oldCart = new Promise<void>(resolve => { releaseOldCart = resolve })
  let submitted: { token?: string, skuIds: number[] } | undefined

  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    const token = route.request().headers().authorization
    let data: unknown = []
    if (pathname.endsWith('/auth/login')) {
      data = { username: 'buyer-b', token: 'buyer-b-token' }
    } else if (pathname.endsWith('/cart')) {
      if (token === 'Bearer buyer-a-token' && !seenA) {
        seenA = true
        await oldCart
      }
      data = token === 'Bearer buyer-a-token' ? [cartRow(41, 'A 的商品')] : [cartRow(42, 'B 的商品')]
    } else if (pathname.endsWith('/addresses')) {
      data = addresses
    } else if (pathname.endsWith('/orders') && route.request().method() === 'POST') {
      submitted = { token, skuIds: route.request().postDataJSON().items.map((item: { skuId: number }) => item.skuId) }
      data = { status: 0, orderNo: 'TEST-42', totalAmount: 20 }
    }
    await route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/cart')
  await expect(page.getByText('A 的商品')).toBeVisible()
  await page.getByRole('button', { name: '退出' }).click()
  await page.getByRole('link', { name: '登录', exact: true }).click()
  await page.getByPlaceholder('用户名').fill('buyer-b')
  await page.getByPlaceholder('密码').fill('test-password')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('link', { name: 'buyer-b' })).toBeVisible()
  await page.locator('a[href="/cart"]').first().click()
  await expect(page.getByText('B 的商品')).toBeVisible()
  releaseOldCart()
  await page.getByRole('button', { name: '去结算' }).click()
  await expect(page.getByText('B 的商品')).toBeVisible()
  await expect(page.getByText('A 的商品')).toHaveCount(0)
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect.poll(() => submitted).toEqual({ token: 'Bearer buyer-b-token', skuIds: [42] })
})

test('已选下架商品需确认跳过，地址保存失败有提示和管理入口', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const orders: { receiverName: string; receiverAddress: string }[] = []
  await page.route('**/api/v1/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (pathname.endsWith('/orders') && route.request().method() === 'POST') {
      orders.push(route.request().postDataJSON())
      return route.fulfill({ json: { code: 400, message: '结束测试' } })
    }
    if (pathname.endsWith('/addresses') && route.request().method() === 'POST') {
      await route.fulfill({ json: { code: 10010003, message: '最多保存 20 个收货地址' } })
      return
    }
    const data = pathname.endsWith('/cart')
      ? [cartRow(41, '在售商品'), cartRow(42, '下架商品', false)]
      : pathname.endsWith('/addresses') ? addresses : []
    await route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await expect(page.getByText('在售商品')).toBeVisible()
  await expect(page.getByText('下架商品')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '提交订单' })).toBeDisabled()
  await page.getByRole('checkbox', { name: /继续结算其余商品/ }).check()
  await expect(page.getByRole('button', { name: '提交订单' })).toBeEnabled()

  await page.getByRole('button', { name: '管理地址' }).click()
  await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(20)
  await expect(page.getByRole('button', { name: '删除', exact: true })).toHaveCount(20)
  await page.getByRole('button', { name: '+ 新建地址' }).click()
  const submit = page.getByRole('button', { name: '提交订单' })
  await expect(submit).toBeEnabled()
  await page.getByPlaceholder('收货人', { exact: true }).fill('新收货人')
  await expect(submit).toBeDisabled()
  await page.getByPlaceholder('手机号').fill('13900000000')
  await page.getByPlaceholder(/详细地址/).fill('新地址')
  await page.getByRole('button', { name: '保存地址' }).click()
  await expect(page.getByRole('alert')).toHaveText('最多保存 20 个收货地址')
  await expect(page.getByText(/新建收货地址尚未保存/)).toBeVisible()
  await expect(page.getByPlaceholder(/详细地址/)).toHaveValue('新地址')
  await expect(submit).toBeDisabled()
  await submit.dispatchEvent('click')
  expect(orders).toHaveLength(0)
  await expect(page.getByRole('radio', { checked: true })).toHaveCount(0)
  await page.getByText('收货人 2', { exact: true }).click()
  await expect(page.getByPlaceholder(/详细地址/)).toHaveCount(0)
  await submit.click()
  await expect.poll(() => orders).toMatchObject([{
    receiverName: '收货人 2', receiverAddress: '北京市北京市朝阳区 测试地址 2',
  }])
})

test('修改数量后的订单只使用匹配该订单的购物车快照', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const requests: { clientRequestId: string; items: { quantity: number }[] }[] = []
  let cleanup: unknown
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      requests.push(request.postDataJSON())
      if (requests.length === 1) return route.abort()
      return route.fulfill({ json: requests.length === 2
        ? { code: 40010016, message: '请调整购物车数量' }
        : { code: 200, data: { orderNo: 'ORDER-UPDATED', status: 0, totalAmount: 40 } } })
    }
    if (pathname.includes('/orders/checkout/')) return route.fulfill({ json: { code: 40010001 } })
    if (pathname.endsWith('/cart-cleanup')) cleanup = request.postDataJSON()
    const quantity = requests.length >= 2 ? 2 : 1
    const data = pathname.endsWith('/cart') ? [
      { ...cartRow(41, '在售商品'), quantity, lineId: 'original-line', addedCount: quantity - 1 }
    ] : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  await page.getByRole('button', { name: '提交订单' }).click()
  await expect(page.getByText('暂未确认下单结果，请查询上次订单')).toBeVisible()
  await page.reload()
  await page.getByRole('button', { name: '重试上次提交' }).click()
  await expect(page.getByText('请调整购物车数量', { exact: false })).toBeVisible()
  await expect(page.getByRole('button', { name: '重试上次提交' })).toHaveCount(0)
  await page.reload()
  await expect(page.getByRole('button', { name: '重试上次提交' })).toHaveCount(0)
  expect(requests).toHaveLength(2)
  await page.getByRole('button', { name: '提交修改后的订单' }).click()
  await expect(page).toHaveURL(/\/payment\/ORDER-UPDATED$/)
  expect(new Set(requests.map(request => request.clientRequestId)).size).toBe(1)
  expect(requests.at(-1)?.items[0].quantity).toBe(2)
  expect(cleanup).toEqual({ lines: [{ skuId: 41, quantity: 2, lineId: 'original-line', addedCount: 1 }] })
})

test('商品不可购时刷新购物车及优惠券，确认跳过商品后才可重新下单', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const submissions: { userCouponId: string | null; items: { skuId: number; quantity: number }[] }[] = []
  let releaseCart!: () => void
  const refreshingCart = new Promise<void>(resolve => { releaseCart = resolve })
  let couponRefreshes = 0
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submissions.push(request.postDataJSON())
      return route.fulfill({ json: submissions.length === 1
        ? { code: 40010016, message: '商品不可购买' }
        : { code: 200, data: { orderNo: 'AVAILABLE-ITEMS', status: 0, totalAmount: 20 } } })
    }
    if (pathname.endsWith('/cart')) {
      if (submissions.length === 1) await refreshingCart
      const data = [cartRow(41, '可能下架的商品', !submissions.length), cartRow(42, '剩余商品')]
      return route.fulfill({ json: { code: 200, data } })
    }
    if (pathname.endsWith('/coupons/mine/summaries')) {
      if (submissions.length) couponRefreshes++
      return route.fulfill({ json: { code: 200, data: [
        { userCouponId: 'min-spend', name: '满减券', status: 0, type: 'FULL_REDUCTION', minAmount: 40, discountAmount: 5 },
      ] } })
    }
    return route.fulfill({ json: { code: 200, data: pathname.endsWith('/addresses') ? addresses : [] } })
  })

  await page.goto('/checkout')
  await page.getByLabel('优惠券').selectOption('min-spend')
  const total = page.getByText('商品应付金额').locator('..')
  await expect(total).toHaveText('商品应付金额¥35.00')
  await page.getByRole('button', { name: '提交订单', exact: true }).click()
  await expect(page.getByText('商品不可购买', { exact: false })).toBeVisible()
  await expect(total).toHaveText('商品应付金额—')
  await expect(page.getByRole('button', { name: '处理中…' })).toBeDisabled()
  releaseCart()
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await expect(total).toHaveText('商品应付金额¥20.00')
  await expect(page.getByLabel('优惠券').locator('option:checked')).toHaveText('不使用优惠券')
  await expect(submit).toBeDisabled()
  expect(couponRefreshes).toBe(1)
  expect(submissions).toHaveLength(1)
  await page.getByRole('checkbox', { name: /继续结算其余商品/ }).check()
  await submit.click()
  await expect(page).toHaveURL(/\/payment\/AVAILABLE-ITEMS$/)
  expect(submissions[1]).toMatchObject({ userCouponId: null, items: [{ skuId: 42, quantity: 1 }] })
})

for (const [code, message] of [
  [70010004, '优惠券已过期'],
  [70010005, '优惠券不可用'],
  [70010006, '优惠券已使用'],
  [70010007, '未满足最低订单金额'],
  [70010011, '订单没有该店铺的商品'],
] as const) {
  test(`${message}后重新校验优惠券和应付金额，等待再次提交`, async ({ page, baseURL }) => {
    await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
    const couponsSubmitted: (string | null)[] = []
    let cartRefreshed = false
    let couponsRefreshed = false
    const dependsOnCart = code === 70010007 || code === 70010011
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        couponsSubmitted.push(request.postDataJSON().userCouponId)
        return couponsSubmitted.length === 1
          ? route.fulfill({ status: code === 70010006 ? 400 : 200, json: { code, message } })
          : route.fulfill({ json: { code: 200, data: { orderNo: 'COUPON-REVIEWED', status: 0, totalAmount: code === 70010007 ? 8 : 20 } } })
      }
      if (pathname.endsWith('/cart')) {
        if (couponsSubmitted.length === 1) cartRefreshed = true
        const price = cartRefreshed && code === 70010007 ? 8 : 20
        const merchantId = cartRefreshed && code === 70010011 ? 12 : 11
        return route.fulfill({ json: { code: 200, data: [{ ...cartRow(41, '在售商品'), merchantId, price }] } })
      }
      if (pathname.endsWith('/coupons/mine/summaries')) {
        if (couponsSubmitted.length === 1) couponsRefreshed = true
        const status = couponsRefreshed && !dependsOnCart ? 1 : 0
        return route.fulfill({ json: { code: 200, data: [
          { userCouponId: 'store-coupon', name: '满减券', status, merchantId: 11, type: 'FULL_REDUCTION', minAmount: 10, discountAmount: 5 },
        ] } })
      }
      return route.fulfill({ json: { code: 200, data: pathname.endsWith('/addresses') ? addresses : [] } })
    })

    await page.goto('/checkout')
    const coupon = page.getByLabel('优惠券')
    const total = page.getByText('商品应付金额').locator('..')
    const submit = page.getByRole('button', { name: '提交订单', exact: true })
    await coupon.selectOption('store-coupon')
    await expect(total).toHaveText('商品应付金额¥15.00')
    await submit.click()
    await expect(page.getByText(message, { exact: false })).toBeVisible()
    await expect(submit).toBeEnabled()
    await expect(coupon.locator('option')).toHaveCount(1)
    await expect(total).toHaveText(code === 70010007 ? '商品应付金额¥8.00' : '商品应付金额¥20.00')
    expect(couponsSubmitted).toEqual(['store-coupon'])
    expect(couponsRefreshed).toBe(true)
    expect(cartRefreshed).toBe(dependsOnCart)
    await submit.click()
    await expect(page).toHaveURL(/\/payment\/COUPON-REVIEWED$/)
    expect(couponsSubmitted).toEqual(['store-coupon', null])
  })
}

test('切换账号后，迟到的结算优惠券刷新不覆盖当前账号', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-a-token', url: baseURL! },
    { name: 'username', value: 'buyer-a', url: baseURL! },
  ])
  let rejected = false
  let releaseOldCoupons!: () => void
  const oldCoupons = new Promise<void>(resolve => { releaseOldCoupons = resolve })
  const submissions: { token?: string; coupon: string }[] = []
  await page.route('**/api/v1/**', async route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    const token = request.headers().authorization
    const old = token === 'Bearer buyer-a-token'
    if (pathname.endsWith('/orders') && request.method() === 'POST') {
      submissions.push({ token, coupon: request.postDataJSON().userCouponId })
      if (old) {
        rejected = true
        return route.fulfill({ json: { code: 70010004, message: '优惠券已过期' } })
      }
      return route.fulfill({ json: { code: 200, data: { orderNo: 'CURRENT-BUYER', status: 0, totalAmount: 15 } } })
    }
    if (pathname.endsWith('/coupons/mine/summaries')) {
      if (old && rejected) await oldCoupons
      return route.fulfill({ json: { code: 200, data: [
        { userCouponId: old ? 'coupon-a' : 'coupon-b', name: old ? 'A 的优惠券' : 'B 的优惠券', status: 0, type: 'FLAT', discountAmount: 5 },
      ] } })
    }
    const data = pathname.endsWith('/cart') ? [cartRow(old ? 41 : 42, '在售商品')]
      : pathname.endsWith('/addresses') ? addresses : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/checkout')
  const coupon = page.getByLabel('优惠券')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await coupon.selectOption('coupon-a')
  const refreshing = page.waitForRequest('**/api/v1/coupons/mine/summaries')
  await submit.click()
  await refreshing
  await page.evaluate(() => {
    const app = (document.getElementById('__nuxt') as any).__vue_app__
    const auth = app.config.globalProperties.$pinia._s.get('auth')
    auth.token = 'buyer-b-token'
    auth.username = 'buyer-b'
  })
  await coupon.selectOption('coupon-b')
  const lateCoupons = page.waitForResponse(response => response.url().endsWith('/coupons/mine/summaries')
    && response.request().headers().authorization === 'Bearer buyer-a-token')
  releaseOldCoupons()
  await (await lateCoupons).finished()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  await expect(coupon).toHaveValue('coupon-b')
  await expect(page.getByText('优惠券已过期', { exact: false })).toHaveCount(0)
  await submit.click()
  await expect(page).toHaveURL(/\/payment\/CURRENT-BUYER$/)
  expect(submissions).toEqual([
    { token: 'Bearer buyer-a-token', coupon: 'coupon-a' },
    { token: 'Bearer buyer-b-token', coupon: 'coupon-b' },
  ])
})

for (const conflict of [false, true]) {
  test(`${conflict ? '冲突回查' : '创建订单'}及刷新时异常回执保留请求和购物车快照，确认后才清车`, async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'buyer-token', url: baseURL! },
      { name: 'username', value: 'buyer', url: baseURL! },
    ])
    let receipt: { orderNo: unknown; status?: unknown; totalAmount?: number } = { orderNo: {}, status: 4 }
    const posts: { clientRequestId: string }[] = []
    const lookups: string[] = []
    const cleanups: unknown[] = []
    await page.route('**/api/v1/**', route => {
      const request = route.request()
      const { pathname } = new URL(request.url())
      if (pathname.endsWith('/orders') && request.method() === 'POST') {
        posts.push(request.postDataJSON())
        if (conflict) return route.fulfill({ json: { code: 40010020 } })
        return route.fulfill({ json: { code: 200, data: receipt } })
      }
      if (pathname.includes('/orders/checkout/')) {
        lookups.push(pathname.split('/').at(-1)!)
        return route.fulfill({ json: { code: 200, data: { ...posts[0], ...receipt } } })
      }
      if (pathname.endsWith('/cart-cleanup')) cleanups.push(request.postDataJSON())
      const data = pathname.endsWith('/cart') ? [{ ...cartRow(41, '在售商品'), lineId: 'original', addedCount: 2 }]
        : pathname.endsWith('/addresses') ? addresses : []
      return route.fulfill({ json: { code: 200, data } })
    })

    await page.goto('/checkout')
    await page.getByRole('button', { name: '提交订单', exact: true }).click()
    const uncertain = page.getByText('暂未确认下单结果，请查询上次订单')
    await expect(uncertain).toBeVisible()
    const saved = () => page.evaluate(() => JSON.parse(sessionStorage.getItem('pending-checkout:buyer') || 'null'))
    const original = await saved()
    const { clientRequestId, ...payload } = posts[0]
    expect(original).toMatchObject({ id: clientRequestId, payload, cartSnapshots: [{ lines: [{ lineId: 'original' }] }] })
    const query = page.getByRole('button', { name: '查询上次订单' })
    receipt = { orderNo: ['INVALID'], status: 0 }
    await page.reload()
    await expect(uncertain).toBeVisible()
    for (receipt of [{ orderNo: '  ', status: 0 }, { orderNo: 'TEST' }, { orderNo: 'TEST', status: null },
      { orderNo: 'TEST', status: '0' }, { orderNo: 'TEST', status: 6 }]) {
      const response = page.waitForResponse('**/api/v1/orders/checkout/*')
      await query.click()
      await response
      await expect(uncertain).toBeVisible()
      await expect(page).toHaveURL(/\/checkout$/)
      expect(await saved()).toEqual(original)
      expect(cleanups).toHaveLength(0)
    }
    receipt = { orderNo: 'RECOVERED', status: 0, totalAmount: 20 }
    await query.click()
    await expect(page).toHaveURL(/\/payment\/RECOVERED$/)
    expect(posts).toHaveLength(1)
    expect(new Set(lookups)).toEqual(new Set([clientRequestId]))
    expect(cleanups).toEqual([{ lines: original.cartLines }])
  })
}

test('首次新增地址回执丢失，重查成功仍为空才能主动结束核对并保留草稿', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  let creates = 0
  let reads = 0
  let orders = 0
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/addresses')) {
      if (request.method() === 'POST') {
        creates++
        return route.abort()
      }
      if (++reads === 2) return route.fulfill({ status: 503 })
    }
    if (path.endsWith('/orders')) orders++
    return route.fulfill({ json: { code: 200, data: path.endsWith('/cart') ? [cartRow(41, '在售商品')] : [] } })
  })
  await page.goto('/checkout')
  await page.getByRole('button', { name: '+ 新建', exact: true }).click()
  const name = page.getByPlaceholder('收货人')
  await name.fill('新买家')
  await page.getByPlaceholder('手机号').fill('13800000001')
  await page.getByPlaceholder(/详细地址/).fill('一号楼')
  const save = page.getByRole('button', { name: '保存地址' })
  await save.click()
  const retry = page.getByRole('button', { name: '重试加载收货地址' })
  const finish = page.getByRole('button', { name: '结束核对并保留草稿' })
  await expect(retry).toBeEnabled()
  await expect(finish).toHaveCount(0)
  await retry.click()
  await finish.click()
  await expect(save).toBeDisabled()
  await retry.click()
  page.once('dialog', dialog => dialog.accept())
  await finish.click()
  await expect(page.getByRole('alert')).toContainText('原操作仍可能生效')
  await expect(save).toBeEnabled()
  await expect(name).toHaveValue('新买家')
  await expect(page.getByPlaceholder(/详细地址/)).toHaveValue('一号楼')
  await name.fill('修改草稿')
  await expect(page.getByRole('button', { name: '请选择收货地址' })).toBeDisabled()
  expect([creates, orders]).toEqual([1, 0])
})

test('结算金额变化须确认，刷新和异常回查保留原报价且不重复下单', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'buyer-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const posts: { clientRequestId: string }[] = []
  const lookups: string[] = []
  let amount: unknown = '15.01'
  let missing = false
  let cleanupFailed = false
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/orders')) posts.push(request.postDataJSON())
    if (path.includes('/orders/checkout/')) {
      lookups.push(path.split('/').at(-1)!)
      if (missing) return route.fulfill({ json: { code: 40010001 } })
    }
    if (path.endsWith('/cart-cleanup') && cleanupFailed) return route.fulfill({ status: 503 })
    const data = path.endsWith('/cart') ? [{ ...cartRow(41, '原商品'), price: posts.length ? 100 : 20 }]
      : path.endsWith('/addresses') ? addresses
      : path.endsWith('/coupons/mine/summaries') ? [{ userCouponId: '7', name: '测试券', status: 0, type: 'FLAT', discountAmount: 5 }]
      : path.endsWith('/orders') || path.includes('/orders/checkout/')
        ? { ...posts[0], orderNo: 'REPRICE', status: 0, totalAmount: amount } : []
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/checkout')
  await page.getByLabel('优惠券', { exact: true }).selectOption('7')
  const submit = page.getByRole('button', { name: '提交订单', exact: true })
  await submit.click()
  const confirm = page.getByRole('button', { name: '确认金额并去支付' })
  const query = page.getByRole('button', { name: '查询上次订单' })
  const details = page.getByRole('link', { name: '查看已生成的订单' })
  await expect(confirm).toBeEnabled()
  await expect(page.getByRole('alert')).toContainText('¥15.00')
  await expect(page.getByRole('alert')).toContainText('¥15.01')
  await expect(submit).toBeDisabled()
  await expect(details).toHaveAttribute('href', '/user/orders/REPRICE')
  missing = true
  await page.reload()
  await expect(query).toBeEnabled()
  await expect(page.getByRole('button', { name: '重试上次提交' })).toHaveCount(0)
  missing = false
  amount = null
  await query.click()
  await expect(page.getByText(/订单金额异常/)).toBeVisible()
  await expect(confirm).toHaveCount(0)
  await expect(details).toHaveAttribute('href', '/user/orders/REPRICE')
  amount = 16
  cleanupFailed = true
  await query.click()
  await expect(page.getByText(/购物车更新失败/)).toBeVisible()
  await expect(page.getByRole('alert')).toContainText('¥15.00')
  await expect(page.getByRole('alert')).toContainText('¥16.00')
  await expect(confirm).toHaveCount(0)
  await expect(details).toHaveAttribute('href', '/user/orders/REPRICE')
  cleanupFailed = false
  amount = 0
  await query.click()
  await expect(page.getByRole('alert')).toContainText('¥15.00')
  await expect(page.getByRole('alert')).toContainText('¥0.00')
  await confirm.click()
  await expect(page).toHaveURL('/payment/REPRICE')
  expect(posts).toHaveLength(1)
  expect(lookups).toEqual(Array(4).fill(posts[0].clientRequestId))
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('pending-checkout:buyer'))).toBeNull()
})
