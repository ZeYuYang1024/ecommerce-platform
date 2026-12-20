import { parsePlatformTime } from '../utils/platformTime.js'
import * as paymentRequests from '../utils/paymentRequestState.js'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'
import { runInNewContext } from 'node:vm'

function deferred() {
  let resolve, reject
  const promise = new Promise((done, fail) => {
    resolve = done
    reject = fail
  })
  return { promise, resolve, reject }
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

async function createPaymentPage(request, now = Date.now) {
  const source = await readFile(new URL('../pages/payment/index.vue', import.meta.url), 'utf8')
  const setup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const ref = value => ({ value })
  let show, hide, tokenChanged
  const token = ref('session-a')
  const page = runInNewContext(`${setup}\n({ load, pay, order, paid, refunding, refunded, payable, amountText, error, paymentUnknown })`, {
    ...paymentRequests, ref, computed: get => ({ get value() { return get() } }),
    token, parsePlatformTime, request, Date: { now },
    watch(_source, callback) { tokenChanged = callback },
    onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(callback) { show = callback }, onHide(callback) { hide = callback }, onUnload() {}, setInterval() {}, clearInterval() {}
  })
  show()
  await new Promise(resolve => setImmediate(resolve))
  return {
    ...page, hide, show,
    switchAccount() {
      token.value = 'session-b'
      tokenChanged()
    },
    logout() {
      token.value = ''
      tokenChanged()
    }
  }
}

const orderData = status => ({
  id: '1', orderNo: 'ORDER-1', status, totalAmount: 10,
  paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
})

test('payment requires a known pending status, a valid Shanghai deadline and a verified unpaid lookup', async () => {
  let now = Date.parse('2026-06-01T01:59:59Z')
  const pending = { ...orderData('0'), paymentExpiresAt: '2026-06-01 10:00:00' }
  let order = { ...pending, status: null }
  let lookup = { code: 50010001 }
  let posts = 0
  const page = await createPaymentPage(async ({ url }) => {
    if (url.endsWith('/pay')) {
      posts++
      return { code: 200, data: { orderNo: 'ORDER-1', status: '1' } }
    }
    if (url.includes('/payment/orders/')) return lookup
    return { code: 200, data: order }
  }, () => now)

  for (const invalid of [
    ...[null, undefined, '', ' ', false, [], [0], '00', 9].map(status => ({ status })),
    ...[undefined, null, '', 'invalid', 123, {}].map(paymentExpiresAt => ({ paymentExpiresAt }))
  ]) {
    order = { ...pending, ...invalid }
    await page.load()
    await page.pay()
    assert.equal(posts, 0)
    assert.equal(page.payable.value, false)
    assert.equal(page.paymentUnknown.value, true)
    assert.match(page.error.value, /查询/)
  }

  order = pending
  lookup = { code: 503 }
  await page.load()
  await page.pay()
  assert.equal(posts, 0)
  assert.equal(page.paymentUnknown.value, true)
  lookup = { code: 50010001 }
  await page.load()
  assert.equal(page.payable.value, true)
  now += 1000
  await page.pay()
  assert.equal(posts, 0)
  assert.equal(page.payable.value, false)

  order = { ...pending, status: 0, paymentExpiresAt: '2026-06-01T10:01:00+08:00' }
  await page.load()
  await page.pay()
  assert.equal(posts, 1)
  assert.equal(page.paid.value, true)
})

async function createAmountPage(totalAmount) {
  const order = { ...orderData(0), totalAmount }
  const posts = []
  const page = await createPaymentPage(async ({ url, method, data }) => {
    if (method === 'POST') {
      posts.push(data.amount)
      return { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
    }
    if (url.includes('/payment/orders/')) return { code: 50010001 }
    return { code: 200, data: { ...order } }
  })
  return { page, order, posts }
}

test('payment requires a valid amount before submitting and rechecks it after a refresh', async () => {
  const { page, order, posts } = await createAmountPage(null)
  for (const totalAmount of [null, undefined, '', ' ', false, true, [], [1], {}, NaN, Infinity,
    'NaN', 'Infinity', '0xff', '1e3', -1, '-0.01', 0.001, '2.345', Number.MAX_SAFE_INTEGER]) {
    order.totalAmount = totalAmount
    await page.load()
    assert.equal(page.payable.value, false)
    assert.equal(page.paymentUnknown.value, true)
    assert.match(page.error.value, /金额.*查询/)
    assert.equal(page.amountText.value, '—')
    await page.pay()
  }
  assert.deepEqual(posts, [])

  order.totalAmount = '12.30'
  await page.load()
  assert.equal(page.payable.value, true)
  assert.equal(page.amountText.value, '¥12.30')
  await page.pay()
  assert.deepEqual(posts, ['12.30'])
  assert.equal(page.paid.value, true)
})

test('payment preserves exact amounts including zero and blocks repeated taps', async () => {
  for (const [amount, label] of [[0, '¥0.00'], ['0.00', '¥0.00'], ['75000000000000.01', '¥75000000000000.01']]) {
    const { page, posts } = await createAmountPage(amount)
    assert.equal(page.amountText.value, label)
    assert.equal(page.payable.value, true)
    await Promise.all([page.pay(), page.pay()])
    await page.pay()
    assert.deepEqual(posts, [amount])
  }
})

test('payment and refund confirmations take precedence over missing amounts', async () => {
  let lookup = { code: 50010001 }
  const page = await createPaymentPage(async ({ url }) => url.includes('/payment/orders/')
    ? lookup : { code: 200, data: { ...orderData(0), totalAmount: null } })
  for (const [status, flag] of [[1, 'paid'], [2, 'refunding'], [3, 'refunded']]) {
    lookup = { code: 200, data: { orderNo: 'ORDER-1', status } }
    await page.load()
    assert.equal(page[flag].value, true)
    lookup = { code: 50010001 }
    await page.load()
    assert.equal(page[flag].value, true)
    assert.equal(page.payable.value, false)
    assert.equal(page.paymentUnknown.value, false)
    assert.equal(page.error.value, '')
  }
})

test('invalid payment details cannot roll back a confirmed payment or refund', async () => {
  let order = orderData('1')
  const page = await createPaymentPage(async ({ url }) => url.includes('/payment/orders/')
    ? { code: 50010001 } : { code: 200, data: order })
  assert.equal(page.paid.value, true)
  order = { ...orderData(null), paymentExpiresAt: {} }
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  order = orderData('5')
  await page.load()
  assert.equal(page.refunded.value, true)
  order = { ...orderData('0'), paymentExpiresAt: null }
  await page.load()
  assert.equal(page.refunded.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)
})

test('an HTTP 499 payment stays pending when the first lookup misses a late commit', async () => {
  const calls = []
  let lookup = { code: 50010001 }
  const api = (await readFile(new URL('../utils/api.js', import.meta.url), 'utf8'))
    .replace(/^import .+$|^export default .+$/gm, '').replace(/^export /gm, '')
    .replace('import.meta.env.VITE_API_BASE_URL', 'undefined')
  const request = runInNewContext(`${api}\nrequest`, {
    token: { value: 'session-a' }, sessionVersion: 0,
    uni: {
      request({ url, method, success }) {
        const path = new URL(url).pathname
        calls.push([method, path])
        if (path === '/api/v1/payment/pay') return success({ statusCode: 499, data: { code: 400 } })
        if (path === '/api/v1/payment/orders/ORDER-1') return success({ statusCode: 200, data: lookup })
        assert.equal(path, '/api/v1/orders/no/ORDER-1')
        success({ statusCode: 200, data: { code: 200, data: orderData(0) } })
      }
    }
  })
  const page = await createPaymentPage(request)
  assert.equal(page.payable.value, true)

  await page.pay()
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.payable.value, false)
  assert.equal(page.error.value, '暂未确认支付结果，请继续查询')
  await page.pay()

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)
  assert.deepEqual(calls.slice(2), [
    ['POST', '/api/v1/payment/pay'],
    ['GET', '/api/v1/orders/no/ORDER-1'],
    ['GET', '/api/v1/payment/orders/ORDER-1'],
    ['GET', '/api/v1/orders/no/ORDER-1'],
    ['GET', '/api/v1/payment/orders/ORDER-1']
  ])
})

test('a hidden ambiguous payment waits for return and a second negative query before manual retry', async () => {
  const response = deferred()
  let posts = 0
  let lookups = 0
  const page = await createPaymentPage(async ({ url }) => {
    if (url === '/api/v1/payment/pay') {
      return ++posts === 1 ? response.promise : { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
    }
    if (url === '/api/v1/payment/orders/ORDER-1') {
      lookups++
      return { code: 50010001 }
    }
    return { code: 200, data: orderData(0) }
  })
  const attempt = page.pay()
  page.hide()
  response.resolve({ code: 499 })
  await attempt
  assert.equal(lookups, 1)
  assert.equal(page.payable.value, false)
  page.show()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(lookups, 2)
  assert.equal(page.paymentUnknown.value, true)
  await page.pay()
  await page.load()
  assert.equal(lookups, 3)
  assert.equal(page.payable.value, true)
  assert.equal(posts, 1)
  await page.pay()
  assert.equal(posts, 2)
  assert.equal(page.paid.value, true)
  assert.equal(page.error.value, '')
})

test('invalid payment success receipts require matching confirmation and never unlock a second POST', async () => {
  for (const data of [null, { orderNo: 'OTHER', status: 1 }, { orderNo: 'ORDER-1' },
    { orderNo: 'ORDER-1', status: 0 }, { orderNo: 'ORDER-1', status: true }]) {
    let posts = 0
    let orderStatus = 0
    let lookup = { code: 50010001 }
    const page = await createPaymentPage(async ({ url }) => {
      if (url.endsWith('/pay')) {
        posts++
        return { code: 200, data }
      }
      if (url.includes('/payment/orders/')) return lookup
      return { code: 200, data: orderData(orderStatus) }
    })
    await page.pay()
    assert.equal(page.paid.value, false)
    assert.equal(page.paymentUnknown.value, true)
    orderStatus = 1
    await page.load()
    assert.equal(page.paid.value, false)
    assert.equal(page.paymentUnknown.value, true)
    orderStatus = 0
    await page.load()
    assert.equal(page.payable.value, false)
    await page.pay()
    assert.equal(posts, 1)
    lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
    await page.load()
    assert.equal(page.paid.value, true)
    assert.equal(page.paymentUnknown.value, false)
  }
})

for (const [status, flag] of [[1, 'paid'], [2, 'refunding'], [3, 'refunded']]) {
  test(`payment keeps confirmed ${flag} through stale reads and resets on account switch`, async () => {
    let lookup = { code: 200, data: { orderNo: 'ORDER-1', status } }
    let posts = 0
    const page = await createPaymentPage(async ({ url }) => {
      if (url.endsWith('/pay')) posts++
      if (url.includes('/payment/orders/')) return lookup
      return { code: 200, data: orderData(0) }
    })
    assert.equal(page[flag].value, true)
    page.hide()
    lookup = { code: 50010001 }
    page.show()
    await new Promise(resolve => setImmediate(resolve))
    for (const stale of [{ code: 503 }, { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }]) {
      assert.equal(page.payable.value, false)
      await page.pay()
      lookup = stale
      await page.load()
      assert.equal(page[flag].value, true)
    }
    assert.equal(posts, 0)
    lookup = { code: 50010001 }
    page.switchAccount()
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(page[flag].value, false)
    assert.equal(page.payable.value, true)
  })
}

test('matching payment receipts preserve paid and refund states across missing lookups', async () => {
  for (const [status, flag] of [[1, 'paid'], [2, 'refunding'], [3, 'refunded']]) {
    let posts = 0
    const page = await createPaymentPage(async ({ url }) => {
      if (url.endsWith('/pay')) {
        posts++
        return { code: 200, data: { orderNo: 'ORDER-1', status } }
      }
      if (url.includes('/payment/orders/')) return { code: 50010001 }
      return { code: 200, data: orderData(0) }
    })
    await page.pay()
    assert.equal(page[flag].value, true)
    assert.equal(page.paid.value, status === 1)
    await page.load()
    assert.equal(page[flag].value, true)
    assert.equal(page.payable.value, false)
    await page.pay()
    assert.equal(posts, 1)
  }
})

test('a late payment receipt after a hidden account switch cannot confirm the new order', async () => {
  const receipt = deferred()
  const page = await createPaymentPage(async ({ url }) => {
    if (url.endsWith('/pay')) return receipt.promise
    if (url.includes('/payment/orders/')) return { code: 50010001 }
    return { code: 200, data: orderData(0) }
  })
  const submitting = page.pay()
  page.hide()
  page.switchAccount()
  page.show()
  await new Promise(resolve => setImmediate(resolve))
  receipt.resolve({ code: 200, data: { orderNo: 'ORDER-1', status: 1 } })
  await submitting
  assert.equal(page.paid.value, false)
  assert.equal(page.payable.value, true)
})

async function paymentConflict(readOrder, readPayment, submitCode = 50010002) {
  let submissions = 0
  const page = await createPaymentPage(async ({ url }) => {
    if (url === '/api/v1/payment/pay') {
      submissions++
      if (submitCode === -1) throw new Error('network disconnected')
      return { code: submitCode }
    }
    if (url === '/api/v1/payment/orders/ORDER-1') return submissions ? readPayment() : { code: 50010001 }
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return submissions ? readOrder() : { code: 200, data: orderData(0) }
  })
  return { ...page, submissions: () => submissions }
}

for (const code of [-1, 408, 499, 503]) {
  test(`ambiguous payment (${code}) checks the cancelled order before reporting success`, async () => {
    const order = deferred()
    let status = 1
    const page = await paymentConflict(() => order.promise, () => ({
      code: 200, data: { orderNo: 'ORDER-1', status }
    }), code)
    const payment = page.pay()
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(page.paid.value, false)
    assert.equal(page.payable.value, false)
    await page.pay()
    order.resolve({ code: 200, data: { ...orderData(4), compensationRefundPending: true } })
    await payment
    assert.equal(page.paid.value, false)
    assert.equal(page.refunding.value, true)
    assert.equal(page.error.value, '')
    status = 3
    await page.load()
    assert.equal(page.refunded.value, true)
    assert.equal(page.refunding.value, false)
    assert.equal(page.submissions(), 1)
  })
}

test('ambiguous payment requires matching reads and accepts a paid record while order status catches up', async () => {
  let order = { code: 503 }
  let paymentOrderNo = 'ORDER-1'
  const page = await paymentConflict(() => order, () => ({ code: 200, data: { orderNo: paymentOrderNo, status: 1 } }), 499)
  await page.pay()
  assert.equal(page.paymentUnknown.value, true)
  for (const [orderNo, recordOrderNo] of [['OTHER', 'ORDER-1'], ['ORDER-1', 'OTHER']]) {
    order = { code: 200, data: { ...orderData(0), orderNo } }
    paymentOrderNo = recordOrderNo
    await page.load()
    assert.equal(page.paid.value, false)
    assert.equal(page.paymentUnknown.value, true)
    assert.equal(page.payable.value, false)
    await page.pay()
  }
  paymentOrderNo = 'ORDER-1'
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.submissions(), 1)
})

test('payment rejection stays query-only across repeated pending reads and a hidden return', async () => {
  let status = 0
  const page = await paymentConflict(() => ({ code: 200, data: orderData(status) }), () => ({ code: 50010001 }), 50010003)
  await page.pay()
  assert.equal(page.payable.value, false)
  assert.equal(page.paymentUnknown.value, true)
  page.hide()
  page.show()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.payable.value, false)
  await page.pay()
  status = 4
  await page.load()
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.error.value, '')
  assert.equal(page.submissions(), 1)
})

test('account switch discards a late payment rejection recheck and permits a fresh payment', async () => {
  const delayed = deferred()
  let read = 0
  const page = await paymentConflict(
    () => ++read === 1 ? delayed.promise : { code: 200, data: orderData(0) },
    () => ({ code: 50010001 }), 50010003
  )
  const attempt = page.pay()
  await new Promise(resolve => setImmediate(resolve))
  page.switchAccount()
  await new Promise(resolve => setImmediate(resolve))
  delayed.resolve({ code: 200, data: { ...orderData(4), compensationRefundPending: true } })
  await attempt
  assert.equal(page.payable.value, true)
  assert.equal(page.refunding.value, false)
  assert.equal(page.paymentUnknown.value, false)
})

test('payment conflict checks compensation before reporting success and tracks completed refunds', async () => {
  const recheck = deferred()
  let status = 1
  const page = await paymentConflict(() => recheck.promise, () => ({ code: 200, data: { orderNo: 'ORDER-1', status } }))
  const attempt = page.pay()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.paid.value, false)
  assert.equal(page.payable.value, false)
  await page.pay()
  recheck.resolve({ code: 200, data: { ...orderData(4), compensationRefundPending: true } })
  await attempt
  assert.equal(page.submissions(), 1)
  assert.equal(page.paid.value, false)
  assert.equal(page.refunding.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.error.value, '')
  status = 3
  await page.load()
  assert.equal(page.refunded.value, true)
  assert.equal(page.refunding.value, false)
})

test('payment conflict remains unconfirmed when reads fail or disagree and never posts again', async () => {
  let order = { code: 503 }
  let payment = { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
  const page = await paymentConflict(() => order, () => payment)
  await page.pay()
  for (const code of [503, 50010001, 200]) {
    assert.equal(page.paid.value, false)
    assert.equal(page.paymentUnknown.value, true)
    assert.equal(page.payable.value, false)
    assert.match(page.error.value, /继续查询/)
    await page.pay()
    order = { code: 200, data: orderData(0) }
    payment = { code, data: { orderNo: 'ORDER-1', status: 1 } }
    await page.load()
  }
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.submissions(), 1)
})

test('payment conflict cannot restore an old session after a delayed payment lookup', async () => {
  const lookup = deferred()
  const page = await paymentConflict(
    () => ({ code: 200, data: { ...orderData(4), compensationRefundPending: true } }),
    () => lookup.promise
  )
  const attempt = page.pay()
  await new Promise(resolve => setImmediate(resolve))
  page.logout()
  lookup.resolve({ code: 200, data: { orderNo: 'ORDER-1', status: 1 } })
  await attempt
  assert.equal(page.order.value, null)
  assert.equal(page.paid.value, false)
  assert.equal(page.refunding.value, false)
  assert.equal(page.paymentUnknown.value, false)
  assert.match(page.error.value, /登录/)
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

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 2 } }
  for (const status of [0, 1]) {
    orderStatus = status
    await page.load()
    assert.equal(page.paid.value, false)
    assert.equal(page.refunding.value, true)
    assert.equal(page.payable.value, false)
  }

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 3 } }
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

test('a cancelled order retains refund tracking until the payment lookup confirms the refund', async () => {
  const responses = [
    { code: 200, data: { orderNo: 'ORDER-1', status: 1 } },
    { code: 503 },
    { code: 50010001 },
    { code: 200, data: { orderNo: 'ORDER-1', status: 2 } },
    { code: 200, data: { orderNo: 'ORDER-1', status: 3 } }
  ]
  const page = await createPaymentPage(async ({ url }) => {
    if (url === '/api/v1/payment/orders/ORDER-1') return responses.shift()
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return { code: 200, data: { ...orderData(4), compensationRefundPending: true } }
  })

  for (const remaining of [4, 3, 2, 1]) {
    assert.equal(responses.length, remaining)
    assert.equal(page.paid.value, false)
    assert.equal(page.refunding.value, true)
    assert.equal(page.refunded.value, false)
    assert.equal(page.paymentUnknown.value, false)
    assert.equal(page.payable.value, false)
    await page.load()
  }

  assert.equal(responses.length, 0)
  assert.equal(page.refunded.value, true)
  assert.equal(page.refunding.value, false)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)
})

async function createMemberPage(request) {
  const source = await readFile(new URL('../pages/user/index.vue', import.meta.url), 'utf8')
  const setup = source.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
  const auth = { token: 'session-a', get isLogin() { return Boolean(this.token) } }
  const toasts = []
  const clock = { now: Date.parse('2026-01-01T15:59:59Z'), timers: new Map() }
  let show, hide, unload, tokenChanged
  const page = runInNewContext(
    `${setup}\n;({ member, memberStatus, showGrowth, progressPercent, checkInStatus, checkedIn, doCheckIn, fetchMember, fetchCheckInStatus })`,
    {
      ref: value => ({ value }), computed: get => ({ get value() { return get() } }),
      useAuthStore: () => auth, request,
      Date: { now: () => clock.now },
      setTimeout(callback, delay) {
        clock.timers.set(callback, delay)
        return callback
      },
      clearTimeout: timer => clock.timers.delete(timer),
      watch(_source, callback) { tokenChanged = callback },
      onShow(callback) { show = callback }, onHide(callback) { hide = callback },
      onUnload(callback) { unload = callback },
      uni: { showToast({ title }) { toasts.push(title) } }
    }
  )
  return { ...page, auth, show, hide, unload, tokenChanged, toasts, clock }
}

test('member profile and check-in status retry independently after an outage', async () => {
  const profileUrl = '/api/v1/member/profile'
  const statusUrl = '/api/v1/member/check-in/status'
  const queries = []
  let profile = { code: 503 }
  let status = { code: 503 }
  const page = await createMemberPage(async ({ url }) => {
    queries.push(url)
    if (url === profileUrl) return profile
    if (url === statusUrl) return status
    assert.equal(url, '/api/v1/member/check-in')
    return { code: 10020003, message: '今日已签到' }
  })

  page.show()
  assert.equal(page.memberStatus.value, 'loading')
  assert.equal(page.checkInStatus.value, 'loading')
  await page.doCheckIn()
  assert.deepEqual(queries, [profileUrl, statusUrl])
  assert.equal(page.memberStatus.value, 'error')
  assert.equal(page.checkInStatus.value, 'error')
  assert.equal(page.member.value, null)
  await page.doCheckIn()
  assert.deepEqual(queries, [profileUrl, statusUrl])

  profile = { code: 200, data: { level: { name: '银卡会员' }, availablePoints: 42 } }
  await page.fetchMember()
  assert.equal(page.memberStatus.value, 'ready')
  assert.equal(page.member.value.availablePoints, 42)
  assert.equal(page.checkInStatus.value, 'error')
  assert.deepEqual(queries, [profileUrl, statusUrl, profileUrl])

  status = { code: 200, data: { checkedToday: false } }
  await page.fetchCheckInStatus()
  assert.equal(page.memberStatus.value, 'ready')
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, false)
  assert.deepEqual(queries, [profileUrl, statusUrl, profileUrl, statusUrl])
  await page.doCheckIn()
  await page.doCheckIn()
  assert.equal(page.checkedIn.value, true)
  assert.deepEqual(page.toasts, ['今日已签到'])
  assert.deepEqual(queries.slice(4), ['/api/v1/member/check-in', profileUrl])
})

test('invalid member points require retry and a real zero balance is displayable', async () => {
  let data
  const page = await createMemberPage(async () => ({ code: 200, data }))
  for (const value of [undefined, null, '', ' ', false, [], -1, 1.5, 'oops', Infinity]) {
    data = value === undefined ? {} : { availablePoints: value }
    await page.fetchMember()
    assert.equal(page.memberStatus.value, 'error')
    assert.equal(page.member.value, null)
  }
  data = { availablePoints: 0 }
  await page.fetchMember()
  assert.equal(page.memberStatus.value, 'ready')
  assert.equal(page.member.value.availablePoints, 0)
})

test('member growth uses a positive threshold and bounds the progress bar', async () => {
  let data
  const page = await createMemberPage(async () => ({ code: 200, data }))
  for (const [growthValue, nextLevelGrowth, expected] of [
    [5, '0', null], [5, -1, null], [5, 'bad', null], [-1, 10, null], [Infinity, 10, null],
    [0, 10, 0], [5, 8, 63], [12, 10, 100]
  ]) {
    data = { availablePoints: 10, growthValue, nextLevelGrowth }
    await page.fetchMember()
    assert.equal(page.memberStatus.value, 'ready')
    assert.equal(page.showGrowth.value, expected !== null)
    assert.equal(page.progressPercent.value, expected ?? 0)
  }
})

test('changing accounts invalidates previous member data and check-in status responses', async () => {
  const profile = deferred()
  const status = deferred()
  const page = await createMemberPage(async ({ url }) => {
    if (url.endsWith('/profile')) return page.auth.token === 'session-a' ? profile.promise : { code: 503 }
    assert.equal(url, '/api/v1/member/check-in/status')
    return page.auth.token === 'session-a' ? status.promise : { code: 200, data: { checkedToday: false } }
  })
  page.show()
  page.auth.token = 'session-b'
  page.tokenChanged()
  profile.resolve({ code: 200, data: { availablePoints: 42 } })
  status.resolve({ code: 200, data: { checkedToday: true } })
  await new Promise(resolve => setImmediate(resolve))

  assert.equal(page.memberStatus.value, 'error')
  assert.equal(page.member.value, null)
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, false)
})

const profileUrl = '/api/v1/member/profile'
const checkInUrl = '/api/v1/member/check-in'
const checkInStatusUrl = `${checkInUrl}/status`
const notCheckedIn = { code: 200, data: { checkedToday: false, pointsAwardedToday: 0 } }
const checkedInToday = { code: 200, data: { checkedToday: true, pointsAwardedToday: 6 } }

async function showMemberPage(page) {
  page.show()
  await new Promise(resolve => setImmediate(resolve))
}

async function reachMidnight({ clock }) {
  assert.deepEqual([...clock.timers.values()], [1000])
  clock.now += 1000
  const [refresh] = clock.timers.keys()
  clock.timers.delete(refresh)
  refresh()
  await new Promise(resolve => setImmediate(resolve))
}

test('recovering a failed check-in status refreshes the authoritative balance without submitting', async () => {
  const calls = []
  let recovered = false
  const page = await createMemberPage(async ({ url, method }) => {
    calls.push([method, url])
    if (url === profileUrl) return { code: 200, data: { availablePoints: recovered ? 43 : 37 } }
    return recovered ? checkedInToday : { code: 503 }
  })
  await showMemberPage(page)
  assert.equal(page.checkInStatus.value, 'error')
  assert.equal(page.member.value.availablePoints, 37)

  recovered = true
  await page.fetchCheckInStatus()
  await page.doCheckIn()
  assert.equal(page.checkedIn.value, true)
  assert.equal(page.member.value.availablePoints, 43)
  assert.deepEqual(calls, [profileUrl, checkInStatusUrl, checkInStatusUrl, profileUrl].map(url => ['GET', url]))
  assert.deepEqual(page.toasts, [])
})

test('check-in refreshes at Shanghai midnight and stops timers on hide, logout and unload', async () => {
  let status = checkedInToday
  let reads = 0
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInUrl) return checkedInToday
    reads++
    return status
  })
  await showMemberPage(page)
  assert.equal(page.checkedIn.value, true)
  status = notCheckedIn
  await reachMidnight(page)
  assert.equal(reads, 2)
  assert.equal(page.checkedIn.value, false)
  assert.deepEqual([...page.clock.timers.values()], [86400000])
  await page.doCheckIn()
  assert.equal(page.checkedIn.value, true)
  page.hide()
  assert.equal(page.clock.timers.size, 0)
  page.clock.now += 86400000
  await showMemberPage(page)
  assert.equal(page.checkedIn.value, false)
  assert.equal(reads, 3)
  page.auth.token = ''
  page.tokenChanged()
  assert.equal(page.clock.timers.size, 0)
  page.auth.token = 'session-b'
  page.tokenChanged()
  assert.deepEqual([...page.clock.timers.values()], [86400000])
  page.unload()
  assert.equal(page.clock.timers.size, 0)
})

for (const phase of ['submitting', 'confirming']) {
  test(`check-in ${phase} across midnight cannot apply yesterday's result or submit twice`, async () => {
    const old = deferred()
    let posts = 0
    let reads = 0
    let points = 0
    const page = await createMemberPage(async ({ url }) => {
      if (url === profileUrl) return { code: 200, data: { availablePoints: points } }
      if (url === checkInUrl) {
        posts++
        return phase === 'submitting' ? old.promise : { code: 503 }
      }
      reads++
      return phase === 'confirming' && reads === 2 ? old.promise : notCheckedIn
    })
    await showMemberPage(page)
    const pending = page.doCheckIn()
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(page.checkInStatus.value, phase)
    points = 6
    await reachMidnight(page)
    if (phase === 'submitting') {
      assert.equal(reads, 1)
      await page.doCheckIn()
    }
    old.resolve(checkedInToday)
    await pending
    assert.equal(posts, 1)
    assert.equal(reads, phase === 'submitting' ? 2 : 3)
    assert.equal(page.member.value.availablePoints, 6)
    assert.equal(page.checkedIn.value, false)
    assert.equal(page.checkInStatus.value, 'ready')
    assert.deepEqual([...page.clock.timers.values()], [86400000])
    assert.deepEqual(page.toasts, [])
  })
}

test('returning before a successful check-in receipt keeps the midnight refresh scheduled', async () => {
  const receipt = deferred()
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    return url === checkInUrl ? receipt.promise : notCheckedIn
  })
  await showMemberPage(page)
  const pending = page.doCheckIn()
  page.hide()
  await showMemberPage(page)
  receipt.resolve(checkedInToday)
  await pending
  assert.equal(page.checkedIn.value, true)
  await reachMidnight(page)
  assert.equal(page.checkedIn.value, false)
})

test('a check-in status arriving after midnight before the timer fires is re-read', async () => {
  const old = deferred()
  let reads = 0
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    return ++reads === 1 ? old.promise : notCheckedIn
  })
  page.show()
  page.clock.now += 1000
  old.resolve(checkedInToday)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(reads, 2)
  assert.equal(page.checkedIn.value, false)
  assert.deepEqual([...page.clock.timers.values()], [86400000])
})

test('hidden check-in submissions stay silent and defer queries until the page returns', async t => {
  for (const [name, receipt, hiddenState, status, expectedToasts] of [
    ['success', checkedInToday, 'ready', checkedInToday, []],
    ['already checked in', { code: 10020003, message: '今日已签到' }, 'ready', checkedInToday, []],
    ['rejection', { code: 400, message: '请求无效' }, 'ready', notCheckedIn, []],
    ['lost connection', new Error('connection closed'), 'unconfirmed', checkedInToday, ['签到成功 +6积分']],
    ['unknown then confirmed', { code: 503 }, 'unconfirmed', checkedInToday, ['签到成功 +6积分']],
    ['unknown then not checked in', { code: 499 }, 'unconfirmed', notCheckedIn, ['今日尚未签到，可以重新签到']]
  ]) {
    await t.test(name, async () => {
      const submission = deferred()
      const calls = []
      let currentStatus = notCheckedIn
      let submissions = 0
      const page = await createMemberPage(async ({ url }) => {
        calls.push(url)
        if (url === profileUrl) return { code: 200, data: { availablePoints: currentStatus.data.pointsAwardedToday } }
        if (url === checkInUrl) return ++submissions === 1 ? submission.promise : checkedInToday
        return currentStatus
      })
      await showMemberPage(page)
      const pending = page.doCheckIn()
      page.hide()
      if (receipt instanceof Error) submission.reject(receipt)
      else submission.resolve(receipt)
      await pending
      await page.doCheckIn()
      await page.fetchCheckInStatus()
      assert.deepEqual(page.toasts, [])
      assert.deepEqual(calls, [profileUrl, checkInStatusUrl, checkInUrl])
      assert.equal(page.checkInStatus.value, hiddenState)
      assert.equal(page.checkedIn.value, hiddenState === 'ready' && status.data.checkedToday)

      currentStatus = status
      await showMemberPage(page)
      assert.deepEqual(calls.slice(3).filter(url => url !== profileUrl), [checkInStatusUrl])
      assert.equal(page.checkInStatus.value, 'ready')
      assert.equal(page.checkedIn.value, status.data.checkedToday)
      assert.equal(page.member.value.availablePoints, status.data.pointsAwardedToday)
      assert.deepEqual(page.toasts, expectedToasts)

      await page.doCheckIn()
      assert.equal(submissions, status.data.checkedToday ? 1 : 2)
      assert.equal(page.checkedIn.value, true)
    })
  }
})

test('unloading the member page discards pending check-in receipts and confirmations', async t => {
  for (const phase of ['submitting', 'confirming']) {
    await t.test(phase, async () => {
      const response = deferred()
      const calls = []
      const page = await createMemberPage(async ({ url }) => {
        calls.push(url)
        if (url === profileUrl) return { code: 200, data: {} }
        if (url === checkInUrl) return phase === 'submitting' ? response.promise : { code: 503 }
        return calls.includes(checkInUrl) ? response.promise : notCheckedIn
      })
      await showMemberPage(page)
      const pending = page.doCheckIn()
      await new Promise(resolve => setImmediate(resolve))
      assert.equal(page.checkInStatus.value, phase)
      const requestCount = calls.length
      page.unload()
      response.resolve(checkedInToday)
      await pending
      assert.deepEqual(page.toasts, [])
      assert.equal(calls.length, requestCount)
      assert.equal(page.checkedIn.value, false)
    })
  }
})

test('returning during a pending check-in waits for the receipt before querying status', async () => {
  const submission = deferred()
  const calls = []
  let status = notCheckedIn
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    calls.push(url)
    return url === checkInUrl ? submission.promise : status
  })
  await showMemberPage(page)
  const pending = page.doCheckIn()
  page.hide()
  await showMemberPage(page)
  await page.doCheckIn()
  assert.equal(page.checkInStatus.value, 'submitting')
  assert.deepEqual(calls, [checkInStatusUrl, checkInUrl])

  status = checkedInToday
  submission.resolve({ code: 503 })
  await pending
  assert.deepEqual(calls, [checkInStatusUrl, checkInUrl, checkInStatusUrl])
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, true)
  assert.deepEqual(page.toasts, ['签到成功 +6积分'])
})

test('check-in stays locked when confirmation fails on return and unlocks after a negative retry', async () => {
  const submission = deferred()
  let status = notCheckedIn
  let submissions = 0
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInUrl) return ++submissions === 1 ? submission.promise : checkedInToday
    return status
  })
  await showMemberPage(page)
  const pending = page.doCheckIn()
  page.hide()
  submission.resolve({ code: 503 })
  await pending

  status = { code: 503 }
  await showMemberPage(page)
  assert.equal(page.checkInStatus.value, 'unconfirmed')
  await page.doCheckIn()
  assert.equal(submissions, 1)
  assert.deepEqual(page.toasts, [])

  status = notCheckedIn
  await page.fetchCheckInStatus()
  await page.doCheckIn()
  assert.equal(submissions, 2)
  assert.equal(page.checkedIn.value, true)
  assert.deepEqual(page.toasts, ['今日尚未签到，可以重新签到', '签到成功 +6积分'])
})

test('hiding during check-in confirmation discards the stale result and resumes on return', async () => {
  const confirmation = deferred()
  let status = notCheckedIn
  let submissions = 0
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInUrl) {
      submissions++
      return { code: 503 }
    }
    return status
  })
  await showMemberPage(page)
  status = confirmation.promise
  const pending = page.doCheckIn()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.checkInStatus.value, 'confirming')
  page.hide()
  confirmation.resolve(checkedInToday)
  await pending
  assert.deepEqual(page.toasts, [])
  assert.equal(page.checkInStatus.value, 'unconfirmed')

  const resumed = deferred()
  status = resumed.promise
  page.show()
  assert.equal(page.checkInStatus.value, 'confirming')
  await page.doCheckIn()
  assert.equal(submissions, 1)
  assert.deepEqual(page.toasts, [])
  resumed.resolve(notCheckedIn)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, false)
  assert.deepEqual(page.toasts, ['今日尚未签到，可以重新签到'])
})

test('a stale check-in confirmation cannot overwrite the result after returning', async () => {
  const stale = deferred()
  let status = notCheckedIn
  const page = await createMemberPage(async ({ url }) => {
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInUrl) return { code: 503 }
    return status
  })
  await showMemberPage(page)
  status = stale.promise
  const pending = page.doCheckIn()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.checkInStatus.value, 'confirming')

  page.hide()
  status = checkedInToday
  await showMemberPage(page)
  stale.resolve(notCheckedIn)
  await pending
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, true)
  assert.deepEqual(page.toasts, ['签到成功 +6积分'])
})

test('a lost check-in response only permits querying the result until verification succeeds', async () => {
  const submission = deferred()
  const confirmation = deferred()
  const checkInCalls = []
  let status = notCheckedIn
  let availablePoints = 42
  const page = await createMemberPage(async ({ url, method }) => {
    if (url === profileUrl) return { code: 200, data: { availablePoints } }
    checkInCalls.push([method, url])
    if (url === checkInUrl) return submission.promise
    assert.equal(url, checkInStatusUrl)
    return status
  })

  await showMemberPage(page)
  const submitted = page.doCheckIn()
  assert.equal(page.checkInStatus.value, 'submitting')
  page.hide()
  page.show()
  const duplicateSubmission = page.doCheckIn()
  status = confirmation.promise
  submission.resolve({ code: -1 })
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.checkInStatus.value, 'confirming')
  const duplicateConfirmation = page.fetchCheckInStatus()
  const submissionDuringConfirmation = page.doCheckIn()
  confirmation.resolve({ code: 503 })
  await Promise.all([submitted, duplicateSubmission, duplicateConfirmation, submissionDuringConfirmation])

  assert.equal(page.checkInStatus.value, 'unconfirmed')
  assert.equal(page.checkedIn.value, false)
  await page.doCheckIn()
  assert.equal(page.member.value.availablePoints, 42)

  status = checkedInToday
  availablePoints = 48
  await page.fetchCheckInStatus()
  await page.doCheckIn()
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, true)
  assert.equal(page.member.value.availablePoints, 48)
  assert.deepEqual(page.toasts, ['签到成功 +6积分'])
  assert.deepEqual(checkInCalls, [
    ['GET', checkInStatusUrl], ['POST', checkInUrl], ['GET', checkInStatusUrl], ['GET', checkInStatusUrl]
  ])
})

test('ambiguous check-in receipts require a status query before another submission', async t => {
  const outcomes = [
    ['network rejection', () => { throw new Error('connection closed') }],
    ['timeout', () => ({ code: 408 })],
    ['disconnection', () => ({ code: 499 })],
    ['server error', () => ({ code: 500 })],
    ['concurrent update', () => ({ code: 10020007 })],
    ['missing receipt', () => null],
    ['missing points', () => ({ code: 200, data: { checkedToday: true } })],
    ['missing check-in status', () => ({ code: 200, data: { pointsAwardedToday: 6 } })]
  ]
  for (const [name, respond] of outcomes) {
    await t.test(name, async () => {
      const calls = []
      let submissions = 0
      const page = await createMemberPage(async ({ url, method }) => {
        calls.push([method, url])
        if (url === profileUrl) return { code: 200, data: { availablePoints: 6 } }
        if (url === checkInUrl) return ++submissions === 1 ? respond() : checkedInToday
        assert.equal(url, checkInStatusUrl)
        return notCheckedIn
      })

      await showMemberPage(page)
      await page.doCheckIn()
      assert.equal(page.checkedIn.value, false)
      assert.deepEqual(page.toasts, ['今日尚未签到，可以重新签到'])
      assert.deepEqual(calls, [['GET', profileUrl], ['GET', checkInStatusUrl], ['POST', checkInUrl], ['GET', checkInStatusUrl]])

      await page.doCheckIn()
      await new Promise(resolve => setImmediate(resolve))
      assert.equal(page.checkedIn.value, true)
      assert.equal(page.member.value?.availablePoints, 6)
      assert.deepEqual(calls.slice(4), [['POST', checkInUrl], ['GET', profileUrl]])
    })
  }
})

test('a definite check-in rejection shows the server message and permits retry', async () => {
  const calls = []
  const page = await createMemberPage(async ({ url, method }) => {
    calls.push([method, url])
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInStatusUrl) return notCheckedIn
    assert.equal(url, checkInUrl)
    return { code: 400, message: '请求无效' }
  })

  await showMemberPage(page)
  await page.doCheckIn()
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, false)
  assert.deepEqual(page.toasts, ['请求无效'])
  assert.deepEqual(calls, [['GET', profileUrl], ['GET', checkInStatusUrl], ['POST', checkInUrl]])
})

test('changing accounts while hidden clears an unconfirmed check-in before returning', async () => {
  const submission = deferred()
  const calls = []
  const page = await createMemberPage(async ({ url }) => {
    calls.push(url)
    if (url === profileUrl) return { code: 200, data: {} }
    if (url === checkInUrl) return submission.promise
    return page.auth.token === 'session-a' ? notCheckedIn : checkedInToday
  })
  await showMemberPage(page)
  const pending = page.doCheckIn()
  page.hide()
  submission.resolve({ code: 503 })
  await pending
  assert.equal(page.checkInStatus.value, 'unconfirmed')

  page.auth.token = 'session-b'
  page.tokenChanged()
  assert.deepEqual(calls, [profileUrl, checkInStatusUrl, checkInUrl])
  await showMemberPage(page)
  assert.deepEqual(calls.slice(3), [profileUrl, checkInStatusUrl])
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, true)
  assert.deepEqual(page.toasts, [])
})

test('switching accounts discards pending check-in submissions and confirmations', async t => {
  for (const [phase, hidden] of [
    ['submitting', false], ['submitting', true],
    ['confirming', false], ['confirming', true]
  ]) {
    await t.test(`${phase} while ${hidden ? 'hidden' : 'visible'}`, async () => {
      const oldResponse = deferred()
      const accountsLoaded = []
      let statusReads = 0
      const page = await createMemberPage(async ({ url }) => {
        const currentToken = page.auth.token
        if (url === profileUrl) {
          accountsLoaded.push(currentToken)
          return { code: 200, data: { availablePoints: 12 } }
        }
        if (url === checkInUrl) return phase === 'submitting' ? oldResponse.promise : { code: -1 }
        assert.equal(url, checkInStatusUrl)
        if (currentToken === 'session-a' && ++statusReads > 1) return oldResponse.promise
        return notCheckedIn
      })

      await showMemberPage(page)
      const pending = page.doCheckIn()
      await new Promise(resolve => setImmediate(resolve))
      assert.equal(page.checkInStatus.value, phase)
      if (hidden) page.hide()
      page.auth.token = 'session-b'
      page.tokenChanged()
      if (hidden) page.show()
      oldResponse.resolve(checkedInToday)
      await pending
      assert.equal(page.checkInStatus.value, 'ready')
      assert.equal(page.checkedIn.value, false)
      assert.equal(page.member.value.availablePoints, 12)
      assert.deepEqual(accountsLoaded, ['session-a', 'session-b'])
      assert.deepEqual(page.toasts, [])
    })
  }
})

test('live check-in recovers a committed submission and points after losing the response', {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway',
  timeout: 30000
}, async () => {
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
  assert.ok(login.data?.token)
  sessionToken = login.data.token

  const calls = []
  let receipt
  let latestStatus, latestProfile
  const page = await createMemberPage(params => {
    calls.push([params.method, params.url])
    const response = gatewayRequest(params)
    if (params.url === checkInStatusUrl) latestStatus = response
    if (params.url === profileUrl) latestProfile = response
    if (params.url !== checkInUrl) return response
    return response.then(result => {
      receipt = result
      return { code: -1 }
    })
  })

  page.show()
  await Promise.all([latestProfile, latestStatus])
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, false)
  const before = Number(page.member.value?.availablePoints)
  assert.ok(Number.isFinite(before))

  await page.doCheckIn()
  assert.equal(receipt?.code, 200, receipt?.message)
  assert.equal(receipt.data.checkedToday, true)
  assert.ok(receipt.data.pointsAwardedToday > 0)
  await latestProfile
  await new Promise(resolve => setImmediate(resolve))
  await page.doCheckIn()

  assert.equal(page.checkInStatus.value, 'ready')
  assert.equal(page.checkedIn.value, true)
  assert.equal(Number(page.member.value?.availablePoints), before + receipt.data.pointsAwardedToday)
  assert.deepEqual(page.toasts, [`签到成功 +${receipt.data.pointsAwardedToday}积分`])
  assert.deepEqual(calls.slice(2), [['POST', checkInUrl], ['GET', checkInStatusUrl], ['GET', profileUrl]])
})
