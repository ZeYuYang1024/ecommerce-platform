import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { parsePlatformTime } from '../utils/platformTime.js'
import { couponDisplay } from '../utils/couponDisplay.js'

const root = new URL('../', import.meta.url)
const couponSource = await readFile(new URL('pages/coupon/index.vue', root), 'utf8')
const setup = couponSource.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
const available = '/api/v1/coupons/available/me?page=1&size=20'
const secondAvailable = '/api/v1/coupons/available/me?page=2&size=20'
const mine = '/api/v1/coupons/mine?page=1&size=20'
const summaries = '/api/v1/coupons/mine/summaries'
const snapshot = data => ({ code: 200, data })
const secondMine = '/api/v1/coupons/mine?page=2&size=20'
const publicCoupons = '/api/v1/coupons/available?page=1&size=20'
const claimTemplate = '/api/v1/coupons/claim?templateId=template'
const success = (records, total = records.length) => ({ code: 200, data: { records, total } })
const flush = () => new Promise(resolve => setImmediate(resolve))

function deferred() {
  let resolve, reject
  const promise = new Promise((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}

function createCouponPage(request, { storage = new Map(), buyer = 'first-buyer', showModal } = {}) {
  const lifecycle = {}
  const clock = { now: Date.parse('2026-01-01T15:59:59Z'), timers: new Map() }
  const toasts = []
  const toastIcons = []
  let tokenChanged
  function changeToken(token, userId = token) {
    auth.userInfo = token ? { userId } : null
    auth.token = token
    tokenChanged()
  }
  const auth = {
    token: 'first-session', userInfo: { userId: buyer },
    get isLogin() { return Boolean(this.token) },
    logout: () => changeToken('')
  }
  const page = runInNewContext(`${setup}\n({ tab, lists, couponCards, retryList, claiming, claim, pendingClaims, endClaimCheck, checkingClaims, retryClaimResults })`, {
    couponDisplay, parsePlatformTime,
    Date: { now: () => clock.now },
    setTimeout(callback, delay) {
      clock.timers.set(callback, delay)
      return callback
    },
    clearTimeout: timer => clock.timers.delete(timer),
    ref: value => ({ value }),
    computed: get => ({ get value() { return get() } }),
    reactive: value => value,
    watch(_source, callback, options) {
      assert.equal(options.flush, 'sync')
      tokenChanged = callback
    },
    onShow: callback => { lifecycle.show = callback },
    onReachBottom: callback => { lifecycle.loadMore = callback },
    onHide: callback => { lifecycle.hide = callback },
    onUnload: callback => { lifecycle.unload = callback },
    useAuthStore: () => auth,
    request: options => request(options, auth.token),
    uni: {
      getStorageSync: key => structuredClone(storage.get(key)),
      setStorageSync: (key, value) => storage.set(key, structuredClone(value)),
      removeStorageSync: key => storage.delete(key),
      showModal,
      showToast({ title, icon }) { toasts.push(title); toastIcons.push(icon) }
    }
  })
  return { ...page, ...lifecycle, toasts, toastIcons, changeToken, clock }
}

test('coupon expiry updates both tabs at Shanghai time and leaves pending claims and perpetual coupons intact', async () => {
  const dated = { id: 'limited', endTime: '2026-01-02 00:00:00' }
  const perpetual = { id: 'always', endTime: null }
  const posts = []
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') { posts.push(url); return { code: 408 } }
    if (url === available) return success([dated, perpetual])
    if (url === summaries) return snapshot([])
    return success([
      { ...dated, status: 0, userCouponId: '1' },
      { ...dated, status: 1, userCouponId: '2' },
      { ...perpetual, status: 0, userCouponId: '3' }
    ])
  })
  await page.show()
  assert.equal(page.couponCards.value[0].expired, false)
  await page.claim('limited')
  const { clock } = page
  assert.deepEqual([...clock.timers.values()], [1000])
  clock.now += 1000
  const [expire] = clock.timers.keys()
  expire()
  assert.equal(clock.timers.size, 0)
  assert.equal(page.couponCards.value[0].expired, true)
  assert.equal(page.pendingClaims.has('limited'), true)
  page.tab.value = 1
  assert.deepEqual(Array.from(page.couponCards.value, c => c.status), [2, 1, 0])
  page.tab.value = 0
  await page.claim('always')
  assert.deepEqual(posts, ['/api/v1/coupons/claim?templateId=limited', '/api/v1/coupons/claim?templateId=always'])
})

test('a coupon expiring during the owned query or before the timer fires cannot be claimed', async () => {
  const baseline = deferred()
  const calls = []
  const page = createCouponPage(async ({ url }) => {
    calls.push(url)
    if (url === available) return success([{ id: '42', endTime: '2026-01-01T16:00:00Z' }])
    return calls.length === 2 ? success([]) : baseline.promise
  })
  await page.show()
  const pending = page.claim(42)
  page.clock.now += 1000
  baseline.resolve(snapshot([]))
  await pending
  await page.claim('42')
  assert.deepEqual(calls, [available, mine, summaries])
  assert.equal(page.claiming.value, null)
  assert.equal(page.couponCards.value[0].expired, true)
})

test('coupon expiry timers stop when hidden, signed out or unloaded and resume with current time', async () => {
  const page = createCouponPage(async ({ url }) => url === available ? success([
    { id: 'first', endTime: '2026-01-02 00:00:00' },
    { id: 'later', endTime: '2026-01-02 00:01:00' }
  ]) : success([]))
  await page.show()
  const { clock } = page
  assert.deepEqual([...clock.timers.values()], [1000])
  page.hide()
  assert.equal(clock.timers.size, 0)
  clock.now += 1000
  await page.show()
  assert.equal(page.couponCards.value[0].expired, true)
  assert.deepEqual([...clock.timers.values()], [60000])
  page.changeToken('')
  assert.equal(clock.timers.size, 0)
  page.changeToken('new')
  await flush()
  assert.deepEqual([...clock.timers.values()], [60000])
  page.unload()
  assert.equal(clock.timers.size, 0)
})

test('coupon cards show the same terms on both tabs and preserve owned status without a template', async () => {
  const template = {
    id: '42', name: ' 店庆 ', type: 'FULL_REDUCTION', discountAmount: '12.50',
    minAmount: '60.00', merchantId: '9007199254740993', endTime: null
  }
  const missing = {
    id: '43', userCouponId: '2', name: '', type: '', discountAmount: null, discountRate: null,
    minAmount: null, merchantId: null, endTime: null, status: 3
  }
  const page = createCouponPage(async ({ url }) => url === available ? success([template]) : success([
    { ...template, userCouponId: '1', status: 1 }, missing, { ...missing, userCouponId: '3', status: 2 }
  ]))
  await page.show()
  const [availableCard] = page.couponCards.value
  assert.deepEqual(availableCard.display, {
    name: '店庆', discount: '¥12.5', condition: '满60可用', scope: '店铺券 #9007199254740993', validity: '长期有效'
  })
  page.tab.value = 1
  const [used, unavailable, expired] = page.couponCards.value
  assert.deepEqual(used.display, availableCard.display)
  assert.equal(used.status, 1)
  assert.deepEqual(unavailable.display, {
    name: '优惠券 #43', discount: '', condition: '', scope: '', validity: '有效期未知'
  })
  assert.equal(unavailable.status, 3)
  assert.equal(expired.status, 2)
  assert.notEqual(unavailable.key, expired.key)
})

test('coupon terms handle dated discounts, zero thresholds and invalid amounts', () => {
  assert.deepEqual(couponDisplay({
    type: 'DISCOUNT', name: '  ', discountRate: '0.85', minAmount: null, endTime: '2026-12-31T15:00:00'
  }), { name: '优惠券', discount: '8.5折', condition: '无门槛', scope: '平台券', validity: '有效期至 2026-12-31' })
  for (const value of [null, undefined, '', 0, -1, 'invalid', Infinity]) {
    assert.equal(couponDisplay({ type: 'FLAT', discountAmount: value }).discount, '')
    assert.equal(couponDisplay({ type: 'DISCOUNT', discountRate: value }).discount, '')
  }
  assert.equal(couponDisplay({ type: 'DISCOUNT', discountRate: 1.1 }).discount, '')
})

test('both coupon tabs can retry the first page, and pagination retries only the failed page', async () => {
  const responses = new Map([
    [available, [{ code: 503, message: '领券服务暂不可用' }, success([])]],
    [mine, [new Error('查询超时'), success([{ userCouponId: 'first' }], 2)]],
    [secondMine, [{ code: 503, message: '优惠券加载失败' }, success([{ userCouponId: 'second' }], 2)]]
  ])
  const queries = []
  const page = createCouponPage(async ({ url }) => {
    queries.push(url)
    const result = responses.get(url).shift()
    if (result instanceof Error) throw result
    return result
  })

  const showing = page.show()
  assert.equal(page.lists[0].loading, true)
  assert.equal(page.lists[1].loading, true)
  await showing
  assert.equal(page.lists[0].failure?.message, '领券服务暂不可用')
  assert.equal(page.lists[1].failure?.message, '查询超时')
  await page.loadMore()
  assert.deepEqual(queries, [available, mine])

  await page.retryList()
  assert.equal(page.lists[0].failure, null)
  assert.equal(page.lists[0].page, 1)
  assert.equal(page.lists[0].rows.length, 0)
  assert.equal(page.lists[1].failure?.message, '查询超时')

  page.tab.value = 1
  await page.retryList()
  assert.equal(page.lists[1].rows[0].userCouponId, 'first')
  await page.loadMore()
  assert.equal(page.lists[1].failure?.page, 2)
  assert.equal(page.lists[1].rows[0].userCouponId, 'first')
  await page.retryList()
  assert.equal(page.lists[1].failure, null)
  assert.deepEqual(Array.from(page.lists[1].rows, row => row.userCouponId), ['first', 'second'])
  await page.loadMore()
  assert.deepEqual(queries, [available, mine, available, mine, secondMine, secondMine])
})

for (const [code, message] of [
  [70010001, '优惠券已下架'],
  [70010002, '优惠券已领完'],
  [70010003, '已达领取上限'],
  [70010004, '优惠券已过期'],
  [70010005, '优惠券尚不可领取']
]) {
  test(`claim rejection ${code} refreshes only the available coupons`, async () => {
    const template = { id: 'template' }
    const refreshed = code === 70010003 ? [{ ...template, claimLimitReached: true }] : []
    const claimed = '/api/v1/coupons/claim?templateId=template'
    const queries = []
    const page = createCouponPage(async ({ url, method }) => {
      queries.push(url)
      if (method === 'POST') return { code, message }
      if (url === summaries) return snapshot([])
      if (url === mine) return success([{ userCouponId: 'owned' }])
      assert.equal(url, available)
      return success(queries.length === 1 ? [template] : refreshed)
    })

    await page.show()
    await page.claim(template.id)
    await flush()

    assert.deepEqual(queries, [available, mine, summaries, claimed, available])
    assert.deepEqual(Array.from(page.lists[0].rows), refreshed)
    assert.equal(page.lists[1].rows[0].userCouponId, 'owned')
    assert.equal(page.tab.value, 0)
    assert.deepEqual(page.toasts, [message])
  })
}

test('a failed availability refresh after a claim rejection can be retried', async () => {
  const template = { id: 'template' }
  let availabilityQueries = 0
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') return { code: 70010002, message: '优惠券已领完' }
    if (url === mine) return success([])
    if (url === summaries) return snapshot([])
    assert.equal(url, available)
    return [success([template]), { code: 503, message: '优惠券加载失败' }, success([])][availabilityQueries++]
  })

  await page.show()
  await page.claim(template.id)
  await flush()
  assert.equal(page.lists[0].failure?.page, 1)
  assert.deepEqual(page.toasts, ['优惠券已领完'])

  await page.retryList()
  assert.equal(availabilityQueries, 3)
  assert.equal(page.lists[0].failure, null)
  assert.equal(page.lists[0].rows.length, 0)
})

test('an HTTP 499 claim stays pending when the first lookup fails and retries with reads only', async () => {
  const template = { id: 'template' }
  const oldCoupon = { id: template.id, userCouponId: 'previous' }
  const newCoupon = { id: template.id, userCouponId: 'new' }
  const firstCheck = deferred()
  const calls = []
  let owned = [oldCoupon]
  let mineQueries = 0
  const page = createCouponPage(async ({ url, method = 'GET' }) => {
    calls.push([method, url])
    if (url === available) return success([template])
    if (url === claimTemplate) return { code: 499 }
    if (url === mine) return success(owned)
    assert.equal(url, summaries)
    if (++mineQueries === 2) return firstCheck.promise
    return snapshot(owned)
  })

  await page.show()
  const claiming = page.claim(template.id)
  await flush()
  assert.equal(page.claiming.value, template.id)
  assert.equal(page.checkingClaims.value, true)
  await page.claim(template.id)
  await page.retryClaimResults()
  firstCheck.resolve({ code: 503, message: '查询失败' })
  await claiming
  assert.equal(page.claiming.value, null)
  assert.equal(page.pendingClaims.has(template.id), true)
  assert.equal(page.lists[1].failure, null)
  assert.deepEqual(calls.slice(2), [['GET', summaries], ['POST', claimTemplate], ['GET', available], ['GET', mine], ['GET', summaries]])

  await page.claim(template.id)
  await page.retryClaimResults()
  assert.equal(page.pendingClaims.has(template.id), true)
  assert.equal(page.tab.value, 0)
  assert.deepEqual(page.toasts, [])
  assert.deepEqual(calls.slice(7), [['GET', available], ['GET', mine], ['GET', summaries]])

  owned = [newCoupon, oldCoupon]
  await page.retryClaimResults()
  assert.equal(page.pendingClaims.has(template.id), false)
  assert.equal(page.tab.value, 1)
  assert.equal(page.lists[1].rows[0].userCouponId, 'new')
  assert.deepEqual(page.toasts, ['已查到新优惠券'])
  assert.deepEqual(calls.slice(10), [['GET', available], ['GET', mine], ['GET', summaries]])
})

for (const recovery of ['list retry', 'return']) {
  test(`a coupon ${recovery} resolves an HTTP 499 claim only from a fresh owned snapshot`, async () => {
    const old = { id: '42', userCouponId: 10 }
    const added = { id: 42, userCouponId: '11' }
    let writes = 0
    let reads = 0
    const page = createCouponPage(async ({ url, method }) => {
      if (method === 'POST') { writes++; return { code: 499 } }
      if (url === available) return success([{ id: writes ? '42' : 42 }])
      if (url === mine) {
        if (++reads === 2) return { code: 503 }
        return success(reads > 2 ? [added, old] : [old], 2)
      }
      assert.equal(url, summaries)
      return snapshot(reads > 2 ? [added, old] : [old])
    })
    await page.show()
    await page.claim(42)
    assert.equal(page.pendingClaims.size, 1)
    await page.claim(page.lists[0].rows[0].id)
    assert.equal(writes, 1)
    if (recovery === 'list retry') {
      page.tab.value = 1
      await page.retryList()
    } else {
      page.hide()
      await page.show()
    }
    assert.equal(page.pendingClaims.size, 0)
    assert.equal(page.lists[1].rows[0], added)
    assert.equal(page.tab.value, 1)
    await page.show()
    await page.retryClaimResults()
    assert.deepEqual(page.toasts, ['已查到新优惠券'])
    assert.equal(writes, 1)
  })
}

test('a successful coupon claim reports the POST result once even when the new coupon is visible', async () => {
  let claimed = false
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') { claimed = true; return { code: 200 } }
    if (url === available) return success([{ id: 'template', claimLimitReached: claimed }])
    if (url === summaries) return snapshot([])
    return success(claimed ? [{ id: 'template', userCouponId: 'new' }] : [])
  })
  await page.show()
  await page.claim('template')
  await page.show()
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.tab.value, 1)
  assert.deepEqual(page.toasts, ['领取成功'])
})

test('coupon pagination cannot confirm a pending claim from an older coupon outside the first page', async () => {
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') return { code: -1 }
    if (url === available) return success([{ id: 'template' }])
    if (url === summaries) return snapshot(['old', 'older'].map(userCouponId => ({ id: 'template', userCouponId })))
    if (url === secondMine) return success([{ id: 'template', userCouponId: 'older' }], 2)
    return success([{ id: 'template', userCouponId: 'old' }], 2)
  })
  await page.show()
  await page.claim('template')
  page.tab.value = 1
  await page.loadMore()
  assert.equal(page.lists[1].page, 2)
  assert.equal(page.pendingClaims.size, 1)
  assert.deepEqual(page.toasts, [])
})

test('claim snapshots find a new coupon on page two without attributing another device’s claim to this request', async () => {
  const id = '9007199254740993'
  const old = { id, userCouponId: '9007199254740992' }
  const added = { id, userCouponId: '9007199254740993' }
  const others = Array.from({ length: 20 }, (_, i) => ({ id: '9007199254740992', userCouponId: i }))
  let owned = [...others, old]
  let writes = 0
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') {
      writes++
      // An old coupon moves to page one as an unrelated template is claimed.
      owned = [old, { id: 'other', userCouponId: 'other' }, ...others]
      return { code: 408 }
    }
    if (url === available) return success([{ id }])
    if (url === summaries) return snapshot(owned)
    if (url === secondMine) return success(owned.slice(20), owned.length)
    return success(owned.slice(0, 20), owned.length)
  })
  await page.show()
  await page.claim(id)
  assert.equal(page.pendingClaims.has(id), true)
  assert.deepEqual(page.toasts, [])
  owned = [...others, added, old]
  await page.retryClaimResults()
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.tab.value, 1)
  assert.deepEqual(Array.from(page.lists[1].rows), others)
  assert.deepEqual(page.toasts, ['已查到新优惠券'])
  assert.deepEqual(page.toastIcons, ['none'])
  await page.loadMore()
  assert.equal(page.lists[1].rows[20], added)
  assert.equal(writes, 1)
})

test('an incomplete coupon baseline or expired session cannot initiate a claim', async () => {
  const responses = [snapshot([{ id: 'template' }]), snapshot([null]), { code: 401 }]
  const writes = []
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') writes.push(url)
    if (url === summaries) return responses.shift()
    if (url === mine) return success([{ id: 'template', userCouponId: 'owned' }])
    return success([{ id: 'template' }])
  })
  await page.show()
  for (let i = 0; i < 3; i++) await page.claim('template')
  assert.deepEqual(writes, [])
  assert.equal(page.lists[1].rows.length, 0)
  assert.equal(page.claiming.value, null)
  assert.equal(page.pendingClaims.size, 0)
})

test('available pagination replaces an expired template with the shifted last coupon and reschedules expiry', async () => {
  const coupons = Array.from({ length: 21 }, (_, id) => ({ id }))
  coupons[0].endTime = '2026-01-02 00:00:00'
  coupons[20].endTime = '2026-01-02 00:01:00'
  const responses = [success(coupons.slice(0, 20), 21), success([], 20), success(coupons.slice(1))]
  const calls = []
  const page = createCouponPage(async ({ url }) => {
    calls.push(url)
    return url === mine ? success([]) : responses.shift()
  })
  await page.show()
  page.clock.now += 1000
  await page.loadMore()
  await page.loadMore()
  assert.deepEqual(Array.from(page.lists[0].rows), coupons.slice(1))
  assert.equal(page.lists[0].page, 1)
  assert.equal(page.lists[0].total, 20)
  assert.deepEqual([...page.clock.timers.values()], [60000])
  assert.deepEqual(calls, [available, mine, secondAvailable, available])
})

test('owned pagination rebuilds by userCouponId without treating the rebuilt first page as claim confirmation', async () => {
  const owned = Array.from({ length: 21 }, (_, userCouponId) => ({ id: 'template', userCouponId }))
  const first = success(owned.slice(0, 20), 21)
  const updated = [{ id: 'template', userCouponId: 'new' }, ...owned.slice(0, 20)]
  const reads = [
    first, first, success([{ id: 'template', userCouponId: '19' }], 21),
    success(updated.slice(0, 20), 21), success(updated.slice(20), 21)
  ]
  const calls = []
  const page = createCouponPage(async ({ url, method }) => {
    calls.push(url)
    if (method === 'POST') return { code: 499 }
    if (url === summaries) return snapshot(owned)
    return url === available ? success([{ id: 'template' }]) : reads.shift()
  })
  await page.show()
  await page.claim('template')
  page.tab.value = 1
  await page.loadMore()
  assert.deepEqual(Array.from(page.lists[1].rows), updated)
  assert.deepEqual(calls, [available, mine, summaries, claimTemplate, available, mine, summaries, secondMine, mine, secondMine])
  assert.equal(page.pendingClaims.size, 1)
  assert.deepEqual(page.toasts, [])
})

test('a failed coupon rebuild keeps the previous list and retries only its own tab from page one', async () => {
  const first = Array.from({ length: 20 }, (_, id) => ({ id }))
  const updated = [{ id: 21 }, ...first]
  const responses = [
    success(first, 21), success([{ id: 19 }], 21), success(updated.slice(0, 20), 21),
    { code: 503 }, success(updated.slice(0, 20), 21), success(updated.slice(20), 21)
  ]
  const calls = []
  const page = createCouponPage(async ({ url }) => {
    calls.push(url)
    return url === mine ? success([]) : responses.shift()
  })
  await page.show()
  await page.loadMore()
  assert.equal(page.lists[0].failure?.page, 2)
  assert.equal(page.lists[0].page, 1)
  assert.deepEqual(Array.from(page.lists[0].rows), first)
  assert.equal(page.lists[1].failure, null)
  await page.retryList()
  assert.deepEqual(calls, [available, mine, secondAvailable, available, secondAvailable, available, secondAvailable])
  assert.deepEqual(Array.from(page.lists[0].rows), updated)
  assert.equal(page.lists[0].failure, null)
})

test('switching accounts discards an in-flight coupon rebuild before it can read another page', async () => {
  const old = deferred()
  const first = Array.from({ length: 20 }, (_, id) => ({ id }))
  const responses = [success(first, 21), success([], 20), old.promise]
  const calls = []
  const page = createCouponPage(async ({ url }, token) => {
    if (url === mine) return success([])
    calls.push(url)
    return token === 'first-session' ? responses.shift() : success([{ id: 'current' }])
  })
  await page.show()
  const loading = page.loadMore()
  await flush()
  page.changeToken('second-session')
  old.resolve(success(first, 21))
  await loading
  await flush()
  assert.deepEqual(calls, [available, secondAvailable, available, available])
  assert.deepEqual(Array.from(page.lists[0].rows), [{ id: 'current' }])
  assert.equal(page.lists[0].failure, null)
})

test('a hidden coupon claim lookup does not notify another page', async () => {
  const check = deferred()
  let posted = false
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') { posted = true; return { code: 408 } }
    if (url === summaries) return posted ? check.promise : snapshot([])
    return success([])
  })
  await page.show()
  const claiming = page.claim('template')
  await flush()
  page.hide()
  check.resolve(snapshot([{ id: 'template', userCouponId: 'new' }]))
  await claiming
  assert.deepEqual(page.toasts, [])
  await page.show()
  assert.equal(page.pendingClaims.size, 0)
})

test('an HTTP 408 claim refreshes both lists and reports only the newly observed coupon', async () => {
  const template = { id: 'template' }
  const calls = []
  let claimed = false
  const page = createCouponPage(async ({ url, method = 'GET' }) => {
    calls.push([method, url])
    if (url === claimTemplate) {
      claimed = true
      return { code: 408 }
    }
    if (url === available) return success([{ ...template, claimLimitReached: claimed }])
    const owned = claimed ? [{ id: template.id, userCouponId: 'new' }] : []
    if (url === summaries) return snapshot(owned)
    assert.equal(url, mine)
    return success(owned)
  })

  await page.show()
  await page.claim(template.id)
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.lists[0].rows[0].claimLimitReached, true)
  assert.equal(page.lists[1].rows[0].userCouponId, 'new')
  assert.equal(page.tab.value, 1)
  assert.deepEqual(page.toasts, ['已查到新优惠券'])
  assert.deepEqual(calls.slice(2), [['GET', summaries], ['POST', claimTemplate], ['GET', available], ['GET', mine], ['GET', summaries]])
})

test('a failed owned-coupon baseline can be retried before sending any claim', async () => {
  const template = { id: 42 }
  const oldCoupon = { id: template.id, userCouponId: 11 }
  const firstBaseline = deferred()
  let owned = [oldCoupon]
  let reads = 0
  let writes = 0
  const page = createCouponPage(async ({ url, method }) => {
    if (url === available) return success([template])
    if (method === 'POST') {
      assert.equal(url, '/api/v1/coupons/claim?templateId=42')
      writes++
      owned = [{ id: '42', userCouponId: '11' }, { id: 43, userCouponId: 12 }]
      return { code: 408 }
    }
    if (url === mine) return success(owned)
    assert.equal(url, summaries)
    if (++reads === 1) return firstBaseline.promise
    if (reads === 2) return { code: 200, data: {} }
    return snapshot(owned)
  })

  const showing = page.show()
  const firstClaim = page.claim(template.id)
  assert.equal(writes, 0)
  assert.equal(reads, 1)
  firstBaseline.resolve({ code: 503 })
  await Promise.all([showing, firstClaim])
  await page.claim(template.id)
  assert.equal(writes, 0)
  assert.equal(page.claiming.value, null)
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.toasts.at(-1), '我的券加载失败，请重试领取')

  await page.claim(template.id)
  assert.equal(writes, 1)
  assert.equal(page.pendingClaims.has(String(template.id)), true)
  assert.equal(page.tab.value, 0)
  owned = [{ id: '42', userCouponId: '13' }, ...owned]
  await page.retryClaimResults()
  assert.equal(writes, 1)
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.tab.value, 1)
  assert.equal(page.toasts.at(-1), '已查到新优惠券')
})

test('changing accounts while reading the baseline discards the pending claim intent', async () => {
  const baseline = deferred()
  const writes = []
  const page = createCouponPage(async ({ url, method }, token) => {
    if (method === 'POST') {
      writes.push(token)
      return { code: 200 }
    }
    if (url === summaries && token === 'first-session') return baseline.promise
    return success([])
  })
  const showing = page.show()
  const claiming = page.claim('template')
  page.changeToken('second-session')
  await flush()
  baseline.resolve(snapshot([]))
  await Promise.all([showing, claiming])
  assert.deepEqual(writes, [])
  assert.deepEqual(page.toasts, [])
  assert.equal(page.claiming.value, null)
})

test('claim confirmation starts an owned-coupon read after the submission settles', async () => {
  const template = { id: 'template' }
  const ownedCoupon = { id: template.id, userCouponId: 'new' }
  const posting = deferred()
  const earlierRead = deferred()
  let mineReads = 0
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') return posting.promise
    if (url === available) return success([template])
    if (url === summaries) return snapshot(mineReads === 3 ? [ownedCoupon] : [])
    if (++mineReads === 2) return earlierRead.promise
    return success(mineReads === 3 ? [ownedCoupon] : [])
  })

  await page.show()
  const claiming = page.claim(template.id)
  await flush()
  const showing = page.show()
  posting.resolve({ code: 408 })
  await flush()
  assert.equal(mineReads, 3)
  earlierRead.resolve(success([]))
  await Promise.all([claiming, showing])
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.lists[1].rows[0], ownedCoupon)
  assert.deepEqual(page.toasts, ['已查到新优惠券'])
})

test('an old claim lookup cannot publish results or unlock a new account’s lookup', async () => {
  const template = { id: 'template' }
  const oldCheck = deferred()
  const newCheck = deferred()
  const reads = new Map()
  const page = createCouponPage(async ({ url, method }, token) => {
    if (method === 'POST') return { code: 408 }
    if (url === available) return success([template])
    if (url === mine) {
      if (!reads.has(token)) return success([])
      const result = await (token === 'first-session' ? oldCheck.promise : newCheck.promise)
      return success(result.data)
    }
    assert.equal(url, summaries)
    const calls = (reads.get(token) || 0) + 1
    reads.set(token, calls)
    if (calls === 1) return snapshot([])
    return token === 'first-session' ? oldCheck.promise : newCheck.promise
  })

  await page.show()
  const oldClaim = page.claim(template.id)
  await flush()
  assert.equal(page.pendingClaims.has(template.id), true)
  page.changeToken('second-session')
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.checkingClaims.value, false)
  await flush()
  const newClaim = page.claim(template.id)
  await flush()

  oldCheck.resolve(snapshot([{ id: template.id, userCouponId: 'old' }]))
  await oldClaim
  assert.equal(page.lists[1].rows.length, 0)
  assert.equal(page.claiming.value, template.id)
  assert.equal(page.checkingClaims.value, true)
  assert.equal(page.pendingClaims.has(template.id), true)
  assert.deepEqual(page.toasts, [])

  newCheck.resolve(snapshot([{ id: template.id, userCouponId: 'new' }]))
  await newClaim
  assert.equal(page.lists[1].rows[0].userCouponId, 'new')
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.checkingClaims.value, false)
  assert.deepEqual(page.toasts, ['已查到新优惠券'])
})

async function checkUnauthorizedRefresh({ http401 }) {
  const oldAvailable = deferred()
  const publicResult = deferred()
  let expire = false
  const page = createCouponPage(async ({ url, auth }) => {
    if (url === publicCoupons) {
      assert.equal(auth, false)
      return publicResult.promise
    }
    assert.equal(auth, true)
    if (url === available) return expire ? oldAvailable.promise : success([{ id: 'personalized' }])
    assert.equal(url, mine)
    if (!expire) return success([{ userCouponId: 'previous' }])
    if (http401) page.changeToken('')
    return { code: 401 }
  })
  await page.show()
  assert.equal(page.lists[0].rows.length, 1)
  assert.equal(page.lists[1].rows.length, 1)

  expire = true
  const refreshing = page.show()
  if (!http401) await flush()
  assert.equal(page.lists[0].rows.length, 0)
  assert.equal(page.lists[1].rows.length, 0)
  oldAvailable.resolve(success([{ id: 'outdated' }]))
  await refreshing
  assert.equal(page.lists[0].loading, true)
  assert.equal(page.lists[0].rows.length, 0)
  assert.equal(page.lists[1].failure, null)
  publicResult.resolve(success([{ id: 'public' }]))
  await flush()
  assert.equal(page.lists[0].loading, false)
  assert.equal(page.lists[0].rows[0].id, 'public')
  assert.equal(page.lists[1].rows.length, 0)
}

test('an HTTP 401 on refresh clears account coupons and ignores delayed personalized results', () =>
  checkUnauthorizedRefresh({ http401: true }))

test('a coupon API response with code 401 also clears account coupons', () =>
  checkUnauthorizedRefresh({ http401: false }))

test('a coupon claim business 401 clears private coupons and reloads public offers', async () => {
  const page = createCouponPage(async ({ url }) => {
    if (url === available) return success([{ id: 'template' }])
    if (url === mine) return success([{ userCouponId: 'private' }])
    if (url === summaries) return snapshot([])
    if (url === publicCoupons) return success([{ id: 'public' }])
    assert.equal(url, claimTemplate)
    return { code: 401 }
  })
  await page.show()
  await page.claim('template')
  await flush()
  assert.equal(page.lists[0].rows[0].id, 'public')
  assert.equal(page.lists[1].rows.length, 0)
  assert.equal(page.pendingClaims.size, 0)
  assert.equal(page.claiming.value, null)
  assert.deepEqual(page.toasts, [])
})

async function checkClaimSessionSwitch(previousResponse) {
  const previousClaim = deferred()
  const currentClaim = deferred()
  const availabilitySessions = []
  const claimSessions = []
  const page = createCouponPage(async ({ url, method }, token) => {
    if (method === 'POST') {
      claimSessions.push(token)
      return token === 'first-session' ? previousClaim.promise : currentClaim.promise
    }
    if (url === summaries) return snapshot([])
    if (url === mine) return success([{ userCouponId: token === 'first-session' ? 'previous' : 'current' }])
    assert.equal(url, available)
    availabilitySessions.push(token)
    return success([{ id: token }])
  })

  await page.show()
  const claimingBeforeSwitch = page.claim('first-template')
  await flush()
  assert.equal(page.lists[0].rows[0].id, 'first-session')
  page.changeToken('second-session')
  assert.equal(page.lists[0].rows.length, 0)
  assert.equal(page.lists[1].rows.length, 0)
  assert.equal(page.claiming.value, null)
  const claimingAfterSwitch = page.claim('second-template')

  previousClaim.resolve(previousResponse)
  await claimingBeforeSwitch
  await flush()
  assert.equal(page.lists[1].rows[0].userCouponId, 'current')
  assert.equal(page.claiming.value, 'second-template')
  assert.equal(page.tab.value, 0)
  assert.deepEqual(page.toasts, [])
  assert.deepEqual(availabilitySessions, ['first-session', 'second-session'])
  assert.deepEqual(claimSessions, ['first-session', 'second-session'])

  currentClaim.reject(new Error('领取超时'))
  await claimingAfterSwitch
  assert.equal(page.claiming.value, null)
  assert.equal(page.pendingClaims.has('second-template'), true)
  assert.deepEqual(page.toasts, [])
}

test('switching accounts ignores an old private response and a successful claim', () =>
  checkClaimSessionSwitch({ code: 200 }))
test('switching accounts ignores an old claim rejection without refreshing the new list', () =>
  checkClaimSessionSwitch({ code: 70010005, message: '优惠券尚不可领取' }))
test('a late coupon claim 401 cannot log out the next buyer', () =>
  checkClaimSessionSwitch({ code: 401 }))

async function createCouponRequest(send) {
  const api = (await readFile(new URL('utils/api.js', root), 'utf8'))
    .replace(/^import .+$|^export default .+$/gm, '').replace(/^export /gm, '')
    .replace('import.meta.env.VITE_API_BASE_URL', 'undefined')
  return runInNewContext(`${api}\nrequest`, {
    token: { value: 'first-session' }, sessionVersion: 0, uni: { request: send }
  })
}

test('an empty claim response after switching buyers leaves the original claim available for reconciliation', async () => {
  const storage = new Map()
  const late = deferred()
  let writes = 0
  const request = await createCouponRequest(({ method, url, success: respond }) => {
    if (method === 'POST') {
      writes++
      return late.resolve(respond)
    }
    respond({ statusCode: 200, data: url.endsWith(summaries) ? snapshot([]) : success([]) })
  })
  const page = createCouponPage(request, { storage })
  await page.show()
  const posting = page.claim(42)
  const respond = await late.promise
  const original = page.pendingClaims.get('42')
  page.changeToken('second-session', 'second-buyer')
  respond({ statusCode: 200, data: '' })
  await posting
  await flush()
  assert.equal(page.pendingClaims.size, 0)
  assert.deepEqual(page.toasts, [])
  page.changeToken('renewed', 'first-buyer')
  await flush()
  assert.equal(page.pendingClaims.get('42')?.id, original.id)
  await page.claim(42)
  assert.equal(writes, 1)
})

test('a restored claim compares the original buyer and template snapshot before allowing another claim',
  () => verifyRestoredClaim({ statusCode: 499, data: { code: 400 } }))

for (const data of ['', null, {}, { code: '200' }, { code: 0 }]) {
  test(`claim keeps the buyer's record after HTTP 200 with body ${JSON.stringify(data)}`,
    () => verifyRestoredClaim({ statusCode: 200, data }))
}

async function verifyRestoredClaim(response) {
  const storage = new Map()
  const template = { id: 42, name: '双份券', perUserLimit: 2 }
  const previous = { id: '42', userCouponId: '9007199254740993' }
  let owned = [previous, { id: '43', userCouponId: 'other' }]
  let writes = 0
  let unavailable = false
  const request = await createCouponRequest(({ url, method, success: respond }) => {
    if (method === 'POST') {
      writes++
      unavailable = true
      return respond(response)
    }
    if (url.endsWith(summaries)) {
      return respond(unavailable ? { statusCode: 503 } : { statusCode: 200, data: snapshot(owned) })
    }
    respond({ statusCode: 200, data: success(url.endsWith(available) ? [template] : owned) })
  })
  const first = createCouponPage(request, { storage })
  await first.show()
  await first.claim(42)
  assert.deepEqual(first.toasts, [])
  assert.equal(first.pendingClaims.size, 1)
  first.unload()
  assert.deepEqual([...storage.values()][0][0].previousIds, [previous.userCouponId])

  const restored = createCouponPage(request, { storage })
  await restored.show()
  await restored.claim('42')
  assert.equal(writes, 1)
  assert.equal(restored.pendingClaims.size, 1)
  restored.changeToken('second', 'other-buyer')
  await flush()
  assert.equal(restored.pendingClaims.size, 0)
  unavailable = false
  restored.changeToken('renewed', 'first-buyer')
  await flush()
  assert.equal(restored.pendingClaims.size, 1)
  owned = [...owned, { id: 42, userCouponId: '9007199254740994' }]
  await restored.retryClaimResults()
  assert.equal(restored.pendingClaims.size, 0)
  assert.equal(storage.size, 0)
  assert.equal(writes, 1)
  assert.equal(restored.tab.value, 1)
  assert.deepEqual(restored.toasts, ['已查到新优惠券'])
}

test('claim intents are durable before POST and a late success cannot erase a replacement after ending a check', async () => {
  const storage = new Map()
  const late = deferred()
  let writes = 0
  let modal
  const request = async ({ url, method }) => {
    if (method === 'POST') return ++writes === 1 ? late.promise : { code: 408 }
    return url === summaries ? snapshot([]) : success([])
  }
  const first = createCouponPage(request, { storage })
  await first.show()
  const posting = first.claim('42')
  await flush()
  first.unload()
  const next = createCouponPage(request, { storage, showModal(options) { modal = options } })
  await next.show()
  const original = next.pendingClaims.get('42')
  assert.ok(original)
  await next.claim(42)
  assert.equal(writes, 1)
  next.endClaimCheck(original)
  modal.success({ confirm: false })
  assert.equal(storage.size, 1)
  next.endClaimCheck(original)
  modal.success({ confirm: true })
  assert.equal(storage.size, 0)
  assert.equal(writes, 1)
  await next.claim(42)
  const replacement = next.pendingClaims.get('42')
  assert.notEqual(replacement.id, original.id)
  late.resolve({ code: 200 })
  await posting
  assert.equal([...storage.values()][0][0].id, replacement.id)
  assert.equal(writes, 2)
  assert.deepEqual(first.toasts, [])
})

test('claim storage failures prevent writes and definite success or rejection removes only that template', async () => {
  const storage = new Map()
  const writes = []
  const page = createCouponPage(async ({ url, method }) => {
    if (method === 'POST') {
      writes.push(url)
      return { code: [499, 70010005, 200][writes.length - 1] }
    }
    return url === summaries ? snapshot([]) : success([])
  }, { storage })
  await page.show()
  storage.set = () => { throw new Error('full') }
  await page.claim(41)
  assert.equal(writes.length, 0)
  delete storage.set
  await page.claim(42)
  await page.claim(43)
  await page.claim(44)
  assert.deepEqual([...storage.values()][0].map(item => item.templateId), ['42'])
  assert.deepEqual([...page.pendingClaims.keys()], ['42'])
})
