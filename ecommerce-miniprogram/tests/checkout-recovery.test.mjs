import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'

const checkout = await readFile(new URL('../pages/checkout/index.vue', import.meta.url), 'utf8')
const setup = checkout.match(/<script setup>([\s\S]+?)<\/script>/)[1].replace(/^import .+$/gm, '')

test('returning from a confirmed order keeps cart cleanup available until its retry succeeds', async () => {
  const key = 'pending-checkout:buyer'
  const lines = [{ skuId: '41', quantity: 1, lineId: 'line-41', addedCount: 0 }]
  const storage = new Map([[key, { id: 'request', orderNo: 'ORDER-1', pay: true, cartLines: lines }]])
  const navigations = []
  const cleanupRequests = []
  let show
  let hide

  const page = runInNewContext(`${setup}\n({ openConfirmedOrder, retryCartCleanup })`, {
    ref: value => ({ value }),
    computed: get => ({ get value() { return get() } }),
    watch() {},
    onLoad() {},
    onShow: callback => { show = callback },
    onHide: callback => { hide = callback },
    onUnload() {},
    useAuthStore: () => ({ isLogin: true, token: 'token', userInfo: { userId: 'buyer' } }),
    useCartStore: () => ({ fetchCart: async () => {} }),
    request: async ({ url, data }) => {
      assert.equal(url, '/api/v1/orders/no/ORDER-1/cart-cleanup')
      cleanupRequests.push(data.lines)
      return { code: cleanupRequests.length === 1 ? 503 : 200 }
    },
    uni: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key),
      navigateTo: ({ url, success }) => {
        navigations.push(url)
        hide()
        success()
      }
    }
  })

  show()
  assert.equal(navigations.length, 0)
  await page.retryCartCleanup()
  assert.equal(navigations.length, 0)
  page.openConfirmedOrder()
  assert.equal(navigations.length, 1)
  show()
  assert.equal(navigations.length, 1)
  assert.deepEqual(storage.get(key).cartLines, lines)

  await page.retryCartCleanup()
  assert.deepEqual(cleanupRequests, [lines, lines])
  assert.deepEqual(navigations, Array(2).fill('/pages/payment/index?orderNo=ORDER-1'))
  assert.equal(storage.has(key), false)
})
