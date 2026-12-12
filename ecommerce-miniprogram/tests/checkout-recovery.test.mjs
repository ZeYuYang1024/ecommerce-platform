import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { acceptedCartLines, retainCartSnapshots } from '../utils/checkoutSnapshot.js'
import { skuDisplayName } from '../utils/skuDisplay.js'

const checkout = await readFile(new URL('../pages/checkout/index.vue', import.meta.url), 'utf8')
const setup = checkout.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
const key = 'pending-checkout:buyer'
const addressKey = 'checkout-address'
const paymentUrl = '/pages/payment/index?orderNo=ORDER-1'
const productOptions = { spuId: '42', skuId: '41' }
const flush = () => new Promise(resolve => setImmediate(resolve))

function createCheckout({ storage = new Map(), options, request, navigate, cart = { fetchCart: async () => {} } }) {
  const auth = {
    token: 'first-session',
    userInfo: { userId: 'buyer' },
    get isLogin() { return Boolean(this.token) }
  }
  const navigations = []
  const lifecycle = {}
  let tokenChanged
  const page = runInNewContext(`${setup}\n({
    confirmedOrder, openConfirmedOrder, resolvePreviousOrder, retryCartCleanup, submitOrder, loadCoupons,
    couponLoading, couponError, couponsReady, checkoutWithoutCoupon, canSubmitCouponChoice,
    chooseCoupon, couponOptions, selectedCouponId, discountCents,
    address, addresses, selectAddress, goAddresses, items, pendingOrder, retryOriginal, editPending, submitError
  })`, {
    ref: value => ({ value }),
    computed: get => ({ get value() { return get() } }),
    watch(source, callback) { if (typeof source === 'function') tokenChanged = callback },
    onLoad: callback => callback(options),
    onShow: callback => { lifecycle.show = callback },
    onHide: callback => { lifecycle.hide = callback },
    onUnload() {},
    useAuthStore: () => auth,
    useCartStore: () => cart,
    isPurchasable: item => item.available !== false,
    checkoutAddressSelectionKey: () => addressKey,
    acceptedCartLines, retainCartSnapshots, skuDisplayName, request,
    uni: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key),
      navigateTo: ({ url, success }) => {
        navigations.push(url)
        lifecycle.hide()
        if (navigate) navigate(success)
        else success?.()
      }
    }
  })
  return {
    ...page, ...lifecycle, navigations,
    changeSession(token, userId) {
      auth.token = token
      auth.userInfo = { userId }
      tokenChanged()
    }
  }
}

function buyNowRequest({ url }) {
  if (url === '/api/v1/products/42') return {
    code: 200,
    data: { spu: { id: '42', status: 1 }, skus: [{ id: '41', name: '商品', price: 10 }] }
  }
  assert.equal(url, '/api/v1/users/addresses')
  return { code: 200, data: [{ id: 'address', receiverName: '买家', receiverPhone: '123', detail: '收货地址' }] }
}

test('buy-now checkout displays the selected variant when its SKU name is blank', async () => {
  const page = createCheckout({
    options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url === '/api/v1/products/42') return {
        code: 200,
        data: {
          spu: { id: '42', name: '衬衫', status: 1 },
          skus: [
            { id: 40, name: '', spec: '{"颜色":"红色"}', price: 10 },
            { id: 41, name: ' ', spec: '{"颜色":"蓝色"}', price: 10 }
          ]
        }
      }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  assert.equal(page.items.value.length, 1)
  assert.equal(page.items.value[0].skuId, 41)
  assert.equal(page.items.value[0].name, '衬衫 · 颜色：蓝色')
})

function deferredResponse() {
  let resolve
  const promise = new Promise(respond => { resolve = respond })
  return { promise, resolve }
}

async function verifyConsumedCheckout({ orderRequest, options = productOptions, productRequest = buyNowRequest }) {
  const storage = new Map()
  const receivedPost = deferredResponse()
  const releasePost = deferredResponse()
  const receivedLookup = deferredResponse()
  const orderCalls = []
  async function request(params) {
    if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
    if (!params.url.startsWith('/api/v1/orders')) return productRequest(params)
    orderCalls.push(params)
    const result = await orderRequest(params)
    if (params.method === 'POST') {
      receivedPost.resolve(result)
      await releasePost.promise
    } else {
      receivedLookup.resolve(result)
    }
    return result
  }

  const first = createCheckout({ storage, request, options })
  first.show()
  await flush()
  const submission = first.submitOrder()
  try {
    const placed = await Promise.race([receivedPost.promise, submission])
    assert.equal(placed?.code, 200, placed?.message)
    const orderNo = placed.data.orderNo
    const requestId = storage.get(key).id
    first.hide()
    const second = createCheckout({ storage, request, options })
    second.show()
    const lookup = await receivedLookup.promise
    assert.equal(lookup.code, 200, lookup.message)
    assert.equal(lookup.data.orderNo, orderNo)
    await flush()
    assert.deepEqual(second.navigations, [`/pages/payment/index?orderNo=${orderNo}`])
    assert.equal(storage.has(key), false)

    releasePost.resolve()
    await submission
    assert.deepEqual(first.navigations, [])
    assert.equal(first.pendingOrder.value, null)
    assert.equal(storage.has(key), false)

    const third = createCheckout({ storage, request, options })
    third.show()
    await flush()
    assert.deepEqual(third.navigations, [])
    assert.deepEqual(orderCalls.map(call => call.url), ['/api/v1/orders', `/api/v1/orders/checkout/${requestId}`])
  } finally {
    releasePost.resolve()
    await submission
  }
}

test('a late submit response cannot restore a checkout consumed by another page', { timeout: 3000 }, async () => {
  await verifyConsumedCheckout({
    orderRequest: async () => ({ code: 200, data: { orderNo: 'ORDER-1', status: 0 } })
  })
})

test('a hidden checkout can still save a result that it owns', async () => {
  const storage = new Map()
  const response = deferredResponse()
  const page = createCheckout({
    storage, options: productOptions,
    request: params => params.method === 'POST' ? response.promise
      : params.url.endsWith('/summaries') ? { code: 200, data: [] } : buyNowRequest(params)
  })
  page.show()
  await flush()
  const submitting = page.submitOrder()
  page.hide()
  response.resolve({ code: 200, data: { orderNo: 'ORDER-1', status: 0 } })
  await submitting
  assert.deepEqual(page.navigations, [])
  assert.equal(storage.get(key)?.orderNo, 'ORDER-1')
  const next = createCheckout({ storage, request: buyNowRequest, options: productOptions })
  next.show()
  assert.deepEqual(next.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)
})

test('a late rejection cannot delete a newer checkout revision with the same request ID', async () => {
  const storage = new Map()
  const response = deferredResponse()
  const page = createCheckout({
    storage, options: productOptions,
    request: params => params.method === 'POST' ? response.promise
      : params.url.endsWith('/summaries') ? { code: 200, data: [] } : buyNowRequest(params)
  })
  page.show()
  await flush()
  const submitting = page.submitOrder()
  const newer = { ...storage.get(key), revision: 'newer-revision' }
  storage.set(key, newer)
  response.resolve({ code: 400, message: '地址无效' })
  await submitting
  assert.equal(storage.get(key), newer)
  assert.deepEqual(page.navigations, [])
})

for (const code of [408, -1, 504]) {
  test(`checkout keeps the request and cart snapshot after an uncertain submit (${code})`, async () => {
    const storage = new Map()
    const line = { skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }
    const item = { ...line, checked: true, price: 10 }
    const orders = []
    const cleanups = []
    let posts = 0
    let lookupResult = { code: 503 }
    const page = createCheckout({
      storage,
      cart: { items: [item], checkedItems: [item], fetchCart: async () => ({ code: 200 }) },
      async request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (params.url.endsWith('/cart-cleanup')) {
          cleanups.push(structuredClone(params.data.lines))
          return { code: 200 }
        }
        if (params.url.startsWith('/api/v1/orders')) {
          orders.push(structuredClone(params))
          if (params.method !== 'POST') return lookupResult
          return ++posts === 1 ? { code } : { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
        }
        const result = buyNowRequest(params)
        return { ...result, data: [...result.data, { ...result.data[0], id: 'other', detail: '新地址' }] }
      }
    })
    page.show()
    await flush()
    await page.submitOrder()
    const saved = storage.get(key)
    assert.ok(saved?.id)
    assert.deepEqual(structuredClone(saved.cartLines), [line])
    assert.equal(page.editPending.value, false)
    assert.equal(page.retryOriginal.value, false)
    page.selectAddress('other')
    await page.submitOrder()
    await page.resolvePreviousOrder(true)
    assert.equal(posts, 1)
    assert.equal(storage.get(key), saved)
    assert.equal(page.retryOriginal.value, false)

    lookupResult = { code: 40010001 }
    await page.resolvePreviousOrder(false)
    assert.equal(page.retryOriginal.value, true)
    await page.resolvePreviousOrder(true)
    const lookupUrl = `/api/v1/orders/checkout/${saved.id}`
    assert.deepEqual(orders.map(({ url }) => url), ['/api/v1/orders', lookupUrl, lookupUrl, lookupUrl, '/api/v1/orders'])
    assert.deepEqual(orders.at(-1).data, orders[0].data)
    assert.deepEqual(cleanups, [[line]])
    assert.deepEqual(page.navigations, [paymentUrl])
    assert.equal(storage.has(key), false)
  })
}

test('a definite checkout rejection allows a corrected submission with a fresh request ID', async () => {
  const storage = new Map()
  const posts = []
  const page = createCheckout({
    storage, options: productOptions,
    async request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url === '/api/v1/orders') {
        posts.push(params.data)
        return posts.length === 1 ? { code: 400, message: '地址无效' } : { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
      }
      const result = buyNowRequest(params)
      if (params.url !== '/api/v1/users/addresses') return result
      return { ...result, data: [...result.data, { ...result.data[0], id: 'valid', detail: '有效地址' }] }
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  assert.equal(page.submitError.value, '地址无效')
  assert.equal(storage.has(key), false)

  page.selectAddress('valid')
  await page.submitOrder()
  assert.equal(posts.length, 2)
  assert.notEqual(posts[0].clientRequestId, posts[1].clientRequestId)
  assert.equal(posts[1].receiverAddress, '有效地址')
  assert.deepEqual(page.navigations, [paymentUrl])
})

test('a checkout HTTP 499 keeps the original request ID and recovers the order without another POST', async () => {
  const storage = new Map()
  const orderCalls = []
  async function request(params) {
    if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
    if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
    orderCalls.push(params)
    if (params.method === 'POST') return { code: 499 }
    return { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
  }

  const first = createCheckout({ storage, request, options: productOptions })
  first.show()
  await flush()
  await first.submitOrder()
  const requestId = orderCalls[0].data.clientRequestId
  assert.equal(storage.get(key)?.id, requestId)
  assert.equal(first.pendingOrder.value?.id, requestId)
  assert.match(first.submitError.value, /待确认|暂未确认/)
  await first.submitOrder()
  first.hide()

  const reopened = createCheckout({ storage, request, options: productOptions })
  reopened.show()
  await flush()
  assert.deepEqual(orderCalls.map(({ url }) => url), ['/api/v1/orders', `/api/v1/orders/checkout/${requestId}`])
  assert.deepEqual(reopened.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)
})

test('late cart cleanup and navigation leave a newer record for the same request intact', async () => {
  const lines = [{ skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }]
  const record = { id: 'request', revision: 'original', orderNo: 'ORDER-1', pay: true, cartLines: lines }
  const storage = new Map([[key, record]])
  const response = deferredResponse()
  const cleaning = createCheckout({ storage, request: () => response.promise })
  cleaning.show()
  const cleanup = cleaning.retryCartCleanup()

  storage.set(key, { ...record, cartLines: [] })
  let finishNavigation
  const opening = createCheckout({ storage, request: buyNowRequest, navigate: success => { finishNavigation = success } })
  opening.show()
  assert.deepEqual(opening.navigations, [paymentUrl])

  const newer = { ...record, revision: 'newer-revision' }
  storage.set(key, newer)
  finishNavigation()
  response.resolve({ code: 200 })
  await cleanup
  assert.equal(storage.get(key), newer)
  assert.deepEqual(cleaning.navigations, [])
})

const gatewayTest = {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway',
  timeout: 30000
}

async function registerGatewayBuyer() {
  let sessionToken
  async function gatewayRequest({ url, method = 'GET', data }) {
    const response = await fetch(new URL(url, 'http://127.0.0.1:8080'), {
      method,
      headers: { 'Content-Type': 'application/json', ...(sessionToken ? { Authorization: `Bearer ${sessionToken}` } : {}) },
      body: data === undefined ? undefined : JSON.stringify(data),
      signal: AbortSignal.timeout(8000)
    })
    return response.json()
  }
  const login = await gatewayRequest({
    url: '/api/v1/auth/register', method: 'POST',
    data: { username: `mp_${randomUUID().slice(0, 12)}`, password: randomUUID().slice(0, 30) }
  })
  assert.equal(login.code, 200, login.message)
  sessionToken = login.data.token
  return gatewayRequest
}

function cancelGatewayOrderAfter(t, gatewayRequest, order) {
  t.after(async () => {
    const canceled = await gatewayRequest({ url: `/api/v1/orders/${order.id}/cancel`, method: 'PUT' })
    assert.equal(canceled.code, 200, canceled.message)
  })
}

test('checkout recovery consumes a delayed order through the local gateway', gatewayTest, async t => {
  const gatewayRequest = await registerGatewayBuyer()

  await verifyConsumedCheckout({
    options: { spuId: '42', skuId: '1' },
    productRequest: params => params.url === '/api/v1/products/42'
      ? { code: 200, data: { spu: { id: '42', status: 1 }, skus: [{ id: '1', name: '商品', price: 10 }] } }
      : buyNowRequest(params),
    async orderRequest(params) {
      const result = await gatewayRequest(params)
      if (params.method === 'POST' && result.code === 200) {
        cancelGatewayOrderAfter(t, gatewayRequest, result.data)
      }
      return result
    }
  })
})

test('live checkout HTTP 408 recovers the committed order without another POST', gatewayTest, async t => {
  const gatewayRequest = await registerGatewayBuyer()
  const savedAddress = await gatewayRequest({
    url: '/api/v1/users/addresses', method: 'POST',
    data: { receiverName: '超时回归测试', receiverPhone: '13800000000', detail: '测试地址', isDefault: 1 }
  })
  assert.equal(savedAddress.code, 200, savedAddress.message)
  t.after(async () => {
    const deleted = await gatewayRequest({ url: `/api/v1/users/addresses/${savedAddress.data.id}`, method: 'DELETE' })
    assert.equal(deleted.code, 200, deleted.message)
  })

  const storage = new Map()
  const initialLoads = []
  const orderCalls = []
  let placed
  const page = createCheckout({
    storage, options: { spuId: '1', skuId: '1' },
    async request(params) {
      const response = gatewayRequest(params)
      if (!params.url.startsWith('/api/v1/orders')) {
        initialLoads.push(response)
        return response
      }
      orderCalls.push(params)
      const result = await response
      if (params.method !== 'POST') return result
      if (result.code === 200) cancelGatewayOrderAfter(t, gatewayRequest, result.data)
      placed = result
      // Simulate the timeout response seen by the page after the gateway committed the order.
      return { code: 408 }
    }
  })
  page.show()
  await Promise.all(initialLoads)
  await flush()
  assert.equal(page.address.value?.id, savedAddress.data.id)
  await page.submitOrder()
  assert.equal(placed?.code, 200, placed?.message || page.submitError.value)
  const id = orderCalls[0].data.clientRequestId
  assert.equal(storage.get(key)?.id, id)

  await page.submitOrder()
  await page.resolvePreviousOrder(false)
  assert.deepEqual(orderCalls.map(({ url }) => url), ['/api/v1/orders', `/api/v1/orders/checkout/${id}`])
  assert.deepEqual(page.navigations, [`/pages/payment/index?orderNo=${placed.data.orderNo}`])
  assert.equal(storage.has(key), false)
})

test('live checkout coupon rejection refreshes a stale coupon before the buyer resubmits', gatewayTest, async t => {
  const gatewayRequest = await registerGatewayBuyer()
  const address = await gatewayRequest({
    url: '/api/v1/users/addresses', method: 'POST',
    data: { receiverName: '优惠券回归测试', receiverPhone: '13800000000', detail: '测试地址', isDefault: 1 }
  })
  assert.equal(address.code, 200, address.message)
  t.after(async () => {
    const deleted = await gatewayRequest({ url: `/api/v1/users/addresses/${address.data.id}`, method: 'DELETE' })
    assert.equal(deleted.code, 200, deleted.message)
  })

  const reads = []
  const summaries = []
  const submissions = []
  const unavailableCouponId = '9223372036854775807'
  const page = createCheckout({
    options: { spuId: '1', skuId: '1' },
    async request(params) {
      const response = gatewayRequest(params)
      if (params.url.endsWith('/summaries')) {
        summaries.push(response)
        if (summaries.length === 1) {
          reads.push(response)
          const result = await response
          // Simulate a stale picker entry without changing shared coupon templates.
          return { ...result, data: [...result.data, {
            userCouponId: unavailableCouponId, name: '旧优惠券', status: 0, type: 'FLAT', discountAmount: 1
          }] }
        }
      }
      if (params.url !== '/api/v1/orders') {
        reads.push(response)
        return response
      }
      const result = await response
      submissions.push({ ...params.data, code: result.code })
      if (result.code === 200) cancelGatewayOrderAfter(t, gatewayRequest, result.data)
      return result
    }
  })
  page.show()
  await Promise.all(reads)
  await flush()
  assert.equal(page.address.value?.id, address.data.id)
  assert.equal(page.couponOptions.value.length, 2)
  page.chooseCoupon({ detail: { value: 1 } })
  assert.equal(page.selectedCouponId.value, unavailableCouponId)

  await page.submitOrder()
  assert.equal(summaries.length, 2)
  const summary = await summaries[1]
  assert.equal(summary.code, 200, summary.message)
  await flush()
  assert.deepEqual(submissions.map(({ userCouponId, code }) => [userCouponId, code]), [[unavailableCouponId, 70010005]])
  assert.match(page.submitError.value, /优惠券不可用/)
  assert.equal(page.selectedCouponId.value, null)
  assert.equal(page.couponOptions.value.length, 1)

  await page.submitOrder()
  assert.deepEqual(submissions.map(({ userCouponId, code }) => [userCouponId, code]), [[unavailableCouponId, 70010005], [null, 200]])
  assert.notEqual(submissions[0].clientRequestId, submissions[1].clientRequestId)
  assert.match(page.navigations[0], /^\/pages\/payment\/index\?orderNo=/)
})

test('returning from a confirmed order keeps cart cleanup available until its retry succeeds', async () => {
  const lines = [{ skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }]
  const storage = new Map([[key, { id: 'request', orderNo: 'ORDER-1', pay: true, cartLines: lines }]])
  const cleanupRequests = []
  const page = createCheckout({
    storage,
    async request({ url, data }) {
      assert.equal(url, '/api/v1/orders/no/ORDER-1/cart-cleanup')
      cleanupRequests.push(data.lines)
      if (cleanupRequests.length === 1) throw new Error('购物车服务暂不可用')
      return { code: 200 }
    }
  })

  page.show()
  assert.equal(page.navigations.length, 0)
  await page.retryCartCleanup()
  assert.equal(page.navigations.length, 0)
  page.openConfirmedOrder()
  assert.equal(page.navigations.length, 1)
  page.show()
  assert.equal(page.navigations.length, 1)
  assert.deepEqual(storage.get(key).cartLines, lines)

  await page.retryCartCleanup()
  assert.deepEqual(cleanupRequests, [lines, lines])
  assert.deepEqual(page.navigations, [paymentUrl, paymentUrl])
  assert.equal(storage.has(key), false)

  page.show()
  assert.equal(page.confirmedOrder.value.cartLines.length, 0)
  page.openConfirmedOrder()
  assert.deepEqual(page.navigations, [paymentUrl, paymentUrl, paymentUrl])
})

test('returning from payment consumes the original buy-now page and a new page can submit independently', async () => {
  const storage = new Map()
  const orderRequests = []
  let productQueries = 0
  async function request(options) {
    if (options.method === 'POST') {
      assert.equal(options.url, '/api/v1/orders')
      orderRequests.push(options.data.clientRequestId)
      return { code: 200, data: { orderNo: `ORDER-${orderRequests.length}`, status: 0 } }
    }
    if (options.url.endsWith('/summaries')) return { code: 200, data: [] }
    if (options.url.startsWith('/api/v1/products/')) productQueries++
    return buyNowRequest(options)
  }
  const first = createCheckout({ storage, request, options: productOptions })
  first.show()
  await flush()
  await first.submitOrder()
  assert.deepEqual(first.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)

  first.show()
  await flush()
  await first.submitOrder()
  assert.equal(productQueries, 1)
  assert.equal(orderRequests.length, 1)
  assert.equal(first.confirmedOrder.value?.orderNo, 'ORDER-1')
  assert.deepEqual(first.navigations, [paymentUrl])
  first.openConfirmedOrder()
  assert.deepEqual(first.navigations, [paymentUrl, paymentUrl])

  first.changeSession('second-session', 'other-buyer')
  first.show()
  await first.submitOrder()
  first.openConfirmedOrder()
  assert.equal(first.confirmedOrder.value, null)
  assert.equal(productQueries, 1)
  assert.equal(orderRequests.length, 1)
  assert.deepEqual(first.navigations, [paymentUrl, paymentUrl])

  first.changeSession('new-first-session', 'buyer')
  assert.equal(first.confirmedOrder.value?.orderNo, 'ORDER-1')

  const second = createCheckout({ storage, request, options: productOptions })
  second.show()
  await flush()
  await second.submitOrder()
  assert.equal(productQueries, 2)
  assert.equal(orderRequests.length, 2)
  assert.notEqual(orderRequests[0], orderRequests[1])
  assert.deepEqual(second.navigations, ['/pages/payment/index?orderNo=ORDER-2'])
})

test('checkout keeps the selected address after edits and selects a new address whose default changed during a timed-out save', async () => {
  const source = await readFile(new URL('../pages/address/index.vue', import.meta.url), 'utf8')
  const addressSetup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const storage = new Map()
  const selected = { id: 1, receiverName: '买家', receiverPhone: '13800000000', detail: '当前地址', isDefault: 0 }
  const alternate = { ...selected, id: 2, detail: '备用地址', isDefault: 1 }
  const creation = deferredResponse()
  const posted = deferredResponse()
  let creates = 0
  let addresses = [alternate, selected]
  async function request(options) {
    const { url, method, data } = options
    if (url.endsWith('/summaries')) return { code: 200, data: [] }
    if (url === '/api/v1/users/addresses' && !method) return { code: 200, data: addresses }
    if (method === 'PUT') {
      assert.equal(url, '/api/v1/users/addresses/2')
      const updated = { ...alternate, ...data }
      addresses = [updated, selected]
      return { code: 200, data: updated }
    }
    if (method === 'POST') {
      assert.equal(url, '/api/v1/users/addresses')
      assert.equal(data.isDefault, 1)
      creates++
      const created = { ...data, id: 3 }
      addresses = [...addresses.map(item => ({ ...item, isDefault: 0 })), created]
      posted.resolve()
      await creation.promise
      return { code: 408 }
    }
    return buyNowRequest(options)
  }
  const page = createCheckout({ storage, request, options: productOptions })
  page.show()
  await flush()
  page.selectAddress(selected.id)
  assert.equal(page.address.value.id, selected.id)

  async function openAddressPage() {
    page.goAddresses()
    assert.equal(page.navigations.at(-1), '/pages/address/index?fromCheckout=1')
    const ref = value => ({ value })
    const lifecycle = {}
    const toasts = []
    const addressPage = runInNewContext(`${addressSetup}\n({ form, editAddress, saveAddress })`, {
      ref, shallowRef: ref, computed: get => ({ get value() { return get() } }),
      token: ref('first-session'), checkoutAddressSelectionKey: () => addressKey, request,
      watch() {}, onLoad(callback) { callback({ fromCheckout: '1' }) }, onUnload() {},
      onShow(callback) { lifecycle.show = callback }, onHide(callback) { lifecycle.hide = callback },
      uni: {
        showToast: ({ title }) => toasts.push(title), pageScrollTo() {},
        setStorageSync: (key, value) => storage.set(key, value),
        navigateBack: page.show
      }
    })
    await lifecycle.show()
    return { ...addressPage, ...lifecycle, toasts }
  }

  const editor = await openAddressPage()
  editor.editAddress(alternate)
  editor.form.value.detail = '更新后的备用地址'
  await editor.saveAddress()
  await flush()
  assert.equal(page.address.value.id, selected.id)
  assert.equal(page.addresses.value.find(item => item.id === alternate.id).detail, '更新后的备用地址')

  const creator = await openAddressPage()
  const { receiverName, receiverPhone } = selected
  Object.assign(creator.form.value, { receiverName, receiverPhone, detail: '新增地址', isDefault: 1 })
  const saving = creator.saveAddress()
  await posted.promise
  creator.hide()
  addresses = addresses.map(item => ({ ...item, isDefault: Number(item.id === alternate.id) }))
  creation.resolve()
  await saving
  assert.deepEqual(creator.toasts, [])
  assert.equal(storage.has(addressKey), false)
  assert.equal(page.address.value.id, selected.id)

  await creator.show()
  await flush()
  assert.equal(creator.form.value.detail, '')
  assert.deepEqual(creator.toasts, ['保存成功'])
  assert.equal(page.address.value.id, 3)
  assert.equal(page.address.value.detail, '新增地址')
  assert.equal(page.address.value.isDefault, 0)
  assert.equal(storage.has(addressKey), false)
  await creator.show()
  await creator.saveAddress()
  assert.equal(creates, 1)
  assert.equal(creator.toasts.filter(title => title === '保存成功').length, 1)
})

test('a timed-out coupon query enables retry and requires explicit choice before submitting without a coupon', async () => {
  const couponRequests = []
  const submittedCoupons = []
  let couponResponse = { code: -1, message: '网络开小差了，请重试' }
  const request = async options => {
    if (options.url.endsWith('/summaries')) {
      couponRequests.push(options.timeout)
      return couponResponse
    }
    if (options.url === '/api/v1/orders') {
      submittedCoupons.push(options.data.userCouponId)
      return { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
    }
    return buyNowRequest(options)
  }
  const retry = createCheckout({ options: productOptions, request })
  retry.show()
  assert.equal(retry.couponLoading.value, true)
  assert.equal(retry.canSubmitCouponChoice.value, false)
  await flush()
  assert.equal(retry.couponLoading.value, false)
  assert.equal(retry.couponError.value, '网络开小差了，请重试')
  assert.equal(retry.canSubmitCouponChoice.value, false)
  couponResponse = { code: 200, data: [] }
  await retry.loadCoupons()
  assert.equal(retry.couponError.value, '')
  assert.equal(retry.couponsReady.value, true)
  assert.equal(retry.canSubmitCouponChoice.value, true)

  couponResponse = { code: -1 }
  const skip = createCheckout({ options: productOptions, request })
  skip.show()
  await flush()
  await skip.submitOrder()
  assert.equal(submittedCoupons.length, 0)
  skip.checkoutWithoutCoupon.value = true
  await skip.submitOrder()
  assert.deepEqual(submittedCoupons, [null])
  assert.deepEqual(couponRequests, [8000, 8000, 8000])
})

const expiredCoupon = { userCouponId: '41', name: '旧优惠券', status: 0, type: 'FLAT', discountAmount: 2 }
const replacementCoupon = { ...expiredCoupon, userCouponId: '42', name: '新优惠券' }

for (const [code, message] of [
  [70010004, '优惠券已过期'],
  [70010005, '优惠券不可用'],
  [70010006, '优惠券已使用'],
  [70010007, '未满足最低订单金额'],
  [70010011, '订单没有该店铺的商品']
]) {
  test(`checkout clears the rejected coupon and refreshes its options (${code})`, async () => {
    const refresh = deferredResponse()
    const posts = []
    let reads = 0
    const page = createCheckout({
      options: productOptions,
      async request(params) {
        if (params.url.endsWith('/summaries')) {
          return ++reads === 1 ? { code: 200, data: [expiredCoupon] } : refresh.promise
        }
        if (params.url === '/api/v1/orders') {
          posts.push(params.data)
          return posts.length === 1 ? { code, message } : { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
        }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    page.chooseCoupon({ detail: { value: 1 } })
    assert.equal(page.discountCents.value, 200)

    await page.submitOrder()
    assert.equal(page.submitError.value, message)
    assert.equal(page.selectedCouponId.value, null)
    assert.equal(page.discountCents.value, 0)
    assert.equal(page.canSubmitCouponChoice.value, false)
    await page.submitOrder()
    assert.deepEqual(posts.map(order => order.userCouponId), [expiredCoupon.userCouponId])

    refresh.resolve({ code: 200, data: [replacementCoupon] })
    await flush()
    assert.equal(reads, 2)
    assert.equal(page.couponOptions.value[1].id, replacementCoupon.userCouponId)
    assert.equal(page.submitError.value, message)
    await page.submitOrder()
    assert.deepEqual(posts.map(order => order.userCouponId), [expiredCoupon.userCouponId, null])
    assert.notEqual(posts[0].clientRequestId, posts[1].clientRequestId)
  })
}

test('checkout recovery keeps the original ID and requires confirmation after a saved coupon is rejected', async () => {
  const storage = new Map([[key, {
    id: 'saved-request',
    revision: 'saved-revision',
    signature: JSON.stringify(['原收件人', '13800000000', '原收货地址', expiredCoupon.userCouponId, [['41', 1]]])
  }]])
  const staleSummary = deferredResponse()
  const orderCalls = []
  let reads = 0
  const request = async params => {
    if (params.url.endsWith('/summaries')) {
      return ++reads === 1 ? staleSummary.promise : { code: 200, data: [replacementCoupon] }
    }
    if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
    orderCalls.push(params)
    if (params.method !== 'POST') return { code: 40010001 }
    if (params.data.userCouponId === expiredCoupon.userCouponId) return { code: 70010004, message: '优惠券已过期' }
    return { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
  }
  const first = createCheckout({ storage, options: productOptions, request })
  first.show()
  await flush()
  assert.equal(first.retryOriginal.value, true)
  const stalePage = createCheckout({ storage, options: productOptions, request })
  stalePage.show()
  await flush()
  assert.equal(stalePage.retryOriginal.value, true)
  await first.resolvePreviousOrder(true)
  await flush()
  assert.equal(orderCalls.at(-1).data.receiverName, '原收件人')
  assert.equal(orderCalls.at(-1).data.userCouponId, expiredCoupon.userCouponId)
  assert.equal(storage.get(key).id, 'saved-request')
  assert.equal(first.submitError.value, '优惠券已过期')
  assert.equal(first.retryOriginal.value, false)
  assert.equal(first.editPending.value, true)
  assert.equal(first.couponOptions.value[1].id, replacementCoupon.userCouponId)
  staleSummary.resolve({ code: 200, data: [expiredCoupon] })
  await flush()
  assert.equal(first.couponOptions.value[1].id, replacementCoupon.userCouponId)
  await stalePage.resolvePreviousOrder(true)
  assert.equal(stalePage.pendingOrder.value, null)
  first.hide()

  const reopened = createCheckout({ storage, options: productOptions, request })
  reopened.show()
  await flush()
  assert.equal(reopened.retryOriginal.value, false)
  assert.equal(reopened.editPending.value, true)
  assert.equal(reopened.submitError.value, '优惠券已过期')
  await reopened.resolvePreviousOrder(true)
  assert.equal(orderCalls.filter(call => call.method === 'POST').length, 1)
  reopened.chooseCoupon({ detail: { value: 1 } })
  await reopened.submitOrder()
  assert.deepEqual(orderCalls.map(call => call.url), [
    '/api/v1/orders/checkout/saved-request', '/api/v1/orders/checkout/saved-request',
    '/api/v1/orders/checkout/saved-request', '/api/v1/orders',
    '/api/v1/orders/checkout/saved-request', '/api/v1/orders'
  ])
  assert.deepEqual(orderCalls.filter(call => call.method === 'POST').map(call => call.data.clientRequestId),
    ['saved-request', 'saved-request'])
  assert.equal(orderCalls.at(-1).data.userCouponId, replacementCoupon.userCouponId)
  assert.deepEqual(reopened.navigations, [paymentUrl])
})
