import { defineStore } from 'pinia'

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
type AddOperation = {
  session: number
  payload: AddItem & { clientRequestId: string }
  expectedQuantity: number
}
type AddResult = { code: number; message?: string }
const cartRequestTimeout = 5000

function isAddRejection(code: number | undefined) {
  return code !== undefined && [400, 422, 35010002, 35010003, 35010004].includes(code)
}

export const useCartStore = defineStore('cart', () => {
  const items = ref<any[]>([])
  const count = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
  const ready = ref(false)
  const loading = ref(false)
  const loadError = ref('')
  const mutationError = ref('')
  const pendingMutations = ref(0)
  const additions = ref<Record<string, CartAddition | undefined>>({})
  const auth = useAuthStore()
  const api = useApi()
  let fetchSequence = 0
  let sessionVersion = 0
  let latestRead: Promise<any[] | null> | null = null
  let mutationQueue = Promise.resolve()

  watch(() => auth.token, token => {
    fetchSequence++
    sessionVersion++
    items.value = []
    ready.value = false
    loading.value = false
    loadError.value = ''
    mutationError.value = ''
    pendingMutations.value = 0
    additions.value = {}
    latestRead = null
    mutationQueue = Promise.resolve()
    if (token && import.meta.client) void fetchCart()
  }, { flush: 'sync' })

  function refreshCart() {
    const sequence = ++fetchSequence
    const session = sessionVersion
    loading.value = true
    loadError.value = ''
    const read = api.get<{ code: number; data?: any[] }>('/cart', undefined, {
      cache: 'no-store', signal: AbortSignal.timeout(cartRequestTimeout)
    }).then(res => {
      if (session !== sessionVersion) return null
      if (res?.code !== 200 || !Array.isArray(res.data)) throw new Error('购物车加载失败')
      if (sequence === fetchSequence) {
        items.value = res.data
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

  function skuQuantity(snapshot: any[], skuId: string) {
    return Number(snapshot.find(item => String(item.skuId) === skuId)?.quantity ?? 0)
  }

  async function verifyAddition(operation: AddOperation) {
    const { session, payload, expectedQuantity } = operation
    const skuId = String(payload.skuId)
    if (session !== sessionVersion) return
    additions.value[skuId] = { phase: 'checking', operation }
    const snapshot = await refreshCart()
    if (session !== sessionVersion) return
    // A request can still commit after a lookup sees the old quantity.
    additions.value[skuId] = snapshot && skuQuantity(snapshot, skuId) >= expectedQuantity
      ? { phase: 'added' }
      : { phase: 'unconfirmed', operation }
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
    return submitAddition(addition.operation)
  }

  async function addItem(item: AddItem) {
    if (!auth.isLoggedIn) {
      navigateTo({ path: '/login', query: { returnTo: '/cart' } })
      return
    }
    const skuId = String(item.skuId)
    const phase = additions.value[skuId]?.phase
    if (phase === 'adding' || phase === 'checking' || phase === 'unconfirmed') return

    const session = sessionVersion
    additions.value[skuId] = { phase: 'adding' }
    const baseline = await refreshCart()
    if (session !== sessionVersion) return
    if (!baseline) {
      additions.value[skuId] = { phase: 'failed', message: '暂时无法读取购物车，请重试' }
      return
    }
    const clientRequestId = Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
    await submitAddition({
      session,
      payload: { ...item, clientRequestId },
      expectedQuantity: skuQuantity(baseline, skuId) + item.quantity,
    })
  }

  async function submitAddition(operation: AddOperation) {
    const { session, payload } = operation
    const skuId = String(payload.skuId)
    if (session !== sessionVersion) return
    additions.value[skuId] = { phase: 'adding' }
    const result = await api.post<AddResult | null>('/cart/items', payload, { signal: AbortSignal.timeout(cartRequestTimeout) })
      .catch((error: { status?: number; body?: AddResult; message?: string }) => {
        const code = error?.body?.code
        return { code: isAddRejection(code) ? code : error?.status, message: error?.message }
      })
    if (session !== sessionVersion) return

    if (result?.code === 200) {
      await fetchCart()
      if (session === sessionVersion) additions.value[skuId] = { phase: 'added' }
    } else if (isAddRejection(result?.code)) {
      additions.value[skuId] = { phase: 'failed', message: result?.message || '加入购物车失败' }
    } else {
      await verifyAddition(operation)
    }
  }

  function enqueueMutation(change: (signal: AbortSignal) => Promise<{ code: number; message?: string }>) {
    if (!auth.isLoggedIn) return
    const session = sessionVersion
    if (!pendingMutations.value) mutationError.value = ''
    pendingMutations.value++
    mutationQueue = mutationQueue.then(async () => {
      if (session !== sessionVersion) return
      try {
        if ((!ready.value || loading.value) && !await fetchCart()) return
        if (session !== sessionVersion) return
        const signal = AbortSignal.timeout(cartRequestTimeout)
        try {
          const result = await change(signal)
          if (result?.code !== 200) throw new Error(result?.message || '购物车更新失败')
        } catch (error) {
          if (session === sessionVersion) {
            mutationError.value = signal.aborted ? '购物车更新超时，请核对当前购物车'
              : error instanceof Error ? error.message : '购物车更新失败'
          }
        } finally {
          if (session === sessionVersion) await fetchCart()
        }
      } finally {
        if (session === sessionVersion) pendingMutations.value--
      }
    })
  }

  function changeQuantity(skuId: string | number, delta: number) {
    enqueueMutation(async signal => {
      const item = items.value.find(item => String(item.skuId) === String(skuId))
      if (!item) throw new Error('购物车商品不存在')
      if (delta > 0 && item.available === false) throw new Error('商品当前不可购买')
      return api.post(`/cart/items/${encodeURIComponent(skuId)}/quantity-adjustment`, { delta }, { signal })
    })
  }

  function removeItem(skuId: string | number) {
    enqueueMutation(signal => api.delete(`/cart/items/${encodeURIComponent(skuId)}`, { signal }))
  }

  function toggleCheck(skuId: string | number) {
    enqueueMutation(signal => api.put(`/cart/items/${encodeURIComponent(skuId)}/check`, undefined, { signal }))
  }

  async function clearCart() {
    const api = useApi()
    const token = auth.token
    await api.delete('/cart')
    if (token === auth.token) await fetchCart()
  }

  return { items, count, ready, loading, loadError, mutationError, pendingMutations, additions, fetchCart, addItem, checkAddition, retryAddition, changeQuantity, removeItem, toggleCheck, clearCart }
})
