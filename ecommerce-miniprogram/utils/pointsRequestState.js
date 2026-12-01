export function createPointsRequestState() {
  return { version: 0, loading: false }
}

export function beginPointsRefresh(state) {
  state.version += 1
  state.loading = false
  return state.version
}

export async function runPointsPageRequest(state, request, isCurrent, apply) {
  if (state.loading) return
  const version = ++state.version
  state.loading = true
  try {
    const result = await request()
    if (version !== state.version || !isCurrent()) return
    apply(result)
  } finally {
    if (version === state.version) state.loading = false
  }
}
