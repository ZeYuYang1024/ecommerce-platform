export function createPaymentRequestState() {
  return { requestId: 0, loading: false }
}

export function beginPaymentRequest(state) {
  state.requestId += 1
  state.loading = true
  return state.requestId
}

export function isCurrentPaymentRequest(state, requestId) {
  return state.requestId === requestId
}

export function finishPaymentRequest(state, requestId) {
  if (isCurrentPaymentRequest(state, requestId)) state.loading = false
}

export function invalidatePaymentRequests(state) {
  state.requestId += 1
  state.loading = false
}
