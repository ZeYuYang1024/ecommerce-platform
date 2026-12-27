import assert from 'node:assert/strict'
import test from 'node:test'
import { resolveAttempt } from '../utils/checkoutAttempt.js'

const record = { issueNonce: 'nonce', issuedId: 'v2_a', payload: { items: [{ skuId: '1', quantity: 2 }] } }
const ok = data => ({ code: 200, data: { clientRequestId: record.issuedId, ...data } })
const registered = ok({ state: 'REGISTERED' })
const run = (action, send) => resolveAttempt(record, action, send, assert.fail, () => true)

test('invalid or unknown decisions never authorize a replacement or cleanup', async () => {
  for (const response of [
    { ...registered, statusCode: 503 }, { code: 40010001 }, { code: 40010020 }, { code: 200 },
    ok({ state: 'COMMIT' }), ok({ state: 'ABORT' }), ok({ state: 'CLOSED' }),
    ok({ state: 'ABORT', clientRequestId: 'v2_b', reasonCode: 'CLOSED' })
  ]) {
    await assert.rejects(run('retry', method => {
      assert.equal(method, 'GET')
      return response
    }), /Unknown checkout|Invalid checkout decision|Invalid order/)
  }
  await assert.rejects(run('lookup', (_, path) => path.includes('attempts')
    ? ok({ state: 'COMMIT', orderNo: 'O1' }) : ok({ orderNo: 'O2' })), /Mismatched/)
})

test('lost close response is recovered by reading the same key without a second write', async () => {
  const writes = []
  let closed = false
  function send(method, path) {
    if (method === 'POST') {
      writes.push(path)
      closed = true
      throw new Error('offline')
    }
    return closed ? ok({ state: 'ABORT', reasonCode: 'CLOSED' }) : registered
  }
  await assert.rejects(run('close', send), /offline/)
  assert.equal((await run('retry', send)).state, 'ABORT')
  assert.deepEqual(writes, ['/orders/checkout-attempts/v2_a/close'])
})

test('storage failure and account change after issue both stop before POST /orders', async () => {
  for (const stale of [true, false]) {
    let current = true
    const calls = []
    await assert.rejects(resolveAttempt({ ...record, issuedId: undefined }, 'submit', (_, path) => {
      calls.push(path)
      current = !stale
      return registered
    }, () => { throw new Error('quota') }, () => current), stale ? /Unknown/ : /quota/)
    assert.deepEqual(calls, ['/orders/checkout-attempts'])
  }
})
