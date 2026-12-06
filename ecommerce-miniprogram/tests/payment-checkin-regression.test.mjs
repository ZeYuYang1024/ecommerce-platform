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

test('an HTTP 499 payment stays pending when the first lookup misses a late commit', async () => {
  const calls = []
  let lookup = { code: 50010001 }
  const page = await createPaymentPage(async ({ url, method = 'GET' }) => {
    calls.push([method, url])
    if (url === '/api/v1/payment/pay') return { code: 499 }
    if (url === '/api/v1/payment/orders/ORDER-1') return lookup
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return { code: 200, data: orderData(0) }
  })
  assert.equal(page.payable.value, true)

  await page.pay()
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.payable.value, false)
  assert.equal(page.error.value, '暂未确认支付结果，请继续查询')
  await page.pay()

  lookup = { code: 200, data: { status: 1 } }
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)
  assert.deepEqual(calls.slice(2), [
    ['POST', '/api/v1/payment/pay'],
    ['GET', '/api/v1/payment/orders/ORDER-1'],
    ['GET', '/api/v1/orders/no/ORDER-1'],
    ['GET', '/api/v1/payment/orders/ORDER-1']
  ])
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

test('a cancelled order retains refund tracking until the payment lookup confirms the refund', async () => {
  const responses = [
    { code: 200, data: { status: 1 } },
    { code: 503 },
    { code: 50010001 },
    { code: 200, data: { status: 2 } },
    { code: 200, data: { status: 3 } }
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
  let show, tokenChanged
  const page = runInNewContext(
    `${setup}\n;({ member, memberStatus, checkInStatus, checkedIn, doCheckIn, fetchMember, fetchCheckInStatus })`,
    {
      ref: value => ({ value }), computed: get => ({ get value() { return get() } }),
      useAuthStore: () => auth, request,
      watch(_source, callback) { tokenChanged = callback },
      onShow(callback) { show = callback }, onHide() {},
      uni: { showToast({ title }) { toasts.push(title) } }
    }
  )
  return { ...page, auth, show, tokenChanged, toasts }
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
