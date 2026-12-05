import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { acceptedCartLines, retainCartSnapshots } from '../utils/checkoutSnapshot.js'

const checkout = await readFile(new URL('../pages/checkout/index.vue', import.meta.url), 'utf8')
const setup = checkout.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
const key = 'pending-checkout:buyer'
const addressKey = 'checkout-address'
const paymentUrl = '/pages/payment/index?orderNo=ORDER-1'
const productOptions = { spuId: '42', skuId: '41' }
const flush = () => new Promise(resolve => setImmediate(resolve))

function createCheckout({ storage = new Map(), options, request }) {
  const auth = {
    token: 'first-session',
    userInfo: { userId: 'buyer' },
    get isLogin() { return Boolean(this.token) }
  }
  const navigations = []
  const lifecycle = {}
  let tokenChanged
  const page = runInNewContext(`${setup}\n({
    confirmedOrder, openConfirmedOrder, retryCartCleanup, submitOrder, loadCoupons,
    couponLoading, couponError, couponsReady, checkoutWithoutCoupon, canSubmitCouponChoice,
    address, addresses, selectAddress, goAddresses
  })`, {
    ref: value => ({ value }),
    computed: get => ({ get value() { return get() } }),
    watch(source, callback) { if (typeof source === 'function') tokenChanged = callback },
    onLoad: callback => callback(options),
    onShow: callback => { lifecycle.show = callback },
    onHide: callback => { lifecycle.hide = callback },
    onUnload() {},
    useAuthStore: () => auth,
    useCartStore: () => ({ fetchCart: async () => {} }),
    checkoutAddressSelectionKey: () => addressKey,
    acceptedCartLines, retainCartSnapshots, request,
    uni: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key),
      navigateTo: ({ url, success }) => {
        navigations.push(url)
        lifecycle.hide()
        success?.()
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

test('checkout refreshes edits while keeping the selected address and selects a newly added address', async () => {
  const source = await readFile(new URL('../pages/address/index.vue', import.meta.url), 'utf8')
  const addressSetup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const storage = new Map()
  const selected = { id: 1, receiverName: '买家', receiverPhone: '13800000000', detail: '当前地址', isDefault: 0 }
  const alternate = { ...selected, id: 2, detail: '备用地址', isDefault: 1 }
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
      const created = { ...data, id: 3 }
      addresses = [...addresses, created]
      return { code: 200, data: created }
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
    const addressPage = runInNewContext(`${addressSetup}\n({ form, fetchAddresses, editAddress, saveAddress })`, {
      ref, shallowRef: ref, computed: get => ({ get value() { return get() } }),
      token: ref('first-session'), checkoutAddressSelectionKey: () => addressKey, request,
      watch() {}, onLoad(callback) { callback({ fromCheckout: '1' }) }, onShow() {}, onHide() {}, onUnload() {},
      uni: {
        showToast() {}, pageScrollTo() {},
        setStorageSync: (key, value) => storage.set(key, value),
        navigateBack: page.show
      }
    })
    await addressPage.fetchAddresses()
    return addressPage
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
  Object.assign(creator.form.value, { receiverName, receiverPhone, detail: '新增地址' })
  await creator.saveAddress()
  await flush()
  assert.equal(page.address.value.id, 3)
  assert.equal(page.address.value.detail, '新增地址')
  assert.equal(storage.has(addressKey), false)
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
