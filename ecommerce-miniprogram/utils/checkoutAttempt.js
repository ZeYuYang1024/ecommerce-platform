const base = '/orders/checkout-attempts'
const headers = { 'X-Checkout-Version': '2' }

function success(result) {
  return result?.code === 200 && (result.statusCode === undefined ||
    (result.statusCode >= 200 && result.statusCode < 300))
}

// A write response can be lost, rejected or superseded. Only the attempt
// decision authorizes clearing the pending request or looking up a receipt.
export async function resolveAttempt(record, action, send, saveId, current) {
  const { issueNonce, payload } = record
  let id = record.issuedId
  if (!issueNonce || !payload || !current()) throw new Error('Invalid checkout')
  async function call(method, path, body) {
    if (!current()) throw new Error('Stale checkout')
    const result = await send(method, path, body, headers)
    if (!current() || !success(result)) throw new Error('Unknown checkout')
    return result.data
  }
  async function decision(method, path, body) {
    const data = await call(method, path, body)
    if (typeof data?.clientRequestId !== 'string' || !/^[a-z0-9_-]{1,64}$/.test(data.clientRequestId)
      || (id && data.clientRequestId !== id)
      || !['REGISTERED', 'OPEN', 'COMMIT', 'ABORT'].includes(data.state)
      || (data.state === 'ABORT' && !String(data.reasonCode ?? '').trim())) {
      throw new Error('Invalid checkout decision')
    }
    return data
  }
  let state
  if (!id) {
    state = await decision('POST', base, { issueNonce, request: payload })
    id = state.clientRequestId
    saveId(id)
  } else {
    state = await decision('GET', base + '/' + encodeURIComponent(id))
  }
  if (state.state === 'REGISTERED') {
    if (action === 'close') {
      state = await decision('POST', base + '/' + id + '/close')
    } else if (action === 'submit' || action === 'retry') {
      try {
        await call('POST', '/orders', { ...payload, clientRequestId: id })
      } catch {
        // Even a definitive POST rejection is not a decision for this key.
      }
      state = await decision('GET', base + '/' + id)
    }
  }
  if (state.state !== 'COMMIT') return state
  if (typeof state.orderNo !== 'string' || !/^[a-zA-Z0-9_-]+$/.test(state.orderNo)) throw new Error('Invalid order')
  const receipt = await call('GET', '/orders/checkout/' + id)
  if (receipt?.orderNo !== state.orderNo) throw new Error('Mismatched order')
  return { ...state, receipt }
}
