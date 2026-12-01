import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'

const root = new URL('../', import.meta.url)
const cartSource = await readFile(new URL('stores/cart.js', root), 'utf8')
const couponSource = await readFile(new URL('pages/coupon/index.vue', root), 'utf8')

test('successful add-to-cart refreshes only the session that submitted it', () => {
  assert.match(cartSource, /async function addToCart\(item\) \{\s*const requestToken = token\.value[\s\S]*?if \(res\.code === 200 && requestToken === token\.value\) await fetchCart\(\)/)
})

test('coupon claim always clears the claiming state after request rejection', () => {
  assert.match(couponSource, /claiming\.value = templateId\s+let res\s+try \{\s*res = await request\([\s\S]*?\)\s*\} catch \(error\) \{[\s\S]*?\}\s*finally \{\s*claiming\.value = null\s*\}/)
})
