import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { orderStatusLabel } from '../utils/orderStatus.js'
import { parsePlatformTime } from '../utils/platformTime.js'
import * as paymentRequests from '../utils/paymentRequestState.js'
import { itemDisplayName, skuDisplayName, skuOptions } from '../utils/skuDisplay.js'

const readSource = path => readFile(new URL(path, import.meta.url), 'utf8')
const withoutImports = source => source.replace(/^import .+$/gm, '')
const ref = value => ({ value })
const computed = get => ({ get value() { return get() } })
const flush = () => new Promise(resolve => setImmediate(resolve))
const readPageScript = async path => withoutImports(
  (await readSource(path)).match(/<script setup>([\s\S]+?)<\/script>/)[1]
)

async function createLoginFlow(request, storage = new Map()) {
  const sessionScript = withoutImports(await readSource('../utils/session.js')).replace(/^export /gm, '')
  const authScript = withoutImports(await readSource('../stores/auth.js')).replace(/^export /gm, '')
  const setup = await readPageScript('../pages/login/index.vue')
  const session = runInNewContext(`${sessionScript}\n;({ token, userInfo, saveSession, clearSession })`, {
    shallowRef: ref,
    uni: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key)
    }
  })
  const useAuthStore = runInNewContext(`${authScript}\nuseAuthStore`, { ...session, request })
  return {
    auth: useAuthStore(), storage,
    page(name) {
      let unload
      const actions = []
      const page = runInNewContext(`${setup}\n;({ username, password, doLogin, loading })`, {
        ref, useAuthStore,
        onUnload(callback) { unload = callback },
        getCurrentPages: () => [{}, {}],
        uni: {
          showToast: ({ title }) => actions.push(title),
          navigateBack: () => actions.push('navigateBack')
        }
      })
      page.username.value = name
      page.password.value = 'password'
      return { ...page, actions, unload: () => unload() }
    }
  }
}

const loginSuccess = username => ({ code: 200, data: { token: `token-${username}`, username, userId: username } })

async function createApi(send) {
  const sessionScript = withoutImports(await readSource('../utils/session.js'))
  const apiScript = withoutImports(await readSource('../utils/api.js'))
    .replace('import.meta.env.VITE_API_BASE_URL', 'undefined')
    .replace(/^export default .+$/m, '')
  const storage = new Map()
  const { token, saveSession, clearSession, request } = runInNewContext(
    `${[sessionScript, apiScript].join('\n').replace(/^export /gm, '')}\n;({ token, saveSession, clearSession, request })`,
    {
      shallowRef: ref,
      uni: {
        getStorageSync: key => storage.get(key),
        setStorageSync: (key, value) => storage.set(key, value),
        removeStorageSync: key => storage.delete(key),
        request: send
      }
    }
  )

  return { token, saveSession, clearSession, request, storage }
}

test('only a 401 from the current session can clear a reused mini program token', async () => {
  const requests = []
  const { token, saveSession, clearSession, request, storage } = await createApi(options => requests.push(options))
  const buyer = loginSuccess('buyer-a').data
  saveSession(buyer)
  const oldRequest = request({ url: '/api/v1/cart' })
  clearSession()
  saveSession(buyer)
  const currentRequest = request({ url: '/api/v1/cart' })
  requests[0].success({ statusCode: 401, data: { code: 400 } })
  assert.equal((await oldRequest).code, 401)
  assert.equal(token.value, buyer.token)
  assert.equal(storage.get('userInfo').userId, buyer.userId)
  requests[1].success({ statusCode: 401, data: { code: 400 } })
  assert.equal((await currentRequest).code, 401)
  assert.equal(token.value, '')
  assert.equal(storage.size, 0)
})

test('login rejects blank credentials and preserves spaces in valid credentials', async () => {
  const credentials = []
  const { page } = await createLoginFlow(({ data }) => {
    credentials.push({ ...data })
    return loginSuccess(data.username)
  })
  const login = page('   ')
  await login.doLogin()
  login.username.value = ' buyer '
  login.password.value = '   '
  await login.doLogin()
  assert.deepEqual(credentials, [])
  assert.deepEqual(login.actions, ['请输入用户名和密码', '请输入用户名和密码'])

  login.password.value = ' password '
  await login.doLogin()
  assert.deepEqual(credentials, [{ username: ' buyer ', password: ' password ' }])
  assert.equal(login.actions.at(-1), 'navigateBack')
})

test('a failed login write cannot publish a partial session, even briefly or after restart', async () => {
  for (const failAt of [1, 2]) {
    const storage = new Map()
    const request = ({ data }) => loginSuccess(data.username)
    const { auth, page } = await createLoginFlow(request, storage)
    const observed = []
    storage.set = (key, value) => {
      observed.push([auth.token, auth.userInfo])
      if (observed.length === failAt) throw new Error('storage full')
      return Map.prototype.set.call(storage, key, value)
    }
    const login = page('buyer')
    await login.doLogin()
    assert.deepEqual(observed, Array(failAt).fill(['', null]))
    assert.deepEqual(login.actions, ['登录失败'])
    assert.equal(auth.isLogin, false)
    assert.equal(auth.userInfo, null)
    assert.equal(storage.size, 0)
    assert.equal((await createLoginFlow(request, storage)).auth.isLogin, false)

    await login.doLogin()
    assert.equal(login.actions.at(-1), 'navigateBack')
    const restarted = await createLoginFlow(request, storage)
    assert.equal(restarted.auth.token, 'token-buyer')
    assert.equal(restarted.auth.userInfo.userId, 'buyer')
  }
})

test('a failed account switch leaves neither the previous token nor the new buyer on restart', async () => {
  const storage = new Map([['token', 'old-token'], ['userInfo', { userId: 'old', username: 'old' }]])
  const { auth, page } = await createLoginFlow(() => loginSuccess('new'), storage)
  assert.equal(auth.token, 'old-token')
  storage.set = (key, value) => {
    if (key === 'token') throw new Error('token write failed')
    return Map.prototype.set.call(storage, key, value)
  }
  const login = page('new')
  await login.doLogin()
  assert.deepEqual(login.actions, ['登录失败'])
  assert.equal(auth.isLogin, false)
  assert.equal(auth.userInfo, null)
  assert.equal(storage.size, 0)
  assert.equal((await createLoginFlow(null, storage)).auth.isLogin, false)
})

test('startup discards incomplete credentials and login rejects a missing buyer ID', async () => {
  for (const saved of [{ token: 'old' }, { userInfo: { userId: 'old' } }, { token: 'old', userInfo: {} }]) {
    const storage = new Map(Object.entries(saved))
    const { auth, page } = await createLoginFlow(() => ({ code: 200, data: { token: 'new' } }), storage)
    assert.equal(auth.isLogin, false)
    assert.equal(auth.userInfo, null)
    assert.equal(storage.size, 0)
    const login = page('new')
    await login.doLogin()
    assert.deepEqual(login.actions, ['登录失败'])
    assert.equal(auth.isLogin, false)
    assert.equal(storage.size, 0)
  }
})

test('logging out invalidates an in-flight login even when there is no saved token', async () => {
  const response = deferredResponse()
  const { auth, storage, page } = await createLoginFlow(() => response.promise)
  const login = page('buyer-a')
  const attempt = login.doLogin()
  auth.logout()
  response.resolve(loginSuccess('buyer-a'))
  await attempt

  assert.equal(auth.isLogin, false)
  assert.equal(auth.userInfo, null)
  assert.equal(storage.size, 0)
  assert.deepEqual(login.actions, [])
  assert.equal(login.loading.value, false)
})

test('a superseded login cannot overwrite the current session or navigate', async () => {
  const oldResponse = deferredResponse()
  const currentResponse = deferredResponse()
  const { auth, storage, page } = await createLoginFlow(({ data, auth }) => {
    assert.equal(auth, false)
    return data.username === 'buyer-a' ? oldResponse.promise : currentResponse.promise
  })
  const oldPage = page('buyer-a')
  const newPage = page('buyer-b')
  const oldAttempt = oldPage.doLogin()
  const currentAttempt = newPage.doLogin()
  currentResponse.resolve(loginSuccess('buyer-b'))
  await currentAttempt
  oldResponse.resolve(loginSuccess('buyer-a'))
  await oldAttempt

  assert.equal(auth.token, 'token-buyer-b')
  assert.equal(auth.userInfo.username, 'buyer-b')
  assert.equal(storage.get('token'), 'token-buyer-b')
  assert.equal(storage.get('userInfo').username, 'buyer-b')
  assert.deepEqual(oldPage.actions, [])
  assert.deepEqual(newPage.actions, ['navigateBack'])
})

test('unloading the login page drops its pending response', async () => {
  const response = deferredResponse()
  const { auth, storage, page } = await createLoginFlow(() => response.promise)
  const login = page('buyer-a')
  const attempt = login.doLogin()
  login.unload()
  response.resolve(loginSuccess('buyer-a'))
  await attempt

  assert.equal(auth.isLogin, false)
  assert.equal(storage.size, 0)
  assert.deepEqual(login.actions, [])
})

test('unloading a displaced login page leaves the newer login in flight', async () => {
  const oldResponse = deferredResponse()
  const currentResponse = deferredResponse()
  const { auth, page } = await createLoginFlow(({ data }) => {
    return data.username === 'buyer-a' ? oldResponse.promise : currentResponse.promise
  })
  const oldPage = page('buyer-a')
  const newPage = page('buyer-b')
  const oldAttempt = oldPage.doLogin()
  const currentAttempt = newPage.doLogin()
  oldPage.unload()
  oldResponse.resolve({ code: 401, message: '旧页面登录失败' })
  await oldAttempt
  currentResponse.resolve(loginSuccess('buyer-b'))
  await currentAttempt

  assert.equal(auth.token, 'token-buyer-b')
  assert.deepEqual(oldPage.actions, [])
  assert.deepEqual(newPage.actions, ['navigateBack'])
})

async function createSearchPage(request) {
  const source = await readSource('../pages/search/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const retry = source.match(/<button class="retry" @click="(\w+)">重试<\/button>/)[1]
  return runInNewContext(`${setup}\n;({ keyword, submittedKeyword, products, total, page, error, doSearch, loadMore, retryMore, retry: ${retry} })`, {
    ref, computed, request
  })
}

test('search retries the submitted keyword before accepting a new draft', async () => {
  const queries = []
  const page = await createSearchPage(async ({ url }) => {
    const params = new URL(url, 'http://ecommerce.test').searchParams
    const query = params.get('keyword')
    queries.push([query, params.get('page')])
    if (queries.length === 1) return { code: 503, message: '搜索暂不可用' }
    return { code: 200, data: { records: [{ id: query }], total: 1 } }
  })

  page.keyword.value = ' 手机 & 配件 '
  await page.doSearch()
  assert.equal(page.error.value, '搜索暂不可用')
  page.keyword.value = '电脑'
  await page.retry()
  assert.deepEqual(queries, [['手机 & 配件', '1'], ['手机 & 配件', '1']])
  assert.equal(page.keyword.value, '电脑')
  assert.equal(page.submittedKeyword.value, '手机 & 配件')
  assert.equal(page.products.value[0].id, '手机 & 配件')
  assert.equal(page.error.value, '')

  await page.doSearch()
  assert.deepEqual(queries.at(-1), ['电脑', '1'])
  assert.deepEqual(Array.from(page.products.value, product => product.id), ['电脑'])
})

test('search shows a placeholder for missing prices and displays both forms of zero', async () => {
  const source = await readSource('../pages/search/index.vue')
  const priceText = source.match(/<text class="text-price">([^<]+)<\/text>/)[1]
  const records = [{ minPrice: null }, {}, { minPrice: 0 }, { minPrice: '0' }, { minPrice: 19.9 }]
  const page = await createSearchPage(async () => ({ code: 200, data: { records, total: records.length } }))

  page.keyword.value = '商品'
  await page.doSearch()

  const prices = Array.from(page.products.value, p => priceText.replace(/\{\{([^}]+)\}\}/g, (_, expression) =>
    runInNewContext(expression, { p }) ?? ''))
  assert.deepEqual(prices, ['¥—', '¥—', '¥0', '¥0', '¥19.9'])
})

async function createCategoryPage(request) {
  const source = await readSource('../pages/category/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const retry = source.match(/<button class="retry" @click="(\w+)">重试<\/button>/)[1]
  const storage = new Map()
  let show
  const page = runInNewContext(`${setup}\n;({ products, total, page, activeId, categoryError, loadError, loadMoreError, selectCat, loadMore,
    retryMore, retry: ${retry} })`, {
    ref, computed, request,
    onShow(callback) { show = callback },
    uni: { getStorageSync: key => storage.get(key), removeStorageSync: key => storage.delete(key) }
  })
  return { ...page, show, storage }
}

for (const kind of ['search', 'category']) {
  async function openProducts(read) {
    const queries = []
    const request = ({ url }) => {
      const params = new URL(url, 'http://ecommerce.test').searchParams
      const index = Number(params.get('page'))
      queries.push(index)
      return read(index, queries.length)
    }
    const page = kind === 'search' ? await createSearchPage(request) : await createCategoryPage(request)
    function select(key) {
      if (kind === 'category') return page.selectCat(key)
      page.keyword.value = key
      return page.doSearch()
    }
    await select('1')
    return { ...page, select, queries, ids: () => Array.from(page.products.value, p => p.id) }
  }

  const initial = Array.from({ length: 21 }, (_, i) => i + 1)
  const result = (ids, total = ids.length) => ({ code: 200, data: { records: ids.map(id => ({ id })), total } })
  for (const [change, updated] of [
    ['insert', [0, ...initial]],
    ['delete', initial.slice(1)],
    ['duplicate across pages', [0, ...initial.slice(0, 19), '20']]
  ]) {
    test(`${kind} rechecks shifted product pages after a leading ${change}`, async () => {
      const page = await openProducts((index, attempt) => {
        const ids = attempt === 1 ? initial : updated
        return result(ids.slice((index - 1) * 20, index * 20), ids.length)
      })
      await page.loadMore()
      await page.loadMore()
      assert.deepEqual(page.ids(), updated)
      assert.equal(page.total.value, updated.length)
      assert.deepEqual(page.queries, updated.length === 20 ? [1, 2, 1] : [1, 2, 1, 2])
    })
  }

  test(`${kind} keeps the original page after one inconsistent recheck and retries from the start`, async () => {
    const responses = [result([1], 2), result([], 2), result([2], 2), result(['2'], 2), result([3])]
    const page = await openProducts(() => responses.shift())
    await page.loadMore()
    await page.loadMore()
    assert.deepEqual(page.queries, [1, 2, 1, 2])
    assert.deepEqual(page.ids(), [1])
    assert.equal(page.page.value, 1)
    assert.equal(page.total.value, 2)
    assert.ok((page.error ?? page.loadMoreError).value)
    await page.retryMore()
    assert.deepEqual(page.ids(), [3])
    assert.deepEqual(page.queries, [1, 2, 1, 2, 1])
  })

  test(`${kind} recovers from a failed page during recheck without showing partial results`, async () => {
    const responses = [result([1], 2), result([2], 3), result([3], 3), { code: 503, message: '加载失败' },
      result([3], 3), result([1, 2], 3)]
    const page = await openProducts(() => responses.shift())
    await page.loadMore()
    assert.equal((page.error ?? page.loadMoreError).value, '加载失败')
    assert.deepEqual(page.ids(), [1])
    assert.equal(page.total.value, 2)
    await page.retryMore()
    assert.deepEqual(page.queries, [1, 2, 1, 2, 1, 2])
    assert.deepEqual(page.ids(), [3, 1, 2])
    assert.equal(page.total.value, 3)
  })

  test(`${kind} ignores an old recheck after switching results`, async () => {
    const old = deferredResponse()
    const responses = [result([1], 2), result([2], 3), old.promise, result([4])]
    const page = await openProducts(() => responses.shift())
    const pending = page.loadMore()
    await flush()
    assert.deepEqual(page.queries, [1, 2, 1])
    await page.select('2')
    old.resolve(result([3], 3))
    await pending
    assert.deepEqual(page.queries, [1, 2, 1, 1])
    assert.deepEqual(page.ids(), [4])
    assert.equal((page.error ?? page.loadMoreError).value, '')
  })
}

test('a category tab refreshes its cached tree and retains the home target for retry', async () => {
  const queries = []
  let treeQueries = 0
  const page = await createCategoryPage(async ({ url }) => {
    if (url === '/api/v1/categories') {
      treeQueries++
      if (treeQueries === 2) return { code: 503, message: '分类暂不可用' }
      return { code: 200, data: [{ id: 10, children: treeQueries === 1 ? [] : [{ id: 20 }] }] }
    }
    const params = new URL(url, 'http://ecommerce.test').searchParams
    const categoryId = params.get('categoryId')
    queries.push(categoryId)
    return { code: 200, data: { records: [{ id: `${categoryId}-1` }], total: 1 } }
  })
  await page.show()
  page.storage.set('browseCategoryId', '20')
  await page.show()

  assert.equal(treeQueries, 2)
  assert.equal(page.categoryError.value, '分类暂不可用')
  assert.equal(page.storage.get('browseCategoryId'), '20')
  assert.equal(page.activeId.value, '10')
  assert.equal(page.products.value[0].id, '10-1')
  assert.deepEqual(queries, ['10'])

  await page.retry()
  assert.equal(treeQueries, 3)
  assert.equal(page.categoryError.value, '')
  assert.equal(page.storage.has('browseCategoryId'), false)
  assert.equal(page.activeId.value, '20')
  assert.equal(page.products.value[0].id, '20-1')
  assert.deepEqual(queries, ['10', '20'])
})

for (const outcome of ['success', 'failure', 'already failed']) {
  test(`manual category selection supersedes a home target during refresh (${outcome})`, async () => {
    const refresh = deferredResponse()
    const queries = []
    const tree = { code: 200, data: [{ id: 10 }, { id: 20 }, { id: 30 }] }
    const failure = { code: 503, message: '分类暂不可用' }
    let treeLoads = 0
    const page = await createCategoryPage(async ({ url }) => {
      if (url === '/api/v1/categories') return ++treeLoads === 1 ? tree : refresh.promise
      const id = new URL(url, 'http://ecommerce.test').searchParams.get('categoryId')
      queries.push(id)
      return { code: 200, data: { records: [{ id }], total: 1 } }
    })
    await page.show()
    page.storage.set('browseCategoryId', '20')
    const loading = page.show()
    if (outcome === 'already failed') {
      refresh.resolve(failure)
      await loading
      assert.ok(page.categoryError.value)
    }
    await page.selectCat('30')
    refresh.resolve(outcome === 'success' ? tree : failure)
    await loading
    assert.equal(page.storage.has('browseCategoryId'), false)
    assert.equal(page.categoryError.value, '')
    await page.show()
    assert.equal(page.activeId.value, '30')
    assert.equal(page.products.value[0].id, '30')
    assert.deepEqual(queries, ['10', '30'])
    assert.equal(treeLoads, 2)
  })
}

test('returning to the same category preserves loaded products and retries the failed page once', async () => {
  const queries = []
  let pageTwoAttempts = 0
  const page = await createCategoryPage(async ({ url }) => {
    if (url === '/api/v1/categories') return { code: 200, data: [{ id: '10' }] }
    const params = new URL(url, 'http://ecommerce.test').searchParams
    const requestedPage = params.get('page')
    queries.push([params.get('categoryId'), requestedPage])
    if (requestedPage === '2' && ++pageTwoAttempts === 1) return { code: 503, message: '第 2 页暂不可用' }
    return { code: 200, data: { records: [{ id: requestedPage }], total: 3 } }
  })
  const productIds = () => Array.from(page.products.value, product => product.id)

  await page.show()
  await page.loadMore()
  await page.show()
  await page.loadMore()
  assert.deepEqual(queries, [['10', '1'], ['10', '2']])
  assert.deepEqual(productIds(), ['1'])
  assert.equal(page.loadError.value, '')
  assert.equal(page.loadMoreError.value, '第 2 页暂不可用')

  await Promise.all([page.retryMore(), page.retryMore()])
  await page.retryMore()
  assert.deepEqual(queries, [['10', '1'], ['10', '2'], ['10', '2']])
  assert.deepEqual(productIds(), ['1', '2'])
  assert.equal(page.loadMoreError.value, '')

  page.storage.set('browseCategoryId', '10')
  await page.show()
  assert.equal(page.storage.has('browseCategoryId'), false)
  assert.deepEqual(queries, [['10', '1'], ['10', '2'], ['10', '2']])
  assert.deepEqual(productIds(), ['1', '2'])

  await page.loadMore()
  assert.deepEqual(queries.at(-1), ['10', '3'])
  assert.deepEqual(productIds(), ['1', '2', '3'])
})

test('a category first-page failure recovers on return and a later category switch ignores in-flight pagination', async () => {
  let firstPageAttempts = 0
  let finishOldPage
  const page = await createCategoryPage(async ({ url }) => {
    if (url === '/api/v1/categories') return { code: 200, data: [{ id: '10' }, { id: '20' }] }
    const params = new URL(url, 'http://ecommerce.test').searchParams
    if (params.get('categoryId') === '20') return { code: 200, data: { records: [{ id: '20-1' }], total: 1 } }
    if (params.get('page') === '2') return new Promise(resolve => { finishOldPage = resolve })
    if (++firstPageAttempts === 1) return { code: 503, message: '首屏暂不可用' }
    return { code: 200, data: { records: [{ id: '10-1' }], total: 2 } }
  })

  await page.show()
  assert.equal(page.loadError.value, '首屏暂不可用')
  assert.equal(page.loadMoreError.value, '')
  await page.show()
  assert.equal(firstPageAttempts, 2)
  assert.equal(page.loadError.value, '')
  assert.equal(page.products.value[0].id, '10-1')

  const oldPage = page.loadMore()
  await page.selectCat('20')
  finishOldPage({ code: 200, data: { records: [{ id: '10-2' }], total: 2 } })
  await oldPage
  assert.deepEqual(Array.from(page.products.value, product => product.id), ['20-1'])
  assert.equal(page.loadMoreError.value, '')
})

test('search retries its submitted first page against the local gateway', {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway'
}, async () => {
  let firstUrl
  let records
  const page = await createSearchPage(async ({ url }) => {
    if (!firstUrl) {
      firstUrl = url
      return { code: 503 }
    }
    assert.equal(url, firstUrl)
    const response = await fetch(new URL(url, 'http://127.0.0.1:8080'), { signal: AbortSignal.timeout(5000) })
    assert.equal(response.status, 200)
    const result = await response.json()
    assert.equal(result.code, 200)
    records = result.data.records
    assert.ok(Array.isArray(records))
    return result
  })

  page.keyword.value = '商品'
  await page.doSearch()
  assert.equal(firstUrl, `/api/v1/search?keyword=${encodeURIComponent('商品')}&page=1&size=20`)
  assert.ok(page.error.value)
  page.keyword.value = '电脑'
  await page.retry()
  assert.deepEqual(Array.from(page.products.value), records)
  assert.equal(page.error.value, '')
})

test('cart selection remains correct if the write succeeds and the refresh fails', async () => {
  let getCalls = 0
  let submitted
  const { cart } = await createCartStore(async options => {
    if (options.method === 'PUT') {
      submitted = options.data.checked
      return { code: 200 }
    }
    return getCalls++ === 0 ? { code: 200, data: [
      { skuId: '41', spuId: '42', name: '商品', checked: false, quantity: 1, price: 8 }
    ] } : { code: 503 }
  })
  await cart.fetchCart()
  const result = await cart.toggleCheck('41')
  assert.equal(submitted, true)
  assert.equal(cart.items[0].checked, true)
  assert.equal(cart.checkedAmount, 8)
  assert.equal(result.needsRefresh, true)
})

test('cart adjustment follows the server quantity when another device has already added an item', async () => {
  let quantity = 1
  const { cart } = await createCartStore(async ({ url, method, data }) => {
    if (method) {
      assert.equal(method, 'POST')
      assert.equal(url, '/api/v1/cart/items/41/quantity-adjustment')
      quantity += data.delta
      return { code: 200 }
    }
    return { code: 200, data: [{ skuId: '41', quantity }] }
  })
  await cart.fetchCart()
  assert.equal(cart.items[0].quantity, 1)
  quantity = 2
  await cart.adjustQuantity('41', 1)
  assert.equal(cart.items[0].quantity, 3)
})

test('cart quantity adjustment reconciles a committed HTTP 499 and preserves a definite rejection', async () => {
  let quantity = 1
  let rejected = false
  const calls = []
  const { cart } = await createCartStore(async ({ method = 'GET', data }) => {
    calls.push(method)
    if (method === 'GET') return { code: 200, data: [{ skuId: '41', quantity }] }
    if (rejected) return { code: 409, message: '库存不足' }
    quantity += data.delta
    return { code: 499 }
  })

  await cart.fetchCart()
  const adjusted = await cart.adjustQuantity('41', 1)
  assert.equal(adjusted.message, '调整结果待确认，购物车数量已重新查询')
  assert.equal(cart.items[0].quantity, 2)
  assert.deepEqual(calls, ['GET', 'POST', 'GET'])

  rejected = true
  const rejectedAdjustment = await cart.adjustQuantity('41', 1)
  assert.equal(rejectedAdjustment.message, '库存不足')
  assert.equal(cart.items[0].quantity, 2)
  assert.deepEqual(calls, ['GET', 'POST', 'GET', 'POST'])
})

test('cart quantity reconciliation reports a newer failed refresh instead of a discarded success', async () => {
  const refreshes = []
  const { cart } = await createCartStore(async ({ method }) => {
    if (method === 'POST') return { code: 200 }
    return new Promise(resolve => { refreshes.push(resolve) })
  })
  const adjustment = cart.adjustQuantity('41', 1)
  await flush()
  const newer = cart.fetchCart()
  refreshes[0]({ code: 200, data: [{ skuId: '41', quantity: 2 }] })
  refreshes[1]({ code: 503 })
  assert.equal((await newer).code, 503)
  assert.equal((await adjustment).needsRefresh, true)
})

test('cart deletion reconciles an HTTP 408 and requires refresh if the result remains unknown', async () => {
  let removed = false
  let refreshFails = true
  let deleteCode = 408
  const { cart } = await createCartStore(async ({ method }) => {
    if (method === 'DELETE') {
      removed = true
      return { code: deleteCode }
    }
    if (removed && refreshFails) return { code: 503 }
    return { code: 200, data: removed ? [] : [{ skuId: '41', quantity: 1 }] }
  })
  await cart.fetchCart()
  assert.equal((await cart.removeItem('41')).needsRefresh, true)
  assert.equal(cart.items.length, 1)

  refreshFails = false
  assert.equal((await cart.removeItem('41')).code, 200)
  assert.equal(cart.items.length, 0)

  removed = false
  await cart.fetchCart()
  deleteCode = 200
  refreshFails = true
  assert.equal((await cart.removeItem('41')).code, 200)
  assert.equal(cart.items.length, 0)
})

async function createCartStore(request, {
  initialToken = 'session-a', initialBuyer = initialToken, now = Date.now, storage = new Map()
} = {}) {
  const setup = withoutImports(await readSource('../stores/cart.js')).replaceAll('export function', 'function')
  const token = ref(initialToken)
  const userInfo = ref(initialBuyer == null ? null : { userId: initialBuyer })
  const watchers = new Map()
  const cart = runInNewContext(`${setup}\nuseCartStore()`, {
    ref, computed, token, userInfo, Date: { now }, request: options => request(options, token.value),
    watch(source, callback) { watchers.set(source, callback) },
    uni: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key)
    }
  })
  function changeToken(value) {
    if (value === token.value) return
    token.value = value
    watchers.get(token)(value)
  }
  function confirmBuyer(userId) {
    userInfo.value = userId == null ? null : { userId }
    watchers.get(userInfo)(userInfo.value)
  }
  function changeSession(value, userId = value) {
    changeToken(value)
    confirmBuyer(value ? userId : null)
  }
  return {
    cart, changeSession, changeToken, confirmBuyer,
    replaceSession() {
      changeSession('')
      changeSession(initialToken, initialBuyer)
    }
  }
}

async function createCartPage(cart, initialToken = 'session-a') {
  const setup = await readPageScript('../pages/cart/index.vue')
  const auth = { token: initialToken, get isLogin() { return Boolean(this.token) } }
  const toasts = []
  let show, hide
  let tokenChanged
  const page = runInNewContext(`${setup}\n({ loadCart, update, loading, busy, needsRefresh, error })`, {
    ref, computed, isPurchasable: item => item.available !== false,
    useAuthStore: () => auth, useCartStore: () => cart,
    onShow: callback => { show = callback }, onHide: callback => { hide = callback },
    watch(_source, callback) { tokenChanged = callback },
    uni: { showToast: toast => toasts.push(toast) }
  })
  return {
    ...page, show, hide, toasts,
    changeSession(value) {
      if (value === auth.token) return
      auth.token = value
      return tokenChanged()
    }
  }
}

test('cart distinguishes duplicate SKU names and selects and removes the displayed row', async () => {
  const source = await readSource('../pages/cart/index.vue')
  const label = source.match(/class="item-name">\{\{ (.+?) \}\}/)[1]
  const ids = ['9007199254740992', '9007199254740993']
  let rows = [
    ...ids.map(skuId => ({ skuId, name: ' 衬衫 ', checked: false, price: 5, quantity: 1, spuId: '1' })),
    { skuId: '42', name: '外套' },
    { skuId: '43', name: null, available: false }
  ]
  const writes = []
  const { cart } = await createCartStore(async ({ method, url, data }) => {
    if (!method) return { code: 200, data: rows }
    writes.push([method, url])
    const skuId = url.split('/')[5]
    if (method === 'PUT') rows.find(row => row.skuId === skuId).checked = data.checked
    if (method === 'DELETE') rows = rows.filter(row => row.skuId !== skuId)
    return { code: 200 }
  })
  const page = await createCartPage(cart)
  await page.show()
  const names = () => Array.from(cart.items, item => runInNewContext(label, { item, itemDisplayName, cartStore: cart }))
  assert.deepEqual(names(), [`衬衫（${ids[0]}）`, `衬衫（${ids[1]}）`, '外套', '商品信息暂不可用'])
  const click = action => {
    const expression = source.match(new RegExp(`@click="([^"]*cartStore\\.${action}[^"]*)"`))[1]
    return runInNewContext(expression, { item: cart.items[1], cartStore: cart, update: page.update })
  }
  await click('toggleCheck')
  assert.deepEqual(Array.from(cart.checkedItems, item => item.skuId), [ids[1]])
  await click('removeItem')
  assert.deepEqual(writes, [['PUT', `/api/v1/cart/items/${ids[1]}/check`], ['DELETE', `/api/v1/cart/items/${ids[1]}`]])
  assert.equal(cart.items[0].skuId, ids[0])
  assert.deepEqual(names(), ['衬衫', '外套', '商品信息暂不可用'])
})

for (const [method, mutate, expectedQuantity] of [
  ['POST', cart => cart.adjustQuantity('41', 1), 2],
  ['DELETE', cart => cart.removeItem('41'), 0]
]) {
  test(`cart ${method} reconciles a late HTTP 499 write through refresh without sending it twice`, async () => {
    const calls = []
    let quantity = 1
    let lookupFails = false
    const { cart } = await createCartStore(async ({ method: requestedMethod = 'GET' }) => {
      calls.push(requestedMethod)
      if (requestedMethod === method) {
        lookupFails = true
        return { code: 499 }
      }
      assert.equal(requestedMethod, 'GET')
      if (lookupFails) return { code: 503 }
      return { code: 200, data: quantity ? [{ skuId: '41', quantity }] : [] }
    })
    const page = await createCartPage(cart)

    await page.show()
    await page.update(() => mutate(cart))
    assert.equal(page.needsRefresh.value, true)
    assert.equal(cart.items[0].quantity, 1)
    await page.update(() => mutate(cart))
    assert.deepEqual(calls, ['GET', method, 'GET'])

    quantity = expectedQuantity
    lookupFails = false
    await page.loadCart()
    assert.equal(page.needsRefresh.value, false)
    assert.equal(cart.items[0]?.quantity ?? 0, expectedQuantity)
    assert.deepEqual(calls, ['GET', method, 'GET', 'GET'])
  })
}

test('an earlier cart load cannot set an error or end the latest load', async () => {
  const earlier = deferredResponse()
  const latest = deferredResponse()
  const reads = [earlier, latest]
  const page = await createCartPage({ fetchCart: () => reads.shift().promise })
  const first = page.show()
  const second = page.loadCart()
  earlier.resolve({ code: 503, message: '旧加载失败' })
  await first
  assert.equal(page.error.value, '')
  assert.equal(page.loading.value, true)

  latest.resolve({ code: 503, message: '当前加载失败' })
  await second
  assert.equal(page.error.value, '当前加载失败')
  assert.equal(page.loading.value, false)
})

test('an earlier cart success cannot clear an unverified state after the latest refresh failed', async () => {
  const earlier = deferredResponse()
  const responses = [{ code: 200 }, earlier.promise, { code: 503 }, { code: 200 }]
  const page = await createCartPage({ fetchCart: () => responses.shift() })
  await page.show()
  await page.update(() => ({ code: 503, needsRefresh: true }))
  const stale = page.loadCart()
  await page.loadCart()
  assert.equal(page.needsRefresh.value, true)
  assert.equal(page.error.value, '')

  earlier.resolve({ code: 200 })
  await stale
  assert.equal(page.needsRefresh.value, true)
  page.changeSession('')
  assert.equal(page.needsRefresh.value, false)
  await page.changeSession('session-b')
  assert.equal(page.loading.value, false)
})

test('a delayed cart read from a logged-out session cannot update the replacement session with the same token', async () => {
  const original = deferredResponse()
  const replacement = deferredResponse()
  const reads = [original, replacement]
  const page = await createCartPage({ fetchCart: () => reads.shift().promise })
  const first = page.show()
  page.changeSession('')
  assert.equal(page.loading.value, false)
  const second = page.changeSession('session-a')
  original.resolve({ code: 401, message: '请先登录' })
  await first
  assert.equal(page.error.value, '')
  assert.equal(page.loading.value, true)

  replacement.resolve({ code: 200 })
  await second
  assert.equal(page.error.value, '')
  assert.equal(page.loading.value, false)
})

test('a hidden cart releases the failed update silently and refreshes without replaying it on return', async () => {
  const response = deferredResponse()
  const calls = []
  const { cart } = await createCartStore(async ({ method = 'GET' }) => {
    calls.push(method)
    if (method === 'POST') return response.promise
    if (calls.length === 3) return { code: 503 }
    return { code: 200, data: [{ skuId: '41', quantity: calls.length === 1 ? 1 : 2 }] }
  })
  const page = await createCartPage(cart)
  await page.show()
  const update = page.update(() => cart.adjustQuantity('41', 1))
  page.hide()
  response.resolve({ code: 499 })
  await update
  assert.deepEqual(page.toasts, [])
  assert.equal(page.busy.value, false)
  assert.equal(page.needsRefresh.value, true)
  await page.update(() => cart.adjustQuantity('41', 1))
  await page.show()
  assert.equal(page.needsRefresh.value, false)
  assert.equal(cart.items[0].quantity, 2)
  assert.deepEqual(calls, ['GET', 'POST', 'GET', 'GET'])
  assert.deepEqual(page.toasts, [])
})

test('a previous buyer’s cart operation cannot block, unlock, or notify the current buyer', async () => {
  const original = deferredResponse()
  const replacement = deferredResponse()
  const page = await createCartPage({ fetchCart: async () => ({ code: 200 }) })
  await page.show()
  const first = page.update(() => original.promise)
  assert.equal(page.busy.value, true)
  await page.changeSession('session-b')
  assert.equal(page.busy.value, false)
  const second = page.update(() => replacement.promise)

  original.resolve({ code: 401, needsRefresh: true, message: '旧操作失败' })
  await first
  assert.equal(page.busy.value, true)
  assert.equal(page.needsRefresh.value, false)
  assert.deepEqual(page.toasts, [])

  replacement.resolve({ code: 503, needsRefresh: true, message: '购物车状态暂未核实' })
  await second
  assert.equal(page.busy.value, false)
  assert.equal(page.needsRefresh.value, true)
  assert.deepEqual(page.toasts.map(({ title }) => title), ['购物车状态暂未核实'])
})

test('live cart session switching ignores a displaced buyer’s delayed cart response', {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway',
  timeout: 30000
}, async t => {
  async function gatewayRequest({ url, method = 'GET', data }, token) {
    const response = await fetch(new URL(url, 'http://127.0.0.1:8080'), {
      method,
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: data === undefined ? undefined : JSON.stringify(data),
      signal: AbortSignal.timeout(8000)
    })
    return response.json()
  }
  async function registerBuyer() {
    const login = await gatewayRequest({
      url: '/api/v1/auth/register', method: 'POST',
      data: { username: `mp_${randomUUID().slice(0, 12)}`, password: randomUUID().slice(0, 30) }
    })
    assert.equal(login.code, 200, login.message)
    return login.data.token
  }
  const firstToken = await registerBuyer()
  const secondToken = await registerBuyer()
  const added = await gatewayRequest({
    url: '/api/v1/cart/items', method: 'POST', data: { spuId: '1', skuId: '1', quantity: 2 }
  }, secondToken)
  assert.equal(added.code, 200, added.message)
  t.after(async () => {
    const removed = await gatewayRequest({ url: '/api/v1/cart/items/1', method: 'DELETE' }, secondToken)
    assert.equal(removed.code, 200, removed.message)
  })

  const firstRead = deferredResponse()
  const releaseFirstRead = deferredResponse()
  const { cart, changeSession } = await createCartStore(async (params, token) => {
    const result = await gatewayRequest(params, token)
    if (token === firstToken) {
      firstRead.resolve(result)
      await releaseFirstRead.promise
    }
    return result
  }, { initialToken: firstToken })
  const page = await createCartPage(cart, firstToken)
  const stale = page.show()
  try {
    const result = await Promise.race([firstRead.promise, stale])
    assert.equal(result?.code, 200, result?.message)
    assert.deepEqual(result.data, [])
    changeSession(secondToken)
    await page.changeSession(secondToken)
    assert.equal(page.error.value, '')
    assert.equal(cart.items.find(item => String(item.skuId) === '1')?.quantity, 2)
  } finally {
    releaseFirstRead.resolve()
    await stale
  }
  assert.equal(page.loading.value, false)
  assert.equal(page.error.value, '')
  assert.deepEqual(page.toasts, [])
  assert.equal(cart.items.find(item => String(item.skuId) === '1')?.quantity, 2)
})

async function createProductPage(cart, {
  skuId = '41',
  spu = { id: '42', status: 1 },
  fetchProduct,
  skus = [{ id: skuId, name: '商品', price: 10 }]
} = {}) {
  const setup = await readPageScript('../pages/product/detail.vue')
  const views = []
  const toasts = []
  const navigations = []
  const lifecycle = {}
  const auth = { token: 'buyer-a', userInfo: { userId: 'a' }, get isLogin() { return Boolean(this.token) } }
  let sessionChanged
  const page = runInNewContext(`${setup}\n;({ options, selectedSkuId, addCart, adding, pendingAddition, buyNow, goCart, loadProduct })`, {
    ref, computed, skuOptions, productImages: () => [],
    recordRecommendationEvents(events) {
      for (const event of events) views.push({ token: auth.token, ...event })
    },
    useAuthStore: () => auth, useCartStore: () => cart,
    watch(_sources, callback) { sessionChanged = callback },
    onLoad: callback => callback({ id: '42' }),
    onShow: callback => { lifecycle.show = callback },
    onHide: callback => { lifecycle.hide = callback },
    onUnload: callback => { lifecycle.unload = callback },
    async request({ url }) {
      if (url.endsWith('/reviews')) return { code: 200, data: [] }
      if (fetchProduct) return fetchProduct()
      return { code: 200, data: { spu, skus } }
    },
    uni: {
      showToast: toast => toasts.push(toast),
      navigateTo: ({ url }) => navigations.push(url),
      switchTab({ url }) {
        navigations.push(url)
        lifecycle.hide()
      }
    }
  })
  lifecycle.show()
  await flush()
  return {
    ...page, ...lifecycle, toasts, navigations, views,
    changeSession(token, userId) {
      auth.token = token
      auth.userInfo = userId ? { userId } : null
      sessionChanged()
    }
  }
}

test('product recommendation records one visible view after load and after a successful retry', async () => {
  const expected = [{ token: 'buyer-a', type: 'VIEW', spuId: '42' }]
  const page = await createProductPage({})
  page.hide()
  page.show()
  await flush()
  assert.deepEqual(page.views, expected)

  let reads = 0
  const retry = await createProductPage({}, {
    fetchProduct: () => ++reads === 1 ? { code: 503 } : { code: 200, data: { spu: { id: '42' } } }
  })
  assert.deepEqual(retry.views, [])
  await Promise.all([retry.loadProduct(), retry.loadProduct()])
  assert.deepEqual(retry.views, expected)
})

for (const leave of ['hide', 'unload', 'return', 'switch buyer', 'reuse token']) {
  test(`product recommendation ignores a late response after ${leave}`, async () => {
    const product = deferredResponse()
    const page = await createProductPage({}, { fetchProduct: () => product.promise })
    if (leave === 'unload') page.unload()
    else if (leave === 'reuse token') {
      page.changeSession('', null)
      page.changeSession('buyer-a', 'a')
    } else {
      page.hide()
      if (leave === 'switch buyer') page.changeSession('buyer-b', 'b')
      if (leave !== 'hide') page.show()
    }
    product.resolve({ code: 200, data: { spu: { id: '42' } } })
    await flush()
    assert.deepEqual(page.views, [])
  })
}

test('product detail distinguishes same-name specifications and purchases the selected SKU ID', async () => {
  const writes = []
  const page = await createProductPage({
    hasPendingAddition: () => false,
    async addToCart(item) {
      writes.push(item)
      return { code: 200 }
    }
  }, {
    spu: { id: '42', name: '衬衫', status: 1 },
    skus: [
      { id: '41', name: '标准款', price: 10, spec: '{"颜色":"红色"}' },
      { id: '42', name: '标准款', price: 10, spec: { 颜色: '蓝色' } },
      { id: '43', name: ' ', price: 10, spec: '{"颜色":"绿色"}' },
      { id: '44', name: null, price: 10, spec: '{坏数据' }
    ]
  })
  assert.deepEqual(page.options.value.map(option => option.label), [
    '标准款 · 颜色：红色', '标准款 · 颜色：蓝色', '颜色：绿色', '规格 44'
  ])
  const source = await readSource('../pages/product/detail.vue')
  assert.match(source, /@click="selectedSkuId = option.id"\s*>\{\{ option.label \}\}/)

  page.selectedSkuId.value = '43'
  await page.addCart()
  assert.equal(writes[0].skuId, '43')
  assert.equal(writes[0].name, '衬衫 · 颜色：绿色')
  page.buyNow()
  assert.deepEqual(page.navigations, ['/pages/checkout/index?spuId=42&skuId=43'])
})

test('product detail uses the selected SKU label for duplicate and missing variants in the cart', async () => {
  const writes = []
  const skus = [
    { id: '9007199254740992', name: ' 标准款 ', spec: '{"颜色":"蓝色"}', price: 10 },
    { id: '9007199254740993', name: '标准款', spec: { 颜色: '蓝色' }, price: 10 },
    { id: '43', name: ' ', spec: '{', price: 10 }
  ]
  const page = await createProductPage({
    hasPendingAddition: () => false,
    async addToCart(item) { writes.push(item); return { code: 200 } }
  }, { spu: { id: '42', name: '衬衫', status: 1 }, skus })
  for (const sku of skus) {
    page.selectedSkuId.value = sku.id
    await page.addCart()
  }
  assert.deepEqual(writes.map(item => item.skuId), skus.map(sku => sku.id))
  assert.deepEqual(writes.map(item => item.name), [
    '衬衫 · 标准款 · 颜色：蓝色（9007199254740992）',
    '衬衫 · 标准款 · 颜色：蓝色（9007199254740993）',
    '衬衫 · 规格 43'
  ])
  assert.deepEqual(writes.map(item => item.name), page.options.value.map(option => '衬衫 · ' + option.label))
})

test('SKU labels distinguish a product-name variant from a blank name with the same attributes', () => {
  const product = { name: '衬衫' }
  const skus = [
    { id: '1', name: '衬衫', spec: { 颜色: '蓝色' } },
    { id: '2', name: '', spec: { 颜色: '蓝色' } }
  ]
  assert.deepEqual(skuOptions(skus, product).map(option => option.label), [
    '衬衫 · 颜色：蓝色（1）', '颜色：蓝色（2）'
  ])
  assert.deepEqual(skus.map(sku => skuDisplayName(product, sku, skus)), [
    '衬衫 · 颜色：蓝色（1）', '衬衫 · 颜色：蓝色（2）'
  ])
})

test('SKU labels handle legacy names, duplicate labels and unusable attributes', () => {
  assert.deepEqual(skuOptions([
    { id: '1', name: ' 旧款 ', spec: '[]' },
    { id: '2', name: '旧款', spec: 'null' },
    { id: '3', spec: '{"尺寸":0,"有帽":false,"空白":" ","对象":{},"空值":null}' },
    { id: '4', spec: null }
  ]).map(option => option.label), ['旧款（1）', '旧款（2）', '尺寸：0 · 有帽：false', '规格 4'])
  assert.equal(skuDisplayName({ name: '同名' }, { name: ' 同名 ', spec: '{}' }), '同名')
  assert.equal(skuDisplayName({ name: ' ' }, { id: '4', spec: 'null' }), '规格 4')
})

test('switching to the cart prevents a late add-to-cart 401 from opening login', async () => {
  const expired = deferredResponse()
  const page = await createProductPage({
    hasPendingAddition: () => false,
    addToCart: () => expired.promise
  })
  const adding = page.addCart()
  page.goCart()
  page.changeSession('', null)
  expired.resolve({ code: 401 })
  await adding
  assert.deepEqual(page.navigations, ['/pages/cart/index'])
  assert.deepEqual(page.toasts, [])
})

test('returning to product detail discards an earlier visit’s delayed success', async () => {
  const success = deferredResponse()
  const page = await createProductPage({ hasPendingAddition: () => false, addToCart: () => success.promise })
  const adding = page.addCart()
  page.hide()
  page.show()
  success.resolve({ code: 200 })
  await adding
  assert.deepEqual(page.toasts, [])
  assert.equal(page.adding.value, false)
})

test('an addition from a replaced session cannot navigate or unlock the current submission', async () => {
  const previous = deferredResponse()
  const current = deferredResponse()
  const responses = [previous, current]
  const page = await createProductPage({
    hasPendingAddition: () => false,
    addToCart: () => responses.shift().promise
  })
  const previousAddition = page.addCart()
  page.changeSession('', null)
  page.changeSession('buyer-a', 'a')
  const currentAddition = page.addCart()
  previous.resolve({ code: 401 })
  await previousAddition
  assert.equal(page.adding.value, true)
  assert.deepEqual(page.navigations, [])
  assert.deepEqual(page.toasts, [])

  page.changeSession('', null)
  current.resolve({ code: 401 })
  await currentAddition
  assert.equal(page.adding.value, false)
  assert.deepEqual(page.navigations, ['/pages/login/index'])
})

test('retrying a late cart addition replays the same request until it is confirmed', async () => {
  let quantity = 2
  let originalRequest
  const writes = []
  const receipts = new Set()
  function commit(data) {
    if (receipts.has(data.clientRequestId)) return
    quantity += data.quantity
    receipts.add(data.clientRequestId)
  }
  const { cart } = await createCartStore(async ({ url, method, data }) => {
    if (method === 'POST') {
      assert.equal(url, '/api/v1/cart/items')
      writes.push(data)
      if (writes.length === 1) {
        originalRequest = () => commit(data)
        return { code: 408 }
      }
      if (writes.length === 2) return { code: 503 }
      commit(data)
      return { code: 200 }
    }
    if (url.startsWith('/api/v1/cart/add-requests/')) {
      assert.equal(url, `/api/v1/cart/add-requests/${writes[0].clientRequestId}?skuId=41&quantity=1`)
      return { code: 200, data: receipts.has(writes[0].clientRequestId) }
    }
    return { code: 200, data: [{ skuId: '41', quantity }] }
  })
  const page = await createProductPage(cart, {
    spu: { id: '42', name: '衬衫', status: 1 },
    skus: [{ id: '41', price: 10, spec: '{"颜色":"红色"}' }]
  })
  await page.addCart()
  await cart.fetchCart()
  assert.equal(page.pendingAddition.value, true)
  assert.equal(page.toasts.at(-1).title, '加购结果待确认，请重试上次加购')
  assert.equal(cart.items[0].quantity, 2)

  await cart.addToCart({ skuId: 41, quantity: 9 })
  assert.equal(page.pendingAddition.value, true)
  originalRequest()
  const reopened = await createProductPage(cart)
  await reopened.addCart()
  assert.equal(page.pendingAddition.value, false)
  assert.equal(reopened.toasts.at(-1).title, '已加入购物车')
  assert.equal(cart.items[0].quantity, 3)
  assert.equal(writes.length, 2)
  assert.equal(writes[0].name, '衬衫 · 颜色：红色')
  assert.match(writes[0].clientRequestId, /^[A-Za-z0-9_-]{1,64}$/)
  assert.deepEqual(writes[1], writes[0])

  await reopened.addCart()
  assert.notEqual(writes[2].clientRequestId, writes[0].clientRequestId)
  assert.equal(writes[2].name, '商品')
  assert.equal(cart.items[0].quantity, 4)
})

test('malformed cart add responses survive restart and only an explicit negative receipt permits replay', async () => {
  for (const body of [{}, null, '', { code: '200' }, { code: 0 }, { code: 401.5 }]) {
    const storage = new Map()
    const calls = []
    const writes = []
    const committed = body !== null
    const { request } = await createApi(({ url, method, data, success }) => {
      calls.push(method)
      if (method === 'POST') {
        writes.push({ ...data })
        success({ statusCode: 200, data: writes.length === 1 ? body : { code: 200 } })
      } else if (url.includes('/add-requests/')) {
        assert.ok(url.endsWith(`/add-requests/${writes[0].clientRequestId}?skuId=41&quantity=2`))
        success({ statusCode: 200, data: { code: 200, data: committed } })
      } else {
        success({ statusCode: 200, data: { code: 200, data: [{ skuId: '41', quantity: 2 }] } })
      }
    })
    const { cart } = await createCartStore(request, { storage })
    const result = await cart.addToCart({ skuId: '41', quantity: 2, name: '原商品' })
    assert.match(result.message, /待确认/)
    assert.equal(cart.hasPendingAddition(41), true)
    const { cart: restarted } = await createCartStore(request, { storage })
    assert.equal(restarted.hasPendingAddition(41), true)
    assert.equal((await restarted.addToCart({ skuId: '41', quantity: 9 })).code, 200)
    assert.deepEqual(calls, committed ? ['POST', 'GET', 'GET'] : ['POST', 'GET', 'POST', 'GET'])
    if (!committed) assert.deepEqual(writes[1], writes[0])
    assert.equal(storage.size, 0)
  }
})

test('empty cart writes require reconciliation while other empty success responses keep their status', async () => {
  let snapshot = [{ skuId: '41', quantity: 1 }]
  const { request } = await createApi(({ success, method }) => success({
    statusCode: 200, data: method === 'GET' ? { code: 200, data: snapshot } : ''
  }))
  assert.equal((await request({ url: '/api/v1/users/addresses/1', method: 'DELETE' })).code, 200)
  const { cart } = await createCartStore(request)
  await cart.fetchCart()
  snapshot = [{ skuId: '41', quantity: 2 }]
  assert.match((await cart.adjustQuantity('41', 1)).message, /待确认/)
  assert.equal(cart.items[0].quantity, 2)
  snapshot = null
  assert.equal((await cart.removeItem('41')).needsRefresh, true)
  assert.equal(cart.items.length, 1)
  snapshot = []
  assert.equal((await cart.removeItem('41')).code, 200)
  assert.equal(cart.items.length, 0)
})

test('a restarted mini program confirms a committed addition using the request saved before the POST', async () => {
  const storage = new Map()
  const firstResponse = deferredResponse()
  const receipts = new Set()
  const writes = []
  let quantity = 0
  const request = async ({ url, method, data }) => {
    if (url.startsWith('/api/v1/cart/add-requests/')) {
      assert.equal(url, `/api/v1/cart/add-requests/${writes[0].clientRequestId}?skuId=41&quantity=1`)
      return { code: 200, data: receipts.has(writes[0].clientRequestId) }
    }
    if (method !== 'POST') return { code: 200, data: [{ skuId: '41', quantity }] }
    writes.push(data)
    const [pending] = storage.values()
    assert.equal(pending['41'].data.clientRequestId, data.clientRequestId)
    if (!receipts.has(data.clientRequestId)) {
      receipts.add(data.clientRequestId)
      quantity += data.quantity
    }
    return writes.length === 1 ? firstResponse.promise : { code: 200 }
  }
  const { cart } = await createCartStore(request, { storage, initialBuyer: 'buyer' })
  const adding = cart.addToCart({ skuId: '41', quantity: 1 })
  assert.equal(quantity, 1)

  const { cart: restarted } = await createCartStore(request, { storage, initialToken: 'new-token', initialBuyer: 'buyer' })
  assert.equal(restarted.hasPendingAddition('41'), true)
  firstResponse.resolve({ code: 408 })
  await adding
  assert.equal((await restarted.addToCart({ skuId: '41', quantity: 9 })).code, 200)
  assert.equal(writes.length, 1)
  assert.equal(restarted.items[0].quantity, 1)
  assert.equal(restarted.hasPendingAddition('41'), false)
  assert.equal(storage.size, 0)
})

test('a pending cart addition is isolated by SKU and account', async () => {
  const writes = []
  const { cart, changeToken, confirmBuyer, changeSession } = await createCartStore(async ({ url, method, data }, session) => {
    if (url.startsWith('/api/v1/cart/add-requests/')) return { code: 200, data: false }
    if (method !== 'POST') return { code: 200, data: [] }
    writes.push([data, session])
    return { code: writes.length === 1 ? -1 : 200 }
  })
  await cart.addToCart({ skuId: '41', quantity: 1 })
  assert.equal(cart.hasPendingAddition('41'), true)
  assert.equal(cart.hasPendingAddition('42'), false)

  await cart.addToCart({ skuId: '42', quantity: 2 })
  assert.equal(cart.hasPendingAddition('41'), true)
  changeToken('session-b')
  assert.equal(cart.hasPendingAddition('41'), false)
  assert.equal((await cart.addToCart({ skuId: '41', quantity: 4 })).code, 409)
  assert.equal(writes.length, 2)
  confirmBuyer('buyer-b')
  assert.equal(cart.hasPendingAddition('41'), false)
  await cart.addToCart({ skuId: '41', quantity: 3 })
  assert.deepEqual(writes.map(([data, session]) => [data.skuId, data.quantity, session]), [
    ['41', 1, 'session-a'], ['42', 2, 'session-a'], ['41', 3, 'session-b']
  ])
  assert.equal(new Set(writes.map(([data]) => data.clientRequestId)).size, 3)
  changeSession('session-a-renewed', 'session-a')
  assert.equal(cart.hasPendingAddition('41'), true)
  await cart.addToCart({ skuId: '41', quantity: 9 })
  assert.equal(writes[3][0].clientRequestId, writes[0][0].clientRequestId)
  assert.equal(writes[3][0].quantity, 1)
})

test('an expired cart replay asks the buyer to check the quantity before a new addition', async () => {
  let now = 0
  const writes = []
  const storage = new Map()
  const request = async ({ url, method, data }) => {
    if (url.startsWith('/api/v1/cart/add-requests/')) return { code: 200, data: false }
    if (method !== 'POST') return { code: 200, data: [] }
    writes.push(data)
    return { code: writes.length === 1 ? 408 : 200 }
  }
  const options = { now: () => now, storage }
  const item = { skuId: '41', quantity: 1 }
  const first = await createCartStore(request, options)
  await first.cart.addToCart(item)
  now += 24 * 60 * 60 * 1000
  const { cart } = await createCartStore(request, options)
  assert.equal((await cart.addToCart(item)).message, '加购核对已超时，请先确认购物车数量')
  assert.equal(writes.length, 1)
  assert.equal(cart.hasPendingAddition('41'), false)
  assert.equal((await cart.addToCart(item)).code, 200)
  assert.notEqual(writes[0].clientRequestId, writes[1].clientRequestId)
})

test('a completed cart addition cannot refresh a replacement session with the same token', async () => {
  const posted = deferredResponse()
  let refreshes = 0
  const { cart, replaceSession } = await createCartStore(async ({ method }) => {
    if (method === 'POST') return posted.promise
    refreshes++
    return { code: 200, data: [] }
  })
  const adding = cart.addToCart({ skuId: '41', quantity: 1 })
  await flush()
  replaceSession()
  posted.resolve({ code: 200 })
  assert.equal((await adding).code, 409)
  assert.equal(refreshes, 0)
})

test('a replacement session for the same buyer keeps the pending request after a delayed replay times out', async () => {
  let writes = 0
  const pendingReplay = deferredResponse()
  const { cart, replaceSession } = await createCartStore(async ({ url, method }) => {
    if (url.startsWith('/api/v1/cart/add-requests/')) return { code: 200, data: false }
    if (method === 'POST') return ++writes === 1 ? { code: 408 } : pendingReplay.promise
    return { code: 200, data: [] }
  })
  await cart.addToCart({ skuId: '41', quantity: 1 })
  const adding = cart.addToCart({ skuId: '41', quantity: 1 })
  await flush()
  assert.equal(cart.hasPendingAddition('41'), true)
  replaceSession()
  pendingReplay.resolve({ code: 408 })
  assert.equal((await adding).code, 409)
  assert.equal(cart.hasPendingAddition('41'), true)
  assert.equal(cart.items.length, 0)
})

test('a displaced session’s confirmed addition cannot erase a newer request for the same SKU', async () => {
  const firstResponse = deferredResponse()
  const newestResponse = deferredResponse()
  const writes = []
  const { cart, replaceSession } = await createCartStore(async ({ url, method, data }) => {
    if (url.startsWith('/api/v1/cart/add-requests/')) return { code: 200, data: false }
    if (method !== 'POST') return { code: 200, data: [] }
    writes.push(data)
    if (writes.length === 1) return firstResponse.promise
    if (writes.length === 2) return { code: 200 }
    return newestResponse.promise
  })
  const item = { skuId: '41', quantity: 1 }
  const first = cart.addToCart(item)
  replaceSession()
  assert.equal((await cart.addToCart(item)).code, 200)
  const newest = cart.addToCart(item)
  firstResponse.resolve({ code: 200 })
  assert.equal((await first).code, 409)
  assert.equal(cart.hasPendingAddition('41'), true)
  assert.equal((await cart.addToCart(item)).code, 409)
  assert.equal(writes.length, 3)
  assert.equal(writes[0].clientRequestId, writes[1].clientRequestId)
  assert.notEqual(writes[2].clientRequestId, writes[0].clientRequestId)
  newestResponse.resolve({ code: 408 })
  await newest
  replaceSession()
  assert.equal(cart.hasPendingAddition('41'), true)
})

test('a failed or malformed receipt lookup cannot trigger another cart write', async () => {
  const responses = [{ code: 404 }, { code: 503 }, { code: -1 }, { code: 200, data: 'false' }]
  const item = { skuId: '41', quantity: 1 }
  let now = 0
  let lookups = 0
  let writes = 0
  const { cart } = await createCartStore(async ({ method, url }) => {
    if (method === 'POST') {
      writes++
      return { code: 408 }
    }
    assert.match(url, /^\/api\/v1\/cart\/add-requests\//)
    return responses[lookups++] ?? { code: 404 }
  }, { now: () => now })
  await cart.addToCart(item)
  for (let i = 0; i < responses.length; i++) {
    assert.equal((await cart.addToCart(item)).message, '加购结果待确认，请查看购物车')
    assert.equal(cart.hasPendingAddition('41'), true)
  }
  assert.equal(lookups, responses.length)
  now += 24 * 60 * 60 * 1000
  assert.equal((await cart.addToCart(item)).message, '加购核对已超时，请先确认购物车数量')
  assert.equal(cart.hasPendingAddition('41'), false)
  assert.equal(writes, 1)
})

test('a delayed negative receipt cannot replay a request already confirmed by the old session', async () => {
  const post = deferredResponse()
  const lookup = deferredResponse()
  let writes = 0
  const { cart, replaceSession } = await createCartStore(async ({ method }) => {
    if (method !== 'POST') return lookup.promise
    writes++
    return post.promise
  })
  const item = { skuId: '41', quantity: 1 }
  const first = cart.addToCart(item)
  replaceSession()
  const retry = cart.addToCart(item)
  post.resolve({ code: 200 })
  await first
  lookup.resolve({ code: 200, data: false })
  assert.equal((await retry).code, 409)
  assert.equal(cart.hasPendingAddition('41'), false)
  assert.equal(writes, 1)
})

test('a negative receipt arriving after a session switch cannot trigger a replay', async () => {
  const lookup = deferredResponse()
  let writes = 0
  const { cart, replaceSession } = await createCartStore(async ({ method }) => {
    if (method !== 'POST') return lookup.promise
    writes++
    return { code: 408 }
  })
  const item = { skuId: '41', quantity: 1 }
  await cart.addToCart(item)
  const retry = cart.addToCart(item)
  replaceSession()
  lookup.resolve({ code: 200, data: false })
  assert.equal((await retry).code, 409)
  assert.equal(cart.hasPendingAddition('41'), true)
  assert.equal(writes, 1)
})

test('an HTTP 408 after a live cart addition checks the receipt without increasing quantity again', {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway',
  timeout: 30000
}, async t => {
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
  t.after(async () => {
    const removed = await gatewayRequest({ url: '/api/v1/cart/items/1', method: 'DELETE' })
    assert.equal(removed.code, 200, removed.message)
  })

  const writes = []
  const receipts = []
  const storage = new Map()
  const request = async options => {
    if (options.method === 'POST') {
      writes.push(options.data)
      const result = await gatewayRequest(options)
      assert.equal(result.code, 200, result.message)
      return writes.length === 1 ? { code: 408 } : result
    }
    if (options.url.startsWith('/api/v1/cart/add-requests/')) {
      const path = `/api/v1/cart/add-requests/${writes[0].clientRequestId}`
      assert.equal(options.url, `${path}?skuId=1&quantity=1`)
      const receipt = await gatewayRequest(options)
      if (receipt.code === 404) {
        assert.equal(receipt.message, `No static resource ${path.slice(1)} for request '${path}'.`)
      } else {
        assert.equal(receipt.code, 200, receipt.message)
        assert.equal(receipt.data, true)
      }
      receipts.push(receipt)
      return receipt
    }
    return gatewayRequest(options)
  }
  const session = { initialToken: sessionToken, initialBuyer: login.data.userId, storage }
  const { cart } = await createCartStore(request, session)
  const page = await createProductPage(cart, { skuId: '1' })
  await page.addCart()
  assert.equal(page.pendingAddition.value, true)
  assert.equal(page.toasts.at(-1).title, '加购结果待确认，请重试上次加购')
  const { cart: restarted } = await createCartStore(request, session)
  const reopened = await createProductPage(restarted, { skuId: '1' })
  assert.equal(reopened.pendingAddition.value, true)
  await reopened.addCart()
  assert.equal(writes.length, 1)
  assert.equal(receipts.length, 1)
  if (receipts[0].code === 404) {
    assert.equal(reopened.pendingAddition.value, true)
    assert.equal(reopened.toasts.at(-1).title, '加购结果待确认，请查看购物车')
    await restarted.fetchCart()
  } else {
    assert.equal(reopened.pendingAddition.value, false)
    assert.equal(reopened.toasts.at(-1).title, '已加入购物车')
  }
  assert.equal(restarted.items.find(item => String(item.skuId) === '1')?.quantity, 1)
})

async function createOrderListPage(request) {
  const setup = await readPageScript('../pages/order/list.vue')
  const token = ref('test-token')
  const lifecycle = {}
  let tokenChanged
  const page = runInNewContext(`${setup}\n({ orders, total, noMore, loadError, loading, refreshOrders, loadMore, orderQuantity, switchTab })`, {
    ref, token, request,
    onLoad(callback) { callback({ status: '0' }) },
    onShow(callback) { lifecycle.show = callback },
    onHide() {}, onUnload() {},
    watch(_source, callback) { tokenChanged = callback }
  })
  return { ...page, ...lifecycle, setToken(value) { token.value = value; tokenChanged() } }
}

function orderPage(start, count, total) {
  const records = Array.from({ length: count }, (_, index) => ({ id: start + index, items: [{ quantity: 3 }] }))
  return { code: 200, data: { total, records } }
}

test('order list replaces a cancelled first row with the last pending order after the total shrinks', async () => {
  const urls = []
  const responses = [orderPage(1, 10, 11), orderPage(11, 0, 10), orderPage(2, 10, 10)]
  const page = await createOrderListPage(({ url }) => {
    urls.push(url)
    return responses.shift()
  })
  await page.refreshOrders()
  await page.loadMore()
  await page.loadMore()
  assert.deepEqual(urls, [1, 2, 1].map(n => `/api/v1/orders?page=${n}&size=10&status=0`))
  assert.deepEqual(Array.from(page.orders.value, o => o.id), [2, 3, 4, 5, 6, 7, 8, 9, 10, 11])
  assert.equal(page.total.value, 10)
  assert.equal(page.noMore.value, true)
})

test('a growing order list rebuilds through the requested page and can continue paging', async () => {
  const responses = [orderPage(2, 10, 20), orderPage(12, 10, 21), orderPage(1, 10, 21),
    orderPage(11, 10, 21), orderPage(21, 1, 21)]
  const page = await createOrderListPage(() => responses.shift())
  await page.refreshOrders()
  await page.loadMore()
  assert.equal(page.noMore.value, false)
  await page.loadMore()
  assert.deepEqual(Array.from(page.orders.value, o => o.id), Array.from({ length: 21 }, (_, i) => i + 1))
  assert.equal(page.noMore.value, true)
})

test('overlapping order IDs and unexpected empty pages allow one rebuild per attempt and a manual retry', async () => {
  const overlap = orderPage(10, 1, 11)
  overlap.data.records[0].id = '10'
  const responses = [orderPage(1, 10, 11), overlap, orderPage(2, 10, 11), orderPage(12, 0, 11)]
  const pages = []
  const page = await createOrderListPage(({ url }) => {
    pages.push(Number(new URL(url, 'http://localhost').searchParams.get('page')))
    return responses.shift()
  })
  await page.refreshOrders()
  await page.loadMore()
  assert.deepEqual(pages, [1, 2, 1, 2])
  assert.ok(page.loadError.value)
  assert.equal(page.orders.value[0].id, 1)
  assert.equal(page.loading.value, false)
  responses.push(orderPage(2, 10, 11), orderPage(12, 1, 11))
  await page.loadMore()
  assert.deepEqual(pages, [1, 2, 1, 2, 1, 2])
  assert.equal(page.orders.value[0].id, 2)
  assert.equal(page.orders.value.at(-1).id, 12)
  assert.equal(page.loadError.value, '')
})

test('a failed order recheck keeps the previous pages until a retry replaces the entire range', async () => {
  const responses = [
    orderPage(1, 10, 22), orderPage(11, 10, 22), orderPage(22, 1, 21),
    orderPage(2, 10, 21), { code: 503, message: '查询失败' },
    orderPage(2, 10, 21), orderPage(12, 10, 21), orderPage(22, 1, 21)
  ]
  const page = await createOrderListPage(() => responses.shift())
  await page.refreshOrders()
  await page.loadMore()
  await page.loadMore()
  assert.equal(page.loadError.value, '查询失败')
  assert.equal(page.total.value, 22)
  assert.equal(page.orders.value.length, 20)
  assert.equal(page.orders.value[0].id, 1)
  await page.loadMore()
  assert.equal(page.loadError.value, '')
  assert.equal(page.total.value, 21)
  assert.deepEqual(Array.from(page.orders.value, o => o.id), Array.from({ length: 21 }, (_, i) => i + 2))
})

for (const change of ['buyer', 'tab']) {
  test(`a delayed order rebuild stops after switching ${change}`, async () => {
    const delayed = deferredResponse()
    const responses = [orderPage(1, 10, 11), orderPage(11, 0, 11), delayed.promise, orderPage(42, 1, 1)]
    const urls = []
    const page = await createOrderListPage(({ url }) => {
      urls.push(url)
      return responses.shift()
    })
    page.show()
    await flush()
    const more = page.loadMore()
    await flush()
    assert.equal(urls.length, 3)
    if (change === 'buyer') page.setToken('new-session')
    else await page.switchTab(2)
    await flush()
    delayed.resolve(orderPage(2, 10, 11))
    await more
    assert.equal(urls.length, 4)
    assert.equal(urls.at(-1), '/api/v1/orders?page=1&size=10&status=' + (change === 'buyer' ? '0' : '1'))
    assert.deepEqual(Array.from(page.orders.value, o => o.id), [42])
    assert.equal(page.loadError.value, '')
  })
}

test('order list clears earlier pages if a load-more request expires the session', async () => {
  let queries = 0
  const page = await createOrderListPage(async () => {
    if (++queries === 1) return orderPage(1, 10, 11)
    page.setToken('')
    return { code: 401 }
  })
  await page.refreshOrders()
  assert.equal(page.orderQuantity(page.orders.value[0]), 3)
  await page.loadMore()
  assert.equal(page.orders.value.length, 0)
  await page.refreshOrders()
  assert.equal(queries, 2)
})

test('order list and detail use the same Chinese labels for gateway order statuses', async () => {
  const [list, detail] = await Promise.all([
    readSource('../pages/order/list.vue'), readSource('../pages/order-detail/index.vue')
  ])
  assert.match(list, /\{\{ orderStatusLabel\(o\.status, o\.statusText\) \}\}/)
  assert.match(detail, /\{\{ orderStatusLabel\(order\.status, order\.statusText\) \}\}/)
  const statuses = ['PENDING', 'PAID', 'SHIPPED', 'COMPLETED', 'CANCELLED', 'REFUNDED']
  assert.deepEqual(statuses.map((status, index) => orderStatusLabel(index, status)), [
    '待支付', '已支付', '已发货', '已完成', '已取消', '已退款'
  ])
  assert.equal(orderStatusLabel('5', 'REFUNDED'), '已退款')
  assert.equal(orderStatusLabel(6, '新的订单状态'), '新的订单状态')
})

test('order list and detail offer refund progress only for cancelled orders awaiting compensation', async () => {
  const navigations = []
  const uni = { navigateTo: ({ url }) => navigations.push(url) }
  const setup = await readPageScript('../pages/order/list.vue')
  const list = runInNewContext(`${setup}\n({ isRefunding, viewRefund })`, {
    ref, uni, token: ref('buyer'), watch() {}, onLoad() {}, onShow() {}, onHide() {}, onUnload() {}
  })
  const orderNo = 'ORDER/1'
  const detail = await createOrderDetailPage(async () => ({ code: 200 }), { orderNo, uni })
  for (const [status, compensationRefundPending, expected] of [
    [4, true, true], ['4', true, true], [4, false, false], [4, undefined, false], [5, true, false], [0, true, false]
  ]) {
    const order = { orderNo, status, compensationRefundPending }
    detail.order.value = order
    assert.equal(list.isRefunding(order), expected)
    assert.equal(detail.refunding.value, expected)
    list.viewRefund(order)
    detail.viewRefund()
    detail.pay()
    assert.deepEqual(navigations.splice(0), Array(expected ? 2 : status === 0 ? 1 : 0).fill('/pages/payment/index?orderNo=ORDER%2F1'))
  }
  const listSource = await readSource('../pages/order/list.vue')
  const detailSource = await readSource('../pages/order-detail/index.vue')
  assert.match(listSource, /v-if="isRefunding\(o\)"[^>]*>退款中/)
  assert.match(listSource, /@click\.stop="viewRefund\(o\)">查询退款进度/)
  assert.match(detailSource, /v-if="refunding"[^>]*>退款中/)
  assert.match(detailSource, /@click="viewRefund">查询退款进度/)
})

test('order list and detail display saved variants and fall back to the SKU ID for blank legacy names', async () => {
  const sources = await Promise.all([
    readSource('../pages/order/list.vue'), readSource('../pages/order-detail/index.vue')
  ])
  for (const source of sources) {
    const nameExpression = source.match(/\{\{ (itemDisplayName\(item, (?:o|order)\.items\)) \}\}/)?.[1]
    assert.ok(nameExpression)
    const label = (item, items = [item]) => runInNewContext(nameExpression, { item, itemDisplayName, o: { items }, order: { items } })
    const items = ['9007199254740992', '9007199254740993'].map(skuId => ({ name: ' 衬衫 ', skuId }))
    for (const item of items) assert.equal(label(item, items), `衬衫（${item.skuId}）`)
    assert.equal(label({ name: '旧款' }), '旧款')
    assert.equal(label({ name: '  ' }), '商品规格')
    assert.equal(label({ id: '8', skuId: '42', name: '衬衫 · 颜色：蓝色' }), '衬衫 · 颜色：蓝色')
    assert.equal(label({ id: '9', skuId: '43', name: '衬衫 · 颜色：红色' }), '衬衫 · 颜色：红色')
    for (const name of ['', '  ', null, undefined]) {
      assert.equal(label({ id: '8', skuId: '9007199254740993', name }), 'SKU 9007199254740993')
    }
  }
})

async function createAddressPage(request, { fromCheckout = '0', uni = {}, autoShow = true } = {}) {
  const setup = await readPageScript('../pages/address/index.vue')
  const lifecycle = {}
  const token = ref('test-token')
  let tokenChanged
  const page = runInNewContext(`${setup}\n;({ addresses, loading, loadError, form, pendingSave, formLocked, canResumeEditing, resumeEditing, fetchAddresses, editAddress,
    setDefault, toggleDefault, saveAddress, removeAddress })`, {
    ref, shallowRef: ref, computed, token, request,
    checkoutAddressSelectionKey: () => `checkoutAddressId:${token.value}`,
    watch(_source, callback) { tokenChanged = callback },
    onLoad(callback) { callback({ fromCheckout }) },
    onShow(callback) { lifecycle.show = callback },
    onHide(callback) { lifecycle.hide = callback },
    onUnload(callback) { lifecycle.unload = callback },
    uni: { pageScrollTo() {}, showToast() {}, ...uni }
  })
  if (autoShow) await lifecycle.show()
  return { ...page, ...lifecycle, changeSession(value) { token.value = value; tokenChanged() } }
}

const buyerAddress = { id: '41', receiverName: '买家', receiverPhone: '13800000000', detail: '原地址', isDefault: 1 }

const malformedReceipts = ['', null, {}, { code: '200' }, { code: 0 }]

test('empty address edit, default and deletion receipts cannot confirm a change against an unchanged list', async () => {
  const other = { ...buyerAddress, id: '42', isDefault: 0 }
  const toasts = []
  const methods = []
  const { request } = await createApi(({ method, success }) => {
    methods.push(method)
    success({ statusCode: 200, data: method === 'GET' ? { code: 200, data: [buyerAddress, other] } : '' })
  })
  const page = await createAddressPage(request, {
    uni: { showModal: async () => ({ confirm: true }), showToast: toast => toasts.push(toast) }
  })
  await page.setDefault(other)
  await page.removeAddress(other)
  page.editAddress(buyerAddress)
  page.form.value.detail = '新地址'
  await page.saveAddress()
  assert.deepEqual(methods, ['GET', 'PUT', 'GET', 'DELETE', 'GET', 'PUT', 'GET'])
  assert.deepEqual(toasts.map(toast => toast.icon), ['none', 'none'])
  assert.equal(page.formLocked.value, true)
  assert.equal(page.form.value.detail, '新地址')
})

test('address validation rejects blank required fields and overlong input before locking or writing', async () => {
  const limits = { receiverName: 64, receiverPhone: 20, province: 64, city: 64, district: 64, detail: 256 }
  const draft = Object.fromEntries(Object.entries(limits).map(([field, length]) =>
    [field, (field === 'receiverPhone' ? '1' : '𠮷').repeat(length)]))
  const requests = []
  const toasts = []
  const page = await createAddressPage(async params => {
    requests.push(params)
    return { code: 200, data: [] }
  }, { uni: { showToast: ({ title }) => toasts.push(title) } })
  for (const field of ['receiverName', 'receiverPhone', 'detail']) {
    Object.assign(page.form.value, draft, { [field]: '　 \t' })
    await page.saveAddress()
    assert.match(toasts.at(-1), /请填写/)
  }
  for (const [field, limit] of Object.entries(limits)) {
    Object.assign(page.form.value, draft, { [field]: draft[field] + '1' })
    await page.saveAddress()
    assert.ok(toasts.at(-1).includes(`不能超过${limit}个字符`))
    assert.equal(page.formLocked.value, false)
    assert.equal(page.form.value[field], draft[field] + '1')
  }
  assert.equal(requests.length, 1)
  Object.assign(page.form.value, draft)
  await page.saveAddress()
  assert.equal(requests[2].method, 'POST')
  assert.deepEqual({ ...requests[2].data }, { ...draft, isDefault: 0 })
})

test('an uncertain address edit checks the original ID and submitted fields, then returns to checkout once', async () => {
  let result = { code: 200, data: [buyerAddress] }
  const writes = []
  const events = []
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return result
    writes.push({ method, data })
    throw new Error('connection lost')
  }, {
    fromCheckout: '1',
    uni: {
      showToast: ({ title }) => events.push(title),
      navigateBack: () => events.push('back'),
      setStorageSync: () => events.push('changed selection')
    }
  })
  page.editAddress(buyerAddress)
  page.form.value.detail = '新地址'
  result = { code: 503 }
  await page.saveAddress()
  assert.equal(writes[0].method, 'PUT')
  assert.equal(Object.hasOwn(writes[0].data, 'isDefault'), false)
  assert.ok(page.loadError.value)
  page.resumeEditing()
  page.editAddress(buyerAddress)
  await page.removeAddress(buyerAddress)
  assert.equal(page.formLocked.value, true)
  assert.equal(page.form.value.detail, '新地址')

  const updated = { ...buyerAddress, id: 41, detail: '新地址', isDefault: 0 }
  result = { code: 200, data: [buyerAddress, { ...updated, id: 42 }] }
  await page.saveAddress()
  assert.equal(page.formLocked.value, true)
  assert.deepEqual(events, [])
  result = { code: 200, data: [updated] }
  await page.saveAddress()
  assert.equal(page.formLocked.value, false)
  assert.equal(page.form.value.detail, '')
  assert.equal(page.addresses.value[0], updated)
  assert.equal(writes.length, 1)
  assert.deepEqual(events, ['保存成功', 'back'])
})

test('returning to an address edit keeps the draft and target when the lookup omitted that address', async () => {
  const writes = []
  const page = await createAddressPage(async ({ url, method }) => {
    if (!method) return { code: 200, data: writes.length ? [] : [buyerAddress] }
    writes.push(`${method} ${url}`)
    return { code: writes.length === 1 ? 499 : 400 }
  })
  page.editAddress(buyerAddress)
  page.form.value.detail = '修改后的地址'
  await page.saveAddress()
  assert.equal(page.formLocked.value, true)
  page.resumeEditing()
  assert.equal(page.form.value.detail, '修改后的地址')
  await page.saveAddress()
  assert.deepEqual(writes, Array(2).fill('PUT /api/v1/users/addresses/41'))
})

test('an uncertain address edit checks an explicit default choice and lets the buyer correct a mismatch', async () => {
  const writes = []
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return { code: 200, data: [buyerAddress] }
    writes.push(data)
    return { code: writes.length === 1 ? 503 : 400 }
  })
  page.editAddress(buyerAddress)
  page.toggleDefault()
  await page.saveAddress()
  assert.equal(page.formLocked.value, true)
  assert.equal(page.form.value.isDefault, 0)
  page.resumeEditing()
  assert.equal(page.formLocked.value, false)
  page.form.value.detail = '修正地址'
  await page.saveAddress()
  assert.equal(writes[1].isDefault, 0)
  assert.equal(page.formLocked.value, false)
  assert.equal(page.form.value.detail, '修正地址')
})

for (const switchBuyer of [false, true]) {
  test(`a late address edit lookup is ignored after ${switchBuyer ? 'switching buyers' : 'hiding the page'}`, async () => {
    const lookup = deferredResponse()
    const events = []
    const updated = { ...buyerAddress, detail: '新地址' }
    let reads = 0
    const page = await createAddressPage(async ({ method }) => {
      if (method) return { code: 408 }
      if (++reads === 1) return { code: 200, data: [buyerAddress] }
      if (reads === 2) return lookup.promise
      return { code: 200, data: switchBuyer ? [] : [updated] }
    }, { uni: { showToast: ({ title }) => events.push(title) } })
    page.editAddress(buyerAddress)
    page.form.value.detail = updated.detail
    const saving = page.saveAddress()
    await flush()
    if (switchBuyer) {
      page.changeSession('another-buyer')
      page.form.value.detail = '另一位买家'
    } else page.hide()
    lookup.resolve({ code: 200, data: [updated] })
    await saving
    assert.deepEqual(events, [])
    assert.equal(page.form.value.detail, switchBuyer ? '另一位买家' : '新地址')
    if (switchBuyer) {
      assert.equal(page.addresses.value.length, 0)
      assert.equal(page.formLocked.value, false)
    } else {
      assert.equal(page.formLocked.value, true)
      await page.show()
      assert.deepEqual(events, ['保存成功'])
      assert.equal(page.formLocked.value, false)
    }
  })
}

test('address fetch keeps a load failure distinct from a successful empty response', async () => {
  let queries = 0
  const page = await createAddressPage(async () => {
    return ++queries === 1 ? { code: 503, message: '地址服务暂不可用' } : { code: 200, data: [] }
  }, { autoShow: false })
  await page.fetchAddresses()
  assert.equal(page.loading.value, false)
  assert.equal(page.loadError.value, '地址服务暂不可用')
  await page.fetchAddresses()
  assert.equal(page.loadError.value, '')
  assert.equal(page.addresses.value.length, 0)
})

test('editing address details preserves a default changed elsewhere and returns to checkout', async () => {
  let defaultId = buyerAddress.id
  let saved
  const checkoutEvents = []
  const page = await createAddressPage(async ({ url, method, data }) => {
    if (!method) return { code: 200, data: [buyerAddress] }
    assert.equal(url, '/api/v1/users/addresses/41')
    assert.equal(method, 'PUT')
    saved = data
    if (data.isDefault === 1) defaultId = buyerAddress.id
    return { code: 200, data: { ...buyerAddress, ...data, isDefault: Number(defaultId === buyerAddress.id) } }
  }, {
    fromCheckout: '1',
    uni: {
      setStorageSync(key, value) { checkoutEvents.push([key, value]) },
      navigateBack() { checkoutEvents.push('back') }
    }
  })
  await page.fetchAddresses()
  page.editAddress(page.addresses.value[0])
  assert.equal(page.form.value.isDefault, 1)
  defaultId = '42'
  page.form.value.detail = '新地址'
  await page.saveAddress()

  assert.equal(saved.detail, '新地址')
  assert.equal(Object.hasOwn(saved, 'isDefault'), false)
  assert.equal(defaultId, '42')
  assert.deepEqual(checkoutEvents, ['back'])
})

test('changing the default from the list updates an untouched checkbox and preserves address edits', async () => {
  let defaultId = '41'
  let saved
  const otherAddress = { ...buyerAddress, id: '42' }
  const page = await createAddressPage(async ({ url, method, data }) => {
    if (!method) {
      return { code: 200, data: [buyerAddress, otherAddress].map(item => ({ ...item, isDefault: Number(item.id === defaultId) })) }
    }
    if (url === '/api/v1/users/addresses/42/default') {
      defaultId = '42'
      return { code: 200 }
    }
    saved = data
    return { code: 200 }
  })
  await page.fetchAddresses()
  page.editAddress(page.addresses.value[0])
  page.form.value.detail = '新地址'
  await page.setDefault(page.addresses.value[1])
  await flush()

  assert.equal(page.form.value.isDefault, 0)
  defaultId = '41'
  await page.fetchAddresses()
  assert.equal(page.form.value.isDefault, 1)
  assert.equal(page.form.value.detail, '新地址')
  await page.saveAddress()
  assert.equal(Object.hasOwn(saved, 'isDefault'), false)
})

for (const [action, code] of [['default', 408], ['default', -1], ['delete', 499], ['delete', 503]]) {
  test(`uncertain address ${action} (${code}) reconciles by reading and keeps the editing draft`, async () => {
    const other = { ...buyerAddress, id: '42', isDefault: 0 }
    const writes = []
    const toasts = []
    let result = { code: 200, data: [buyerAddress, other] }
    const page = await createAddressPage(async ({ method }) => {
      if (!method) return result
      writes.push(method)
      result = { code: 503, message: '查询失败' }
      return { code }
    }, { uni: { showModal: async () => ({ confirm: true }), showToast: ({ title }) => toasts.push(title) } })
    page.editAddress(buyerAddress)
    page.form.value.detail = '编辑中'
    const change = action === 'default' ? page.setDefault : page.removeAddress
    await change(other)
    assert.equal(page.loadError.value, '查询失败')
    await change(other)
    await page.saveAddress()
    assert.deepEqual(toasts, [])
    result = { code: 200, data: action === 'default'
      ? [{ ...buyerAddress, isDefault: 0 }, { ...other, isDefault: 1 }] : [buyerAddress] }
    await page.fetchAddresses()
    assert.equal(page.form.value.detail, '编辑中')
    assert.equal(page.form.value.isDefault, result.data[0].isDefault)
    assert.deepEqual(page.addresses.value, result.data)
    assert.deepEqual(toasts, [action === 'default' ? '设置成功' : '删除成功'])
    assert.deepEqual(writes, [action === 'default' ? 'PUT' : 'DELETE'])
  })
}

test('a hidden address default change is checked on return without overriding a manual choice', async () => {
  const other = { ...buyerAddress, id: '42', isDefault: 0 }
  const response = deferredResponse()
  let rows = [buyerAddress, other]
  const toasts = []
  const page = await createAddressPage(async ({ method }) => method ? response.promise : { code: 200, data: rows },
    { uni: { showToast: ({ title }) => toasts.push(title) } })
  page.editAddress(buyerAddress)
  page.toggleDefault()
  page.toggleDefault()
  const changing = page.setDefault(other)
  page.hide()
  rows = [{ ...buyerAddress, isDefault: 0 }, { ...other, isDefault: 1 }]
  response.resolve({ code: 408 })
  await changing
  assert.deepEqual(toasts, [])
  await page.show()
  assert.equal(page.addresses.value[0].isDefault, 0)
  assert.equal(page.form.value.isDefault, 1)
  assert.deepEqual(toasts, ['设置成功'])
})

test('address deletion ignores a stale read and waits for a valid list before clearing the deleted draft', async () => {
  const stale = deferredResponse()
  const toasts = []
  let reads = 0
  const page = await createAddressPage(async ({ method }) => {
    if (method) throw new Error('断网')
    if (++reads === 1) return { code: 200, data: [buyerAddress] }
    if (reads === 2) return stale.promise
    return { code: 200, data: reads === 3 ? null : [] }
  }, { uni: { showModal: async () => ({ confirm: true }), showToast: ({ title }) => toasts.push(title) } })
  page.editAddress(buyerAddress)
  page.form.value.detail = '待核对的地址'
  const earlier = page.fetchAddresses()
  await page.removeAddress(buyerAddress)
  stale.resolve({ code: 200, data: [buyerAddress] })
  await earlier
  assert.ok(page.loadError.value)
  assert.equal(page.form.value.detail, '待核对的地址')
  assert.deepEqual(toasts, [])
  await page.fetchAddresses()
  assert.equal(page.form.value.detail, '')
  assert.deepEqual(toasts, ['删除成功'])
})

test('an old address deletion lookup cannot clear the new buyer’s draft or report success', async () => {
  const lookup = deferredResponse()
  let reads = 0
  const toasts = []
  const page = await createAddressPage(async ({ method }) => {
    if (method) return { code: 499 }
    if (++reads === 2) return lookup.promise
    return { code: 200, data: [buyerAddress] }
  }, { uni: { showModal: async () => ({ confirm: true }), showToast: ({ title }) => toasts.push(title) } })
  const deleting = page.removeAddress(buyerAddress)
  await flush()
  page.changeSession('second')
  await flush()
  page.editAddress(buyerAddress)
  page.form.value.detail = '新买家草稿'
  lookup.resolve({ code: 200, data: [] })
  await deleting
  assert.equal(page.form.value.detail, '新买家草稿')
  assert.equal(page.addresses.value.length, 1)
  assert.deepEqual(toasts, [])
})

test('saving an edit submits an explicit default checkbox choice even after refreshing the list', async () => {
  let address = { ...buyerAddress, isDefault: 0 }
  const submitted = []
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return { code: 200, data: [address] }
    submitted.push(data.isDefault)
    address = { ...address, ...data }
    return { code: 200 }
  })
  await page.fetchAddresses()
  for (const choice of [1, 0]) {
    page.editAddress(page.addresses.value[0])
    page.toggleDefault()
    await page.fetchAddresses()
    assert.equal(page.form.value.isDefault, choice)
    await page.saveAddress()
    await flush()
  }
  page.editAddress(page.addresses.value[0])
  await page.saveAddress()
  assert.deepEqual(submitted, [1, 0, undefined])
})

test('a new address submits its default checkbox value', async () => {
  const submitted = []
  const page = await createAddressPage(async ({ url, method, data }) => {
    if (!method) return { code: 200, data: [] }
    assert.equal(url, '/api/v1/users/addresses')
    assert.equal(method, 'POST')
    submitted.push(data.isDefault)
    return { code: 200, data: { id: submitted.length } }
  })
  const { receiverName, receiverPhone, detail } = buyerAddress
  Object.assign(page.form.value, { receiverName, receiverPhone, detail })
  await page.saveAddress()
  Object.assign(page.form.value, { receiverName, receiverPhone, detail })
  page.toggleDefault()
  await page.saveAddress()

  assert.deepEqual(submitted, [0, 1])
})

for (const confirmedByLookup of [false, true]) {
  test(`checkout address retries only storage after ${confirmedByLookup ? 'lookup' : 'direct'} confirmation`, async () => {
    const methods = []
    const events = []
    const attempts = []
    let created
    const page = await createAddressPage(async ({ method = 'GET', data }) => {
      methods.push(method)
      if (method === 'GET') return { code: 200, data: created ? [buyerAddress, created] : [buyerAddress] }
      created = { ...data, id: 42 }
      return confirmedByLookup ? { code: 408 } : { code: 200, data: created }
    }, { fromCheckout: '1', uni: {
      setStorageSync(key, id) {
        attempts.push([key, id])
        if (attempts.length <= 2) throw new Error('storage full')
      },
      showToast: ({ title }) => events.push(title),
      navigateBack: () => events.push('back')
    } })
    const { receiverName, receiverPhone } = buyerAddress
    Object.assign(page.form.value, { receiverName, receiverPhone, detail: '新增地址' })
    await page.saveAddress()
    assert.equal(page.formLocked.value, true)
    assert.match(events[0], /已保存.*重试/)
    page.editAddress(buyerAddress)
    await page.setDefault({ ...buyerAddress, isDefault: 0 })
    await page.removeAddress(buyerAddress)
    await page.saveAddress()
    assert.equal(page.form.value.detail, '新增地址')
    assert.equal(events.includes('保存成功'), false)
    assert.equal(events.includes('back'), false)
    await page.saveAddress()
    assert.equal(page.formLocked.value, false)
    assert.equal(page.form.value.detail, '')
    assert.deepEqual(events.slice(-2), ['保存成功', 'back'])
    assert.deepEqual(attempts, Array(3).fill(['checkoutAddressId:test-token', '42']))
    assert.deepEqual(methods, confirmedByLookup ? ['GET', 'GET', 'POST', 'GET'] : ['GET', 'GET', 'POST'])
  })
}

test('failed checkout address selection cannot carry over to another session or survive unload', async () => {
  for (const leave of ['switch', 'unload']) {
    const writes = []
    const page = await createAddressPage(async ({ method }) =>
      method ? { code: 200, data: { id: 42 } } : { code: 200, data: [] }, {
      fromCheckout: '1', uni: {
        setStorageSync(key) { writes.push(key); throw new Error('storage full') },
        navigateBack: () => assert.fail('unexpected return')
      }
    })
    const { receiverName, receiverPhone, detail } = buyerAddress
    Object.assign(page.form.value, { receiverName, receiverPhone, detail })
    await page.saveAddress()
    page.hide()
    if (leave === 'switch') {
      page.changeSession('other-buyer')
      await page.show()
      assert.equal(page.form.value.detail, '')
    } else page.unload()
    await page.saveAddress()
    assert.equal(page.formLocked.value, false)
    assert.deepEqual(writes, ['checkoutAddressId:test-token'])
  }
})

test('an uncertain first address save recognizes the server-set default address', async () => {
  const events = []
  let addresses = []
  let writes = 0
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return { code: 200, data: addresses }
    writes++
    assert.equal(data.isDefault, 0)
    addresses = [{ ...data, id: 'new-address', isDefault: 1, province: null }]
    return { code: -1 }
  }, {
    fromCheckout: '1',
    uni: {
      showToast: ({ title }) => events.push(title),
      setStorageSync: (...args) => events.push(args),
      navigateBack: () => events.push('back')
    }
  })
  Object.assign(page.form.value, { receiverName: '买家', receiverPhone: '13800000000', detail: '新地址' })
  await page.saveAddress()
  assert.equal(page.pendingSave.value, null)
  assert.equal(page.form.value.detail, '')
  assert.equal(writes, 1)
  assert.deepEqual(events, [['checkoutAddressId:test-token', 'new-address'], '保存成功', 'back'])
})

test('an uncertain address save recovers after another session changes the default', async () => {
  const events = []
  let addresses = [buyerAddress]
  let writes = 0
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return { code: 200, data: addresses }
    writes++
    assert.equal(data.isDefault, 1)
    addresses = [buyerAddress, { ...data, id: 'new-address', isDefault: 0 }]
    return { code: 408 }
  }, {
    fromCheckout: '1',
    uni: {
      showToast: ({ title }) => events.push(title),
      setStorageSync: (...args) => events.push(args),
      navigateBack: () => events.push('back')
    }
  })
  Object.assign(page.form.value, { receiverName: '买家', receiverPhone: '13800000000', detail: '新地址' })
  page.toggleDefault()
  await page.saveAddress()
  assert.equal(page.pendingSave.value, null)
  assert.equal(writes, 1)
  assert.deepEqual(events, [['checkoutAddressId:test-token', 'new-address'], '保存成功', 'back'])
})

test('an uncertain address creation with no new match can explicitly resume without reposting', async () => {
  const writes = []
  const events = []
  const lookup = deferredResponse()
  let result = { code: 200, data: [buyerAddress] }
  const page = await createAddressPage(async ({ method, data }) => {
    if (!method) return result
    writes.push({ method, data })
    return { code: 408 }
  }, {
    fromCheckout: '1',
    uni: {
      showToast: ({ title }) => events.push(title),
      setStorageSync: () => events.push('selection'),
      navigateBack: () => events.push('back')
    }
  })
  const { receiverName, receiverPhone, detail } = buyerAddress
  Object.assign(page.form.value, { receiverName, receiverPhone, detail })
  page.toggleDefault()
  const draft = { ...page.form.value }
  await page.saveAddress()
  assert.equal(page.formLocked.value, true)
  assert.equal(page.canResumeEditing.value, true)
  result = lookup.promise
  const retry = page.saveAddress()
  page.resumeEditing()
  assert.equal(page.formLocked.value, true)
  lookup.resolve({ code: 503 })
  await retry
  page.resumeEditing()
  assert.equal(page.formLocked.value, true)
  result = { code: 200, data: [buyerAddress] }
  await page.saveAddress()
  page.resumeEditing()
  assert.equal(page.pendingSave.value, null)
  assert.equal(page.formLocked.value, false)
  assert.deepEqual({ ...page.form.value }, draft)
  assert.deepEqual(events, [])
  assert.deepEqual(writes.map(write => write.method), ['POST'])
  page.form.value.detail = '更新后的草稿'
  await page.saveAddress()
  assert.equal(writes.length, 2)
  assert.equal(writes[1].data.detail, '更新后的草稿')
})

test('a late address creation lookup cannot unlock the next buyer’s draft', async () => {
  const firstLookup = deferredResponse()
  let writes = 0
  let result = { code: 200, data: [] }
  const page = await createAddressPage(async ({ method }) => {
    if (!method) return result
    result = ++writes === 1 ? firstLookup.promise : { code: 503 }
    return { code: 408 }
  })
  const { receiverName, receiverPhone, detail } = buyerAddress
  Object.assign(page.form.value, { receiverName, receiverPhone, detail })
  const saving = page.saveAddress()
  await flush()
  result = { code: 200, data: [] }
  page.changeSession('second-session')
  await flush()
  Object.assign(page.form.value, { receiverName, receiverPhone, detail: '另一买家的草稿' })
  await page.saveAddress()
  firstLookup.resolve({ code: 200, data: [] })
  await saving
  page.resumeEditing()
  assert.equal(writes, 2)
  assert.equal(page.formLocked.value, true)
  assert.equal(page.form.value.detail, '另一买家的草稿')
})

test('a failed or ambiguous address lookup retains the draft and retries with reads only',
  () => verifyAmbiguousAddress({ code: 408 }, '0'))

for (const body of malformedReceipts) {
  test(`address creation reconciles HTTP 200 with body ${JSON.stringify(body)} without reposting`,
    () => verifyAmbiguousAddress(body, '1'))
}

for (const id of [undefined, ' ', buyerAddress.id]) {
  test(`checkout retains the draft until a unique address is found after receiving ID ${JSON.stringify(id)}`,
    () => verifyAmbiguousAddress({ code: 200, data: { id } }, '1'))
}

async function verifyAmbiguousAddress(receipt, fromCheckout) {
  const oldAddress = { ...buyerAddress, isDefault: 0 }
  const firstMatch = { ...oldAddress, id: '42' }
  const secondMatch = { ...oldAddress, id: '43', isDefault: 1 }
  const differentAddress = { ...oldAddress, id: '44', detail: '其他地址' }
  let readResult = { code: 200, data: [oldAddress] }
  const events = []
  let writes = 0
  const { request } = await createApi(({ method, success }) => {
    if (method === 'GET') return success({ statusCode: 200, data: readResult })
    writes++
    readResult = { code: 503, message: '暂时无法加载地址' }
    success({ statusCode: 200, data: receipt })
  })
  const page = await createAddressPage(request, { fromCheckout, uni: {
    showToast: ({ title }) => events.push(title),
    setStorageSync: (...args) => events.push(args),
    navigateBack: () => events.push('back')
  } })
  Object.assign(page.form.value, { receiverName: oldAddress.receiverName, receiverPhone: oldAddress.receiverPhone, detail: oldAddress.detail })
  await page.saveAddress()
  assert.equal(page.loadError.value, '暂时无法加载地址')
  assert.ok(page.pendingSave.value)

  for (const matches of [[], [firstMatch, secondMatch]]) {
    readResult = { code: 200, data: [oldAddress, differentAddress, ...matches] }
    await page.saveAddress()
    if (matches.length > 1) page.resumeEditing()
    assert.ok(page.pendingSave.value)
    assert.equal(page.form.value.detail, oldAddress.detail)
    assert.deepEqual(events, [])
  }

  readResult = { code: 200, data: [oldAddress, differentAddress, secondMatch] }
  await page.saveAddress()
  assert.equal(page.pendingSave.value, null)
  assert.equal(page.form.value.detail, '')
  assert.equal(writes, 1)
  assert.deepEqual(events, fromCheckout === '0' ? ['保存成功']
    : [['checkoutAddressId:test-token', secondMatch.id], '保存成功', 'back'])
}

test('an address creation waits for a successful baseline lookup before writing', async () => {
  let queryFails = false
  let writes = 0
  const page = await createAddressPage(async ({ method }) => {
    if (!method) return queryFails ? { code: 503 } : { code: 200, data: [] }
    writes++
    return { code: 200, data: { id: 'new-address' } }
  })
  Object.assign(page.form.value, { receiverName: '买家', receiverPhone: '13800000000', detail: '新地址' })

  queryFails = true
  await page.saveAddress()
  assert.equal(page.loadError.value, '获取地址失败')
  assert.equal(page.form.value.detail, '新地址')
  assert.equal(writes, 0)

  queryFails = false
  await page.saveAddress()
  assert.equal(writes, 1)
  assert.equal(page.form.value.detail, '')
})

for (const leave of ['change account', 'unload']) {
  test(`a hidden address save is discarded after ${leave}`, async () => {
    const response = deferredResponse()
    const events = []
    const page = await createAddressPage(async ({ method }) =>
      method === 'POST' ? response.promise : { code: 200, data: [] }, {
      fromCheckout: '1',
      uni: {
        showToast: ({ title }) => events.push(title),
        setStorageSync: (...args) => events.push(args),
        navigateBack: () => events.push('back')
      }
    })
    const { receiverName, receiverPhone, detail } = buyerAddress
    Object.assign(page.form.value, { receiverName, receiverPhone, detail })
    const saving = page.saveAddress()
    await flush()
    page.hide()
    if (leave === 'unload') page.unload()
    response.resolve({ code: 200, data: { id: 'new-address' } })
    await saving
    if (leave === 'change account') {
      page.changeSession('new-buyer')
      await page.show()
      assert.equal(page.form.value.detail, '')
    }
    assert.deepEqual(events, [])
  })
}

for (const [mutation, expectedWrite] of [
  ['save', 'PUT /api/v1/users/addresses/41'],
  ['set default', 'PUT /api/v1/users/addresses/42/default'],
  ['delete', 'DELETE /api/v1/users/addresses/42']
]) {
  test(`pending address ${mutation} blocks other writes and releases the lock on failure`, async () => {
    const otherAddress = { ...buyerAddress, id: '42', isDefault: 0 }
    const delayedWrite = deferredResponse()
    const writes = []
    const toasts = []
    const page = await createAddressPage(async ({ url, method }) => {
      if (!method) return { code: 200, data: [buyerAddress, otherAddress] }
      writes.push(`${method} ${url}`)
      return writes.length === 1 ? delayedWrite.promise : { code: 200 }
    }, {
      uni: { showModal: async () => ({ confirm: true }), showToast: ({ title }) => toasts.push(title) }
    })
    await page.fetchAddresses()
    page.editAddress(buyerAddress)
    const mutations = {
      save: () => page.saveAddress(),
      'set default': () => page.setDefault(otherAddress),
      delete: () => page.removeAddress(otherAddress)
    }

    const pending = mutations[mutation]()
    await flush()
    await Promise.all(Object.values(mutations).map(write => write()))
    assert.deepEqual(writes, [expectedWrite])

    delayedWrite.resolve({ code: mutation === 'save' ? 400 : 503, message: '地址暂时无法修改' })
    await pending
    assert.deepEqual(toasts, ['地址暂时无法修改'])
    const nextMutation = mutation === 'save' ? 'set default' : 'save'
    await mutations[nextMutation]()
    assert.equal(writes.length, 2)
    assert.notEqual(writes[1], expectedWrite)
  })
}

test('canceling a pending address deletion confirmation allows another write', async () => {
  const confirmation = deferredResponse()
  const writes = []
  const otherAddress = { ...buyerAddress, id: '42', isDefault: 0 }
  const page = await createAddressPage(async ({ url, method }) => {
    if (!method) return { code: 200, data: [buyerAddress, otherAddress] }
    writes.push(`${method} ${url}`)
    return { code: 200 }
  }, { uni: { showModal: () => confirmation.promise } })
  await page.fetchAddresses()
  page.editAddress(buyerAddress)

  const pending = page.removeAddress(otherAddress)
  await Promise.all([page.saveAddress(), page.setDefault(otherAddress)])
  assert.deepEqual(writes, [])

  confirmation.resolve({ confirm: false })
  await pending
  await page.setDefault(otherAddress)
  assert.deepEqual(writes, ['PUT /api/v1/users/addresses/42/default'])
})

async function createOrderDetailPage(request, { orderNo = 'ORDER-1', sessionToken = 'session-a', uni = {}, now = Date.now } = {}) {
  const source = await readSource('../pages/order-detail/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const retry = source.match(/@click="(\w+)">\{\{ pendingAction \? '重新查询结果' : '重试' \}\}/)[1]
  const token = ref(sessionToken)
  const lifecycle = {}
  const timers = new Set()
  let tokenChanged
  const page = runInNewContext(`${setup}\n({ order, afterSale, loading, afterSaleLoading, afterSaleError, statusError, loadError, actionError, cancelling,
    applying, reason, submitting, load, loadAfterSale, refreshOrderStatus, pay, cancel, submitAfterSale, refunding, viewRefund,
    amountDetails, formatAmount, canPay, canCancel, canSubmitAfterSale, recheckAction, retryMissingOrder: ${retry} })`, {
    ref, computed, token, request, uni, orderStatusLabel, parsePlatformTime, Date: { now },
    setTimeout(callback, delay) {
      const timer = { delay, fire() { timers.delete(timer); callback() } }
      timers.add(timer)
      return timer
    },
    clearTimeout(timer) { timers.delete(timer) },
    watch(_source, callback) { tokenChanged = callback },
    onLoad(callback) { callback({ orderNo }) },
    onShow(callback) { lifecycle.show = callback },
    onHide(callback) { lifecycle.hide = callback },
    onUnload(callback) { lifecycle.unload = callback }
  })
  return {
    ...page, ...lifecycle, timers,
    setToken(value) {
      token.value = value
      tokenChanged()
    }
  }
}

function deferredResponse() {
  let resolve
  const promise = new Promise(respond => { resolve = respond })
  return { promise, resolve }
}

const pendingOrderDetail = { id: '41', orderNo: 'ORDER-1', status: 0, receiverAddress: '模拟地址' }

test('order detail shows the saved coupon and points deductions, including a zero total and legacy orders', async () => {
  const page = await createOrderDetailPage(async ({ url }) => ({
    code: 200, data: url.endsWith('/after-sale') ? {} : {
      ...pendingOrderDetail, originalAmount: '25.50', couponDiscountAmount: 20, pointsDeductionAmount: '5.50', totalAmount: 0
    }
  }))
  page.show()
  await flush()
  assert.deepEqual(structuredClone(page.amountDetails.value), [
    { label: '商品金额', value: '¥25.50' },
    { label: '优惠券抵扣', value: '-¥20.00' },
    { label: '积分抵扣', value: '-¥5.50' }
  ])
  assert.equal(page.formatAmount(page.order.value.totalAmount), '¥0.00')
  page.order.value = { originalAmount: 0, couponDiscountAmount: '0.00', pointsDeductionAmount: null, totalAmount: 0 }
  assert.deepEqual(structuredClone(page.amountDetails.value), [{ label: '商品金额', value: '¥0.00' }])
  page.order.value = { totalAmount: '12.3' }
  assert.equal(page.amountDetails.value.length, 0)
  assert.equal(page.formatAmount(page.order.value.totalAmount), '¥12.30')
  page.setToken('')
  assert.equal(page.amountDetails.value.length, 0)
  const source = await readSource('../pages/order-detail/index.vue')
  assert.match(source, /v-for="row in amountDetails"/)
  assert.match(source, /\{\{ formatAmount\(order.totalAmount\) \}\}/)
})

test('order detail rechecks the Shanghai deadline on tap and still allows cancellation at expiry', async () => {
  const deadline = Date.parse('2026-06-01T02:00:00Z')
  let now = deadline - 1
  const navigations = []
  const cancellations = []
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') cancellations.push(url)
    else if (!url.endsWith('/after-sale')) {
      return { code: 200, data: { ...pendingOrderDetail, paymentExpiresAt: '2026-06-01 10:00:00' } }
    }
    return { code: 200 }
  }, { now: () => now, uni: { navigateTo: ({ url }) => navigations.push(url) } })

  page.show()
  await flush()
  assert.equal(page.canPay.value, true)
  page.pay()
  assert.deepEqual(navigations.splice(0), ['/pages/payment/index?orderNo=ORDER-1'])
  now = deadline
  page.pay()
  assert.deepEqual(navigations, [])
  assert.equal(page.canPay.value, false)
  assert.equal(page.canCancel.value, true)
  await page.cancel()
  assert.deepEqual(cancellations, ['/api/v1/orders/41/cancel'])
  assert.equal(page.timers.size, 0)
})

test('order detail tracks a single visible deadline and disables payment even without a tap', async () => {
  const paymentExpiresAt = '2026-06-01T10:00:00+08:00'
  const deadline = Date.parse(paymentExpiresAt)
  let now = deadline - 2000
  const page = await createOrderDetailPage(async ({ url }) => ({
    code: 200, data: url.endsWith('/after-sale') ? {} : { ...pendingOrderDetail, paymentExpiresAt }
  }), { now: () => now })

  page.show()
  page.hide()
  await flush()
  assert.equal(page.timers.size, 0)
  page.show()
  await flush()
  assert.equal(page.timers.size, 1)
  page.hide()
  assert.equal(page.timers.size, 0)
  now += 500
  page.show()
  await flush()
  assert.equal(page.timers.size, 1)
  const [timer] = page.timers
  assert.equal(timer.delay, 1500)
  now = deadline
  timer.fire()
  assert.equal(page.canPay.value, false)
  assert.equal(page.canCancel.value, true)
  assert.equal(page.timers.size, 0)
  page.hide()
  page.show()
  await flush()
  assert.equal(page.canPay.value, false)
  assert.equal(page.timers.size, 0)
  now = deadline - 1000
  page.show()
  await flush()
  assert.equal(page.timers.size, 1)
  page.unload()
  assert.equal(page.timers.size, 0)
})

test('session invalidation clears order details and ignores delayed after-sale data', async () => {
  const afterSale = deferredResponse()
  const page = await createOrderDetailPage(async ({ url }) => {
    if (url.endsWith('/after-sale')) return afterSale.promise
    return { code: 200, data: { ...pendingOrderDetail } }
  })
  page.show()
  await flush()
  assert.equal(page.order.value?.receiverAddress, '模拟地址')
  page.setToken('')
  assert.equal(page.order.value, null)
  afterSale.resolve({ code: 200, data: { canApply: true } })
  await flush()
  assert.equal(page.afterSale.value, null)
})

test('successful cancellation discards delayed detail, status and after-sale responses and allows a fresh load', async () => {
  const cancelResponse = deferredResponse()
  const staleDetail = deferredResponse()
  const staleStatus = deferredResponse()
  const staleAfterSale = deferredResponse()
  const details = [
    { code: 200, data: { ...pendingOrderDetail } },
    staleDetail.promise,
    staleStatus.promise,
    { code: 200, data: { ...pendingOrderDetail, status: 4, receiverAddress: '刷新后的地址' } }
  ]
  let afterSaleQueries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') {
      assert.equal(url, '/api/v1/orders/41/cancel')
      return cancelResponse.promise
    }
    if (url.endsWith('/after-sale')) {
      return ++afterSaleQueries === 2 ? staleAfterSale.promise : { code: 200, data: { canApply: false } }
    }
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return details.shift()
  })
  page.show()
  await flush()
  assert.equal(page.order.value.status, 0)

  const cancellation = page.cancel()
  page.show()
  const status = page.refreshOrderStatus()
  const afterSale = page.loadAfterSale()
  assert.equal(page.loading.value, true)
  assert.equal(page.afterSaleLoading.value, true)

  cancelResponse.resolve({ code: 200 })
  await cancellation
  assert.equal(page.order.value.status, 4)
  assert.equal(page.loading.value, false)
  assert.equal(page.afterSaleLoading.value, false)
  assert.equal(page.cancelling.value, false)

  staleDetail.resolve({ code: 200, data: { ...pendingOrderDetail } })
  staleStatus.resolve({ code: 200, data: { ...pendingOrderDetail } })
  staleAfterSale.resolve({ code: 200, data: { canApply: true } })
  await Promise.all([status, afterSale, flush()])
  assert.equal(page.order.value.status, 4)
  assert.equal(page.afterSale.value.canApply, false)
  assert.equal(afterSaleQueries, 2)

  page.show()
  await flush()
  assert.equal(page.order.value.status, 4)
  assert.equal(page.order.value.receiverAddress, '刷新后的地址')
  assert.equal(afterSaleQueries, 3)
})

test('successful cancellation restores the order when a concurrent detail refresh has failed', async () => {
  const cancelResponse = deferredResponse()
  const details = [{ code: 200, data: { ...pendingOrderDetail } }, { code: 503, message: '订单服务暂不可用' }]
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') return cancelResponse.promise
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    return details.shift()
  })
  await page.load()
  const cancellation = page.cancel()
  await page.load()
  assert.equal(page.order.value, null)
  assert.equal(page.loadError.value, '订单服务暂不可用')

  cancelResponse.resolve({ code: 200 })
  await cancellation
  assert.equal(page.order.value?.status, 4)
  assert.equal(page.order.value.receiverAddress, pendingOrderDetail.receiverAddress)
  assert.equal(page.loadError.value, '')
})

for (const body of malformedReceipts) {
  test(`cancellation waits for order confirmation after HTTP 200 with body ${JSON.stringify(body)}`, async () => {
    let status = 0
    let writes = 0
    const { request } = await createApi(({ method, url, success }) => {
      if (method === 'PUT') {
        writes++
        return success({ statusCode: 200, data: body })
      }
      const data = url.endsWith('/after-sale') ? { canApply: false } : { ...pendingOrderDetail, status }
      success({ statusCode: 200, data: { code: 200, data } })
    })
    const page = await createOrderDetailPage(request)
    await page.load()
    await page.cancel()
    assert.equal(page.order.value.status, 0)
    assert.equal(page.actionError.value, '暂未确认取消结果，请重新查询')
    assert.equal(page.canPay.value, false)
    await page.cancel()
    status = 4
    await page.recheckAction()
    assert.equal(page.order.value.status, 4)
    assert.equal(page.actionError.value, '')
    assert.equal(writes, 1)
  })
}

test('rejected cancellation reports the error and reloads the current order', async () => {
  let detailQueries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') return { code: 409, message: '订单已支付，无法取消' }
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    return { code: 200, data: { ...pendingOrderDetail, status: detailQueries++ } }
  })
  await page.load()
  await page.cancel()
  assert.equal(detailQueries, 2)
  assert.equal(page.order.value.status, 1)
  assert.equal(page.actionError.value, '订单已支付，无法取消')
  assert.equal(page.loading.value, false)
  assert.equal(page.cancelling.value, false)
})

test('HTTP 499 cancellation clears the error when a detail lookup confirms cancellation', async () => {
  let cancelled = false
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') {
      cancelled = true
      return { code: 499 }
    }
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    assert.equal(url, '/api/v1/orders/no/ORDER-1')
    return { code: 200, data: { ...pendingOrderDetail, status: cancelled ? 4 : 0 } }
  })

  await page.load()
  await page.cancel()
  assert.equal(page.order.value.status, 4)
  assert.equal(page.actionError.value, '')
  assert.equal(page.cancelling.value, false)
})

for (const [status, outcome] of [[0, 'still awaiting payment'], [4, 'cancelled']]) {
  test(`HTTP 499 cancellation stays pending after automatic lookups until a manual recheck finds the order ${outcome}`, async () => {
    const detailStatuses = [0, 0, 0, status]
    const navigations = []
    let writes = 0
    const page = await createOrderDetailPage(async ({ url, method }) => {
      if (method === 'PUT') {
        writes++
        return { code: writes === 1 ? 499 : 200 }
      }
      if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
      return { code: 200, data: { ...pendingOrderDetail, status: detailStatuses.shift() } }
    }, { uni: { navigateTo: options => navigations.push(options.url) } })

    await page.load()
    await page.cancel()
    assert.equal(page.order.value.status, 0)
    assert.equal(page.actionError.value, '暂未确认取消结果，请重新查询')
    page.pay()
    await page.cancel()
    assert.equal(writes, 1)
    assert.deepEqual(navigations, [])

    page.show()
    await flush()
    assert.equal(page.actionError.value, '暂未确认取消结果，请重新查询')

    await page.retryMissingOrder()
    assert.equal(page.order.value.status, status)
    assert.equal(page.actionError.value, status === 0 ? '订单仍待支付，可重新取消' : '')
    assert.equal(writes, 1)
    assert.equal(detailStatuses.length, 0)
    page.pay()
    await page.cancel()
    assert.deepEqual(navigations, status === 0 ? ['/pages/payment/index?orderNo=ORDER-1'] : [])
    assert.equal(writes, status === 0 ? 2 : 1)
  })
}

test('HTTP 499 cancellation blocks repeat writes and payment until a lookup allows a manual retry', async () => {
  const failedRecheck = deferredResponse()
  const details = [
    { code: 200, data: pendingOrderDetail },
    failedRecheck.promise,
    { code: 503, message: '订单服务暂不可用' },
    { code: 200, data: pendingOrderDetail }
  ]
  const navigations = []
  let writes = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') return { code: ++writes === 1 ? 499 : 200, message: '请求已取消' }
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    return details.shift()
  }, { uni: { navigateTo: options => navigations.push(options.url) } })

  await page.load()
  const cancellation = page.cancel()
  await flush()
  assert.equal(page.order.value.status, 0)
  page.pay()
  await page.cancel()
  assert.equal(writes, 1)
  assert.deepEqual(navigations, [])
  failedRecheck.resolve({ code: 503, message: '订单服务暂不可用' })
  await cancellation

  await page.retryMissingOrder()
  assert.equal(page.loadError.value, '订单服务暂不可用')
  assert.equal(page.actionError.value, '暂未确认取消结果，请重新查询')
  page.pay()
  await page.cancel()
  assert.equal(writes, 1)
  assert.deepEqual(navigations, [])
  await page.retryMissingOrder()
  assert.equal(page.order.value.status, 0)
  assert.equal(page.actionError.value, '订单仍待支付，可重新取消')
  assert.equal(writes, 1)
  page.pay()
  assert.deepEqual(navigations, ['/pages/payment/index?orderNo=ORDER-1'])
  await page.cancel()
  assert.equal(writes, 2)
  assert.equal(page.order.value.status, 4)
  assert.equal(page.actionError.value, '')
})

test('a cancellation lookup from a previous session cannot update the new order or its pending result', async () => {
  const oldLookup = deferredResponse()
  const newLookup = deferredResponse()
  let detailQueries = 0
  let cancelQueries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') return { code: ++cancelQueries === 1 ? -1 : 503 }
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    if (++detailQueries === 2) return oldLookup.promise
    if (detailQueries === 4) return newLookup.promise
    return { code: 200, data: { ...pendingOrderDetail, receiverAddress: `地址 ${detailQueries}` } }
  })

  page.show()
  await flush()
  const oldCancellation = page.cancel()
  await flush()
  page.setToken('session-b')
  await flush()
  const newCancellation = page.cancel()
  await flush()
  oldLookup.resolve({ code: 200, data: { ...pendingOrderDetail, status: 4 } })
  await oldCancellation

  assert.equal(page.order.value.receiverAddress, '地址 3')
  assert.equal(page.order.value.status, 0)
  assert.equal(page.actionError.value, '暂未确认取消结果，请重新查询')
  newLookup.resolve({ code: 200, data: { ...pendingOrderDetail, status: 4, receiverAddress: '地址 4' } })
  await newCancellation
  assert.equal(page.order.value.receiverAddress, '地址 4')
  assert.equal(page.order.value.status, 4)
  assert.equal(page.actionError.value, '')
})

const refundApplication = { orderNo: 'ORDER-1', status: 'PENDING', reason: '商品有问题' }

test('failed refund progress is read-only and retains the confirmed application until the same order is found', async () => {
  const source = await readSource('../pages/order-detail/index.vue')
  assert.match(source, /'FAILED'[^>]+@click="loadAfterSale">刷新进度/)
  assert.match(source, /@click="refreshOrderStatus">重试订单查询/)
  const failed = { ...refundApplication, status: 'FAILED', failureReason: '退款失败' }
  const refunded = { ...refundApplication, status: 'REFUNDED' }
  const applications = [
    { code: 200, data: { application: failed } },
    { code: 503 },
    { code: 200, data: { application: { ...refunded, orderNo: 'other' } } },
    { code: 200, data: { canApply: true } },
    { code: 200, data: { application: refunded } }
  ]
  const details = [
    { code: 200, data: { ...pendingOrderDetail, status: 1 } },
    { code: 503 },
    { code: 200, data: { ...pendingOrderDetail, orderNo: 'other', status: 5 } },
    { code: 200, data: { ...pendingOrderDetail, status: 1 } },
    { code: 200, data: { ...pendingOrderDetail, status: 5 } }
  ]
  const reads = []
  const page = await createOrderDetailPage(({ url, method }) => {
    reads.push(method || 'GET')
    return url.endsWith('/after-sale') ? applications.shift() : details.shift()
  })
  page.show()
  await flush()
  assert.equal(page.afterSale.value.application, failed)
  for (let i = 0; i < 3; i++) {
    await page.loadAfterSale()
    assert.equal(page.afterSale.value.application, failed)
    assert.ok(page.afterSaleError.value)
    assert.equal(page.canSubmitAfterSale.value, false)
    assert.equal(details.length, 4)
  }
  await page.loadAfterSale()
  await flush()
  assert.equal(page.afterSale.value.application, refunded)
  assert.equal(page.afterSaleError.value, '')
  assert.equal(details.length, 3)
  for (let i = 0; i < 3; i++) {
    assert.match(page.statusError.value, /订单/)
    assert.equal(page.order.value.orderNo, 'ORDER-1')
    assert.equal(page.order.value.status, 1)
    assert.equal(page.afterSale.value.application, refunded)
    await page.refreshOrderStatus()
  }
  assert.equal(page.order.value.status, 5)
  assert.equal(page.statusError.value, '')
  assert.deepEqual(reads, Array(10).fill('GET'))
})

for (const code of [200, 503]) {
  test(`a late order status response after refund (${code}) cannot change another session`, async () => {
    const delayed = deferredResponse()
    let details = 0
    const page = await createOrderDetailPage(({ url }) => {
      if (url.endsWith('/after-sale')) return { code: 200, data: details === 1
        ? { application: { ...refundApplication, status: 'REFUNDED' } } : { canApply: true } }
      if (++details === 2) return delayed.promise
      return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    })
    page.show()
    await flush()
    assert.equal(details, 2)
    page.setToken('session-b')
    await flush()
    delayed.resolve({ code, data: { ...pendingOrderDetail, status: 5 } })
    await flush()
    assert.equal(page.statusError.value, '')
    assert.equal(page.order.value.status, 1)
    assert.equal(page.canSubmitAfterSale.value, true)
  })
}

test('a refund submission for the wrong order is reconciled with reads before accepting the result', async () => {
  const refunded = { ...refundApplication, status: 'REFUNDED' }
  let writes = 0
  let details = 0
  const page = await createOrderDetailPage(({ url, method }) => {
    if (!url.endsWith('/after-sale')) {
      return { code: 200, data: { ...pendingOrderDetail, status: ++details === 1 ? 1 : 5 } }
    }
    if (method === 'POST') {
      writes++
      return { code: 200, data: { ...refundApplication, orderNo: 'other' } }
    }
    return { code: 200, data: writes ? { application: refunded } : { canApply: true } }
  })
  page.show()
  await flush()
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  await flush()
  assert.equal(writes, 1)
  assert.equal(page.afterSale.value.application, refunded)
  assert.equal(page.actionError.value, '')
  assert.equal(page.order.value.status, 5)
})

test('refund submission waits for both refreshed responses and rejects stale eligibility after shipment', async () => {
  const detail = deferredResponse()
  const eligibility = deferredResponse()
  const details = [{ code: 200, data: { ...pendingOrderDetail, status: 1 } }, detail.promise]
  const lookups = [{ code: 200, data: { canApply: true } }, eligibility.promise]
  const writes = []
  const page = await createOrderDetailPage(({ url, method }) => {
    if (method === 'POST') {
      writes.push(url)
      return { code: 200, data: refundApplication }
    }
    return url.endsWith('/after-sale') ? lookups.shift() : details.shift()
  })
  page.show()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  assert.equal(page.canSubmitAfterSale.value, true)
  page.hide()
  page.show()
  await page.submitAfterSale()
  assert.equal(page.canSubmitAfterSale.value, false)
  detail.resolve({ code: 200, data: { ...pendingOrderDetail, status: 2 } })
  await flush()
  assert.equal(page.afterSaleLoading.value, true)
  await page.submitAfterSale()
  eligibility.resolve({ code: 200, data: { canApply: true } })
  await flush()
  await page.submitAfterSale()
  assert.equal(page.canSubmitAfterSale.value, false)
  assert.deepEqual(writes, [])
})

test('a paid order keeps its refund draft but waits for fresh eligibility before submitting', async () => {
  const delayed = deferredResponse()
  let queries = 0
  const writes = []
  const page = await createOrderDetailPage(({ url, method, data }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    if (method === 'POST') {
      writes.push(data.reason)
      return { code: 200, data: refundApplication }
    }
    return ++queries === 2 ? delayed.promise : { code: 200, data: { canApply: true } }
  })
  page.show()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  page.hide()
  page.show()
  await flush()
  await page.submitAfterSale()
  assert.deepEqual(writes, [])
  delayed.resolve({ code: 200, data: { canApply: true } })
  await flush()
  assert.equal(page.applying.value, true)
  assert.equal(page.reason.value, refundApplication.reason)
  await page.submitAfterSale()
  assert.deepEqual(writes, [refundApplication.reason])
})

test('a refund response without a business code retains the draft until the application is found', async () => {
  let writes = 0
  let lookup = { code: 200, data: { canApply: true } }
  const { request } = await createApi(({ method, url, success }) => {
    if (method === 'POST') {
      writes++
      lookup = { code: 503 }
      return success({ statusCode: 200, data: { data: refundApplication } })
    }
    success({ statusCode: 200, data: url.endsWith('/after-sale') ? lookup
      : { code: 200, data: { ...pendingOrderDetail, status: 1 } } })
  })
  const page = await createOrderDetailPage(request)
  await page.load()
  await flush()
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  assert.equal(page.actionError.value, '暂未确认退款申请结果，请重新查询')
  assert.equal(page.reason.value, refundApplication.reason)
  await page.submitAfterSale()
  lookup = { code: 200, data: { application: refundApplication } }
  await page.recheckAction()
  assert.equal(page.actionError.value, '')
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(writes, 1)
})

test('uncertain refund submission clears the draft and error when the after-sale lookup finds an application', async () => {
  let applied = false
  const page = await createOrderDetailPage(async ({ url, method, data }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    assert.equal(url, '/api/v1/orders/no/ORDER-1/after-sale')
    if (method === 'POST') {
      assert.equal(data.reason, refundApplication.reason)
      applied = true
      return { code: -1, message: '网络开小差了，请重试' }
    }
    return { code: 200, data: applied ? { canApply: false, application: refundApplication } : { canApply: true } }
  })

  await page.load()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(page.actionError.value, '')
  assert.equal(page.applying.value, false)
  assert.equal(page.reason.value, '')
  assert.equal(page.submitting.value, false)
})

test('a late refund application clears the retry hint and draft on return after an HTTP 499', async () => {
  let writes = 0
  let application
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    if (method === 'POST') {
      writes++
      return { code: 499 }
    }
    return { code: 200, data: { canApply: !application, application } }
  })
  page.show()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  assert.equal(page.canSubmitAfterSale.value, true)
  assert.equal(page.actionError.value, '未查询到退款申请，可重新提交')
  assert.equal(page.reason.value, refundApplication.reason)
  application = { ...refundApplication, orderNo: 'OTHER' }
  await page.loadAfterSale()
  assert.equal(page.reason.value, refundApplication.reason)
  assert.equal(page.actionError.value, '未查询到退款申请，可重新提交')
  page.hide()
  application = refundApplication
  page.show()
  await flush()
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(page.actionError.value, '')
  assert.equal(page.applying.value, false)
  assert.equal(page.reason.value, '')
  assert.equal(page.canSubmitAfterSale.value, false)
  assert.equal(writes, 1)
})

test('a rejected refund submission preserves the business reason even if the status lookup finds an application', async () => {
  let queries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    if (method === 'POST') return { code: 40010010, message: '订单当前不可申请售后' }
    return { code: 200, data: ++queries === 1 ? { canApply: true } : { application: refundApplication } }
  })

  await page.load()
  await flush()
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(page.actionError.value, '订单当前不可申请售后')
})

test('HTTP 499 refund recheck uses the after-sale endpoint even when order detail is unavailable', async () => {
  const delayedRecheck = deferredResponse()
  const lookups = [
    { code: 200, data: { canApply: true } },
    { code: 503 },
    delayedRecheck.promise
  ]
  let detailQueries = 0
  let writes = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (!url.endsWith('/after-sale')) return ++detailQueries === 1
      ? { code: 200, data: { ...pendingOrderDetail, status: 1 } } : { code: 503 }
    if (method === 'POST') {
      writes++
      return { code: 499 }
    }
    return lookups.shift()
  })

  await page.load()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  assert.equal(page.actionError.value, '暂未确认退款申请结果，请重新查询')
  assert.equal(page.reason.value, refundApplication.reason)
  await page.submitAfterSale()
  assert.equal(writes, 1)
  await page.load()
  assert.equal(page.order.value, null)
  assert.equal(page.actionError.value, '暂未确认退款申请结果，请重新查询')
  const recheck = page.retryMissingOrder()
  assert.equal(detailQueries, 2)
  await page.retryMissingOrder()
  assert.equal(page.afterSaleLoading.value, true)
  delayedRecheck.resolve({ code: 200, data: { canApply: false, application: refundApplication } })
  await recheck
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(page.actionError.value, '')
  assert.equal(page.applying.value, false)
  assert.equal(page.reason.value, '')
})

test('a successful refund recheck enables a manual retry with the original reason', async () => {
  const reasons = []
  let afterSaleQueries = 0
  const page = await createOrderDetailPage(async ({ url, method, data }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    if (method === 'POST') {
      reasons.push(data.reason)
      return reasons.length === 1 ? { code: -1 } : { code: 200, data: refundApplication }
    }
    return ++afterSaleQueries === 2 ? { code: 503 } : { code: 200, data: { canApply: true } }
  })

  await page.load()
  await flush()
  page.applying.value = true
  page.reason.value = refundApplication.reason
  await page.submitAfterSale()
  await page.recheckAction()
  assert.equal(page.actionError.value, '未查询到退款申请，可重新提交')
  assert.equal(page.applying.value, true)
  assert.equal(page.reason.value, refundApplication.reason)
  assert.deepEqual(reasons, [refundApplication.reason])
  await page.submitAfterSale()
  assert.deepEqual(reasons, [refundApplication.reason, refundApplication.reason])
  assert.equal(page.afterSale.value.application, refundApplication)
  assert.equal(page.actionError.value, '')
})

test('an after-sale lookup from a previous session leaves the new buyer’s draft and pending result untouched', async () => {
  const oldLookup = deferredResponse()
  const newLookup = deferredResponse()
  let queries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (!url.endsWith('/after-sale')) return { code: 200, data: { ...pendingOrderDetail, status: 1 } }
    if (method === 'POST') return { code: -1 }
    if (++queries === 2) return oldLookup.promise
    if (queries === 4) return newLookup.promise
    return { code: 200, data: { canApply: true } }
  })

  page.show()
  await flush()
  page.reason.value = refundApplication.reason
  const oldSubmission = page.submitAfterSale()
  await flush()
  page.setToken('session-b')
  await flush()
  page.applying.value = true
  page.reason.value = '新会话退款原因'
  const newSubmission = page.submitAfterSale()
  await flush()
  oldLookup.resolve({ code: 200, data: { application: refundApplication } })
  await oldSubmission

  assert.equal(page.afterSale.value.canApply, true)
  assert.equal(page.applying.value, true)
  assert.equal(page.reason.value, '新会话退款原因')
  assert.equal(page.actionError.value, '暂未确认退款申请结果，请重新查询')
  newLookup.resolve({ code: 200, data: { canApply: true } })
  await newSubmission
  assert.equal(page.reason.value, '新会话退款原因')
  assert.equal(page.actionError.value, '未查询到退款申请，可重新提交')
})

test('a cancellation response from a previous session leaves the current order untouched', async () => {
  const cancelResponse = deferredResponse()
  let detailQueries = 0
  const page = await createOrderDetailPage(async ({ url, method }) => {
    if (method === 'PUT') return cancelResponse.promise
    if (url.endsWith('/after-sale')) return { code: 200, data: { canApply: false } }
    const address = detailQueries++ === 0 ? '旧会话地址' : '新会话地址'
    return { code: 200, data: { ...pendingOrderDetail, receiverAddress: address } }
  })
  page.show()
  await flush()
  const cancellation = page.cancel()
  page.setToken('session-b')
  await flush()
  cancelResponse.resolve({ code: 200 })
  await cancellation

  assert.equal(page.order.value.receiverAddress, '新会话地址')
  assert.equal(page.order.value.status, 0)
  assert.equal(page.actionError.value, '')
  assert.equal(page.cancelling.value, false)
})

test('live order detail cancellation', {
  skip: process.env.MINIPROGRAM_GATEWAY_TESTS !== '1' && 'Set MINIPROGRAM_GATEWAY_TESTS=1 to use the shared local gateway'
}, async t => {
  let sessionToken
  async function gatewayRequest({ url, method = 'GET', data }) {
    const response = await fetch(new URL(url, 'http://127.0.0.1:8080'), {
      method,
      headers: {
        'Content-Type': 'application/json',
        ...(sessionToken ? { Authorization: `Bearer ${sessionToken}` } : {})
      },
      body: data === undefined ? undefined : JSON.stringify(data),
      signal: AbortSignal.timeout(8000)
    })
    return response.json()
  }

  const login = await gatewayRequest({
    url: '/api/v1/auth/login', method: 'POST', data: { username: 'testuser', password: 'test123' }
  })
  assert.equal(login.code, 200, login.message)
  sessionToken = login.data.token
  const created = await gatewayRequest({
    url: '/api/v1/orders', method: 'POST',
    data: {
      clientRequestId: randomUUID(), items: [{ skuId: '1', quantity: 1 }],
      receiverName: '取消订单测试', receiverPhone: '13800000000', receiverAddress: '测试地址'
    }
  })
  assert.equal(created.code, 200, created.message)
  const { id, orderNo } = created.data
  const detailUrl = `/api/v1/orders/no/${encodeURIComponent(orderNo)}`
  t.after(async () => {
    const detail = await gatewayRequest({ url: detailUrl })
    assert.equal(detail.code, 200, detail.message)
    if (detail.data.status === 0) {
      const result = await gatewayRequest({ url: `/api/v1/orders/${id}/cancel`, method: 'PUT' })
      assert.equal(result.code, 200, result.message)
    }
  })

  const snapshot = deferredResponse()
  const releaseSnapshot = deferredResponse()
  let delayDetail = false
  const page = await createOrderDetailPage(async options => {
    const result = await gatewayRequest(options)
    if (delayDetail && options.url === detailUrl) {
      snapshot.resolve(result)
      await releaseSnapshot.promise
    }
    return result
  }, { orderNo, sessionToken })
  await page.load()
  assert.equal(page.order.value?.status, 0, page.loadError.value)

  delayDetail = true
  const refresh = page.load()
  try {
    const staleDetail = await Promise.race([snapshot.promise, refresh])
    assert.equal(staleDetail?.data?.status, 0, staleDetail?.message)
    await page.cancel()
    assert.equal(page.order.value?.status, 4, page.actionError.value)
    assert.equal(page.loading.value, false)
  } finally {
    delayDetail = false
    releaseSnapshot.resolve()
    await refresh
  }
  assert.equal(page.order.value.status, 4)
  await page.load()
  assert.equal(page.order.value?.status, 4, page.loadError.value)
  })

test('payment reloads on return and clears the order if the status check expires the session', async () => {
  const source = await readSource('../pages/payment/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  const token = ref('test-token')
  const flush = () => new Promise(resolve => setImmediate(resolve))
  let show, hide, tokenChanged
  let orderStatus = 0
  let orderQueries = 0
  let compensationRefundPending = false
  let sessionExpired = false
  const page = runInNewContext(`${setup}\n({ order, payable, refunding, paymentUnknown, error })`, {
    ...paymentRequests, ref, computed, token, parsePlatformTime,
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
      return {
        code: 200,
        data: {
          orderNo: 'ORDER-1', status: orderStatus, totalAmount: 10, compensationRefundPending,
          paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
        }
      }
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
  assert.equal(page.refunding.value, false)
  assert.equal(page.paymentUnknown.value, false)

  hide()
  compensationRefundPending = true
  show()
  await flush()
  assert.equal(page.refunding.value, true)

  hide()
  sessionExpired = true
  show()
  await flush()
  assert.equal(page.order.value, null)
  assert.equal(page.error.value, '请先登录后查看订单')
  assert.equal(page.payable.value, false)
  assert.equal(page.refunding.value, false)
  assert.equal(page.paymentUnknown.value, false)
})

test('payment queries after an unavailable lookup or an ambiguous submit before offering payment again', async () => {
  const setup = await readPageScript('../pages/payment/index.vue')
  let lookup = { code: 503 }
  let payments = 0
  const page = runInNewContext(`${setup}\n({ load, pay, paid, payable, paymentUnknown, refunded })`, {
    ...paymentRequests, ref, computed, token: ref('session-a'), parsePlatformTime,
    watch() {},
    onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(show) { show() }, onHide() {}, onUnload() {}, setInterval() {}, clearInterval() {},
    async request({ url }) {
      if (url.endsWith('/pay')) {
        payments++
        return { code: -1 }
      }
      if (url.includes('/payment/orders/')) return lookup
      return { code: 200, data: {
        id: '1', orderNo: 'ORDER-1', status: 0, totalAmount: 10,
        paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
      } }
    }
  })
  await flush()
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.payable.value, false)
  await page.pay()
  assert.equal(payments, 0)

  lookup = { code: 50010001 }
  await page.load()
  assert.equal(page.payable.value, true)
  await page.pay()
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.payable.value, false)
  await page.pay()
  assert.equal(payments, 1)

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 3 } }
  await page.load()
  assert.equal(page.refunded.value, true)
  assert.equal(page.payable.value, false)
})

test('an HTTP 408 payment stays pending after the first lookup fails and can be confirmed with reads', async () => {
  const setup = await readPageScript('../pages/payment/index.vue')
  const requests = []
  let submitCode = 422
  let lookup = { code: 50010001 }
  const orderUrl = '/api/v1/orders/no/ORDER-1'
  const statusUrl = '/api/v1/payment/orders/ORDER-1'
  const payUrl = '/api/v1/payment/pay'
  const page = runInNewContext(`${setup}\n({ load, pay, paid, payable, paymentUnknown, error })`, {
    ...paymentRequests, ref, computed, token: ref('session-a'), parsePlatformTime,
    watch() {},
    onLoad(callback) { callback({ orderNo: 'ORDER-1' }) },
    onShow(show) { show() }, onHide() {}, onUnload() {}, setInterval() {}, clearInterval() {},
    async request({ url, method = 'GET' }) {
      requests.push([method, url])
      if (url === payUrl) {
        if (submitCode === 408) lookup = { code: 503 }
        return { code: submitCode, message: submitCode === 422 ? '支付方式不可用' : '请求超时' }
      }
      if (url === statusUrl) return lookup
      assert.equal(url, orderUrl)
      return { code: 200, data: {
        id: '1', orderNo: 'ORDER-1', status: 0, totalAmount: 10,
        paymentExpiresAt: new Date(Date.now() + 60000).toISOString()
      } }
    }
  })

  await flush()
  await page.pay()
  assert.equal(page.error.value, '支付方式不可用')
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, true)
  assert.deepEqual(requests, [['GET', orderUrl], ['GET', statusUrl], ['POST', payUrl]])

  submitCode = 408
  await page.pay()
  assert.equal(page.paymentUnknown.value, true)
  assert.equal(page.error.value, '暂未确认支付结果，请继续查询')
  assert.equal(page.payable.value, false)
  await page.pay()
  assert.deepEqual(requests.slice(3), [['POST', payUrl], ['GET', orderUrl], ['GET', statusUrl]])

  lookup = { code: 200, data: { orderNo: 'ORDER-1', status: 1 } }
  await page.load()
  assert.equal(page.paid.value, true)
  assert.equal(page.paymentUnknown.value, false)
  assert.equal(page.payable.value, false)
  assert.deepEqual(requests.slice(6), [['GET', orderUrl], ['GET', statusUrl]])
})

test('logistics status labels have a contrasting fallback and backgrounds for states 0 through 7', async () => {
  const source = await readSource('../pages/logistics/detail.vue')
  const rules = [...source.matchAll(/(\.status-[^{]+)\{[^}]*background:\s*#([0-9a-f]{6})/gi)]
  const colors = new Map()
  for (const [, selectors, hex] of rules) {
    for (const selector of selectors.split(',')) colors.set(selector.trim(), hex)
  }
  assert.match(source, /\.status-tag\s*\{[^}]*color:\s*#fff;/)
  for (const status of ['tag', 0, 1, 2, 3, 4, 5, 6, 7]) {
    const color = colors.get('.status-' + status)
    assert.ok(color, 'missing background for status ' + status)
    const [r, g, b] = color.match(/../g).map(pair => {
      const value = parseInt(pair, 16) / 255
      return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
    })
    assert.ok(1.05 / (0.2126 * r + 0.7152 * g + 0.0722 * b + 0.05) >= 4.5)
  }
})

test('logistics clears tracking on session changes and ignores requests from expired sessions and hidden pages', async () => {
  const setup = await readPageScript('../pages/logistics/detail.vue')
  const token = ref('')
  let show, hide, unload, tokenChanged
  const queries = []
  const page = runInNewContext(`${setup}\n;({ tracking, tracks, loading, loadError })`, {
    ref, computed, token,
    onLoad(callback) { callback({ orderNo: 'ORDER/1' }) },
    onShow(callback) { show = callback },
    onHide(callback) { hide = callback },
    onUnload(callback) { unload = callback },
    watch(_source, callback, options) {
      assert.equal(options.flush, 'sync')
      tokenChanged = callback
    },
    request({ url }) {
      assert.equal(url, '/api/v1/orders/no/ORDER%2F1/logistics')
      return new Promise(resolve => { queries.push({ token: token.value, resolve }) })
    }
  })
  function switchSession(value) {
    token.value = value
    tokenChanged()
  }
  const response = { code: 200, data: { trackingNo: 'WAYBILL-1', tracks: [{ desc: '已揽收' }] } }

  show()
  assert.equal(queries.length, 0)
  assert.equal(page.loadError.value, '请先登录后查看物流')
  switchSession('session-a')
  assert.equal(queries[0].token, 'session-a')
  queries[0].resolve(response)
  await flush()
  assert.equal(page.tracking.value?.trackingNo, 'WAYBILL-1')
  assert.equal(page.tracks.value[0].desc, '已揽收')

  switchSession('')
  assert.equal(page.tracking.value, null)
  assert.equal(page.tracks.value.length, 0)
  switchSession('session-a')
  assert.equal(queries[1].token, 'session-a')
  switchSession('')
  assert.equal(page.loadError.value, '请先登录后查看物流')
  assert.equal(page.loading.value, false)
  switchSession('session-b')
  assert.equal(queries[2].token, 'session-b')
  queries[1].resolve(response)
  await flush()
  assert.equal(page.tracking.value, null)
  assert.equal(page.loading.value, true)
  queries[2].resolve({ code: 404, message: '订单不存在' })
  await flush()
  assert.equal(page.loadError.value, '订单不存在')
  assert.equal(page.tracks.value.length, 0)

  hide()
  switchSession('session-a')
  assert.equal(queries.length, 3)
  show()
  hide()
  show()
  queries[3].resolve({ code: 503, message: '旧请求失败' })
  await flush()
  assert.equal(page.loadError.value, '')
  assert.equal(page.loading.value, true)
  unload()
  queries[4].resolve(response)
  await flush()
  assert.equal(page.tracking.value, null)
  assert.equal(page.loading.value, false)
})

async function createHomePage(token, request) {
  const source = await readSource('../pages/index/index.vue')
  const setup = withoutImports(source.match(/<script setup>([\s\S]+?)<\/script>/)[1])
  let show, hide, tokenChanged
  const navigation = []
  const page = runInNewContext(`${setup}\n({ sections, seckillItems, goSeckill, goSeckillItem, loadSeckill })`, {
    ref, token, reactive: value => value, getCurrentInstance: () => null, async loadRecommendations() {},
    onMounted() {}, onUnload() {},
    onShow(callback) { show = callback },
    onHide(callback) { hide = callback },
    watch(_source, callback) { tokenChanged = callback },
    uni: { navigateTo({ url }) { navigation.push(url) } },
    request
  })
  return { ...page, source, navigation, show, hide, tokenChanged }
}

test('home keeps the seckill entry visible and refreshes featured items when shown again', async () => {
  const token = ref('')
  let firstSessionHasStock = false
  let deferSessions = false
  let finishSessions
  const queries = []
  const page = await createHomePage(token, async ({ url }) => {
    queries.push(url)
    const path = new URL(url, 'https://ecommerce.test')
    if (path.pathname.endsWith('/sessions')) {
      if (deferSessions) return new Promise(resolve => { finishSessions = resolve })
      return { code: 200, data: { records: [{ id: '10' }, { id: '20' }, { id: '30' }], total: 3 } }
    }
    if (path.searchParams.get('sessionId') === '10') {
      return { code: 200, data: { records: [{ id: '2', remainingCount: firstSessionHasStock ? 1 : 0 }] } }
    }
    assert.equal(path.searchParams.get('sessionId'), '20')
    return { code: 200, data: Array.from({ length: 12 }, (_, index) => ({ id: String(index + 1), remainingCount: 1 })) }
  })
  const { source, navigation, show, hide, tokenChanged } = page
  assert.match(source, /<view class="section">\s+<view class="section-header" @click="goSeckill">/)
  show()
  await flush()
  assert.equal(queries.length, 0)
  page.goSeckill()
  assert.deepEqual(navigation, ['/pages/seckill/index'])

  hide()
  token.value = 'session-a'
  tokenChanged()
  assert.equal(queries.length, 0)
  show()
  await flush()
  assert.equal(page.seckillItems.value.length, 5)
  const featuredItem = page.seckillItems.value[0]
  assert.equal(featuredItem.id, '1')
  page.goSeckillItem(featuredItem)
  assert.equal(navigation.at(-1), '/pages/seckill/index?sessionId=20&itemId=1')
  assert.equal(queries.length, 3)
  hide()
  firstSessionHasStock = true
  show()
  await flush()
  assert.equal(page.seckillItems.value[0].id, '2')
  page.goSeckillItem(page.seckillItems.value[0])
  assert.equal(navigation.at(-1), '/pages/seckill/index?sessionId=10&itemId=2')
  assert.equal(queries.length, 5)

  hide()
  deferSessions = true
  show()
  hide()
  finishSessions({ code: 200, data: { records: [{ id: '10' }] } })
  await flush()
  assert.equal(queries.length, 6, 'hidden homepage must not continue with a request for session items')
})

test('home looks past unavailable and empty seckill sessions to find items on the next page', async () => {
  const queries = []
  let hasFeaturedItem = true
  const page = await createHomePage(ref('session-a'), async ({ url }) => {
    queries.push(url)
    const path = new URL(url, 'https://ecommerce.test')
    if (path.pathname.endsWith('/sessions')) {
      const records = path.searchParams.get('page') === '1'
        ? Array.from({ length: 10 }, (_, index) => ({ id: String(index + 1) }))
        : [{ id: '11' }]
      return { code: 200, data: { records, total: 11 } }
    }
    const sessionId = path.searchParams.get('sessionId')
    if (sessionId === '1') return { code: 503 }
    return { code: 200, data: { records: sessionId === '11' && hasFeaturedItem ? [{ id: '20', remainingCount: 1 }] : [] } }
  })
  page.show()
  await flush()
  assert.deepEqual(queries, [
    '/api/v1/seckill/sessions?page=1&size=10&activeOnly=true',
    ...Array.from({ length: 10 }, (_, index) => `/api/v1/seckill/items?sessionId=${index + 1}&page=1&size=10`),
    '/api/v1/seckill/sessions?page=2&size=10&activeOnly=true',
    '/api/v1/seckill/items?sessionId=11&page=1&size=10'
  ])
  assert.equal(page.sections.seckill.error, false)
  assert.equal(page.seckillItems.value[0].id, '20')
  assert.equal(page.seckillItems.value[0].sessionId, '11')

  hasFeaturedItem = false
  await page.loadSeckill()
  assert.equal(page.sections.seckill.error, true)
  assert.equal(page.sections.seckill.loading, false)
})

test('home checks item pages in session order and features only the first five items in stock', async () => {
  const queries = []
  const soldOut = Array.from({ length: 28 }, (_, index) => ({ id: `sold-${index}`, remainingCount: 0 }))
  const available = Array.from({ length: 7 }, (_, index) => ({ id: `available-${index}`, remainingCount: '1' }))
  const featuredSessionItems = [
    ...soldOut.slice(0, 10),
    ...available.slice(0, 2), ...soldOut.slice(10, 18),
    ...available.slice(2), ...soldOut.slice(18)
  ]
  const page = await createHomePage(ref('session-a'), async ({ url }) => {
    const path = new URL(url, 'https://ecommerce.test')
    if (path.pathname.endsWith('/sessions')) {
      return { code: 200, data: { records: [{ id: '10' }, { id: '20' }, { id: '30' }], total: 3 } }
    }
    const sessionId = path.searchParams.get('sessionId')
    const itemPage = path.searchParams.get('page')
    queries.push([sessionId, itemPage])
    const items = sessionId === '10' ? soldOut.slice(0, 11) : featuredSessionItems
    const offset = (Number(itemPage) - 1) * 10
    return { code: 200, data: { records: items.slice(offset, offset + 10), total: items.length } }
  })

  await page.loadSeckill()

  assert.deepEqual(queries, [['10', '1'], ['10', '2'], ['20', '1'], ['20', '2'], ['20', '3']])
  assert.deepEqual(Array.from(page.seckillItems.value, item => item.id), available.slice(0, 5).map(item => item.id))
  assert.ok(page.seckillItems.value.every(item => item.sessionId === '20'))
})

test('home restarts item pagination after a sold-out insertion and keeps full IDs in stock order', async () => {
  const sessionId = '9007199254740993'
  const items = Array.from({ length: 14 }, (_, index) => ({
    id: String(9007199254741005n - BigInt(index)), remainingCount: index >= 9 ? 1 : 0
  }))
  const expected = items.slice(-5).map(item => item.id)
  const pages = []
  const page = await createHomePage(ref('session-a'), async ({ url }) => {
    if (url.includes('/sessions?')) return { code: 200, data: [{ id: sessionId }] }
    const number = Number(new URL(url, 'https://example.test').searchParams.get('page'))
    pages.push(number)
    if (pages.length === 2) items.unshift({ id: 'new', remainingCount: 0 })
    return { code: 200, data: { records: items.slice((number - 1) * 10, number * 10), total: items.length } }
  })
  await page.loadSeckill()
  assert.deepEqual(Array.from(page.seckillItems.value, item => item.id), expected)
  assert.deepEqual(pages, [1, 2, 1, 2])
  page.goSeckillItem(page.seckillItems.value[0])
  assert.deepEqual(page.navigation, [`/pages/seckill/index?sessionId=${sessionId}&itemId=${expected[0]}`])
})

test('home finds the last active session after the first one ends between pages', async () => {
  const sessions = Array.from({ length: 11 }, (_, i) => ({ id: String(i + 1) }))
  const pages = []
  const page = await createHomePage(ref('session-a'), async ({ url }) => {
    const params = new URL(url, 'https://example.test').searchParams
    if (url.includes('/sessions?')) {
      const number = Number(params.get('page'))
      pages.push(number)
      if (pages.length === 2) sessions.shift()
      return { code: 200, data: { records: sessions.slice((number - 1) * 10, number * 10), total: sessions.length } }
    }
    return { code: 200, data: params.get('sessionId') === '11' ? [{ id: '1', remainingCount: 1 }] : [] }
  })
  await page.loadSeckill()
  assert.equal(page.seckillItems.value[0]?.sessionId, '11')
  assert.deepEqual(pages, [1, 2, 1])
})

for (const problem of ['duplicate', 'empty']) {
  test(`home bounds retries for a persistent ${problem} second item page and allows manual recovery`, async () => {
    const first = Array.from({ length: 10 }, (_, i) => ({ id: String(i), remainingCount: i === 9 ? 1 : 0 }))
    let attempts = 0
    let repaired = false
    const page = await createHomePage(ref('session-a'), async ({ url }) => {
      if (url.includes('/sessions?')) return { code: 200, data: [{ id: '1' }, { id: '2' }] }
      if (url.includes('page=1')) return { code: 200, data: { records: first, total: 11 } }
      attempts++
      const records = repaired ? [{ id: '10', remainingCount: 1 }] : problem === 'duplicate' ? [first[9]] : []
      return { code: 200, data: { records, total: 11 } }
    })
    await page.loadSeckill()
    assert.equal(page.sections.seckill.error, true)
    assert.equal(page.seckillItems.value.length, 0)
    assert.equal(attempts, 2)
    repaired = true
    await page.loadSeckill()
    assert.equal(page.sections.seckill.error, false)
    assert.deepEqual(Array.from(page.seckillItems.value, item => item.id), ['9', '10'])
  })
}

test('home retries a failed later item page of the first session with stock', async () => {
  const queries = []
  let secondPageAttempts = 0
  const soldOut = Array.from({ length: 9 }, (_, index) => ({ id: `sold-${index}`, remainingCount: 0 }))
  const page = await createHomePage(ref('session-a'), async ({ url }) => {
    const path = new URL(url, 'https://ecommerce.test')
    if (path.pathname.endsWith('/sessions')) {
      return { code: 200, data: { records: [{ id: '10' }, { id: '20' }], total: 2 } }
    }
    const sessionId = path.searchParams.get('sessionId')
    const itemPage = path.searchParams.get('page')
    queries.push([sessionId, itemPage])
    if (itemPage === '2' && ++secondPageAttempts === 1) throw new Error('Network unavailable')
    const records = [{ id: itemPage, remainingCount: 1 },
      ...soldOut.map(item => ({ ...item, id: itemPage + '-' + item.id }))]
    return { code: 200, data: { records, total: 20 } }
  })

  await page.loadSeckill()
  assert.equal(page.sections.seckill.error, true)
  assert.equal(page.sections.seckill.loading, false)

  await page.loadSeckill()
  assert.deepEqual(queries, [['10', '1'], ['10', '2'], ['10', '1'], ['10', '2']])
  assert.deepEqual(Array.from(page.seckillItems.value, item => item.id), ['1', '2'])
  assert.equal(page.sections.seckill.error, false)
  assert.equal(page.sections.seckill.loading, false)
})

test('home stops a seckill reread if the page is hidden before the replacement sessions arrive', async () => {
  const replacement = deferredResponse()
  const queries = []
  const page = await createHomePage(ref('session-a'), ({ url }) => {
    queries.push(url)
    if (queries.length === 1) return { code: 200, data: { records: [{ id: 1 }, { id: '1' }], total: 2 } }
    return replacement.promise
  })
  page.show()
  await flush()
  page.hide()
  replacement.resolve({ code: 200, data: [{ id: '2' }] })
  await flush()
  assert.equal(queries.length, 2)
  assert.equal(queries[0], queries[1])
  assert.equal(page.sections.seckill.loading, false)
  assert.equal(page.sections.seckill.error, false)
  assert.equal(page.seckillItems.value.length, 0)
})

test('home drops in-flight seckill items after changing sessions without requesting another page', async () => {
  const token = ref('session-a')
  const queries = []
  let finishOldItems
  const page = await createHomePage(token, async ({ url }) => {
    queries.push([token.value, url])
    if (url.includes('/sessions?')) {
      const data = token.value === 'session-a'
        ? { records: Array.from({ length: 10 }, (_, index) => ({ id: String(index + 10) })), total: 11 }
        : { records: [{ id: '20' }], total: 1 }
      return { code: 200, data }
    }
    if (token.value === 'session-a') {
      if (url.includes('page=2')) return new Promise(resolve => { finishOldItems = resolve })
      const records = Array.from({ length: 10 }, (_, index) => ({ id: `sold-${index}`, remainingCount: 0 }))
      return { code: 200, data: { records, total: 21 } }
    }
    return { code: 200, data: { records: [{ id: '22', remainingCount: 1 }], total: 1 } }
  })
  page.show()
  await flush()
  token.value = 'session-b'
  page.tokenChanged()
  await flush()
  const records = Array.from({ length: 10 }, (_, index) => ({ id: `old-${index}`, remainingCount: index === 0 ? 1 : 0 }))
  finishOldItems({ code: 200, data: { records, total: 21 } })
  await flush()

  assert.equal(queries.length, 5)
  assert.equal(page.seckillItems.value[0].id, '22')
  assert.equal(page.sections.seckill.error, false)
})

async function createSeckillPage({ auth, options, now, request, uni = {} }) {
  const setup = await readPageScript('../pages/seckill/index.vue')
  const lifecycle = {}
  const watchers = []
  const page = runInNewContext(
    `${setup}\n({ sessions, sessionPage, sessionPages, loading, loadError, itemsBySession, itemPages, loadItems,
      changeSessionPage, browseSessions, submittingItemId, pendingRequests, recoveryMessage, placeOrder, recoverRequest, tick,
      progress, purchaseLabel, canPurchase, originalRecipient, retryableRequests, finishableRequests, finishRequest })`,
    {
      ref, request, parsePlatformTime, useAuthStore: () => auth, Date: { now },
      onLoad(callback) { callback(options) },
      onShow(callback) { lifecycle.show = callback },
      onHide(callback) { lifecycle.hide = callback },
      onUnload() {}, onUnmounted() {}, setInterval() {}, clearInterval() {},
      watch(_source, callback) { watchers.push(callback) },
      uni: { getStorageInfoSync: () => ({ keys: [] }), ...uni }
    }
  )
  return { ...page, ...lifecycle, changeSession() { watchers.forEach(callback => callback()) } }
}

test('seckill defers a protected deep link until login and drops an older session response', async () => {
  const auth = { token: '', get isLogin() { return Boolean(this.token) } }
  const queries = []
  let finishDetail
  const page = await createSeckillPage({
    auth, options: { sessionId: '10', itemId: '20' }, now: Date.now,
    async request({ url }) {
      queries.push(url)
      return new Promise(resolve => { finishDetail = resolve })
    }
  })
  page.show()
  assert.deepEqual(queries, [])
  assert.equal(page.loading.value, false)
  auth.token = 'session-a'
  page.changeSession()
  assert.deepEqual(queries, ['/api/v1/seckill/sessions/10/items/20'])
  auth.token = ''
  page.changeSession()
  finishDetail({ code: 200, data: { session: { id: '10' }, item: { id: '20' } } })
  await flush()
  assert.equal(page.sessions.value.length, 0)
  assert.equal(page.loading.value, false)
})

test('seckill deep links refresh stock without interrupting the card or pending order recovery', async () => {
  let currentTime = Date.now()
  const session = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 3600000).toISOString()
  }
  const item = { id: '20', stockCount: 4, remainingCount: 1 }
  const pending = { id: 'pending-request', name: '商品' }
  const pendingKey = 'pending-seckill-order:41:20'
  const outage = deferredResponse()
  let detailQueries = 0
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true, userInfo: { userId: 41 } },
    options: { sessionId: '10', itemId: '20' }, now: () => currentTime,
    uni: {
      getStorageInfoSync: () => ({ keys: [pendingKey] }),
      getStorageSync: key => key === pendingKey ? pending : undefined
    },
    async request({ url }) {
      if (url === '/api/v1/seckill/order-requests/pending-request?itemId=20') return { code: 503 }
      assert.equal(url, '/api/v1/seckill/sessions/10/items/20')
      if (++detailQueries === 2) return outage.promise
      if (detailQueries === 4) return { code: 95010002, message: '秒杀商品不存在' }
      return { code: 200, data: { session, item: { ...item, remainingCount: detailQueries === 1 ? 1 : 0 } } }
    }
  })
  page.show()
  await flush()
  const card = page.itemsBySession.value['10'][0]
  assert.equal(page.canPurchase(session, card, currentTime), true)
  currentTime += 14999
  page.tick()
  assert.equal(detailQueries, 1)

  currentTime++
  page.tick()
  page.tick()
  assert.equal(detailQueries, 2)
  assert.equal(page.loading.value, false)
  assert.equal(page.itemsBySession.value['10'][0], card)
  outage.resolve({ code: 503 })
  await flush()
  assert.equal(page.loadError.value, '')
  assert.equal(page.itemsBySession.value['10'][0], card)

  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(detailQueries, 3)
  const refreshed = page.itemsBySession.value['10'][0]
  assert.equal(refreshed.remainingCount, 0)
  assert.equal(page.progress(refreshed), '100%')
  assert.equal(page.canPurchase(session, refreshed, currentTime), false)
  assert.equal(page.purchaseLabel(session, refreshed), '查询提交结果')
  assert.equal(page.pendingRequests.value['20'], pending)
  await page.placeOrder(refreshed, session)
  assert.equal(page.recoveryMessage.value, '暂时无法确认秒杀请求')

  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(page.loadError.value, '秒杀商品不存在')
  assert.equal(page.sessions.value.length, 0)
  assert.equal(page.pendingRequests.value['20'], pending)
})

test('seckill deep links discard late stock responses after leaving their request context', async t => {
  for (const action of ['switch buyer', 'hide page', 'browse sessions']) {
    await t.test(action, async () => {
      let currentTime = Date.now()
      const auth = { token: 'session-a', isLogin: true }
      const session = {
        id: '10', startTime: new Date(currentTime - 1000).toISOString(),
        endTime: new Date(currentTime + 3600000).toISOString()
      }
      const detail = remainingCount => ({ code: 200, data: { session, item: { id: '20', remainingCount } } })
      const staleStock = deferredResponse()
      let detailQueries = 0
      const page = await createSeckillPage({
        auth, options: { sessionId: '10', itemId: '20' }, now: () => currentTime,
        async request({ url }) {
          if (url.includes('/sessions?')) return { code: 200, data: { records: [], total: 0 } }
          if (++detailQueries === 2) return staleStock.promise
          return detail(auth.token === 'session-a' ? 1 : 2)
        }
      })
      page.show()
      await flush()
      currentTime += 15000
      page.tick()
      assert.equal(detailQueries, 2)

      let expectedStock = 1
      if (action === 'switch buyer') {
        auth.token = 'session-b'
        page.changeSession()
        expectedStock = 2
      } else if (action === 'hide page') {
        page.hide()
      } else {
        page.browseSessions(true)
        expectedStock = undefined
      }
      await flush()
      staleStock.resolve(detail(0))
      await flush()
      assert.equal(page.itemsBySession.value['10']?.[0].remainingCount, expectedStock)
      assert.equal(page.loadError.value, '')
    })
  }
})

test('seckill refreshes an expired session after a purchase delayed the countdown refresh', async () => {
  let currentTime = Date.now()
  const session = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 1000).toISOString()
  }
  let sessionQueries = 0
  const oldItems = deferredResponse()
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => currentTime,
    async request({ url }) {
      if (url.includes('/items?')) return oldItems.promise
      if (++sessionQueries === 1) {
        return { code: 200, data: { records: [session], total: 1 } }
      }
      return { code: 200, data: { records: [], total: 0 } }
    }
  })
  page.show()
  await flush()
  assert.equal(page.sessions.value[0].id, '10')
  assert.equal(page.progress({ stockCount: 0, remainingCount: 0 }), '0%')
  page.submittingItemId.value = '20'
  currentTime += 2000
  page.tick()
  assert.equal(sessionQueries, 1)
  page.submittingItemId.value = null
  page.tick()
  await flush()
  assert.equal(sessionQueries, 2)
  assert.equal(page.sessions.value.length, 0)
  oldItems.resolve({ code: 200, data: { records: [{ id: '20' }], total: 1 } })
  await flush()
  assert.equal(page.itemsBySession.value['10'], undefined)
  assert.equal(page.itemPages.value['10'], undefined)
})

test('seckill discovers newly active sessions while preserving pagination and loaded items', async () => {
  const items = Array.from({ length: 41 }, (_, i) => ({ id: String(i + 20) }))
  let currentTime = Date.now()
  const session = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 3600000).toISOString()
  }
  const newSession = { ...session, id: '11', startTime: new Date(currentTime + 15000).toISOString() }
  const sessionQueries = []
  const itemQueries = []
  const refresh = deferredResponse()
  const nextItems = deferredResponse()
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => currentTime,
    async request({ url }) {
      if (url.includes('/sessions?')) {
        sessionQueries.push(url)
        if (sessionQueries.length === 1) return { code: 200, data: { records: [{ ...session, id: '9' }], total: 11 } }
        if (sessionQueries.length === 2) return { code: 200, data: { records: [session], total: 11 } }
        return refresh.promise
      }
      itemQueries.push(url)
      if (url.includes('sessionId=10&page=2')) return nextItems.promise
      if (url.includes('sessionId=10&')) return { code: 200, data: { records: items.slice(0, 20), total: items.length } }
      return { code: 200, data: { records: [{ id: '30' }], total: 1 } }
    }
  })
  page.show()
  await flush()
  page.changeSessionPage(1)
  await flush()
  const loadingItems = page.loadItems('10')
  currentTime += 14999
  page.tick()
  assert.equal(sessionQueries.length, 2)

  currentTime++
  page.submittingItemId.value = '20'
  page.tick()
  assert.equal(sessionQueries.length, 2)
  assert.equal(page.submittingItemId.value, '20')
  page.submittingItemId.value = null

  page.tick()
  page.tick()
  assert.equal(sessionQueries.length, 3)
  assert.equal(sessionQueries[2], '/api/v1/seckill/sessions?page=2&size=10&activeOnly=true')
  assert.equal(page.loading.value, false)
  assert.equal(page.sessions.value[0].id, '10')
  assert.equal(page.itemsBySession.value['10'][0].id, '20')
  refresh.resolve({ code: 200, data: { records: [session, newSession], total: 12 } })
  await flush()
  assert.equal(page.itemPages.value['10'].loading, true)
  nextItems.resolve({ code: 200, data: { records: items.slice(20, 40), total: items.length } })
  await loadingItems

  assert.equal(page.sessionPage.value, 2)
  assert.equal(page.sessionPages.value, 2)
  assert.deepEqual(Array.from(page.sessions.value, record => record.id), ['10', '11'])
  assert.deepEqual(Array.from(page.itemsBySession.value['10']), items.slice(0, 40))
  assert.equal(page.itemPages.value['10'].page, 2)
  assert.equal(page.itemPages.value['10'].hasMore, true)
  assert.equal(page.itemsBySession.value['11'][0].id, '30')
  assert.deepEqual(itemQueries.filter(url => url.includes('sessionId=10&')), [
    '/api/v1/seckill/items?sessionId=10&page=1&size=20',
    '/api/v1/seckill/items?sessionId=10&page=2&size=20',
    '/api/v1/seckill/items?sessionId=10&page=1&size=20'
  ])
})

async function createSeckillList(readItems) {
  let time = Date.now()
  const session = {
    id: '10', startTime: new Date(time - 1000).toISOString(), endTime: new Date(time + 3600000).toISOString()
  }
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => time,
    async request({ url }) {
      if (url.includes('/sessions?')) return { code: 200, data: { records: [session], total: 1 } }
      return readItems(Number(new URL(url, 'http://ecommerce.test').searchParams.get('page')))
    }
  })
  page.show()
  await flush()
  return {
    state: page.itemPages.value['10'],
    cards: () => page.itemsBySession.value['10'],
    more: () => page.loadItems('10'),
    async poll() {
      time += 15000
      page.tick()
      await flush()
    }
  }
}

test('seckill polling restores an empty session, adds new items and shrinks loaded pages after removals', async () => {
  let records = []
  const list = await createSeckillList(page => ({
    code: 200, data: { records: records.slice((page - 1) * 20, page * 20), total: records.length }
  }))
  assert.equal(list.state.hasMore, false)
  assert.equal(list.cards().length, 0)
  records = Array.from({ length: 21 }, (_, i) => ({ id: 21 - i, remainingCount: 2 }))
  await list.poll()
  assert.equal(list.state.hasMore, true)
  assert.equal(list.cards().length, 20)
  await list.more()
  assert.equal(list.state.page, 2)
  assert.equal(list.state.hasMore, false)
  records = [{ id: 22 }, { id: '21', remainingCount: 0 }]
  await list.poll()
  assert.deepEqual(Array.from(list.cards(), item => String(item.id)), ['22', '21'])
  assert.equal(list.cards()[1].remainingCount, 0)
  assert.equal(list.state.page, 1)
  assert.equal(list.state.hasMore, false)
  records = []
  await list.poll()
  assert.equal(list.cards().length, 0)
})

test('seckill load more repairs shifted pages without duplicate IDs and keeps a retry after a partial failure', async () => {
  const original = Array.from({ length: 20 }, (_, i) => ({ id: 21 - i, remainingCount: 3 }))
  let reads = 0
  const list = await createSeckillList(page => {
    if (page === 2) return { code: 200, data: { records: [{ id: '2', remainingCount: 0 }, { id: 1 }], total: 22 } }
    if (++reads === 1) return { code: 200, data: { records: original, total: 21 } }
    if (reads === 2) return { code: 503 }
    return { code: 200, data: { records: [{ id: 22 }, ...original.slice(0, 19)], total: 22 } }
  })
  await list.more()
  assert.equal(list.state.page, 1)
  assert.equal(list.state.hasMore, true)
  assert.ok(list.state.error)
  assert.equal(list.cards().length, 21)
  assert.equal(list.cards()[19].remainingCount, 0)
  await list.more()
  assert.deepEqual(Array.from(list.cards(), item => Number(item.id)), Array.from({ length: 22 }, (_, i) => 22 - i))
  assert.equal(list.state.page, 2)
  assert.equal(list.state.error, '')
  assert.equal(list.state.hasMore, false)
})

test('seckill retries overlapping pages even when totals match and keeps stock updates', async () => {
  const first = Array.from({ length: 20 }, (_, i) => ({ id: i + 1, remainingCount: 3 }))
  let last = { id: '20', remainingCount: 0 }
  const list = await createSeckillList(page => ({
    code: 200, data: { records: page === 1 ? first : [last], total: 21 }
  }))
  await list.more()
  assert.equal(list.cards().length, 20)
  assert.equal(list.cards()[19].remainingCount, 0)
  assert.equal(list.state.page, 1)
  assert.equal(list.state.hasMore, true)
  assert.ok(list.state.error)

  last = { id: '21' }
  await list.more()
  assert.equal(list.cards().length, 21)
  assert.equal(list.state.hasMore, false)
  assert.equal(list.state.error, '')

  last = { id: 20, remainingCount: 2 }
  await list.poll()
  assert.equal(list.cards()[19].remainingCount, 2)
  assert.equal(list.cards()[20].id, '21')
  assert.equal(list.state.hasMore, true)
  assert.ok(list.state.error)
  last = { id: '22' }
  await list.more()
  assert.equal(list.cards().length, 21)
  assert.equal(list.cards()[20].id, '22')
  assert.equal(list.state.page, 2)
  assert.equal(list.state.hasMore, false)
  assert.equal(list.state.error, '')
})

test('seckill retries short and duplicate pages without counting stale cards toward the total', async () => {
  const items = Array.from({ length: 22 }, (_, i) => ({ id: String(9007199254740992n + BigInt(i)) }))
  let first = items.slice(0, 19)
  let last = [items[20], items[20]]
  const list = await createSeckillList(page => ({
    code: 200, data: { records: page === 1 ? first : last, total: 22 }
  }))
  assert.equal(list.state.page, 0)
  assert.ok(list.state.error)
  first = items.slice(0, 20)
  await list.more()
  assert.equal(list.state.page, 1)
  await list.more()
  assert.equal(list.state.page, 1)
  assert.equal(list.state.hasMore, true)
  assert.ok(list.state.error)
  last = [items[21]]
  await list.more()
  assert.ok(list.state.error)
  assert.equal(list.state.hasMore, true)
  last = items.slice(20)
  await list.more()
  assert.deepEqual(Array.from(list.cards()), items)
  assert.equal(list.state.hasMore, false)
  assert.equal(list.state.error, '')
})

test('seckill refreshes stock on loaded pages and keeps their cards and pagination intact', async () => {
  let currentTime = Date.now()
  const session = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 3600000).toISOString()
  }
  const itemQueries = []
  let poll = 0
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => currentTime,
    async request({ url }) {
      if (url.includes('/sessions?')) return { code: 200, data: { records: [session], total: 1 } }
      const itemPage = new URL(url, 'http://ecommerce.test').searchParams.get('page')
      itemQueries.push(itemPage)
      if (poll === 1 && itemPage === '1') return { code: 503 }
      const items = Array.from({ length: 41 }, (_, i) => ({
        id: String(i + 1), stockCount: poll ? 4 : 2, remainingCount: poll ? 1 : 0
      }))
      if (poll) items.unshift({ id: 'new-item', stockCount: 8, remainingCount: 8 })
      return { code: 200, data: { records: items.slice((itemPage - 1) * 20, itemPage * 20), total: items.length } }
    }
  })
  page.show()
  await flush()
  await page.loadItems('10')
  const cards = page.itemsBySession.value['10']
  const first = cards[0]
  const second = cards[20]
  assert.equal(page.purchaseLabel(session, second), '已售罄')

  poll++
  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(first.remainingCount, 0)
  assert.equal(second.remainingCount, 1)
  assert.equal(page.purchaseLabel(session, second), '立即秒杀')
  assert.equal(page.canPurchase(session, second, currentTime), true)
  assert.equal(page.progress(second), '75%')

  poll++
  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(first.remainingCount, 1)
  assert.equal(page.itemsBySession.value['10'], cards)
  assert.deepEqual(Array.from(cards, item => item.id), ['new-item', ...Array.from({ length: 39 }, (_, i) => String(i + 1))])
  assert.equal(page.itemPages.value['10'].page, 2)
  assert.equal(page.itemPages.value['10'].hasMore, true)
  assert.equal(page.itemPages.value['10'].error, '')
  assert.deepEqual(itemQueries, ['1', '2', '1', '2', '1', '2'])
})

test('seckill refreshes stock for active sessions while browsing all sessions', async () => {
  let currentTime = Date.now()
  const active = {
    id: '10', startTime: new Date(currentTime - 60000).toISOString(),
    endTime: new Date(currentTime + 60000).toISOString()
  }
  const ended = { ...active, id: '11', endTime: new Date(currentTime - 1000).toISOString() }
  const queries = []
  let remainingCount = 0
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => currentTime,
    async request({ url }) {
      queries.push(url)
      if (url.includes('/sessions?')) {
        const records = url.endsWith('activeOnly=false') ? [active, ended] : [active]
        return { code: 200, data: { records, total: records.length } }
      }
      return { code: 200, data: { records: [{ id: '20', remainingCount }], total: 1 } }
    }
  })
  page.show()
  await flush()
  page.browseSessions(false)
  await flush()
  const [item] = page.itemsBySession.value['10']
  queries.length = 0
  remainingCount = 1

  currentTime += 15000
  page.tick()
  await flush()
  assert.deepEqual(queries, [
    '/api/v1/seckill/sessions?page=1&size=10&activeOnly=false',
    '/api/v1/seckill/items?sessionId=10&page=1&size=20'
  ])
  assert.equal(page.purchaseLabel(active, item), '立即秒杀')
  assert.equal(page.itemsBySession.value['11'][0].remainingCount, 0)
})

test('seckill ignores a late stock refresh after switching buyers', async () => {
  let currentTime = Date.now()
  const auth = { token: 'session-a', isLogin: true }
  const session = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 3600000).toISOString()
  }
  const oldStock = deferredResponse()
  let itemQueries = 0
  const page = await createSeckillPage({
    auth, now: () => currentTime,
    async request({ url }) {
      if (url.includes('/sessions?')) return { code: 200, data: { records: [session], total: 1 } }
      if (++itemQueries === 2) return oldStock.promise
      return { code: 200, data: { records: [{ id: '20', remainingCount: auth.token === 'session-a' ? 0 : 2 }], total: 1 } }
    }
  })
  page.show()
  await flush()
  const oldItem = page.itemsBySession.value['10'][0]
  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(itemQueries, 2)

  auth.token = 'session-b'
  page.changeSession()
  await flush()
  oldStock.resolve({ code: 200, data: { records: [{ id: '20', remainingCount: 1 }], total: 1 } })
  await flush()
  assert.equal(itemQueries, 3)
  assert.equal(oldItem.remainingCount, 0)
  assert.equal(page.itemsBySession.value['10'][0].remainingCount, 2)
})

test('a failed seckill refresh leaves the visible list intact and stops polling outside active sessions', async () => {
  let currentTime = Date.now()
  const activeSession = {
    id: '10', startTime: new Date(currentTime - 1000).toISOString(),
    endTime: new Date(currentTime + 3600000).toISOString()
  }
  const endedSession = { ...activeSession, status: 2 }
  const sessionQueries = []
  const pendingRefresh = deferredResponse()
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true }, now: () => currentTime,
    async request({ url }) {
      if (url.includes('/items?')) return { code: 200, data: { records: [{ id: '20' }], total: 1 } }
      sessionQueries.push(url)
      if (sessionQueries.length === 2) return { code: 503 }
      if (sessionQueries.length === 3) return pendingRefresh.promise
      const session = url.endsWith('activeOnly=false') ? endedSession : activeSession
      return { code: 200, data: { records: [session], total: 1 } }
    }
  })
  page.show()
  await flush()
  currentTime += 15000
  page.tick()
  await flush()
  assert.equal(page.loadError.value, '')
  assert.equal(page.sessions.value[0].id, '10')
  assert.equal(page.itemsBySession.value['10'][0].id, '20')
  page.tick()
  assert.equal(sessionQueries.length, 2)

  currentTime += 15000
  page.tick()
  page.browseSessions(false)
  pendingRefresh.resolve({ code: 200, data: { records: [], total: 0 } })
  await flush()
  assert.equal(page.sessions.value[0].id, '10')
  currentTime += 15000
  page.tick()
  assert.equal(sessionQueries.length, 4)
  assert.ok(sessionQueries[3].endsWith('activeOnly=false'))

  page.browseSessions(true)
  await flush()
  page.hide()
  currentTime += 15000
  page.tick()
  assert.equal(sessionQueries.length, 5)
})

async function createSeckillPurchasePage(request, uni = {}) {
  const time = Date.now()
  const storage = new Map()
  const auth = { token: 'session-a', isLogin: true, userInfo: { userId: 41 } }
  const page = await createSeckillPage({
    auth, now: () => time,
    uni: {
      getStorageInfoSync: () => ({ keys: [...storage.keys()] }),
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key),
      ...uni
    },
    request: options => request(options, storage)
  })
  const item = { id: '20', remainingCount: 1 }
  const session = {
    startTime: new Date(time - 1000).toISOString(), endTime: new Date(time + 1000).toISOString()
  }
  return {
    ...page, storage, buy: () => page.placeOrder(item, session),
    setBuyer(token, userId) {
      auth.token = token
      auth.userInfo = { userId }
      page.changeSession()
    }
  }
}

test('switching buyers releases a seckill purchase while its late response preserves the original request', async () => {
  const oldSubmission = deferredResponse()
  const newLookup = deferredResponse()
  const oldKey = 'pending-seckill-order:41:20'
  const newKey = 'pending-seckill-order:42:20'
  const queries = []
  const page = await createSeckillPurchasePage(async ({ url }) => {
    queries.push(url)
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ receiverName: '顾客', receiverPhone: '13812345678', detail: '街道 1 号' }] }
    }
    if (url === '/api/v1/seckill/order') return oldSubmission.promise
    return newLookup.promise
  })

  const oldPurchase = page.buy()
  await flush()
  const originalId = page.storage.get(oldKey).id
  assert.equal(page.submittingItemId.value, '20')
  page.storage.set(newKey, { id: 'buyer-b-request' })
  page.setBuyer('session-b', 42)
  assert.equal(page.submittingItemId.value, null)
  assert.equal(page.pendingRequests.value['20'].id, 'buyer-b-request')

  const newRecovery = page.recoverRequest('20')
  assert.equal(page.submittingItemId.value, '20')
  oldSubmission.resolve({ code: 200, data: 'SK1' })
  await oldPurchase
  assert.equal(page.storage.get(oldKey).id, originalId)
  assert.equal(page.storage.get(oldKey).orderNo, 'SK1')
  assert.equal(page.submittingItemId.value, '20')
  assert.equal(page.pendingRequests.value['20'].id, 'buyer-b-request')

  newLookup.resolve({ code: 503, message: '新买家查询暂不可用' })
  await newRecovery
  assert.equal(page.submittingItemId.value, null)
  assert.equal(page.recoveryMessage.value, '新买家查询暂不可用')
  assert.deepEqual(queries, [
    '/api/v1/users/addresses', '/api/v1/seckill/order', '/api/v1/seckill/order-requests/buyer-b-request?itemId=20'
  ])
})

test('a previous buyer’s seckill lookup cannot unlock a new buyer’s purchase for the same item', async () => {
  const oldLookup = deferredResponse()
  const newSubmission = deferredResponse()
  const oldKey = 'pending-seckill-order:41:20'
  const newKey = 'pending-seckill-order:42:20'
  let submissions = 0
  const page = await createSeckillPurchasePage(async ({ url }) => {
    if (url.includes('/order-requests/')) return oldLookup.promise
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ receiverName: '顾客', receiverPhone: '13812345678', detail: '街道 1 号' }] }
    }
    assert.equal(url, '/api/v1/seckill/order')
    submissions++
    return newSubmission.promise
  })

  page.storage.set(oldKey, { id: 'buyer-a-request' })
  page.changeSession()
  const oldRecovery = page.recoverRequest('20')
  assert.equal(page.submittingItemId.value, '20')
  page.setBuyer('session-b', 42)
  assert.equal(page.submittingItemId.value, null)
  assert.equal(page.pendingRequests.value['20'], undefined)

  const newPurchase = page.buy()
  await flush()
  oldLookup.resolve({ code: 503, message: '旧买家查询暂不可用' })
  await oldRecovery
  assert.equal(page.submittingItemId.value, '20')
  assert.equal(page.recoveryMessage.value, '')
  assert.equal(page.storage.get(oldKey).id, 'buyer-a-request')
  assert.ok(page.storage.get(newKey).id)
  assert.equal(submissions, 1)

  newSubmission.resolve({ code: -1, message: '新买家提交待确认' })
  await newPurchase
  assert.equal(page.submittingItemId.value, null)
  assert.equal(page.recoveryMessage.value, '新买家提交待确认')
})

test('seckill checks the combined address in UTF-16 units before saving or posting', async () => {
  const address = {
    receiverName: '顾客', receiverPhone: '+86 (10) 1234-5678',
    province: '省', city: '市', district: '区', detail: '街'.repeat(252) + '🏠'
  }
  const submissions = []
  const navigations = []
  let modal
  const page = await createSeckillPurchasePage(async ({ url, data }) => {
    if (url === '/api/v1/users/addresses') return { code: 200, data: [address] }
    submissions.push(data)
    return { code: 503 }
  }, {
    showModal(options) { modal = options },
    navigateTo({ url }) { navigations.push(url) }
  })

  await page.buy()
  assert.equal(page.storage.size, 0)
  assert.equal(submissions.length, 0)
  assert.match(modal.content, /256/)
  modal.success({ confirm: true })
  assert.deepEqual(navigations, ['/pages/address/index'])

  address.detail = address.detail.slice(1)
  await page.buy()
  assert.equal(submissions.length, 1)
  assert.equal(submissions[0].receiverAddress, '省市区' + address.detail)
  assert.equal(submissions[0].receiverAddress.length, 256)
  assert.equal(page.storage.get('pending-seckill-order:41:20').id, submissions[0].clientRequestId)
})

test('seckill rejects invalid recipient fields without writing pending requests', async () => {
  const address = { receiverName: '顾客', receiverPhone: '13812345678', detail: '街道' }
  const requests = []
  const messages = []
  const writes = []
  let invalid
  const page = await createSeckillPurchasePage(async ({ url }) => {
    requests.push(url)
    return { code: 200, data: [{ ...address, ...invalid }] }
  }, {
    showModal({ content }) { messages.push(content) },
    setStorageSync(key) { writes.push(key) }
  })

  for (invalid of [
    { receiverPhone: '12345' }, { receiverPhone: '12345a' }, { receiverPhone: '      ' },
    { receiverPhone: '1'.repeat(21) }, { receiverName: ' ' }, { receiverName: '名'.repeat(65) }, { detail: ' ' }
  ]) {
    await page.buy()
    assert.deepEqual(requests.splice(0), ['/api/v1/users/addresses'])
    assert.deepEqual(writes, [])
    assert.equal(page.submittingItemId.value, null)
    assert.match(messages.shift(), invalid.receiverPhone ? /电话|手机/ : invalid.detail ? /地址/ : /收货人/)
  }
})

test('seckill can still query a legacy request whose phone fails the new validation', async () => {
  const urls = []
  const page = await createSeckillPurchasePage(async ({ url }) => {
    urls.push(url)
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ id: 41, receiverName: '买家', receiverPhone: '12345', detail: '街道' }] }
    }
    return { code: 503 }
  })
  page.storage.set('pending-seckill-order', { id: 'legacy-key', signature: '20|41|买家|12345||||街道' })
  await page.buy()
  assert.equal(page.pendingRequests.value['20'].id, 'legacy-key')
  await page.buy()
  assert.deepEqual(urls, ['/api/v1/users/addresses', '/api/v1/seckill/order-requests/legacy-key?itemId=20'])
})

test('seckill removes a rejected address snapshot and uses a new request after editing it', async () => {
  const key = 'pending-seckill-order:41:20'
  const submissions = []
  let phone = '13900000000'
  const page = await createSeckillPurchasePage(async ({ url, data }) => {
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ receiverName: '顾客', receiverPhone: phone, detail: '街道 1 号' }] }
    }
    if (url === '/api/v1/orders/no/SK2') return { code: 503 }
    assert.equal(url, '/api/v1/seckill/order')
    submissions.push(data)
    return submissions.length === 1 ? { code: 400, message: '收货手机号无效' } : { code: 200, data: 'SK2' }
  })

  await page.buy()
  assert.equal(page.storage.has(key), false)
  assert.equal(page.pendingRequests.value['20'], undefined)
  assert.equal(page.recoveryMessage.value, '收货手机号无效')

  phone = '13812345678'
  await page.buy()
  assert.deepEqual(submissions.map(submission => submission.receiverPhone), ['13900000000', '13812345678'])
  assert.notEqual(submissions[0].clientRequestId, submissions[1].clientRequestId)
  assert.equal(page.storage.get(key).orderNo, 'SK2')
})

test('seckill keeps the original key and address after an uncertain submission until a definite rejection', async () => {
  const key = 'pending-seckill-order:41:20'
  const submissions = []
  const statuses = [-1, 503, 400]
  let phone = '13900000000'
  const page = await createSeckillPurchasePage(async ({ url, data }) => {
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ receiverName: '顾客', receiverPhone: phone, detail: '街道 1 号' }] }
    }
    if (url.includes('/order-requests/')) return { code: 200, data: { orderNo: 'SK1', reserved: false, canRetry: true } }
    if (url === '/api/v1/orders/no/SK1') return { code: 40010001 }
    assert.equal(url, '/api/v1/seckill/order')
    submissions.push(data)
    return { code: statuses.shift() }
  })

  await page.buy()
  const original = page.storage.get(key)
  assert.equal(original.id, submissions[0].clientRequestId)
  phone = '13812345678'
  await page.buy()
  assert.equal(submissions.length, 1)
  assert.equal(page.recoveryMessage.value, '暂未查到受理记录，可以重试原请求。')
  assert.equal(page.retryableRequests.value['20'], original.id)
  assert.equal(page.originalRecipient('20', page.pendingRequests.value['20']), '顾客 13900000000 街道 1 号')
  assert.equal(page.originalRecipient('20', { signature: '20|41|买家|123|省|市|区|街道' }), '买家 123 省市区街道')
  const source = await readSource('../pages/seckill/index.vue')
  assert.match(source, /重试将使用原收货信息.*originalRecipient\(itemId, pending\)/)

  await page.recoverRequest('20', true)
  assert.equal(page.storage.get(key), original)
  await page.recoverRequest('20', true)
  assert.equal(page.storage.has(key), false)
  assert.equal(page.pendingRequests.value['20'], undefined)
  assert.deepEqual(submissions, [submissions[0], submissions[0], submissions[0]])
})

test('seckill keeps a newer request or confirmed order when a rejection arrives late', async () => {
  const key = 'pending-seckill-order:41:20'
  let replacement = () => ({ id: 'newer-request' })
  const page = await createSeckillPurchasePage(async ({ url, data }, storage) => {
    if (url === '/api/v1/users/addresses') {
      return { code: 200, data: [{ receiverName: '顾客', receiverPhone: '13900000000', detail: '街道 1 号' }] }
    }
    assert.equal(url, '/api/v1/seckill/order')
    storage.set(key, replacement(data.clientRequestId))
    return { code: 400 }
  })
  await page.buy()
  assert.equal(page.storage.get(key).id, 'newer-request')

  page.storage.delete(key)
  page.changeSession()
  replacement = id => ({ id, orderNo: 'SK1' })
  await page.buy()
  assert.equal(page.storage.get(key).orderNo, 'SK1')
})

test('seckill recovery retries an outage and preserves a confirmed order if navigation fails', async () => {
  const key = 'pending-seckill-order:41:20'
  const storage = new Map([[key, { id: 'attempt-1' }]])
  let orderResult = { code: 503 }
  let paymentUrl
  const page = await createSeckillPage({
    auth: { token: 'session-a', isLogin: true, userInfo: { userId: 41 } }, now: Date.now,
    uni: {
      getStorageInfoSync: () => ({ keys: [key] }),
      getStorageSync: item => storage.get(item),
      setStorageSync: (item, value) => storage.set(item, value),
      navigateTo({ url, fail }) {
        paymentUrl = url
        fail()
      }
    },
    async request({ url }) {
      if (url.includes('/order-requests/')) return { code: 200, data: { reserved: true, canRetry: false, orderNo: 'SK1' } }
      assert.equal(url, '/api/v1/orders/no/SK1')
      return orderResult
    }
  })
  page.changeSession()
  await page.recoverRequest('20')
  assert.equal(page.recoveryMessage.value, '暂时无法确认秒杀订单，请重试。')
  assert.equal(page.pendingRequests.value['20'].id, 'attempt-1')
  assert.equal(paymentUrl, undefined)

  orderResult = { code: 200, data: { orderNo: 'SK1' } }
  await page.recoverRequest('20')
  assert.equal(paymentUrl, '/pages/payment/index?orderNo=SK1')
  assert.equal(page.recoveryMessage.value, '订单已生成，打开失败，请重试')
  assert.equal(page.pendingRequests.value['20'].orderNo, 'SK1')
})

const seckillAddress = { receiverName: '买家', receiverPhone: '13812345678', detail: '街道 1 号' }
const seckillPendingKey = 'pending-seckill-order:41:20'
const retryableStatus = { code: 200, data: { orderNo: 'SK1', reserved: false, canRetry: true } }
const unavailableStatus = { code: 200, data: { orderNo: 'SK1', reserved: false, canRetry: false } }

test('seckill rejects missing, non-boolean and contradictory flags even on an explicit retry', async () => {
  const calls = []
  let response = retryableStatus
  const page = await createSeckillPurchasePage(async ({ url }) => {
    calls.push(url)
    if (url.includes('/order-requests/')) return response
    return { code: 40010001 }
  })
  const pending = { id: 'original', payload: { itemId: '20', ...seckillAddress } }
  page.storage.set(seckillPendingKey, pending)
  page.changeSession()
  await page.recoverRequest('20')
  assert.equal(page.retryableRequests.value['20'], 'original')
  for (const [reserved, canRetry] of [['false', true], [false, 'false'], [false, 'true'], [false, 1],
    [0, true], [null, true], [undefined, true], [true, undefined], [false, undefined], [true, true]]) {
    calls.length = 0
    response = { code: 200, data: { orderNo: 'SK1', reserved, canRetry } }
    await page.recoverRequest('20', true)
    assert.deepEqual(calls, ['/api/v1/seckill/order-requests/original?itemId=20'])
    assert.equal(page.storage.get(seckillPendingKey), pending)
    assert.equal(page.retryableRequests.value['20'], undefined)
    assert.equal(page.finishableRequests.value['20'], undefined)
    assert.match(page.recoveryMessage.value, /无法确认/)
  }
})

test('seckill keeps unavailable requests until explicit confirmation and a fresh negative lookup', async () => {
  let status = unavailableStatus
  let order = { code: 40010001 }
  let modal
  const calls = []
  const page = await createSeckillPurchasePage(async ({ url }) => {
    calls.push(url)
    return url.includes('/order-requests/') ? status : order
  }, { showModal(options) { modal = options } })
  const pending = { id: 'original', payload: { itemId: '20', ...seckillAddress } }
  page.storage.set(seckillPendingKey, pending)
  page.changeSession()
  await page.recoverRequest('20', true)
  assert.equal(page.finishableRequests.value['20'].id, pending.id)
  assert.equal(page.retryableRequests.value['20'], undefined)
  assert.equal(page.storage.get(seckillPendingKey), pending)
  page.finishRequest('20')
  modal.success({ confirm: false })
  assert.equal(calls.length, 2)
  assert.equal(page.storage.get(seckillPendingKey), pending)

  // A temporary stock shortage has ended. Finishing must neither replay nor discard the request.
  status = retryableStatus
  page.finishRequest('20')
  modal.success({ confirm: true })
  await flush()
  assert.equal(page.storage.get(seckillPendingKey), pending)
  assert.equal(page.retryableRequests.value['20'], pending.id)
  assert.equal(page.finishableRequests.value['20'], undefined)

  status = unavailableStatus
  await page.recoverRequest('20')
  order = { code: 503 }
  page.finishRequest('20')
  modal.success({ confirm: true })
  await flush()
  assert.equal(page.storage.get(seckillPendingKey), pending)
  assert.equal(page.finishableRequests.value['20'], undefined)

  order = { code: 40010001 }
  await page.recoverRequest('20')
  page.finishRequest('20')
  modal.success({ confirm: true })
  await flush()
  assert.equal(page.storage.has(seckillPendingKey), false)
  assert.equal(page.pendingRequests.value['20'], undefined)
  assert.match(page.recoveryMessage.value, /已结束核对/)
  assert.deepEqual(calls, Array(6).fill(['/api/v1/seckill/order-requests/original?itemId=20', '/api/v1/orders/no/SK1']).flat())
})

test('seckill ignores a stale finish dialog or a late negative lookup after a replacement', async () => {
  const lookup = deferredResponse()
  let modal
  let queries = 0
  const page = await createSeckillPurchasePage(async ({ url }) => {
    if (url.includes('/order-requests/')) return unavailableStatus
    return ++queries === 3 ? lookup.promise : { code: 40010001 }
  }, { showModal(options) { modal = options } })
  page.storage.set(seckillPendingKey, { id: 'original' })
  page.changeSession()
  await page.recoverRequest('20')
  page.finishRequest('20')
  page.setBuyer('other', 42)
  modal.success({ confirm: true })
  await flush()
  assert.equal(queries, 1)
  assert.equal(page.storage.get(seckillPendingKey).id, 'original')

  page.setBuyer('session-a', 41)
  await page.recoverRequest('20')
  page.finishRequest('20')
  modal.success({ confirm: true })
  await flush()
  assert.equal(queries, 3)
  const replacement = { id: 'original', orderNo: 'SK1' }
  page.storage.set(seckillPendingKey, replacement)
  lookup.resolve({ code: 40010001 })
  await flush()
  assert.equal(page.storage.get(seckillPendingKey), replacement)
  assert.equal(page.pendingRequests.value['20'], replacement)
  assert.equal(page.finishableRequests.value['20'], undefined)
})

test('seckill retains the original request across malformed submission and recovery order numbers', async () => {
  for (const invalid of [{ orderNo: 'SK1' }, ['SK1'], 123, true, '  ', null, '下单成功！', 'ORDER-1', 'SK', 'SK/1', ' SK1 ']) {
    const submissions = []
    const queries = []
    const navigations = []
    let orderNo = invalid
    const page = await createSeckillPurchasePage(async ({ url, data }) => {
      if (url.endsWith('/addresses')) return { code: 200, data: [seckillAddress] }
      if (url === '/api/v1/seckill/order') {
        submissions.push(data)
        return { code: 200, message: '成功', data: invalid }
      }
      queries.push(url)
      if (url.includes('/order-requests/')) return { code: 200, message: '成功', data: { orderNo, reserved: true, canRetry: false } }
      return { code: 200, data: { orderNo: 'SK1' } }
    }, { navigateTo({ url, success }) { navigations.push(url); success() } })

    await page.buy()
    const saved = page.storage.get(seckillPendingKey)
    assert.equal(saved.id, submissions[0].clientRequestId)
    assert.equal(saved.orderNo, undefined)
    assert.equal(saved.payload.itemId, '20')
    assert.equal(page.originalRecipient('20', saved), '买家 13812345678 街道 1 号')
    assert.match(page.recoveryMessage.value, /查询原请求/)
    assert.deepEqual(queries, [])

    const lookup = `/api/v1/seckill/order-requests/${saved.id}?itemId=20`
    await page.recoverRequest('20', true)
    assert.equal(page.storage.get(seckillPendingKey), saved)
    assert.match(page.recoveryMessage.value, /无法确认/)
    assert.deepEqual(queries, [lookup])
    assert.deepEqual(navigations, [])
    orderNo = 'SK1'
    await page.buy()
    assert.deepEqual(queries, [lookup, lookup, '/api/v1/orders/no/SK1'])
    assert.equal(submissions.length, 1)
    assert.deepEqual(navigations, ['/pages/payment/index?orderNo=SK1'])
    assert.equal(page.storage.has(seckillPendingKey), false)
  }
})

test('seckill recovers malformed cached receipts by request ID', async () => {
  for (const orderNo of ['[object Object]', '下单成功！', 'ORDER-1', 'SK?', ' SK1 ']) {
    const queries = []
    const navigations = []
    const page = await createSeckillPurchasePage(async ({ url }) => {
      queries.push(url)
      if (url.includes('/order-requests/')) return { code: 200, data: { orderNo: 'SKa_1-B', reserved: true, canRetry: false } }
      return { code: 200, data: { orderNo: 'SKa_1-B' } }
    }, { navigateTo({ url, success }) { navigations.push(url); success() } })
    page.storage.set(seckillPendingKey, { id: 'old-request', orderNo })
    page.changeSession()
    await page.recoverRequest('20')
    assert.deepEqual(queries, ['/api/v1/seckill/order-requests/old-request?itemId=20', '/api/v1/orders/no/SKa_1-B'])
    assert.deepEqual(navigations, ['/pages/payment/index?orderNo=SKa_1-B'])
    assert.equal(page.storage.has(seckillPendingKey), false)
  }
})

for (const [queryCount, stage] of ['before recovery', 'during status lookup', 'during order lookup'].entries()) {
  test(`seckill stops a replay after the original POST is rejected ${stage}`, async () => {
    const original = deferredResponse()
    const lookup = deferredResponse()
    let queries = 0
    let posts = 0
    const page = await createSeckillPurchasePage(async ({ url, method }) => {
      if (url.endsWith('/addresses')) return { code: 200, data: [seckillAddress] }
      if (url.includes('/sessions?')) return { code: 200, data: { records: [], total: 0 } }
      if (method === 'POST') {
        posts++
        return original.promise
      }
      queries++
      if (url.includes('/order-requests/')) return stage === 'during status lookup' ? lookup.promise : retryableStatus
      return lookup.promise
    })
    const purchase = page.buy()
    await flush()
    page.hide()
    page.show()
    const recovery = stage === 'before recovery' ? null : page.recoverRequest('20', true)
    await flush()
    original.resolve({ code: 400, message: '收货信息错误' })
    await purchase
    lookup.resolve(stage === 'during status lookup' ? retryableStatus : { code: 40010001 })
    await (recovery || page.recoverRequest('20', true))
    assert.equal(queries, queryCount)
    assert.equal(posts, 1)
    assert.equal(page.storage.has(seckillPendingKey), false)
    assert.equal(page.pendingRequests.value['20'], undefined)
    assert.equal(page.submittingItemId.value, null)
  })
}

for (const replacement of [{ id: 'original', orderNo: 'SK2' }, { id: 'new-request' }]) {
  test(`seckill ignores retry permission when storage changes to ${replacement.orderNo || replacement.id}`, async () => {
    const lookup = deferredResponse()
    let posts = 0
    const page = await createSeckillPurchasePage(async ({ url, method }) => {
      if (method === 'POST') {
        posts++
        return { code: 200, data: 'SK1' }
      }
      if (url.includes('/order-requests/')) return retryableStatus
      return lookup.promise
    })
    page.storage.set(seckillPendingKey, { id: 'original', payload: { itemId: '20', ...seckillAddress } })
    page.changeSession()
    const recovery = page.recoverRequest('20', true)
    await flush()
    page.storage.set(seckillPendingKey, replacement)
    lookup.resolve({ code: 40010001 })
    await recovery
    assert.equal(posts, 0)
    assert.equal(page.storage.get(seckillPendingKey), replacement)
    assert.equal(page.pendingRequests.value['20'], replacement)
  })
}

test('seckill polling cannot navigate to a superseded order or overwrite its replacement', async () => {
  const order = deferredResponse()
  const navigations = []
  const page = await createSeckillPurchasePage(() => order.promise, {
    navigateTo({ url }) { navigations.push(url) }
  })
  page.storage.set(seckillPendingKey, { id: 'original', orderNo: 'SK1' })
  page.changeSession()
  const recovery = page.recoverRequest('20')
  const replacement = { id: 'original', orderNo: 'SK2' }
  page.storage.set(seckillPendingKey, replacement)
  order.resolve({ code: 200, data: { orderNo: 'SK1' } })
  await recovery
  assert.deepEqual(navigations, [])
  assert.equal(page.storage.get(seckillPendingKey), replacement)
  assert.equal(page.pendingRequests.value['20'], replacement)
})

test('seckill preserves a pending request created while fetching the address', async () => {
  const address = deferredResponse()
  let posts = 0
  const page = await createSeckillPurchasePage(async ({ method }) => {
    if (method === 'POST') posts++
    return address.promise
  })
  const purchase = page.buy()
  const newer = { id: 'new-request' }
  page.storage.set(seckillPendingKey, newer)
  address.resolve({ code: 200, data: [seckillAddress] })
  await purchase
  assert.equal(posts, 0)
  assert.equal(page.pendingRequests.value['20'], newer)
})

for (const outcome of ['restocked', 'failed', 'buyer changed']) {
  test(`seckill stock rejection disables the all-sessions card until detail is verified (${outcome})`, async () => {
    const detail = deferredResponse()
    const session = { id: '10', startTime: '2020-01-01 00:00:00', endTime: '2099-01-01 00:00:00' }
    const details = []
    let posts = 0
    const page = await createSeckillPurchasePage(async ({ url, method }) => {
      if (url.includes('/sessions?')) return { code: 200, data: { total: 1, records: [session] } }
      if (url.includes('/items?')) return { code: 200, data: { total: 1, records: [{ id: '20', remainingCount: 1 }] } }
      if (url.endsWith('/addresses')) return { code: 200, data: [seckillAddress] }
      if (method === 'POST') {
        posts++
        return { code: 95010003, message: '库存不足' }
      }
      details.push(url)
      return detail.promise
    })
    page.browseSessions(false)
    await flush()
    const card = page.itemsBySession.value['10'][0]
    const purchase = page.placeOrder(card, session)
    await flush()
    assert.equal(card.remainingCount, 0)
    assert.deepEqual(details, ['/api/v1/seckill/sessions/10/items/20'])
    assert.equal(page.storage.has(seckillPendingKey), false)
    if (outcome === 'buyer changed') page.setBuyer('session-b', 42)
    detail.resolve(outcome === 'failed' ? { code: 503 } :
      { code: 200, data: { session, item: { id: '20', remainingCount: 3 } } })
    await purchase
    await flush()
    assert.equal(card.remainingCount, outcome === 'restocked' ? 3 : 0)
    if (outcome === 'failed') {
      assert.equal(page.purchaseLabel(session, card), '已售罄')
      await page.placeOrder(card, session)
      assert.equal(posts, 1)
    }
  })
}

test('seckill verifies stock independently for two rejected items in the same session', async () => {
  const session = { id: '10', startTime: '2020-01-01 00:00:00', endTime: '2099-01-01 00:00:00' }
  const cards = ['20', '21'].map(id => ({ id, remainingCount: 1 }))
  const details = cards.map(() => deferredResponse())
  const page = await createSeckillPurchasePage(async ({ url, method }) => {
    if (url.endsWith('/addresses')) return { code: 200, data: [seckillAddress] }
    if (method === 'POST') return { code: 95010003 }
    return details[cards.findIndex(card => url.endsWith('/items/' + card.id))].promise
  })
  page.itemsBySession.value[session.id] = cards
  for (const card of cards) await page.placeOrder(card, session)
  assert.deepEqual(cards.map(card => card.remainingCount), [0, 0])
  details[1].resolve({ code: 200, data: { session, item: { id: '21', remainingCount: 2 } } })
  details[0].resolve({ code: 200, data: { session, item: { id: '20', remainingCount: 3 } } })
  await flush()
  assert.deepEqual(cards.map(card => card.remainingCount), [3, 2])
})

test('seckill never replays a saved payload for a different item', async () => {
  const queries = []
  const page = await createSeckillPurchasePage(async ({ url }) => {
    queries.push(url)
    if (url.includes('/order-requests/')) return retryableStatus
    return { code: 40010001 }
  })
  page.storage.set(seckillPendingKey, { id: 'mismatched', payload: { ...seckillAddress, itemId: '21' } })
  page.changeSession()
  await page.recoverRequest('20', true)
  assert.deepEqual(queries, [])
  assert.equal(page.submittingItemId.value, null)
})

for (const first of ['pagination', 'stock rejection']) {
  test(`seckill uses the newest stock when pagination overlaps a detail check (${first} first)`, async () => {
    const session = { id: '10', startTime: '2020-01-01 00:00:00', endTime: '2099-01-01 00:00:00' }
    const detail = deferredResponse()
    const list = deferredResponse()
    const page = await createSeckillPurchasePage(async ({ url, method }) => {
      if (url.endsWith('/addresses')) return { code: 200, data: [seckillAddress] }
      if (method === 'POST') return { code: 95010003 }
      if (url.includes('/items?')) return list.promise
      return detail.promise
    })
    const card = { id: '20', remainingCount: 1 }
    page.itemsBySession.value['10'] = [card]
    const loading = first === 'pagination' && page.loadItems('10')
    await page.placeOrder(card, session)
    const refresh = loading || page.loadItems('10')
    list.resolve({ code: 200, data: { total: 1, records: [{ id: '20', remainingCount: 4 }] } })
    await refresh
    assert.equal(card.remainingCount, first === 'pagination' ? 0 : 4)
    detail.resolve({ code: 200, data: { session, item: { id: '20', remainingCount: 2 } } })
    await flush()
    assert.equal(card.remainingCount, first === 'pagination' ? 2 : 4)
  })
}

for (const statusCode of [408, 499, 503]) {
  test(`HTTP ${statusCode} overrides a rejection body for cart and seckill writes, then queries the same ID`, async () => {
    const writes = []
    const reads = []
    const { request } = await createApi(({ url, method, data, success }) => {
      if (method === 'POST') {
        writes.push(data)
        return success({ statusCode, data: { code: 400, message: '参数错误' } })
      }
      reads.push(url)
      if (url.endsWith('/addresses')) return success({ statusCode: 200, data: {
        code: 200, data: [{ receiverName: '顾客', receiverPhone: '13812345678', detail: '街道' }]
      } })
      if (url.includes('/order-requests/')) return success({ statusCode: 503, data: { code: 400 } })
      success({ statusCode: 200, data: { code: 200, data: url.includes('/add-requests/') ? true : [] } })
    })
    const { cart } = await createCartStore(request)
    const result = await cart.addToCart({ skuId: 20, quantity: 2 })
    assert.equal(result.statusCode, statusCode)
    assert.equal(result.code, statusCode)
    assert.equal(result.businessCode, 400)
    assert.equal(cart.hasPendingAddition(20), true)
    await cart.addToCart({ skuId: 20, quantity: 4 })
    assert.ok(reads[0].endsWith(`/add-requests/${writes[0].clientRequestId}?skuId=20&quantity=2`))
    assert.equal(cart.hasPendingAddition(20), false)

    const page = await createSeckillPurchasePage(request)
    await page.buy()
    const pending = page.storage.get('pending-seckill-order:41:20')
    assert.equal(pending.id, writes[1].clientRequestId)
    assert.equal(pending.payload.receiverPhone, writes[1].receiverPhone)
    assert.match(page.recoveryMessage.value, /未确认.*查询原请求/)
    await page.buy()
    assert.ok(reads.at(-1).endsWith(`/order-requests/${pending.id}?itemId=20`))
    assert.equal(writes.length, 2)
  })
}

test('ordinary HTTP and business rejections keep their codes through the request wrapper', async () => {
  for (const [statusCode, code] of [[400, 400], [400, 95010003], [200, 70010005]]) {
    const { request } = await createApi(({ success }) => success({ statusCode, data: { code } }))
    const result = await request({ url: '/api/v1/orders', method: 'POST' })
    assert.equal(result.statusCode, statusCode)
    assert.equal(result.code, code)
  }
})
