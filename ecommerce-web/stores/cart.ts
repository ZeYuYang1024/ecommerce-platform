import { defineStore } from 'pinia'

type CartAddition =
  | { phase: 'adding' | 'added' }
  | { phase: 'failed'; message: string }
  | { phase: 'checking' | 'unconfirmed'; expectedQuantity: number }
type AddItem = {
  skuId: string | number
  spuId: string | number
  name: string
  image?: string
  price: number | string
  quantity: number
}
type AddResult = { code: number; message?: string }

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
    mutationQueue = Promise.resolve()
    if (token && import.meta.client) void fetchCart()
  }, { flush: 'sync' })

  async function fetchCart() {
    if (!auth.isLoggedIn) return false
    const sequence = ++fetchSequence
    loading.value = true
    loadError.value = ''
    try {
      const res: any = await api.get('/cart', undefined, {
        cache: 'no-store', signal: AbortSignal.timeout(5000)
      })
      if (sequence !== fetchSequence) return false
      if (res?.code !== 200 || !Array.isArray(res.data)) throw new Error(res?.message || '购物车加载失败')
      items.value = res.data
      ready.value = true
      return true
    } catch {
      if (sequence === fetchSequence) {
        ready.value = false
        loadError.value = '购物车加载失败，请重试'
      }
      return false
    } finally {
      if (sequence === fetchSequence) loading.value = false
    }
  }

  function skuQuantity(skuId: string) {
    return Number(items.value.find(item => String(item.skuId) === skuId)?.quantity ?? 0)
  }

  async function verifyAddition(skuId: string, expectedQuantity: number, session: number) {
    additions.value[skuId] = { phase: 'checking', expectedQuantity }
    const loaded = await fetchCart()
    if (session !== sessionVersion) return
    // A request can still commit after a lookup sees the old quantity.
    additions.value[skuId] = loaded && skuQuantity(skuId) >= expectedQuantity
      ? { phase: 'added' }
      : { phase: 'unconfirmed', expectedQuantity }
  }

  function checkAddition(skuId: string | number) {
    const id = String(skuId)
    const addition = additions.value[id]
    if (!auth.isLoggedIn || addition?.phase !== 'unconfirmed') return
    return verifyAddition(id, addition.expectedQuantity, sessionVersion)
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
    const loaded = await fetchCart()
    if (session !== sessionVersion) return
    if (!loaded) {
      additions.value[skuId] = { phase: 'failed', message: '暂时无法读取购物车，请重试' }
      return
    }
    const expectedQuantity = skuQuantity(skuId) + item.quantity
    const result = await api.post<AddResult | null>('/cart/items', item, { signal: AbortSignal.timeout(5000) })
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
      await verifyAddition(skuId, expectedQuantity, session)
    }
  }

  function enqueueMutation(change: () => Promise<{ code: number; message?: string } | undefined>) {
    if (!auth.isLoggedIn) return
    const session = sessionVersion
    if (!pendingMutations.value) mutationError.value = ''
    pendingMutations.value++
    mutationQueue = mutationQueue.then(async () => {
      if (session !== sessionVersion) return
      try {
        if (!ready.value && !await fetchCart()) return
        if (session !== sessionVersion) return
        try {
          const result = await change()
          if (result && result.code !== 200) throw new Error(result.message || '购物车更新失败')
        } finally {
          if (session === sessionVersion) await fetchCart()
        }
      } catch (error) {
        if (session === sessionVersion) {
          mutationError.value = error instanceof Error ? error.message : '购物车更新失败'
        }
      } finally {
        if (session === sessionVersion) pendingMutations.value--
      }
    })
  }

  function changeQuantity(skuId: string | number, delta: number) {
    enqueueMutation(async () => {
      const item = items.value.find(item => item.skuId === skuId)
      if (!item) throw new Error('购物车商品不存在')
      if (delta > 0 && item.available === false) throw new Error('商品当前不可购买')
      return api.post(`/cart/items/${encodeURIComponent(skuId)}/quantity-adjustment`, { delta })
    })
  }

  function removeItem(skuId: string | number) {
    enqueueMutation(() => api.delete(`/cart/items/${encodeURIComponent(skuId)}`))
  }

  function toggleCheck(skuId: string | number) {
    enqueueMutation(() => api.put(`/cart/items/${encodeURIComponent(skuId)}/check`))
  }

  async function clearCart() {
    const api = useApi()
    const token = auth.token
    await api.delete('/cart')
    if (token === auth.token) await fetchCart()
  }

  return { items, count, ready, loading, loadError, mutationError, pendingMutations, additions, fetchCart, addItem, checkAddition, changeQuantity, removeItem, toggleCheck, clearCart }
})
