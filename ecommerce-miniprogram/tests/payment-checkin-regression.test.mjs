import * as paymentRequests from '../utils/paymentRequestState.js'
import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'
import { runInNewContext } from 'node:vm'

function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

test('stale payment loads cannot overwrite latest data or clear its loading state', async () => {
  const { createPaymentRequestState, beginPaymentRequest, finishPaymentRequest, isCurrentPaymentRequest } = paymentRequests
  const state = createPaymentRequestState()
  const first = deferred()
  const second = deferred()
  const firstId = beginPaymentRequest(state)
  const secondId = beginPaymentRequest(state)
  first.resolve('old')
  await first.promise
  finishPaymentRequest(state, firstId)
  assert.equal(isCurrentPaymentRequest(state, firstId), false)
  assert.equal(state.loading, true)
  assert.equal(isCurrentPaymentRequest(state, secondId), true)
  second.resolve('new')
  await second.promise
  finishPaymentRequest(state, secondId)
  assert.equal(state.loading, false)
})

async function createPaymentPage(request) {
  const source = await readFile(new URL('../pages/payment/index.vue', import.meta.url), 'utf8')
  const setup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const ref = value => ({ value })
  let show
  const page = runInNewContext(`${setup}\n({ load, pay, order, paid, refunding, refunded, payable, error, paymentUnknown })`, {
    ...paymentRequests, ref, computed: get => ({ get value() { return get() } }),
    token: ref('session-a'), parsePlatformTime: Date.parse, request,
    watch() {}, onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(callback) { show = callback }, onHide() {}, onUnload() {}, setInterval() {}, clearInterval() {}
  })
  show()
  await new Promise(resolve => setImmediate(resolve))
  return page
}

const orderData = status => ({
  id: '1', orderNo: 'ORDER-1', status, totalAmount: 10,
  paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
})

test('payment rejection for an order cancelled elsewhere refreshes the order and blocks a second submission', async () => {
  const recheck = deferred()
  let orderQueries = 0
  let submissions = 0
  const page = await createPaymentPage(async ({ url }) => {
    if (url === '/api/v1/payment/pay') {
      submissions++
      return { code: 50010003, message: '订单未支付，无法退款' }
    }
    if (url === '/api/v1/payment/orders/ORDER-1') return { code: 50010001 }
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return ++orderQueries === 1 ? { code: 200, data: orderData(0) } : recheck.promise
  })
  assert.equal(page.payable.value, true)
  const firstPayment = page.pay()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(orderQueries, 2)
  assert.equal(page.payable.value, false)
  await page.pay()
  recheck.resolve({ code: 200, data: orderData(4) })
  await firstPayment
  assert.equal(page.order.value?.status, 4)
  assert.equal(page.error.value, '')
  assert.equal(page.payable.value, false)
  await page.pay()
  assert.equal(submissions, 1)
})

test('refund status takes precedence while the order service catches up', async () => {
  let orderStatus = 1
  let lookup = { code: 503 }
  let paymentQueries = 0
  const page = await createPaymentPage(async ({ url }) => {
    if (url === '/api/v1/payment/orders/ORDER-1') {
      paymentQueries++
      return lookup
    }
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return { code: 200, data: orderData(orderStatus) }
  })
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)

  lookup = { code: 200, data: { status: 2 } }
  for (const status of [0, 1]) {
    orderStatus = status
    await page.load()
    assert.equal(page.paid.value, false)
    assert.equal(page.refunding.value, true)
    assert.equal(page.payable.value, false)
  }

  lookup = { code: 200, data: { status: 3 } }
  for (const status of [1, 2, 3, 4]) {
    orderStatus = status
    await page.load()
    assert.equal(page.paid.value, false)
    assert.equal(page.refunding.value, false)
    assert.equal(page.refunded.value, true)
    assert.equal(page.payable.value, false)
  }

  orderStatus = 5
  await page.load()
  assert.equal(page.refunded.value, true)
  assert.equal(paymentQueries, 7)
})

test('already checked response shows informational toast rather than failure toast', async () => {
  const source = await readFile(new URL('../pages/user/index.vue', import.meta.url), 'utf8')
  assert.match(source, /else if \(res\.code === alreadyCheckedInCode\) \{\s*uni\.showToast\(\{ title: res\.message \|\| '今日已签到', icon: 'none' \}\)/)
})
