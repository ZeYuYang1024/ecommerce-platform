import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'
import { runInNewContext } from 'node:vm'

const root = new URL('../', import.meta.url)
const cartSource = await readFile(new URL('stores/cart.js', root), 'utf8')
const couponSource = await readFile(new URL('pages/coupon/index.vue', root), 'utf8')
const setup = couponSource.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')
const available = '/api/v1/coupons/available/me?page=1&size=20'
const mine = '/api/v1/coupons/mine?page=1&size=20'
const secondMine = '/api/v1/coupons/mine?page=2&size=20'
const publicCoupons = '/api/v1/coupons/available?page=1&size=20'
const success = (records, total = records.length) => ({ code: 200, data: { records, total } })
const flush = () => new Promise(resolve => setImmediate(resolve))

function deferred() {
  let resolve, reject
  const promise = new Promise((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}

function createCouponPage(request) {
  const lifecycle = {}
  const toasts = []
  let tokenChanged
  function changeToken(token) {
    auth.token = token
    tokenChanged()
  }
  const auth = {
    token: 'first-session',
    get isLogin() { return Boolean(this.token) },
    logout: () => changeToken('')
  }
  const page = runInNewContext(`${setup}\n({ tab, lists, retryList, claiming, claim })`, {
    ref: value => ({ value }),
    computed: get => ({ get value() { return get() } }),
    reactive: value => value,
    watch(_source, callback, options) {
      assert.equal(options.flush, 'sync')
      tokenChanged = callback
    },
    onShow: callback => { lifecycle.show = callback },
    onReachBottom: callback => { lifecycle.loadMore = callback },
    onHide() {},
    onUnload() {},
    useAuthStore: () => auth,
    request: options => request(options, auth.token),
    uni: { showToast: ({ title }) => toasts.push(title) }
  })
  return { ...page, ...lifecycle, toasts, changeToken }
}

test('successful add-to-cart refreshes only the session that submitted it', () => {
  assert.match(cartSource, /async function addToCart\(item\) \{\s*const requestToken = token\.value[\s\S]*?if \(res\.code === 200 && requestToken === token\.value\) await fetchCart\(\)/)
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
      if (url === mine) return success([{ userCouponId: 'owned' }])
      assert.equal(url, available)
      return success(queries.length === 1 ? [template] : refreshed)
    })

    await page.show()
    await page.claim(template.id)
    await flush()

    assert.deepEqual(queries, [available, mine, claimed, available])
    assert.deepEqual(page.lists[0].rows, refreshed)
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

async function checkClaimSessionSwitch(previousResponse) {
  const previousMine = deferred()
  const previousClaim = deferred()
  const currentClaim = deferred()
  const availabilitySessions = []
  const page = createCouponPage(async ({ url, method }, token) => {
    if (method === 'POST') return token === 'first-session' ? previousClaim.promise : currentClaim.promise
    if (url === mine) return token === 'first-session' ? previousMine.promise : success([{ userCouponId: 'current' }])
    assert.equal(url, available)
    availabilitySessions.push(token)
    return success([{ id: token }])
  })

  const showing = page.show()
  const claimingBeforeSwitch = page.claim('first-template')
  await flush()
  assert.equal(page.lists[0].rows[0].id, 'first-session')
  page.changeToken('second-session')
  assert.equal(page.lists[0].rows.length, 0)
  assert.equal(page.lists[1].rows.length, 0)
  assert.equal(page.claiming.value, null)
  const claimingAfterSwitch = page.claim('second-template')

  previousMine.resolve(success([{ userCouponId: 'previous' }]))
  previousClaim.resolve(previousResponse)
  await Promise.all([showing, claimingBeforeSwitch])
  assert.equal(page.lists[1].rows[0].userCouponId, 'current')
  assert.equal(page.claiming.value, 'second-template')
  assert.equal(page.tab.value, 0)
  assert.deepEqual(page.toasts, [])
  assert.deepEqual(availabilitySessions, ['first-session', 'second-session'])

  currentClaim.reject(new Error('领取超时'))
  await claimingAfterSwitch
  assert.equal(page.claiming.value, null)
  assert.deepEqual(page.toasts, ['领取超时'])
}

test('switching accounts ignores an old private response and a successful claim', () =>
  checkClaimSessionSwitch({ code: 200 }))
test('switching accounts ignores an old claim rejection without refreshing the new list', () =>
  checkClaimSessionSwitch({ code: 70010005, message: '优惠券尚不可领取' }))
