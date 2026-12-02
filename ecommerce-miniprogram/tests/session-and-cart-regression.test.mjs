import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'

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
