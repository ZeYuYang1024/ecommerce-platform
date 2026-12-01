import { createPaymentRequestState, beginPaymentRequest, finishPaymentRequest, isCurrentPaymentRequest } from '../utils/paymentRequestState.js'
import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'
import test from 'node:test'

function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

test('stale payment loads cannot overwrite latest data or clear its loading state', async () => {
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

test('already checked response shows informational toast rather than failure toast', async () => {
  const source = await readFile(new URL('../pages/user/index.vue', import.meta.url), 'utf8')
  assert.match(source, /else if \(res\.code === alreadyCheckedInCode\) \{\s*uni\.showToast\(\{ title: res\.message \|\| '今日已签到', icon: 'none' \}\)/)
})
