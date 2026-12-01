<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">限时秒杀</h1>

    <div v-if="Object.keys(pendingOrders).length" class="mb-6 space-y-2 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm">
      <div v-for="(orderNo, itemId) in pendingOrders" :key="itemId" class="flex flex-wrap items-center justify-between gap-2">
        <span class="text-amber-900">秒杀已受理，订单号 {{ orderNo }}</span>
        <button type="button" class="font-medium text-amber-700 disabled:opacity-60"
          :disabled="submittingItemId !== null" @click="resumeOrder(String(itemId), orderNo)">
          {{ submittingItemId === itemId ? '查询中…' : '继续查询订单' }}
        </button>
      </div>
    </div>

    <div v-if="loading" class="text-center py-8 text-gray-400">加载中...</div>

    <div v-else-if="sessionError" class="text-center py-8">
      <p role="alert" class="text-red-600">{{ sessionError }}</p>
      <button type="button" class="mt-2 text-amber-700" @click="fetchData">重试</button>
    </div>

    <div v-else-if="sessions.length===0" class="text-center py-16 text-gray-400">
      暂无秒杀活动
      <NuxtLink to="/products" class="text-amber-600 block mt-2">逛逛商品 →</NuxtLink>
    </div>

    <div v-else v-for="s in sessions" :key="s.id" class="mb-12">
      <div class="flex items-center justify-between mb-4">
        <h2 class="text-lg font-semibold text-gray-800">{{ s.name }}</h2>
        <span class="text-sm text-red-500 font-mono">{{ sessionTiming(s) }}</span>
      </div>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-4">
        <div v-for="item in itemsBySession[s.id]?.records" :key="item.id" class="bg-white rounded-2xl border border-red-100 p-4 hover:shadow-lg transition-shadow">
          <div class="text-sm font-medium truncate mb-2">{{ item.name }}</div>
          <div class="flex items-baseline gap-2 mb-3">
            <span class="text-xl font-bold text-red-500">¥{{ item.seckillPrice }}</span>
            <span class="text-xs text-gray-400 line-through">¥{{ item.originalPrice }}</span>
          </div>
          <div class="text-xs text-gray-400 mb-3">剩余 {{ item.remainingCount }} 件</div>
          <button
            class="rounded-lg bg-red-500 px-4 py-2 text-sm font-medium text-white hover:bg-red-600 disabled:cursor-not-allowed disabled:bg-gray-300"
            :disabled="submittingItemId !== null || (!pendingOrders[item.id] && !canPurchase(s, item, now))"
            @click="placeOrder(item, s)"
          >
            {{ purchaseLabel(s, item) }}
          </button>
        </div>
      </div>
      <div v-if="itemsBySession[s.id]" class="mt-4 text-center text-sm">
        <p v-if="itemsBySession[s.id].error" role="alert" class="text-red-600">{{ itemsBySession[s.id].error }}</p>
        <p v-else-if="itemsBySession[s.id].loading" role="status">商品加载中…</p>
        <p v-else-if="!itemsBySession[s.id].records.length" class="text-gray-500">暂无秒杀商品</p>
        <button v-if="itemsBySession[s.id].error || itemsBySession[s.id].hasMore" type="button"
          :disabled="itemsBySession[s.id].loading" class="mt-2 text-amber-700 disabled:opacity-60" @click="loadItems(s.id)">
          {{ itemsBySession[s.id].error ? '重试加载商品' : '加载更多商品' }}
        </button>
      </div>
    </div>

    <p v-if="actionMessage" role="alert" class="mb-4 text-center text-sm text-red-600">{{ actionMessage }}</p>
    <NuxtLink v-if="needsAddress" to="/checkout" class="mb-4 block text-center text-sm text-amber-700">
      前往结算页添加收货地址
    </NuxtLink>
    <Pagination v-model:page="page" v-model:size="size" :total="total" @change="fetchData" />
  </div>
</template>

<script setup lang="ts">
import { parsePlatformTime } from '~/utils/platformTime'

type Session = { id: string | number; name: string; startTime: string; endTime: string; status: number }
type Item = { id: string | number; remainingCount: number | string }
type SeckillItem = Item & { name: string; seckillPrice: number; originalPrice: number }
type ItemPage = { records: SeckillItem[]; page: number; hasMore: boolean; loading: boolean; error: string }

const auth = useAuthStore()
const api = useApi()
const router = useRouter()
const route = useRoute()
const sessions = ref<Session[]>([])
const itemsBySession = ref<Record<string, ItemPage>>({})
const loading = ref(true)
const sessionError = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const now = ref(Date.now())
const submittingItemId = ref<string | null>(null)
const actionMessage = ref('')
const needsAddress = ref(false)
const pendingOrders = ref<Record<string, string>>({})
const accountKey = computed(() => {
  if (!auth.token) return null
  try {
    const payload = auth.token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')
    const userId = JSON.parse(atob(payload)).sub
    if (typeof userId === 'string' && userId) return `buyer:${userId}`
  } catch {
    // Older sessions may only expose the username.
  }
  return auth.username ? `name:${auth.username}` : `token:${auth.token}`
})
const pendingStorageKey = computed(() => accountKey.value && `seckill-orders:${accountKey.value}`)
let orderLookup: AbortController | undefined
let active = true
let countdownTimer: ReturnType<typeof setInterval> | undefined
let sessionRequestVersion = 0
const itemPageSize = 20

onMounted(() => {
  watch([() => auth.token, pendingStorageKey], () => {
    orderLookup?.abort()
    actionMessage.value = ''
    needsAddress.value = false
    pendingOrders.value = readPendingOrders(pendingStorageKey.value)
  }, { immediate: true, flush: 'sync' })
  countdownTimer = setInterval(() => { now.value = Date.now() }, 1000)
  fetchData()
})

onUnmounted(() => {
  active = false
  orderLookup?.abort()
  if (countdownTimer) clearInterval(countdownTimer)
})

async function fetchData() {
  const version = ++sessionRequestVersion
  loading.value = true
  sessionError.value = ''
  itemsBySession.value = {}
  try {
    const result = await api.get<{ code: number; message?: string; data?: { records: Session[]; total: number } }>(
      '/seckill/sessions', { page: page.value, size: size.value })
    if (version !== sessionRequestVersion || !active) return
    if (result.code !== 200) throw new Error(result.message || '秒杀场次加载失败')
    sessions.value = result.data?.records || []
    total.value = result.data?.total || 0
    for (const session of sessions.value) void loadItems(session.id)
  } catch (error) {
    if (version === sessionRequestVersion) {
      sessionError.value = error instanceof Error ? error.message : '秒杀场次加载失败'
    }
  } finally {
    if (version === sessionRequestVersion) loading.value = false
  }
}

async function loadItems(sessionId: Session['id']) {
  const version = sessionRequestVersion
  itemsBySession.value[sessionId] ??= { records: [], page: 0, hasMore: true, loading: false, error: '' }
  const state = itemsBySession.value[sessionId]
  if (state.loading || !state.hasMore) return
  const nextPage = state.page + 1
  state.loading = true
  state.error = ''
  try {
    const result = await api.get<{ code: number; message?: string; data?: { records: SeckillItem[]; total: number } }>(
      '/seckill/items', { sessionId, page: nextPage, size: itemPageSize })
    if (version !== sessionRequestVersion || !active) return
    if (result.code !== 200) throw new Error(result.message || '秒杀商品加载失败')
    state.records.push(...(result.data?.records || []))
    state.page = nextPage
    state.hasMore = nextPage * itemPageSize < Number(result.data?.total || 0)
  } catch (error) {
    state.error = error instanceof Error ? error.message : '秒杀商品加载失败'
  } finally {
    state.loading = false
  }
}

function countdown(diff: number) {
  const h = Math.floor(diff/3600000), m = Math.floor((diff%3600000)/60000), s = Math.floor((diff%60000)/1000)
  return `${h}:${String(m).padStart(2,'0')}:${String(s).padStart(2,'0')}`
}

function sessionPhase(session: Session, time: number) {
  const start = parsePlatformTime(session.startTime)
  const end = parsePlatformTime(session.endTime)
  if (session.status === 2 || time > end) return 'ended'
  if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return 'unavailable'
  return time < start ? 'upcoming' : 'active'
}

function sessionTiming(session: Session) {
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return `距开始 ${countdown(parsePlatformTime(session.startTime) - now.value)}`
    case 'active': return `距结束 ${countdown(parsePlatformTime(session.endTime) - now.value)}`
    case 'ended': return '已结束'
    default: return '场次时间不可用'
  }
}

function canPurchase(session: Session, item: Item, time: number) {
  return Number(item.remainingCount) > 0 && sessionPhase(session, time) === 'active'
}

function purchaseLabel(session: Session, item: Item) {
  if (pendingOrders.value[item.id]) return submittingItemId.value === String(item.id) ? '查询中…' : '查询订单'
  if (submittingItemId.value === String(item.id)) return '提交中...'
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return '未开始'
    case 'ended': return '已结束'
    case 'active': return Number(item.remainingCount) > 0 ? '立即秒杀' : '已售罄'
    default: return '暂不可参与'
  }
}

function readPendingOrders(key: string | null): Record<string, string> {
  if (!key) return {}
  try {
    return JSON.parse(sessionStorage.getItem(key) || '{}') || {}
  } catch {
    return {}
  }
}

function savePendingOrder(key: string | null, itemId: string, orderNo: string) {
  const orders = key ? { ...readPendingOrders(key), [itemId]: orderNo } : { ...pendingOrders.value, [itemId]: orderNo }
  if (key) sessionStorage.setItem(key, JSON.stringify(orders))
  if (active && key === pendingStorageKey.value) pendingOrders.value = orders
}

function requestId(owner: string | null, itemId: string | number, address: any) {
  const key = `seckill-request:${owner || ''}:${itemId}`
  const signature = JSON.stringify([itemId, address.id, address.receiverName, address.receiverPhone,
    address.province, address.city, address.district, address.detail])
  const saved = sessionStorage.getItem(key)
  if (saved) {
    try {
      const parsed = JSON.parse(saved)
      if (parsed.signature === signature) return { key, id: parsed.id as string }
    } catch {
      sessionStorage.removeItem(key)
    }
  }

  const id = typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `sk-${Date.now()}-${Math.random().toString(36).slice(2)}`
  sessionStorage.setItem(key, JSON.stringify({ signature, id }))
  return { key, id }
}

async function placeOrder(item: Item, session: Session) {
  const itemId = String(item.id)
  if (submittingItemId.value !== null) return
  const pendingOrder = pendingOrders.value[itemId]
  if (pendingOrder) return resumeOrder(itemId, pendingOrder)
  now.value = Date.now()
  if (!canPurchase(session, item, now.value)) return
  const token = auth.token
  if (!token) {
    await router.push({ path: '/login', query: { returnTo: route.fullPath } })
    return
  }

  const owner = accountKey.value
  const pendingKey = pendingStorageKey.value
  submittingItemId.value = itemId
  actionMessage.value = ''
  needsAddress.value = false
  try {
    const addressResponse: any = await api.get('/users/addresses')
    if (!active || auth.token !== token) return
    if (addressResponse.code !== 200) throw new Error(addressResponse.message || '收货地址加载失败')
    const addresses = addressResponse.data || []
    const address = addresses.find((row: any) => row.isDefault) || addresses[0]
    if (!address) {
      needsAddress.value = true
      actionMessage.value = '参加秒杀前请先添加收货地址。'
      return
    }

    const receiverAddress = [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
    if (!canPurchase(session, item, Date.now())) {
      actionMessage.value = '当前场次已无法下单。'
      return
    }
    const request = requestId(owner, item.id, address)
    const response: any = await api.post('/seckill/order', {
      itemId: item.id,
      clientRequestId: request.id,
      receiverName: address.receiverName,
      receiverPhone: address.receiverPhone,
      receiverAddress
    })
    if (response.code !== 200 || !response.data) {
      if (response.code >= 400 && response.code < 500) sessionStorage.removeItem(request.key)
      throw new Error(response.message || '秒杀失败，请重试')
    }

    const orderNo = String(response.data)
    if (pendingKey || (active && auth.token === token)) {
      savePendingOrder(pendingKey, itemId, orderNo)
      sessionStorage.removeItem(request.key)
    }
    if (active && auth.token === token) {
      await lookupOrder(itemId, orderNo, token, pendingKey)
    }
  } catch (error) {
    if (active && auth.token === token) actionMessage.value = error instanceof Error ? error.message : '秒杀失败，请重试'
  } finally {
    submittingItemId.value = null
  }
}

async function resumeOrder(itemId: string, orderNo: string) {
  const token = auth.token
  if (!token || submittingItemId.value !== null) return
  submittingItemId.value = itemId
  actionMessage.value = ''
  needsAddress.value = false
  try {
    await lookupOrder(itemId, orderNo, token, pendingStorageKey.value)
  } finally {
    submittingItemId.value = null
  }
}

async function lookupOrder(itemId: string, orderNo: string, token: string, key: string | null) {
  const controller = new AbortController()
  orderLookup = controller
  const timeout = setTimeout(() => controller.abort(), 8000)
  try {
    const encodedOrderNo = encodeURIComponent(orderNo)
    for (let attempt = 0; attempt < 10 && !controller.signal.aborted; attempt += 1) {
      const response = await api.get<{ code: number; data?: { orderNo: string } }>(
        `/orders/no/${encodedOrderNo}`, undefined, { signal: controller.signal }
      )
      if (controller.signal.aborted || !active || auth.token !== token) return
      if (response.code === 200 && response.data?.orderNo === orderNo) {
        const failure = await router.push(`/payment/${encodedOrderNo}`)
        if (failure || router.currentRoute.value.params.orderNo !== orderNo) break
        const orders = key ? readPendingOrders(key) : { ...pendingOrders.value }
        delete orders[itemId]
        if (key) sessionStorage.setItem(key, JSON.stringify(orders))
        if (active && auth.token === token) pendingOrders.value = orders
        return
      }
      await new Promise(resolve => setTimeout(resolve, 500))
    }
  } catch {
    // The order was accepted. Keep the order number when querying or navigation fails.
  } finally {
    clearTimeout(timeout)
    orderLookup = undefined
  }
  if (active && auth.token === token) actionMessage.value = '秒杀订单已受理，请继续查询订单。'
}

</script>
