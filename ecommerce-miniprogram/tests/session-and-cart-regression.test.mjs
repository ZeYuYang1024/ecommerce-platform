import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import * as paymentRequests from '../utils/paymentRequestState.js'

const readSource = path => readFile(new URL(path, import.meta.url), 'utf8')
const withoutImports = source => source.replace(/^import .+$/gm, '')
const ref = value => ({ value })
const computed = get => ({ get value() { return get() } })

test('cart selection remains correct if the write succeeds and the refresh fails', async () => {
  const setup = withoutImports(await readSource('../stores/cart.js')).replaceAll('export function', 'function')
  let getCalls = 0
  let submitted
  const cart = runInNewContext(`${setup}\nuseCartStore()`, {
    ref, computed, token: ref('test-token'), watch() {},
    async request(options) {
      if (options.method === 'PUT') {
        submitted = options.data.checked
        return { code: 200 }
      }
      return getCalls++ === 0 ? { code: 200, data: [
        { skuId: '41', spuId: '42', name: '商品', checked: false, quantity: 1, price: 8 }
      ] } : { code: 503 }
    }
  })
  await cart.fetchCart()
  const result = await cart.toggleCheck('41')
  assert.equal(submitted, true)
  assert.equal(cart.items[0].checked, true)
  assert.equal(cart.checkedAmount, 8)
  assert.equal(result.needsRefresh, true)
})

test('cart adjustment follows the server quantity when another device has already added an item', async () => {
  const setup = withoutImports(await readSource('../stores/cart.js')).replaceAll('export function', 'function')
  let quantity = 1
  const cart = runInNewContext(`${setup}\nuseCartStore()`, {
    ref, computed, token: ref('test-token'), watch() {},
    async request({ url, method, data }) {
      if (method) {
        assert.equal(method, 'POST')
        assert.equal(url, '/api/v1/cart/items/41/quantity-adjustment')
        quantity += data.delta
        return { code: 200 }
      }
      return { code: 200, data: [{ skuId: '41', quantity }] }
    }
  })
  await cart.fetchCart()
  assert.equal(cart.items[0].quantity, 1)
  quantity = 2
  await cart.adjustQuantity('41', 1)
  assert.equal(cart.items[0].quantity, 3)
})

test('order list clears earlier pages if a load-more request expires the session', async () => {
  const source = await readSource('../pages/order/list.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const token = ref('test-token')
  let tokenChanged
  let queries = 0
  const page = runInNewContext(`${setup}\n({ orders, refreshOrders, loadMore, orderQuantity })`, {
    ref, token, onLoad() {}, onShow() {}, onHide() {}, onUnload() {},
    watch(_source, callback) { tokenChanged = callback },
    async request() {
      if (++queries === 1) return { code: 200, data: { total: 11, records: [{ items: [{ quantity: 3 }] }] } }
      token.value = ''
      tokenChanged()
      return { code: 401 }
    }
  })
  await page.refreshOrders()
  assert.equal(page.orderQuantity(page.orders.value[0]), 3)
  await page.loadMore()
  assert.equal(page.orders.value.length, 0)
  await page.refreshOrders()
  assert.equal(queries, 2)
})

test('address fetch keeps a load failure distinct from a successful empty response', async () => {
  const source = await readSource('../pages/address/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  let queries = 0
  const page = runInNewContext(`${setup}\n({ addresses, loading, loadError, fetchAddresses })`, {
    ref, token: ref('test-token'), watch() {}, onLoad() {}, onShow() {}, onHide() {}, onUnload() {},
    async request() {
      return ++queries === 1 ? { code: 503, message: '地址服务暂不可用' } : { code: 200, data: [] }
    }
  })
  await page.fetchAddresses()
  assert.equal(page.loading.value, false)
  assert.equal(page.loadError.value, '地址服务暂不可用')
  await page.fetchAddresses()
  assert.equal(page.loadError.value, '')
  assert.equal(page.addresses.value.length, 0)
})

test('session invalidation clears order details and ignores delayed after-sale data', async () => {
  const page = await readSource('../pages/order-detail/index.vue')
  const setup = withoutImports(page.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const token = ref('session-a')
  let show, tokenChanged, finishAfterSale
  const afterSale = new Promise(resolve => { finishAfterSale = resolve })
  const state = runInNewContext(`${setup}\n({ order, afterSale })`, {
    ref, computed, token,
    watch(_source, callback) { tokenChanged = callback },
    onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(callback) { show = callback },
    onHide() {}, onUnload() {},
    async request({ url }) {
      if (url.endsWith('/after-sale')) return afterSale
      return { code: 200, data: { orderNo: 'ORDER-1', receiverAddress: '模拟地址' } }
    }
  })
  show()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(state.order.value?.receiverAddress, '模拟地址')
  token.value = ''
  tokenChanged()
  assert.equal(state.order.value, null)
  finishAfterSale({ code: 200, data: { canApply: true } })
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(state.afterSale.value, null)
})

test('payment reloads on return and clears the order if the status check expires the session', async () => {
  const source = await readSource('../pages/payment/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const token = ref('test-token')
  const flush = () => new Promise(resolve => setImmediate(resolve))
  let show, hide, tokenChanged
  let orderStatus = 0
  let orderQueries = 0
  let sessionExpired = false
  const page = runInNewContext(`${setup}\n({ order, payable, error })`, {
    ...paymentRequests, ref, computed, token, parsePlatformTime: Date.parse,
    watch(_source, callback) { tokenChanged = callback },
    onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(callback) { show = callback },
    onHide(callback) { hide = callback },
    onUnload() {}, setInterval() {}, clearInterval() {},
    async request({ url }) {
      if (url.includes('/payment/orders/')) {
        if (sessionExpired) {
          token.value = ''
          tokenChanged()
          return { code: 401 }
        }
        return { code: 50010001 }
      }
      orderQueries++
      return { code: 200, data: { orderNo: 'ORDER-1', status: orderStatus, paymentExpiresAt: new Date(Date.now() + 60000).toISOString() } }
    }
  })
  show()
  await flush()
  assert.equal(page.payable.value, true)

  hide()
  orderStatus = 4
  show()
  await flush()
  assert.equal(orderQueries, 2)
  assert.equal(page.order.value?.status, 4)
  assert.equal(page.payable.value, false)

  hide()
  orderStatus = 0
  sessionExpired = true
  show()
  await flush()
  assert.equal(page.order.value, null)
  assert.equal(page.error.value, '请先登录后查看订单')
  assert.equal(page.payable.value, false)
})
