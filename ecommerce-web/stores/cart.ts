import { defineStore, skipHydrate } from 'pinia'

type CartAddition =
  | { phase: 'adding' | 'added' }
  | { phase: 'failed'; message: string }
  | { phase: 'checking' | 'unconfirmed'; operation: AddOperation }
type AddItem = {
  skuId: string | number
  spuId: string | number
  name: string
  image?: string
  price: number | string
  quantity: number
}
type PendingAddition = {
  payload: AddItem & { clientRequestId: string }
  startedAt: number
}
type AddOperation = PendingAddition & { session: number }
type AddResult = { code: number; message?: string }
const cartRequestTimeout = 5000
const addReceiptLifetime = 24 * 60 * 60 * 1000

function isAddRejection(code: number | undefined) {
  return code !== undefined && [400, 422, 35010002, 35010003, 35010004].includes(code)
}

function buyerAdditionKey(token?: string | null) {
  try {
    const claims = token?.split('.')[1]
    if (!claims) return null
    const buyerId = JSON.parse(atob(claims.replace(/-/g, '+').replace(/_/g, '/'))).sub
    return typeof buyerId === 'string' && /^[1-9]\d*$/.test(buyerId) ? `pending-cart-additions:buyer:${buyerId}` : null
  } catch {
    return null
  }
}

function readPendingAdditions(key: string): Record<string, PendingAddition> {
  const saved: unknown = JSON.parse(sessionStorage.getItem(key) || '{}')
  return saved && typeof saved === 'object' && !Array.isArray(saved) ? saved as Record<string, PendingAddition> : {}
}

export const useCartStore = defineStore('cart', () => {
  const items = ref<any[]>([])
  const cartSkuIds = computed(() => new Set(items.value.map(item => String(item.skuId))))
  const count = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
  const ready = ref(false)
  const loading = ref(false)
  const loadError = ref('')
  const mutationError = ref('')
  const pendingMutations = ref(0)
  const pendingChecks = skipHydrate(ref(new Set<string>()))
  const additions = skipHydrate(ref<Record<string, CartAddition | undefined>>({}))
  const auth = useAuthStore()
  const api = useApi()
  let fetchSequence = 0
  let sessionVersion = 0
  let sessionRequests = new AbortController()
  let latestRead: Promise<any[] | null> | null = null
  let mutationQueue = Promise.resolve()
  let additionStorageKey: string | null = null

  function restoreAdditions(token?: string | null) {
    additionStorageKey = buyerAdditionKey(token)
    if (!additionStorageKey) return
    try {
      for (const [skuId, saved] of Object.entries(readPendingAdditions(additionStorageKey))) {
        const payload = saved?.payload
        if (!payload || !/^[1-9]\d*$/.test(skuId) || String(payload.skuId) !== skuId
          || typeof payload.clientRequestId !== 'string' || !/^[a-zA-Z0-9_-]{1,64}$/.test(payload.clientRequestId)
          || !Number.isInteger(payload.quantity) || payload.quantity <= 0 || !Number.isFinite(saved.startedAt)) continue
        additions.value[skuId] = { phase: 'unconfirmed', operation: { ...saved, session: sessionVersion } }
      }
    } catch {
      // A new request still needs a successful write before it can be sent.
    }
  }

  if (import.meta.client) restoreAdditions(auth.token)

  watch(() => auth.token, token => {
    fetchSequence++
    sessionVersion++
    sessionRequests.abort()
    sessionRequests = new AbortController()
    items.value = []
    ready.value = false
    loading.value = false
    loadError.value = ''
    mutationError.value = ''
    pendingMutations.value = 0
    pendingChecks.value.clear()
    additions.value = {}
    latestRead = null
    mutationQueue = Promise.resolve()
    if (import.meta.client) {
      restoreAdditions(token)
      if (token) void fetchCart()
    }
  }, { flush: 'sync' })

  function cartRequestSignal() {
    return AbortSignal.any([sessionRequests.signal, AbortSignal.timeout(cartRequestTimeout)])
  }

  function refreshCart() {
    const sequence = ++fetchSequence
    const session = sessionVersion
    loading.value = true
    loadError.value = ''
    const read = api.get<{ code: number; data?: any[] }>('/cart', undefined, {
      cache: 'no-store', signal: cartRequestSignal()
    }).then(res => {
      if (session !== sessionVersion) return null
      if (res?.code !== 200 || !Array.isArray(res.data)) throw new Error('购物车加载失败')
      if (sequence === fetchSequence) {
        items.value = res.data
        for (const [skuId, addition] of Object.entries(additions.value)) {
          if (addition?.phase === 'added' && !cartSkuIds.value.has(skuId)) delete additions.value[skuId]
        }
        ready.value = true
      }
      return res.data
    }).catch(() => {
      if (sequence === fetchSequence) {
        ready.value = false
        loadError.value = '购物车加载失败，请重试'
      }
      return null
    }).finally(() => {
      if (sequence === fetchSequence) loading.value = false
    })
    latestRead = read
    return read
  }

  async function fetchCart() {
    if (!auth.isLoggedIn) return false
    const session = sessionVersion
    let read = refreshCart()
    let result = await read
    // Callers using the visible list wait for the read that can actually update it.
    while (session === sessionVersion && latestRead && read !== latestRead) {
      read = latestRead
      result = await read
    }
    return session === sessionVersion && result !== null
  }

  function forgetAddition({ payload }: AddOperation) {
    if (!additionStorageKey) return
    try {
      const pending = readPendingAdditions(additionStorageKey)
      const skuId = String(payload.skuId)
      if (pending[skuId]?.payload.clientRequestId !== payload.clientRequestId) return
      delete pending[skuId]
      sessionStorage.setItem(additionStorageKey, JSON.stringify(pending))
    } catch {
      // A retained request will be checked against the same receipt on reload.
    }
  }

  async function confirmAddition(operation: AddOperation) {
    const refreshed = await fetchCart()
    if (operation.session !== sessionVersion) return
    forgetAddition(operation)
    const skuId = String(operation.payload.skuId)
    if (refreshed && !cartSkuIds.value.has(skuId)) delete additions.value[skuId]
    else additions.value[skuId] = { phase: 'added' }
  }

  async function verifyAddition(operation: AddOperation, retry = false) {
    const { session, payload } = operation
    const skuId = String(payload.skuId)
    if (session !== sessionVersion) return
    additions.value[skuId] = { phase: 'checking', operation }
    const receipt = await api.get<{ code: number; data?: boolean }>(
      `/cart/add-requests/${encodeURIComponent(payload.clientRequestId)}`,
      { skuId, quantity: payload.quantity },
      { cache: 'no-store', signal: cartRequestSignal() },
    ).catch(() => null)
    if (session !== sessionVersion) return
    if (receipt?.code === 200 && receipt.data === true) {
      await confirmAddition(operation)
    } else if (Date.now() >= operation.startedAt + addReceiptLifetime) {
      forgetAddition(operation)
      additions.value[skuId] = { phase: 'failed', message: '上次加购回执已过期，请先核对购物车再重新加购' }
    } else if (retry && receipt?.code === 200 && receipt.data === false) {
      // A missing receipt endpoint can also mean the server cannot deduplicate POSTs.
      await submitAddition(operation, true)
    } else {
      additions.value[skuId] = { phase: 'unconfirmed', operation }
    }
  }

  function checkAddition(skuId: string | number) {
    const id = String(skuId)
    const addition = additions.value[id]
    if (!auth.isLoggedIn || addition?.phase !== 'unconfirmed') return
    return verifyAddition(addition.operation)
  }

  function retryAddition(skuId: string | number) {
    const addition = additions.value[String(skuId)]
    if (!auth.isLoggedIn || addition?.phase !== 'unconfirmed') return
    return verifyAddition(addition.operation, true)
  }

  async function addItem(item: AddItem) {
    if (!auth.isLoggedIn) {
      navigateTo({ path: '/login', query: { returnTo: '/cart' } })
      return
    }
    const skuId = String(item.skuId)
    const phase = additions.value[skuId]?.phase
    if (phase === 'adding' || phase === 'checking' || phase === 'unconfirmed') return

    const clientRequestId = Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
    const pending = { payload: { ...item, clientRequestId }, startedAt: Date.now() }
    try {
      if (!additionStorageKey) throw new Error('缺少买家标识')
      const saved = readPendingAdditions(additionStorageKey)
      saved[skuId] = pending
      sessionStorage.setItem(additionStorageKey, JSON.stringify(saved))
    } catch {
      additions.value[skuId] = { phase: 'failed', message: '无法保存本次加购请求，请刷新页面后重试' }
      return
    }
    await submitAddition({ ...pending, session: sessionVersion })
  }

  async function submitAddition(operation: AddOperation, retry = false) {
    const { session, payload } = operation
    const skuId = String(payload.skuId)
    if (session !== sessionVersion) return
    additions.value[skuId] = { phase: 'adding' }
    const result = await api.post<AddResult | null>('/cart/items', payload, { signal: cartRequestSignal() })
      .catch((error: { status?: number; body?: AddResult; message?: string }) => {
        const code = error?.body?.code
        return { code: isAddRejection(code) ? code : error?.status, message: error?.message }
      })
    if (session !== sessionVersion) return

    if (result?.code === 200) {
      await confirmAddition(operation)
    } else if (!retry && isAddRejection(result?.code)) {
      forgetAddition(operation)
      additions.value[skuId] = { phase: 'failed', message: result?.message || '加入购物车失败' }
    } else {
      await verifyAddition(operation)
    }
  }

  function enqueueMutation(change: (signal: AbortSignal) => Promise<{ code: number; message?: string }> | undefined) {
    if (!auth.isLoggedIn) return
    const session = sessionVersion
    if (!pendingMutations.value) mutationError.value = ''
    pendingMutations.value++
    mutationQueue = mutationQueue.then(async () => {
      if (session !== sessionVersion) return
      try {
        if ((!ready.value || loading.value) && !await fetchCart()) return
        if (session !== sessionVersion) return
        const signal = cartRequestSignal()
        try {
          const request = change(signal)
          if (!request) return
          const result = await request
          if (result?.code !== 200) throw new Error(result?.message || '购物车更新失败')
        } catch (error) {
          if (session === sessionVersion) {
            mutationError.value = signal.aborted ? '购物车更新超时，请核对当前购物车'
              : error instanceof Error ? error.message : '购物车更新失败'
          }
        }
        if (session === sessionVersion) await fetchCart()
      } finally {
        if (session === sessionVersion) pendingMutations.value--
      }
    })
    return mutationQueue
  }

  function changeQuantity(skuId: string | number, delta: number) {
    enqueueMutation(signal => {
      const item = items.value.find(item => String(item.skuId) === String(skuId))
      if (!item) throw new Error('购物车商品不存在')
      if (delta < 0 && Number(item.quantity) + delta < 1) return
      if (delta > 0 && item.available === false) throw new Error('商品当前不可购买')
      return api.post(`/cart/items/${encodeURIComponent(skuId)}/quantity-adjustment`, { delta }, { signal })
    })
  }

  function removeItem(skuId: string | number) {
    enqueueMutation(signal => api.delete(`/cart/items/${encodeURIComponent(skuId)}`, { signal }))
  }

  async function setChecked(skuId: string | number, checked: boolean) {
    const id = String(skuId)
    if (!auth.isLoggedIn || pendingChecks.value.has(id)) return
    const session = sessionVersion
    pendingChecks.value.add(id)
    try {
      await enqueueMutation(signal => api.put(`/cart/items/${encodeURIComponent(id)}/check`, { checked }, { signal }))
    } finally {
      if (session === sessionVersion) pendingChecks.value.delete(id)
    }
  }

  async function clearCart() {
    const api = useApi()
    const token = auth.token
    await api.delete('/cart')
    if (token === auth.token) await fetchCart()
  }

  return { items, count, ready, loading, loadError, mutationError, pendingMutations, pendingChecks, additions, fetchCart, addItem, checkAddition, retryAddition, changeQuantity, removeItem, setChecked, clearCart }
})
