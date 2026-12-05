import { defineStore } from 'pinia'

export const useCartStore = defineStore('cart', () => {
  const items = ref<any[]>([])
  const count = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
  const ready = ref(false)
  const loading = ref(false)
  const loadError = ref('')
  const mutationError = ref('')
  const pendingMutations = ref(0)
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
      if (res.code !== 200) throw new Error(res.message || '购物车加载失败')
      items.value = Array.isArray(res.data) ? res.data : []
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

  async function addItem(item: any) {
    const auth = useAuthStore()
    if (!auth.isLoggedIn) {
      navigateTo({ path: '/login', query: { returnTo: '/cart' } })
      return
    }
    const api = useApi()
    const result: any = await api.post('/cart/items', item)
    if (result.code !== 200) throw new Error(result.message || '加入购物车失败')
    await fetchCart()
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

  return { items, count, ready, loading, loadError, mutationError, pendingMutations, fetchCart, addItem, changeQuantity, removeItem, toggleCheck, clearCart }
})
