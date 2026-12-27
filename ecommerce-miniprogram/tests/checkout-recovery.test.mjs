import { resolveAttempt } from '../utils/checkoutAttempt.js'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { acceptedCartLines, checkoutSignature, retainCartSnapshots } from '../utils/checkoutSnapshot.js'
import { buildCouponOptions, couponOptionLabel } from '../utils/couponDisplay.js'
import { parsePlatformTime } from '../utils/platformTime.js'
import { itemDisplayName, skuDisplayName } from '../utils/skuDisplay.js'

const checkout = await readFile(new URL('../pages/checkout/index.vue', import.meta.url), 'utf8')
const setup = checkout.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
const key = 'pending-checkout:buyer'
const addressKey = 'checkout-address'
const paymentUrl = '/pages/payment/index?orderNo=ORDER-1'
const productOptions = { spuId: '42', skuId: '41' }
const flush = () => new Promise(resolve => setImmediate(resolve))

function createCheckout({ checkoutV2Enabled = false, storage = new Map(), options, request, navigate, now = Date.now, showModal, cart = { fetchCart: async () => {} } }) {
  const auth = {
    token: 'first-session',
    logout() {
      this.token = ''
      this.userInfo = null
      tokenChanged()
    },
    userInfo: { userId: 'buyer' },
    get isLogin() { return Boolean(this.token) }
  }
  const navigations = []
  const lifecycle = {}
  const timers = new Set()
  let tokenChanged
  const watchers = new Set()
  let queued = false
  function ref(value) {
    return {
      get value() { return value },
      set value(next) {
        if (Object.is(value, next)) return
        value = next
        if (queued) return
        queued = true
        queueMicrotask(() => {
          queued = false
          for (const notify of watchers) notify()
        })
      }
    }
  }
  const page = runInNewContext(`${setup}\n({
    resolveOrder, confirmedOrder, openConfirmedOrder, amountNotice, confirmOrderAmount, resolvePreviousOrder, retryCartCleanup, submitOrder, loadCoupons,
    couponLoading, couponError, couponsReady, checkoutWithoutCoupon, canSubmitCouponChoice,
    couponOptions, openCouponPicker, cancelCouponPicker, chooseCoupon, skipCoupon, couponNotice,
    discountCents, totalCents, selectedCouponId, submitting, error,
    originalSummary, chooseAddress, showAddresses, loadCheckout, pendingAddressId,
    address, addresses, selectAddress, goAddresses, items, pendingOrder, retryOriginal, editPending, submitError
  })`, {
    resolveAttempt, checkoutV2Enabled, ref,
    computed: get => ({ get value() { return get() } }),
    watch(source, callback) {
      if (typeof source === 'function') tokenChanged = callback
      else watchers.add(() => callback(Array.isArray(source) ? source.map(item => item.value) : source.value))
    },
    onLoad: callback => callback(options),
    onShow: callback => { lifecycle.show = callback },
    onHide: callback => { lifecycle.hide = callback },
    onUnload: callback => { lifecycle.unload = callback },
    parsePlatformTime, Date: { now },
    setTimeout(callback, delay) {
      const timer = { delay, fire() { timers.delete(timer); callback() } }
      timers.add(timer)
      return timer
    },
    clearTimeout(timer) { timers.delete(timer) },
    useAuthStore: () => auth,
    useCartStore: () => cart,
    isPurchasable: item => item.available !== false,
    checkoutAddressSelectionKey: () => auth.userInfo.userId === 'buyer' ? addressKey : addressKey + ':' + auth.userInfo.userId,
    acceptedCartLines, checkoutSignature, retainCartSnapshots, buildCouponOptions, couponOptionLabel, skuDisplayName, request,
    uni: {
      showModal,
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
    ...page, ...lifecycle, auth, navigations, timers,
    selectCoupon(value) {
      page.openCouponPicker()
      page.chooseCoupon({ detail: { value } })
    },
    changeSession(token, userId) {
      auth.token = token
      auth.userInfo = { userId }
      tokenChanged()
    }
  }
}

async function createCheckoutApi(send) {
  const api = (await readFile(new URL('../utils/api.js', import.meta.url), 'utf8'))
    .replace(/^import .+$|^export default .+$/gm, '').replace(/^export /gm, '')
    .replace('import.meta.env.VITE_API_BASE_URL', 'undefined')
  return runInNewContext(`${api}\nrequest`, {
    token: { value: 'first-session' }, sessionVersion: 0, uni: { request: send }
  })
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

test('checkout distinguishes duplicate SKU names in saved cart rows', () => {
  const items = [{ name: '衬衫', skuId: '41' }, { name: '衬衫', skuId: '42' }]
  const expression = checkout.match(/\{\{ (itemDisplayName\(item, items\)) \}\}/)?.[1]
  assert.ok(expression)
  const names = items.map(item => runInNewContext(expression, { itemDisplayName, item, items }))
  assert.deepEqual(names, ['衬衫（41）', '衬衫（42）'])
})

test('buy-now checkout uses the full SKU ID to distinguish duplicate variants', async () => {
  const ids = ['9007199254740992', '9007199254740993']
  for (const skuId of ids) {
    const page = createCheckout({
      options: { ...productOptions, skuId },
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (params.url === '/api/v1/products/42') return {
          code: 200, data: {
            spu: { id: '42', name: '衬衫', status: 1 },
            skus: ids.map(id => ({ id, name: '标准款', spec: '{"颜色":"蓝色"}', price: 10 }))
          }
        }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    assert.equal(page.items.value[0].skuId, skuId)
    assert.equal(page.items.value[0].name, `衬衫 · 标准款 · 颜色：蓝色（${skuId}）`)
  }
})

function deferredResponse() {
  let resolve
  const promise = new Promise(respond => { resolve = respond })
  return { promise, resolve }
}

const coupon = { userCouponId: '9007199254740993', name: '店铺券', merchantId: 11, status: 0,
  type: 'FULL_REDUCTION', minAmount: 10, discountAmount: 5 }
const alternate = { id: 'other', receiverName: '收件人', receiverPhone: '456', detail: '新地址' }

test('checkout checks the 256-character address including separators before saving or posting', async () => {
  const storage = new Map()
  const posts = []
  const valid = { ...alternate, province: '省', city: '市', district: '区', detail: '𠮷'.repeat(250) }
  const tooLong = { ...valid, id: 'long', detail: valid.detail + '号' }
  const page = createCheckout({
    storage, options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url.endsWith('/addresses')) return { code: 200, data: [tooLong, valid] }
      if (params.method === 'POST') {
        posts.push(params.data)
        return { code: 408 }
      }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  assert.match(page.submitError.value, /256/)
  assert.equal(storage.has(key), false)
  assert.equal(posts.length, 0)
  page.selectAddress(valid.id)
  await page.submitOrder()
  assert.equal(posts.length, 1)
  assert.equal(posts[0].receiverAddress, '省 市 区 ' + valid.detail)
})

test('checkout looks up an overlong pending address and reuses the request ID only with corrected data', async () => {
  const saved = { id: 'original', payload: { receiverAddress: '路'.repeat(257), items: [{ skuId: '41', quantity: 1 }] } }
  const storage = new Map([[key, saved]])
  const posts = []
  const page = createCheckout({
    storage, options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url.endsWith('/original')) return { code: 40010001 }
      if (params.method === 'POST') {
        posts.push(params.data)
        return { code: 408 }
      }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  assert.match(page.submitError.value, /256/)
  assert.equal(page.retryOriginal.value, false)
  assert.equal(page.editPending.value, true)
  await page.resolvePreviousOrder(true)
  assert.equal(posts.length, 0)
  assert.equal(storage.get(key), saved)
  await page.submitOrder()
  assert.equal(posts.length, 1)
  assert.equal(posts[0].clientRequestId, saved.id)
  assert.equal(posts[0].receiverAddress, '收货地址')
})

test('checkout locks all address actions during a delayed POST and unlocks after rejection', async () => {
  const response = deferredResponse()
  const posts = []
  const page = createCheckout({
    options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.method === 'POST') {
        posts.push(params.data)
        return response.promise
      }
      const result = buyNowRequest(params)
      if (params.url.endsWith('/addresses')) result.data.push(alternate)
      return result
    }
  })
  page.show()
  await flush()
  page.chooseAddress()
  const submission = page.submitOrder()
  page.chooseAddress()
  assert.equal(page.showAddresses.value, true)
  page.selectAddress(alternate.id)
  page.goAddresses()
  assert.equal(page.address.value.detail, posts[0].receiverAddress)
  assert.equal(page.address.value.id, 'address')
  assert.deepEqual(page.navigations, [])
  response.resolve({ code: 400 })
  await submission
  page.selectAddress(alternate.id)
  assert.equal(page.address.value.id, alternate.id)
  assert.equal(page.showAddresses.value, false)
  page.goAddresses()
  assert.deepEqual(page.navigations, ['/pages/address/index?fromCheckout=1'])
  for (const action of ['chooseAddress', 'selectAddress\\(item.id\\)', 'goAddresses']) {
    assert.match(checkout, new RegExp(`<button[^>]*:disabled="submitting"[^>]*@click="${action}"`))
  }
})

test('legacy signature recovery shows the actual retry and honors a returned address during lookup', async () => {
  const lookup = deferredResponse()
  const payload = {
    receiverName: '买家', receiverPhone: '123', receiverAddress: '收货地址', userCouponId: coupon.userCouponId,
    items: [{ skuId: '41', quantity: 2 }, { skuId: '42', quantity: 1 }]
  }
  const saved = { id: 'original', signature: checkoutSignature(payload), cartLines: [{ skuId: '41', quantity: 2 }] }
  const storage = new Map([[key, saved], [addressKey, alternate.id]])
  const items = [{ skuId: 41, quantity: 1, merchantId: 11, price: 20 }]
  const posts = []
  const page = createCheckout({
    storage, cart: { items, checkedItems: items, fetchCart: async () => ({ code: 200 }) },
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [coupon] }
      if (params.url.endsWith('/original')) return lookup.promise
      if (params.method === 'POST') {
        posts.push(structuredClone(params.data))
        return { code: 408 }
      }
      const result = buyNowRequest(params)
      result.data.push(alternate)
      return result
    }
  })
  page.show()
  await flush()
  assert.equal(page.submitting.value, true)
  assert.equal(page.address.value.id, alternate.id)
  assert.equal(storage.has(addressKey), false)
  lookup.resolve({ code: 40010001 })
  await flush()
  assert.equal(page.retryOriginal.value, true)
  assert.deepEqual(structuredClone(page.originalSummary.value), {
    recipient: '买家 123 收货地址', products: 'SKU 41 × 2、SKU 42 × 1',
    coupon: '优惠券 #' + coupon.userCouponId, difference: '收货信息、商品或数量、优惠券与当前选择不同'
  })
  page.selectAddress('address')
  page.selectCoupon(1)
  page.items.value = [{ skuId: 42, quantity: 1 }, { skuId: 41, quantity: 2, merchantId: 11, price: 20 }]
  assert.equal(page.originalSummary.value.difference, '')
  page.selectAddress(alternate.id)
  assert.equal(page.originalSummary.value.difference, '收货信息与当前选择不同')
  await page.resolvePreviousOrder(true)
  assert.deepEqual(posts, [{ ...payload, clientRequestId: saved.id }])
  assert.equal(storage.get(key), saved)
  assert.match(checkout, /重试将使用以上内容/)
})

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
    if (Number(lookup.data.totalAmount) !== 10) {
      assert.deepEqual(second.navigations, [])
      assert.match(second.amountNotice.value, /提交时 ¥10.00/)
      second.confirmOrderAmount()
    }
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
    orderRequest: async () => ({ code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } })
  })
})

test('malformed checkout receipts keep the original request and cart until a valid lookup', async () => {
  const invalid = [
    ...[{}, ['ORDER-1'], 123, true, '  ', ' [object Object] '].map(orderNo => ({ orderNo, status: 0 })),
    ...[undefined, null, false, [], '', '  ', '0.0', -1, 1.5, 6].map(status => ({ orderNo: 'ORDER-1', status }))
  ]
  for (const receipt of invalid) {
    const storage = new Map()
    const line = { skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }
    const item = { ...line, price: 10 }
    const calls = []
    let result = receipt
    const page = createCheckout({
      storage, cart: { items: [item], checkedItems: [item], fetchCart: async () => ({ code: 200 }) },
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
        calls.push(params)
        return { code: 200, data: result }
      }
    })
    page.show()
    await flush()
    await page.submitOrder()
    const saved = storage.get(key)
    assert.equal(saved?.id, calls[0].data.clientRequestId)
    assert.deepEqual(structuredClone(saved.cartSnapshots[0].lines), [line])
    await page.submitOrder()
    await page.resolvePreviousOrder(true)
    assert.equal(storage.get(key), saved)
    assert.equal(page.pendingOrder.value.id, saved.id)
    assert.equal(page.confirmedOrder.value, null)
    assert.match(page.submitError.value, /暂未确认/)
    assert.deepEqual(page.navigations, [])
    const lookup = '/api/v1/orders/checkout/' + saved.id
    assert.deepEqual(calls.map(call => call.url), ['/api/v1/orders', lookup])

    result = { ...saved.payload, orderNo: 'ORDER-1', status: '0', totalAmount: 10 }
    await page.resolvePreviousOrder(false)
    assert.deepEqual(calls.slice(2).map(call => call.url), [lookup, '/api/v1/orders/no/ORDER-1/cart-cleanup'])
    assert.deepEqual(structuredClone(calls.at(-1).data.lines), [line])
    assert.deepEqual(page.navigations, [paymentUrl])
    assert.equal(storage.has(key), false)
  }
})

test('invalid saved confirmations are checked by request ID before opening the order', async () => {
  for (const fields of [{ orderNo: {} }, { orderNo: ['ORDER-1'] }, { orderNo: 42 }, { orderNo: '  ' },
    { orderNo: '[object Object]' }, { status: true }, { pay: 'false' }]) {
    const saved = { id: 'original', orderNo: 'ORDER-1', pay: true, ...fields }
    const storage = new Map([[key, saved]])
    const queries = []
    let status = null
    const page = createCheckout({
      storage, options: productOptions,
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
        queries.push(params.url)
        return { code: 200, data: { orderNo: 'ORDER-2', status } }
      }
    })
    page.show()
    await flush()
    assert.deepEqual(page.navigations, [])
    assert.equal(storage.get(key), saved)
    assert.equal(page.pendingOrder.value.id, 'original')
    status = 1
    await page.resolvePreviousOrder(false)
    assert.deepEqual(queries, Array(2).fill('/api/v1/orders/checkout/original'))
    assert.deepEqual(page.navigations, ['/pages/order-detail/index?orderNo=ORDER-2'])
    assert.equal(storage.has(key), false)
  }
})

test('repairing a legacy confirmation retains the selected cart lines and amount review', async () => {
  const cartLines = [{ skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }]
  const saved = {
    id: 'original', orderNo: '[object Object]', pay: true, cartLines,
    amountReview: { expectedCents: 900, actualCents: 1000 }
  }
  const storage = new Map([[key, saved]])
  const cleanups = []
  const page = createCheckout({
    storage, options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url.endsWith('/checkout/original')) {
        return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
      }
      if (params.method === 'POST') {
        cleanups.push([params.url, params.data.lines])
        return { code: 200 }
      }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  assert.deepEqual(cleanups, [['/api/v1/orders/no/ORDER-1/cart-cleanup', cartLines]])
  assert.deepEqual(page.navigations, [])
  assert.match(page.amountNotice.value, /¥9\.00.*¥10\.00/)
  page.confirmOrderAmount()
  assert.deepEqual(page.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)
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
  response.resolve({ code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } })
  await submitting
  assert.deepEqual(page.navigations, [])
  assert.equal(storage.get(key)?.orderNo, 'ORDER-1')
  const next = createCheckout({ storage, request: buyNowRequest, options: productOptions })
  next.show()
  assert.deepEqual(next.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)
})

test('a retry lookup returning after hide and show cannot place an order in the new view', async () => {
  const saved = { id: 'retry', payload: {
    receiverName: '买家', receiverPhone: '123', receiverAddress: '收货地址', items: [{ skuId: '41', quantity: 1 }]
  } }
  const storage = new Map([[key, saved]])
  const lookup = deferredResponse()
  let queries = 0
  const posts = []
  const page = createCheckout({
    storage, options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url.endsWith('/retry')) return ++queries === 2 ? lookup.promise : { code: 40010001 }
      if (params.method === 'POST') {
        posts.push(params.data)
        return { code: 408 }
      }
      if (queries > 2 && params.url.endsWith('/addresses')) return { code: 200, data: [alternate] }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  const retry = page.resolvePreviousOrder(true)
  page.hide()
  page.show()
  lookup.resolve({ code: 40010001 })
  await retry
  await flush()
  assert.deepEqual(posts, [])
  assert.equal(page.address.value.id, alternate.id)
  assert.equal(page.retryOriginal.value, true)
  assert.equal(storage.get(key), saved)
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

function blockStorageRead(storage, blockedKey) {
  storage.get = name => {
    if (name === blockedKey) throw new Error('storage unavailable')
    return Map.prototype.get.call(storage, name)
  }
}

for (const blockedKey of [key, 'pending-checkout']) {
  test(`checkout stops on an unreadable ${blockedKey} and checks for a newer order on retry`, async () => {
    const storage = new Map()
    const calls = []
    const page = createCheckout({
      storage, options: productOptions,
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
        calls.push(params.url)
        return { code: 503 }
      }
    })
    page.show()
    await flush()
    blockStorageRead(storage, blockedKey)
    await page.submitOrder()
    assert.match(page.submitError.value, /读取.*重试/)
    assert.equal(page.submitting.value, false)
    assert.equal(storage.size, 0)
    assert.deepEqual(calls, [])

    delete storage.get
    const newer = { id: 'another-page' }
    storage.set(key, newer)
    await page.submitOrder()
    assert.equal(storage.get(key), newer)
    assert.equal(page.pendingOrder.value, newer)
    assert.deepEqual(calls, ['/api/v1/orders/checkout/another-page'])
  })
}

test('failed ownership reads preserve the pending checkout and a replacement revision on recovery', async () => {
  const storage = new Map()
  const calls = []
  const page = createCheckout({
    storage, options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
      calls.push(params.url)
      blockStorageRead(storage, key)
      return { code: 400 }
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  const saved = page.pendingOrder.value
  assert.ok(saved?.id)
  assert.match(page.submitError.value, /读取.*重试/)
  await page.resolvePreviousOrder(false)
  assert.equal(page.submitting.value, false)
  assert.equal(page.pendingOrder.value, saved)
  assert.match(page.submitError.value, /读取.*重试/)
  delete storage.get
  assert.equal(storage.get(key), saved)
  const newer = { ...saved, revision: 'another-page' }
  storage.set(key, newer)
  await page.resolvePreviousOrder(true)
  assert.equal(storage.get(key), newer)
  assert.equal(page.pendingOrder.value, null)
  assert.deepEqual(calls, ['/api/v1/orders'])
})

test('a failed ownership read after navigation preserves the confirmation and unlocks reopening', () => {
  const saved = { id: 'request', orderNo: 'ORDER-1', pay: true }
  const storage = new Map([[key, saved]])
  let finish
  const page = createCheckout({ storage, navigate: success => { finish = success } })
  page.show()
  blockStorageRead(storage, key)
  finish()
  assert.match(page.submitError.value, /读取.*重试/)
  delete storage.get
  assert.equal(storage.get(key), saved)
  page.show()
  page.openConfirmedOrder()
  assert.deepEqual(page.navigations, [paymentUrl, paymentUrl])
  finish()
  assert.equal(storage.has(key), false)
})

for (const receipt of [
  { code: 408 }, { code: -1 }, { code: 504 }, { code: 400, uncertain: true },
  { code: '408' }, { code: '499' }, { code: '70010005' }, { code: [400] },
  { code: 400.5 }, { code: Number.MAX_SAFE_INTEGER + 1 }
]) {
  test(`checkout keeps the request and cart snapshot after an uncertain submit (${JSON.stringify(receipt)})`, async () => {
    const storage = new Map()
    const line = { skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }
    const item = { ...line, checked: true, price: 10 }
    const orders = []
    const cleanups = []
    let posts = 0
    let lookupResult = { code: 503 }
    const uncertainPost = await createCheckoutApi(({ success }) => success({ statusCode: 200, data: receipt }))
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
          return ++posts === 1 ? uncertainPost(params) : { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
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
    assert.equal(saved.id, orders[0].data.clientRequestId)
    assert.equal(saved.payload.receiverAddress, '收货地址')
    assert.deepEqual(structuredClone(saved.cartSnapshots[0].lines), [line])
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
        return posts.length === 1 ? { code: 400, message: '地址无效' } : { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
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
    return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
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
  page.selectCoupon(1)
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

test('empty HTTP 200 cleanup keeps the confirmed checkout until an explicit success without data', async () => {
  const storage = new Map()
  const line = { skuId: '41', quantity: 2, lineId: 'line-41', addedCount: 3 }
  const item = { ...line, price: 10 }
  const cart = { items: [item], checkedItems: [item], fetchCart: async () => ({ code: 200 }) }
  const orders = []
  const cleanups = []
  const receipts = ['', { code: '200' }, { code: 200, data: null }]
  const request = await createCheckoutApi(({ url, data, success }) => {
    const path = new URL(url).pathname
    if (path === '/api/v1/orders') {
      orders.push(data.clientRequestId)
      return success({ statusCode: 200, data: { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 20 } } })
    }
    if (path === '/api/v1/orders/no/ORDER-1/cart-cleanup') {
      cleanups.push(data.lines)
      return success({ statusCode: 200, data: receipts.shift() })
    }
    success({ statusCode: 200, data: path.endsWith('/summaries') ? { code: 200, data: [] } : buyNowRequest({ url: path }) })
  })
  const page = createCheckout({ storage, cart, request })
  page.show()
  await flush()
  await page.submitOrder()
  assert.deepEqual(page.navigations, [])
  assert.match(page.submitError.value, /购物车更新失败/)
  const saved = storage.get(key)
  assert.equal(saved.id, orders[0])
  assert.equal(saved.orderNo, 'ORDER-1')
  assert.deepEqual(structuredClone(saved.cartLines), [line])
  await page.submitOrder()
  page.unload()

  const reopened = createCheckout({ storage, cart, request })
  reopened.show()
  await reopened.retryCartCleanup()
  assert.equal(storage.get(key), saved)
  assert.deepEqual(reopened.navigations, [])
  await reopened.submitOrder()
  await reopened.retryCartCleanup()
  assert.deepEqual(orders, [saved.id])
  assert.deepEqual(structuredClone(cleanups), [[line], [line], [line]])
  assert.deepEqual(reopened.navigations, [paymentUrl])
  assert.equal(storage.has(key), false)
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
      return { code: 200, data: { orderNo: `ORDER-${orderRequests.length}`, status: 0, totalAmount: 10 } }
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

for (const operation of ['get', 'delete']) {
  test(`checkout blocks the old address until selection storage recovers from a failed ${operation}`, async () => {
    const storage = new Map()
    const posts = []
    const page = createCheckout({
      storage, options: productOptions,
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (params.method === 'POST') {
          posts.push(params.data.receiverAddress)
          return { code: 408 }
        }
        const result = buyNowRequest(params)
        if (params.url.endsWith('/addresses')) result.data.push(alternate)
        return result
      }
    })
    page.show()
    await flush()
    assert.equal(page.address.value.id, 'address')
    page.goAddresses()
    storage.set(addressKey, alternate.id)
    storage[operation] = key => {
      if (key === addressKey) throw new Error('storage unavailable')
      return Map.prototype[operation].call(storage, key)
    }
    page.show()
    await flush()
    assert.equal(page.address.value, undefined)
    assert.match(page.error.value, /地址.*重试/)
    await page.submitOrder()
    assert.deepEqual(posts, [])
    delete storage[operation]
    assert.equal(storage.get(addressKey), alternate.id)
    await page.loadCheckout()
    assert.equal(storage.has(addressKey), false)
    assert.equal(page.address.value.id, alternate.id)
    await page.submitOrder()
    assert.deepEqual(posts, [alternate.detail])
  })
}

for (const manual of [false, true]) {
  test(`checkout waits for a missing new address until ${manual ? 'explicit selection' : 'refresh'}`, async () => {
    const first = { ...alternate, id: 1, detail: '原地址' }
    const second = { ...alternate, id: 2, detail: '默认地址', isDefault: 1 }
    const storage = new Map()
    const posts = []
    let addresses = [first, second]
    const page = createCheckout({
      storage, options: productOptions,
      request(params) {
        if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
        if (params.url.endsWith('/addresses')) return { code: 200, data: addresses }
        if (params.method === 'POST') {
          posts.push(params.data)
          return { code: 408 }
        }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    page.selectAddress(first.id)
    page.hide()
    storage.set(addressKey, '3')
    page.show()
    await flush()
    assert.equal(page.address.value, undefined)
    assert.equal(page.pendingAddressId.value, '3')
    assert.equal(storage.get(addressKey), '3')
    await page.submitOrder()
    assert.equal(posts.length, 0)
    assert.equal(storage.has(key), false)
    page.changeSession('other-session', 'other')
    await flush()
    assert.equal(page.address.value.id, 2)
    assert.equal(storage.get(addressKey), '3')
    page.changeSession('back', 'buyer')
    await flush()
    assert.equal(page.address.value, undefined)
    if (manual) page.selectAddress(first.id)
    else {
      addresses = [...addresses, { ...alternate, id: 3 }]
      await page.loadCheckout()
    }
    assert.equal(storage.has(addressKey), false)
    assert.equal(page.address.value.id, manual ? 1 : 3)
    await page.submitOrder()
    assert.deepEqual(posts.map(post => post.receiverAddress), [manual ? first.detail : alternate.detail])
  })
}

for (const [scenario, receipt] of [['timeout', { code: 408 }], ['success without ID', { code: 200 }]]) {
  test(`checkout preserves selection on edit and finds the new address despite a changed default (${scenario})`,
    () => verifyCheckoutAddressRecovery(receipt))
}

async function verifyCheckoutAddressRecovery(receipt) {
  const source = await readFile(new URL('../pages/address/index.vue', import.meta.url), 'utf8')
  const addressSetup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const storage = new Map()
  const selected = { id: 1, receiverName: '买家', receiverPhone: '13800000000', detail: '当前地址', isDefault: 0 }
  const alternate = { ...selected, id: 2, detail: '备用地址', isDefault: 1 }
  const creation = deferredResponse()
  const posted = deferredResponse()
  let creates = 0
  let defaultChanges = 0
  let addresses = [alternate, selected]
  async function request(options) {
    const { url, method, data } = options
    if (url.endsWith('/summaries')) return { code: 200, data: [] }
    if (url === '/api/v1/users/addresses' && !method) return { code: 200, data: addresses }
    if (url === '/api/v1/users/addresses/1/default' && method === 'PUT') {
      defaultChanges++
      addresses = addresses.map(item => ({ ...item, isDefault: Number(item.id === selected.id) }))
      return { code: 408 }
    }
    if (method === 'PUT') {
      assert.equal(url, '/api/v1/users/addresses/2')
      assert.equal(Object.hasOwn(data, 'isDefault'), false)
      const updated = { ...addresses.find(item => item.id === alternate.id), ...data }
      addresses = addresses.map(item => item.id === alternate.id ? updated : item)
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
      return receipt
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
    const addressPage = runInNewContext(`${addressSetup}\n({ form, editAddress, saveAddress, setDefault })`, {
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
  await editor.setDefault(selected)
  assert.equal(defaultChanges, 1)
  assert.equal(editor.form.value.isDefault, 0)
  assert.equal(editor.form.value.detail, '更新后的备用地址')
  assert.equal(storage.has(addressKey), false)
  // Another device changes the default again before the detail edit is saved.
  addresses = [alternate, selected]
  await editor.saveAddress()
  await flush()
  assert.equal(page.address.value.id, selected.id)
  assert.equal(page.address.value.isDefault, 0)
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
}

const expiry = Date.parse('2026-06-01T02:00:00Z')
const timedCoupon = { ...coupon, merchantId: null, endTime: '2026-06-01 10:00:00' }

function timedCheckout({ coupons = [timedCoupon], ...options } = {}) {
  let now = expiry - 1000
  const posts = []
  const storage = new Map()
  const page = createCheckout({
    storage, options: productOptions, now: () => now,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [...coupons] }
      if (params.url.includes('/orders/checkout/')) return { code: 40010001 }
      if (params.url === '/api/v1/orders') {
        posts.push(params.data)
        return { code: 408 }
      }
      return buyNowRequest(params)
    },
    ...options
  })
  return { ...page, storage, posts, setNow(value) { now = value } }
}

for (const first of ['product', 'coupon']) {
  for (const change of ['below minimum', 'merchant removed', 'still eligible']) {
    test(`checkout rechecks coupon after both refreshes (${first} first, ${change})`, async () => {
      const product = deferredResponse()
      const summaries = deferredResponse()
      let refreshing = false
      const page = timedCheckout({
        request(params) {
          if (params.url.endsWith('/summaries')) return refreshing ? summaries.promise : { code: 200, data: [coupon] }
          if (params.url.endsWith('/products/42') && refreshing) return product.promise
          const result = buyNowRequest(params)
          if (result.data.spu) result.data.spu.merchantId = 11
          return result
        }
      })
      page.show()
      await flush()
      page.selectCoupon(1)
      assert.equal(page.discountCents.value, 500)
      page.hide()
      refreshing = true
      page.show()
      const finish = {
        product: () => product.resolve({ code: 200, data: {
          spu: { id: '42', status: 1, merchantId: change === 'below minimum' ? 11 : 12 },
          skus: [{ id: '41', price: change === 'below minimum' ? 9 : 10 }]
        } }),
        coupon: () => summaries.resolve({ code: 200, data: [change === 'still eligible' ? { ...coupon, merchantId: 12 } : coupon] })
      }
      finish[first]()
      await flush()
      assert.equal(page.selectedCouponId.value, coupon.userCouponId)
      assert.equal(page.couponNotice.value, '')
      finish[first === 'product' ? 'coupon' : 'product']()
      await flush()
      if (change === 'still eligible') {
        assert.equal(page.selectedCouponId.value, coupon.userCouponId)
        assert.equal(page.discountCents.value, 500)
        assert.equal(page.couponNotice.value, '')
      } else {
        assert.equal(page.selectedCouponId.value, null)
        assert.equal(page.discountCents.value, 0)
        assert.match(page.couponNotice.value, /确认.*金额/)
      }
    })
  }
}

test('checkout checks the coupon minimum before submitting even before watchers run', async () => {
  const page = timedCheckout()
  page.show()
  await flush()
  page.selectCoupon(1)
  page.items.value = [{ ...page.items.value[0], price: 9 }]
  await page.submitOrder()
  assert.equal(page.posts.length, 0)
  assert.equal(page.storage.has(key), false)
  assert.match(page.couponNotice.value, /确认.*金额/)
  await page.submitOrder()
  assert.deepEqual(page.posts.map(post => post.userCouponId), [null])
})

test('checkout distinguishes duplicate coupon labels by exact expiry then full user coupon ID', async () => {
  const secondId = '9007199254740995'
  const page = timedCheckout({ coupons: [
    timedCoupon,
    { ...timedCoupon, userCouponId: secondId },
    { ...timedCoupon, userCouponId: '3', endTime: '2026-06-01T10:00:01' },
    { ...timedCoupon, userCouponId: '4', endTime: null },
    { ...timedCoupon, userCouponId: '5', name: '独立券' }
  ] })
  page.show()
  await flush()
  const base = '店铺券 · ¥5 · 满10可用 · 平台券'
  assert.deepEqual(Array.from(page.couponOptions.value, option => option.label), [
    '不使用优惠券',
    base + ' · 有效期至 2026-06-01 10:00:00 · #' + timedCoupon.userCouponId,
    base + ' · 有效期至 2026-06-01 10:00:00 · #' + secondId,
    base + ' · 有效期至 2026-06-01 10:00:01',
    base + ' · 长期有效',
    '独立券 · ¥5 · 满10可用 · 平台券'
  ])
  page.selectCoupon('2')
  await page.submitOrder()
  assert.deepEqual(page.posts.map(post => post.userCouponId), [secondId])
})

test('checkout uses the original picker ID when a preceding coupon expires before change', async () => {
  assert.match(checkout, /<picker [^>]+@change="chooseCoupon"[^>]+@cancel="cancelCouponPicker">\s*<view [^>]+@tap="openCouponPicker"/)
  const second = { ...timedCoupon, userCouponId: '9007199254740992', endTime: null }
  const third = { ...second, userCouponId: '3', discountAmount: 1 }
  const page = timedCheckout({ coupons: [timedCoupon, second, third] })
  page.show()
  await flush()
  page.openCouponPicker()
  page.setNow(expiry)
  Array.from(page.timers)[0].fire()
  assert.equal(page.couponOptions.value[2].id, third.userCouponId)
  page.chooseCoupon({ detail: { value: '2' } })
  assert.equal(page.discountCents.value, 500)
  await page.submitOrder()
  assert.deepEqual(page.posts.map(post => post.userCouponId), [second.userCouponId])
})

test('checkout rejects an expired picker choice instead of applying its successor', async () => {
  const page = timedCheckout({ coupons: [timedCoupon, { ...timedCoupon, userCouponId: 'next', endTime: null }] })
  page.show()
  await flush()
  page.openCouponPicker()
  page.setNow(expiry)
  page.chooseCoupon({ detail: { value: 1 } })
  assert.equal(page.selectedCouponId.value, null)
  assert.match(page.couponNotice.value, /确认.*金额/)
  page.selectCoupon(1)
  assert.equal(page.selectedCouponId.value, 'next')
  assert.equal(page.couponNotice.value, '')
})

for (const action of ['refresh', 'cancel', 'hide', 'switch buyer']) {
  test(`checkout ignores a delayed coupon change after ${action}`, async () => {
    const coupons = [timedCoupon, { ...timedCoupon, userCouponId: 'other', endTime: null }]
    const page = timedCheckout({ coupons })
    page.show()
    await flush()
    page.openCouponPicker()
    if (action !== 'cancel') coupons.reverse()
    if (action === 'refresh') await page.loadCoupons()
    if (action === 'cancel') page.cancelCouponPicker()
    if (action === 'hide') {
      page.hide()
      page.show()
    }
    if (action === 'switch buyer') page.changeSession('second-session', 'second')
    await flush()
    page.chooseCoupon({ detail: { value: 1 } })
    assert.equal(page.selectedCouponId.value, null)
    if (action === 'refresh') assert.match(page.couponNotice.value, /确认.*金额/)
    page.selectCoupon(1)
    assert.equal(page.selectedCouponId.value, action === 'cancel' ? timedCoupon.userCouponId : 'other')
  })
}

test('checkout expires coupons at platform time, updates the amount and schedules only the next deadline', async () => {
  const page = timedCheckout({ coupons: [
    { ...timedCoupon, userCouponId: 'expired', endTime: '2026-06-01T01:59:59Z' },
    timedCoupon,
    { ...timedCoupon, userCouponId: 'later', endTime: '2026-06-01T10:00:03+08:00' },
    { ...timedCoupon, userCouponId: 'forever', endTime: null }
  ] })
  page.show()
  await flush()
  assert.deepEqual(Array.from(page.couponOptions.value, o => o.id), [null, coupon.userCouponId, 'later', 'forever'])
  page.selectCoupon(1)
  assert.equal(page.discountCents.value, 500)
  const [timer] = page.timers
  assert.equal(timer.delay, 1000)
  page.setNow(expiry)
  timer.fire()
  assert.equal(page.selectedCouponId.value, null)
  assert.equal(page.discountCents.value, 0)
  assert.match(page.couponNotice.value, /过期.*确认.*金额/)
  assert.deepEqual(Array.from(page.timers, t => t.delay), [3000])
  page.selectCoupon(2)
  assert.equal(page.couponNotice.value, '')
  page.setNow(expiry + 3000)
  Array.from(page.timers)[0].fire()
  assert.equal(page.selectedCouponId.value, 'forever')
  assert.equal(page.timers.size, 0)
})

test('checkout notices a hidden coupon expiry on return before a delayed refresh completes', async () => {
  const delayed = deferredResponse()
  let queries = 0
  const page = timedCheckout({
    request(params) {
      if (params.url.endsWith('/summaries')) return ++queries === 1 ? { code: 200, data: [timedCoupon] } : delayed.promise
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  page.selectCoupon(1)
  page.hide()
  assert.equal(page.timers.size, 0)
  page.setNow(expiry)
  page.show()
  assert.equal(page.selectedCouponId.value, null)
  assert.match(page.couponNotice.value, /过期/)
  delayed.resolve({ code: 200, data: [timedCoupon] })
  await flush()
  assert.equal(page.couponOptions.value.length, 1)
  assert.equal(page.discountCents.value, 0)
  assert.equal(page.timers.size, 0)
})

test('checkout rechecks expiry synchronously before recording a new request if the timer was delayed', async () => {
  const page = timedCheckout()
  page.show()
  await flush()
  page.selectCoupon(1)
  page.setNow(expiry)
  await page.submitOrder()
  assert.equal(page.posts.length, 0)
  assert.equal(page.storage.has(key), false)
  assert.equal(page.discountCents.value, 0)
  assert.match(page.couponNotice.value, /确认.*金额/)
  await page.submitOrder()
  assert.deepEqual(page.posts.map(post => post.userCouponId), [null])
})

test('checkout stops when the selected discount expires during the unavailable-item prompt', async () => {
  const item = { skuId: 41, price: 10, quantity: 1, checked: true }
  let confirm
  const page = timedCheckout({
    options: undefined,
    cart: { items: [item, { checked: true, available: false }], checkedItems: [item], fetchCart: () => ({ code: 200 }) },
    showModal({ success }) { confirm = success }
  })
  page.show()
  await flush()
  page.selectCoupon(1)
  const submission = page.submitOrder()
  page.setNow(expiry)
  Array.from(page.timers)[0].fire()
  confirm({ confirm: true })
  await submission
  assert.equal(page.posts.length, 0)
  assert.match(page.couponNotice.value, /确认.*金额/)
})

test('coupon expiry during recovery leaves the original request and its explicit retry intact', async () => {
  const page = timedCheckout()
  page.show()
  await flush()
  page.selectCoupon(1)
  await page.submitOrder()
  const saved = JSON.stringify(page.storage.get(key))
  page.setNow(expiry)
  Array.from(page.timers)[0].fire()
  assert.equal(page.selectedCouponId.value, null)
  assert.equal(JSON.stringify(page.storage.get(key)), saved)
  await page.resolvePreviousOrder(false)
  assert.match(page.originalSummary.value.difference, /优惠券/)
  await page.resolvePreviousOrder(true)
  assert.equal(page.posts[0].userCouponId, timedCoupon.userCouponId)
  assert.deepEqual(page.posts[1], page.posts[0])
})

test('switching buyers clears coupon timers and ignores delayed summaries from the previous session', async () => {
  const delayed = deferredResponse()
  let queries = 0
  const page = timedCheckout({
    request(params) {
      if (!params.url.endsWith('/summaries')) return buyNowRequest(params)
      if (++queries === 2) return delayed.promise
      return { code: 200, data: queries === 1 ? [timedCoupon] : [
        { ...timedCoupon, userCouponId: 'other', endTime: '2026-06-01 10:00:03' }
      ] }
    }
  })
  page.show()
  await flush()
  page.selectCoupon(1)
  const old = page.loadCoupons()
  page.changeSession('other-token', 'other')
  assert.equal(page.timers.size, 0)
  await flush()
  page.selectCoupon(1)
  page.setNow(expiry)
  delayed.resolve({ code: 200, data: [timedCoupon] })
  await old
  assert.deepEqual(Array.from(page.timers, timer => timer.delay), [4000])
  assert.equal(page.selectedCouponId.value, 'other')
  assert.equal(page.couponNotice.value, '')
  page.unload()
  assert.equal(page.timers.size, 0)
})

test('checkout distinguishes same-name coupons and submits the selected user coupon at its merchant subtotal', async () => {
  const items = [
    { skuId: '1', merchantId: '12', price: 40, quantity: 2 },
    { skuId: '2', merchantId: '13', price: 20, quantity: 1 }
  ]
  const flat = { id: '1', userCouponId: '11', name: '春季券', type: 'FLAT', discountAmount: 10, minAmount: 0, status: 0 }
  const shop = {
    id: '2', userCouponId: '9007199254740993', name: '春季券', type: 'DISCOUNT',
    discountRate: 0.85, minAmount: 80, merchantId: 12, status: 0
  }
  const submitted = []
  const page = createCheckout({
    cart: { items, checkedItems: items, fetchCart: async () => ({ code: 200 }) },
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [
        flat, shop, { ...shop, userCouponId: '13', minAmount: 81 },
        { ...flat, userCouponId: '14', status: 1 }, { ...flat, userCouponId: '15', merchantId: 99 }
      ] }
      if (params.url === '/api/v1/orders') {
        submitted.push(params.data.userCouponId)
        return { code: 409 }
      }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  assert.deepEqual(Array.from(page.couponOptions.value, option => option.label), [
    '不使用优惠券', '春季券 · ¥10 · 无门槛 · 平台券', '春季券 · 8.5折 · 满80可用 · 店铺券 #12'
  ])
  page.selectCoupon('1')
  assert.equal(page.discountCents.value, 1000)
  page.selectCoupon('2')
  assert.equal(page.discountCents.value, 1200)
  await page.submitOrder()
  assert.deepEqual(submitted, [shop.userCouponId])
})

for (const code of [70010004, 70010005, 70010006, 70010007, 70010011]) {
  test(`coupon rejection ${code} updates the amount and waits for a new submission`, async () => {
    const posts = []
    let queries = 0
    let cartLoads = 0
    const dependsOnCart = code === 70010007 || code === 70010011
    const cart = {
      async fetchCart() {
        cartLoads++
        const price = cartLoads > 1 && code === 70010007 ? 8 : 20
        const merchantId = cartLoads > 1 && code === 70010011 ? 12 : 11
        this.items = this.checkedItems = [{ skuId: 41, merchantId, quantity: 1, price }]
        return { code: 200 }
      }
    }
    const page = createCheckout({
      cart,
      request(params) {
        if (params.url.endsWith('/summaries')) {
          queries++
          return { code: 200, data: [{ ...coupon, status: queries > 1 && !dependsOnCart ? 1 : 0 }] }
        }
        if (params.url === '/api/v1/orders') {
          posts.push(params.data)
          return posts.length === 1 ? { code, message: '用券失败' } : { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: code === 70010007 ? 8 : 20 } }
        }
        if (params.url.endsWith('/cart-cleanup')) return { code: 200 }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    page.selectCoupon(1)
    assert.equal(page.totalCents.value - page.discountCents.value, 1500)
    await page.submitOrder()
    assert.equal(queries, 2)
    assert.equal(cartLoads, dependsOnCart ? 2 : 1)
    assert.equal(page.selectedCouponId.value, null)
    assert.equal(page.couponOptions.value.length, 1)
    assert.equal(page.totalCents.value - page.discountCents.value, code === 70010007 ? 800 : 2000)
    assert.match(page.submitError.value, /用券失败.*核对/)
    assert.equal(posts.length, 1)
    await page.submitOrder()
    assert.deepEqual(posts.map(post => post.userCouponId), [coupon.userCouponId, null])
    assert.notEqual(posts[0].clientRequestId, posts[1].clientRequestId)
    assert.deepEqual(page.navigations, [paymentUrl])
  })
}

test('a rejected replay keeps the original cart snapshot and requires a reviewed submission even after reopening', async () => {
  const storage = new Map()
  const posts = []
  const item = { skuId: 41, name: '衬衫', price: 20, quantity: 1, merchantId: 11, lineId: 'line-41' }
  const options = {
    storage, cart: { items: [item], checkedItems: [item], fetchCart: async () => ({ code: 200 }) },
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [coupon] }
      if (params.url.includes('/orders/checkout/')) return { code: 40010001 }
      if (params.method === 'POST') {
        posts.push(params.data)
        return posts.length === 2 ? { code: 70010004 } : { code: 408 }
      }
      return buyNowRequest(params)
    }
  }
  const page = createCheckout(options)
  page.show()
  await flush()
  page.selectCoupon(1)
  await page.submitOrder()
  const original = storage.get(key)
  await page.resolvePreviousOrder(false)
  assert.equal(page.originalSummary.value.products, '衬衫 SKU 41 × 1')
  assert.match(page.originalSummary.value.coupon, /店铺券/)
  await page.resolvePreviousOrder(true)
  assert.deepEqual(posts[1], posts[0])
  assert.equal(page.retryOriginal.value, false)
  assert.equal(page.editPending.value, true)
  assert.equal(page.discountCents.value, 0)
  assert.deepEqual(storage.get(key).cartSnapshots, original.cartSnapshots)
  page.hide()
  const reopened = createCheckout(options)
  reopened.show()
  await flush()
  assert.equal(reopened.retryOriginal.value, false)
  assert.equal(reopened.editPending.value, true)
  assert.equal(posts.length, 2)
  await reopened.submitOrder()
  assert.equal(posts[2].clientRequestId, original.id)
  assert.equal(posts[2].userCouponId, null)
  assert.deepEqual(storage.get(key).cartSnapshots[0], original.cartSnapshots[0])
})

test('buy-now checkout blocks a stale amount if the product refresh after coupon rejection fails', async () => {
  let posts = 0
  const page = createCheckout({
    options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [coupon] }
      if (params.method === 'POST') {
        posts++
        return { code: 70010007 }
      }
      if (params.url.endsWith('/42') && posts) return { code: -1 }
      const result = buyNowRequest(params)
      if (result.data.spu) result.data.spu.merchantId = 11
      return result
    }
  })
  page.show()
  await flush()
  page.selectCoupon(1)
  await page.submitOrder()
  assert.match(page.error.value, /商品信息刷新失败/)
  await page.submitOrder()
  assert.equal(posts, 1)
})

for (const change of ['hide', 'switch buyer']) {
  test(`late coupon and buy-now product refreshes are discarded after ${change}`, async () => {
    const products = deferredResponse()
    const coupons = deferredResponse()
    let refreshing = false
    let posts = 0
    const page = createCheckout({
      options: productOptions,
      request(params) {
        if (params.method === 'POST') {
          posts++
          refreshing = true
          return { code: 70010011 }
        }
        if (params.url.endsWith('/summaries')) return refreshing ? coupons.promise
          : { code: 200, data: [{ ...coupon, userCouponId: posts ? 'new' : 'old' }] }
        if (refreshing && params.url.endsWith('/42')) return products.promise
        const result = buyNowRequest(params)
        if (result.data.spu) result.data.spu.merchantId = 11
        return result
      }
    })
    page.show()
    await flush()
    page.selectCoupon(1)
    const submission = page.submitOrder()
    await flush()
    assert.equal(page.selectedCouponId.value, null)
    assert.equal(page.couponLoading.value, true)
    await page.submitOrder()
    assert.equal(posts, 1)
    refreshing = false
    if (change === 'hide') page.hide()
    else {
      page.changeSession('other-session', 'other')
      await flush()
      page.selectCoupon(1)
    }
    products.resolve({ code: 200, data: { spu: { status: 1 }, skus: [{ id: 41, price: 99 }] } })
    coupons.resolve({ code: 200, data: [{ ...coupon, userCouponId: 'late' }] })
    await submission
    assert.equal(page.totalCents.value, 1000)
    assert.equal(page.couponOptions.value[1].id, change === 'hide' ? 'old' : 'new')
    if (change === 'hide') {
      page.show()
      await flush()
      assert.equal(page.couponOptions.value[1].id, 'new')
    } else {
      assert.equal(page.discountCents.value, 500)
      assert.equal(page.submitError.value, '')
    }
    assert.deepEqual(page.navigations, [])
  })
}

test('explicitly skipping a selected coupon after a failed refresh survives a successful retry', async () => {
  let fail = false
  const page = timedCheckout({
    request(params) {
      if (params.url.endsWith('/summaries')) return fail ? { code: -1 } : { code: 200, data: [timedCoupon] }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  page.selectCoupon(1)
  fail = true
  await page.loadCoupons()
  assert.equal(page.canSubmitCouponChoice.value, false)
  assert.equal(page.selectedCouponId.value, timedCoupon.userCouponId)
  page.skipCoupon()
  assert.equal(page.canSubmitCouponChoice.value, true)
  fail = false
  await page.loadCoupons()
  assert.equal(page.selectedCouponId.value, null)
  assert.equal(page.couponNotice.value, '')
  assert.equal(page.discountCents.value, 0)
})

for (const switchBuyer of [false, true]) {
  test(`checkout coupon summary 401 ${switchBuyer ? 'ignores a previous buyer' : 'ends the session without a skip option'}`, async () => {
    const summary = deferredResponse()
    let delayed = false
    const page = createCheckout({
      options: productOptions,
      request(params) {
        if (params.url.endsWith('/summaries')) {
          return delayed ? summary.promise : { code: 200, data: [{ ...coupon, merchantId: null }] }
        }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    page.selectCoupon(1)
    assert.equal(page.selectedCouponId.value, coupon.userCouponId)
    delayed = true
    const loading = page.loadCoupons()
    if (switchBuyer) {
      delayed = false
      page.changeSession('second-session', 'second')
      await flush()
    }
    summary.resolve({ code: 401, message: '请登录' })
    await loading
    assert.equal(page.auth.token, switchBuyer ? 'second-session' : '')
    assert.equal(page.items.value.length, switchBuyer ? 1 : 0)
    assert.equal(page.addresses.value.length, switchBuyer ? 1 : 0)
    assert.equal(page.couponOptions.value.length, switchBuyer ? 2 : 1)
    assert.equal(page.selectedCouponId.value, null)
    assert.equal(page.couponError.value, '')
    assert.equal(page.couponLoading.value, false)
    assert.equal(page.canSubmitCouponChoice.value, switchBuyer)
  })
}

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
      return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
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
  skip.skipCoupon()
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
          return posts.length === 1 ? { code, message } : { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
        }
        return buyNowRequest(params)
      }
    })
    page.show()
    await flush()
    page.selectCoupon(1)
    assert.equal(page.discountCents.value, 200)

    const submission = page.submitOrder()
    await flush()
    assert.ok(page.submitError.value.startsWith(message))
    assert.equal(page.selectedCouponId.value, null)
    assert.equal(page.discountCents.value, 0)
    assert.equal(page.canSubmitCouponChoice.value, false)
    await page.submitOrder()
    assert.deepEqual(posts.map(order => order.userCouponId), [expiredCoupon.userCouponId])

    refresh.resolve({ code: 200, data: [replacementCoupon] })
    await submission
    assert.equal(reads, 2)
    assert.equal(page.couponOptions.value[1].id, replacementCoupon.userCouponId)
    assert.ok(page.submitError.value.startsWith(message))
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
      return ++reads === 3 ? staleSummary.promise : { code: 200, data: [replacementCoupon] }
    }
    if (!params.url.startsWith('/api/v1/orders')) return buyNowRequest(params)
    orderCalls.push(params)
    if (params.method !== 'POST') return { code: 40010001 }
    if (params.data.userCouponId === expiredCoupon.userCouponId) return { code: 70010004, message: '优惠券已过期' }
    return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 8 } }
  }
  const first = createCheckout({ storage, options: productOptions, request })
  first.show()
  await flush()
  assert.equal(first.retryOriginal.value, true)
  const stalePage = createCheckout({ storage, options: productOptions, request })
  stalePage.show()
  await flush()
  assert.equal(stalePage.retryOriginal.value, true)
  const retry = first.resolvePreviousOrder(true)
  const staleRead = first.loadCoupons()
  await retry
  assert.equal(orderCalls.at(-1).data.receiverName, '原收件人')
  assert.equal(orderCalls.at(-1).data.userCouponId, expiredCoupon.userCouponId)
  assert.equal(storage.get(key).id, 'saved-request')
  assert.match(first.submitError.value, /优惠券已过期/)
  assert.equal(first.retryOriginal.value, false)
  assert.equal(first.editPending.value, true)
  assert.equal(first.couponOptions.value[1].id, replacementCoupon.userCouponId)
  staleSummary.resolve({ code: 200, data: [expiredCoupon] })
  await staleRead
  assert.equal(first.couponOptions.value[1].id, replacementCoupon.userCouponId)
  await stalePage.resolvePreviousOrder(true)
  assert.equal(stalePage.pendingOrder.value, null)
  first.hide()

  const reopened = createCheckout({ storage, options: productOptions, request })
  reopened.show()
  await flush()
  assert.equal(reopened.retryOriginal.value, false)
  assert.equal(reopened.editPending.value, true)
  assert.match(reopened.submitError.value, /优惠券已过期/)
  await reopened.resolvePreviousOrder(true)
  assert.equal(orderCalls.filter(call => call.method === 'POST').length, 1)
  reopened.selectCoupon(1)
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

for (const recover of [false, true]) {
  test(`changed coupon amount waits for confirmation on ${recover ? 'lookup' : 'submit'} and after reopening`, async () => {
    const storage = new Map()
    const posts = []
    const order = { orderNo: 'ORDER-1', status: 0, totalAmount: '95.00' }
    const request = await createCheckoutApi(({ url, method, data, success }) => {
      const path = new URL(url).pathname
      if (method === 'POST') {
        posts.push(data)
        if (recover) return success({ statusCode: 503, data: { code: 70010005 } })
      }
      let result
      if (path.startsWith('/api/v1/orders')) result = { code: 200, data: order }
      else if (path.endsWith('/summaries')) result = { code: 200, data: [{ ...coupon, merchantId: null, discountAmount: posts.length ? 5 : 30 }] }
      else {
        result = buyNowRequest({ url: path })
        if (result.data.skus) result.data.skus[0].price = 100
      }
      success({ statusCode: 200, data: result })
    })
    let page = createCheckout({ storage, request, options: productOptions })
    page.show()
    await flush()
    page.selectCoupon(1)
    await page.submitOrder()
    assert.equal(posts[0].userCouponId, coupon.userCouponId)
    assert.equal('expectedCents' in posts[0], false)
    if (recover) {
      assert.equal(storage.get(key).expectedCents, 7000)
      assert.equal(storage.get(key).id, posts[0].clientRequestId)
      page.unload()
      page = createCheckout({ storage, request, options: productOptions })
      page.show()
      await flush()
    }
    assert.deepEqual(page.navigations, [])
    assert.match(page.amountNotice.value, /¥70\.00.*¥95\.00/)
    assert.equal(storage.get(key).orderNo, order.orderNo)
    await page.submitOrder()
    page.unload()
    const reopened = createCheckout({ storage, request, options: productOptions })
    reopened.show()
    assert.deepEqual(reopened.navigations, [])
    assert.equal(reopened.amountNotice.value, page.amountNotice.value)
    await reopened.submitOrder()
    reopened.confirmOrderAmount()
    assert.deepEqual(reopened.navigations, [paymentUrl])
    assert.equal(storage.has(key), false)
    assert.equal(posts.length, 1)
  })
}

test('a lower price keeps the amount review through cart cleanup retry and offers order details without payment', async () => {
  const storage = new Map()
  const item = { skuId: 41, price: '10.15', quantity: 2 }
  let cleanup = 0
  const page = createCheckout({
    storage, cart: { items: [item], checkedItems: [item], fetchCart: async () => ({ code: 200 }) },
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.url.endsWith('/cart-cleanup')) return { code: ++cleanup === 1 ? 503 : 200 }
      if (params.method === 'POST') return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 20.29 } }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  assert.match(page.amountNotice.value, /¥20\.30.*¥20\.29/)
  await page.retryCartCleanup()
  assert.equal(cleanup, 2)
  assert.deepEqual(page.navigations, [])
  assert.equal(storage.get(key).amountReview.actualCents, 2029)
  page.openConfirmedOrder()
  assert.deepEqual(page.navigations, ['/pages/order-detail/index?orderNo=ORDER-1'])
})

test('a missing payable total on a new order only permits checking its details', async () => {
  const page = createCheckout({
    options: productOptions,
    request(params) {
      if (params.url.endsWith('/summaries')) return { code: 200, data: [] }
      if (params.method === 'POST') return { code: 200, data: { orderNo: 'ORDER-1', status: 0 } }
      return buyNowRequest(params)
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  page.confirmOrderAmount()
  assert.match(page.amountNotice.value, /无法核对订单金额/)
  assert.deepEqual(page.navigations, [])
  page.openConfirmedOrder()
  assert.deepEqual(page.navigations, ['/pages/order-detail/index?orderNo=ORDER-1'])
})

test('v2 persists before issue, recovers after flag rollback and polls through a close race', async () => {
  const storage = new Map()
  const issues = []
  const posts = []
  let state = 'REGISTERED'
  function request(params) {
    const { url, data, header } = params
    if (url.endsWith('/summaries')) return { code: 200, data: [] }
    if (!url.includes('/orders')) return buyNowRequest(params)
    assert.equal(header['X-Checkout-Version'], '2')
    if (url.endsWith('/checkout-attempts')) {
      assert.equal(storage.get(key).issueNonce, data.issueNonce)
      issues.push(JSON.stringify(data))
      if (issues.length === 1) return { code: -1 }
    }
    if (url.endsWith('/orders')) {
      assert.equal(storage.get(key).issuedId, data.clientRequestId)
      posts.push(JSON.stringify(data))
      return { code: 40010020 }
    }
    if (url.endsWith('/close')) state = 'OPEN'
    if (url.endsWith('/checkout/v2_test')) return { code: 200, data: { orderNo: 'ORDER-1', status: 0, totalAmount: 10 } }
    return { code: 200, data: { clientRequestId: 'v2_test', state, orderNo: state === 'COMMIT' ? 'ORDER-1' : null } }
  }
  const first = createCheckout({ checkoutV2Enabled: true, storage, options: productOptions, request })
  first.show()
  await flush()
  await first.submitOrder()
  assert.equal(issues.length, 1)
  first.unload()
  const page = createCheckout({ storage, options: productOptions, request })
  page.show()
  await flush()
  assert.deepEqual(issues, [issues[0], issues[0]])
  assert.equal(posts.length, 0)
  await page.resolvePreviousOrder(true)
  assert.deepEqual(posts.map(x => JSON.parse(x)), [{ ...JSON.parse(issues[0]).request, clientRequestId: 'v2_test' }])
  assert.equal(page.editPending.value, false)
  await page.resolveOrder(page.pendingOrder.value, 'close')
  assert.equal(storage.get(key).issuedId, 'v2_test')
  assert.equal(page.retryOriginal.value, false)
  state = 'COMMIT'
  ;[...page.timers].find(timer => timer.delay === 3000).fire()
  await flush()
  assert.deepEqual(page.navigations, [paymentUrl])
  assert.equal(posts.length, 1)
})

test('v2 keeps the buyer request on lost close and requires a new click after ABORT', async () => {
  const storage = new Map()
  const issues = []
  let state = 'REGISTERED'
  const page = createCheckout({
    checkoutV2Enabled: true, storage, options: productOptions,
    request(params) {
      const { url, data } = params
      if (url.endsWith('/summaries')) return { code: 200, data: [] }
      if (!url.includes('/orders')) return buyNowRequest(params)
      if (url.endsWith('/checkout-attempts')) {
        issues.push(data.issueNonce)
        state = 'REGISTERED'
      }
      if (url.endsWith('/orders')) return { code: 503 }
      if (url.endsWith('/close')) {
        state = 'ABORT'
        return { code: -1 }
      }
      return { code: 200, data: { state, clientRequestId: 'v2_' + issues.length, reasonCode: 'CLOSED' } }
    }
  })
  page.show()
  await flush()
  await page.submitOrder()
  assert.equal(page.retryOriginal.value, true)
  await page.resolveOrder(page.pendingOrder.value, 'close')
  assert.equal(storage.get(key).issuedId, 'v2_1')
  await page.submitOrder()
  assert.equal(issues.length, 1)
  await page.resolvePreviousOrder(false)
  assert.equal(storage.has(key), false)
  assert.equal(issues.length, 1)
  await page.submitOrder()
  assert.equal(issues.length, 2)
  assert.notEqual(issues[1], issues[0])
  assert.equal(storage.get(key).issuedId, 'v2_2')
})
