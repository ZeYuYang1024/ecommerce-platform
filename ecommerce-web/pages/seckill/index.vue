<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">限时秒杀</h1>

    <div v-if="Object.keys(unconfirmedRequests).length" class="mb-6 space-y-2 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm">
      <div v-for="(pending, itemId) in unconfirmedRequests" :key="itemId" class="flex flex-wrap items-center gap-3">
        <span>{{ pending.name || `商品 ${itemId}` }}的秒杀提交待确认</span>
        <button type="button" class="text-amber-700" :disabled="submittingItemId !== null"
          @click="recoverRequest(String(itemId))">查询提交结果</button>
        <template v-if="unreservedRequests[itemId]?.id === pending.id">
          <span>暂未查到预留或订单，可能是暂时缺货，原请求仍可能成功。可稍后再查。</span>
          <button type="button" class="text-amber-700" :disabled="submittingItemId !== null"
            @click="endRequestCheck(String(itemId))">结束核对</button>
        </template>
        <template v-if="retryableRequests[itemId]">
          <span class="break-all">原收货信息：{{ receiverText(retryableRequests[itemId]) }}</span>
          <button type="button" class="text-amber-700" :disabled="submittingItemId !== null"
            @click="recoverRequest(String(itemId), true)">重试原请求</button>
        </template>
      </div>
    </div>

    <div v-if="Object.keys(pendingOrders).length" class="mb-6 space-y-2 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm">
      <div v-for="(orderNo, itemId) in pendingOrders" :key="itemId" class="flex flex-wrap items-center justify-between gap-2">
        <span class="text-amber-900">秒杀已受理，订单号 {{ orderNo }}</span>
        <button type="button" class="font-medium text-amber-700 disabled:opacity-60"
          :disabled="submittingItemId !== null" @click="resumeOrder(String(itemId), orderNo)">
          {{ submittingItemId === itemId ? '查询中…' : '继续查询订单' }}
        </button>
      </div>
    </div>

    <div v-if="!auth.isLoggedIn" class="text-center py-16">
      <p class="text-gray-500">请先登录后查看秒杀活动</p>
      <NuxtLink :to="loginDestination" class="mt-2 inline-block text-amber-700">去登录</NuxtLink>
    </div>

    <div v-else-if="loading" class="text-center py-8 text-gray-400">加载中...</div>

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
            :disabled="submittingItemId !== null || (!pendingOrders[item.id] && !pendingRequests[item.id] && !canPurchase(s, item, now))"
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
    <NuxtLink v-if="addressAction" to="/checkout" class="mb-4 block text-center text-sm text-amber-700">
      前往结算页{{ addressAction }}收货地址
    </NuxtLink>
    <Pagination v-if="auth.isLoggedIn" v-model:page="page" v-model:size="size" :total="total" @change="fetchData" />
  </div>
</template>

<script setup lang="ts">
import { parsePlatformTime } from '~/utils/platformTime'

type Session = { id: string | number; name: string; startTime: string; endTime: string; status: number }
type Item = { id: string | number; remainingCount: number | string }
type SeckillItem = Item & { name: string; seckillPrice: number; originalPrice: number }
type StockCheck = { version: number; pending: boolean; remainingCount: Item['remainingCount'] }
type ItemPage = {
  records: SeckillItem[]; page: number; total: number; hasMore: boolean; loading: boolean; error: string
  stockChecks: Record<string, StockCheck>
}
type OrderPayload = { itemId: string | number; receiverName: string; receiverPhone: string; receiverAddress: string }
type Address = {
  isDefault?: number; receiverName: string; receiverPhone: string
  province?: string | null; city?: string | null; district?: string | null; detail: string
}
type PendingRequest = { id: string; sessionId?: string; payload?: OrderPayload; signature?: string; name?: string }
type RequestStatus = { code: number; message?: string; data?: { orderNo: unknown; reserved: unknown; canRetry: unknown } }

const auth = useAuthStore()
const api = useApi()
const router = useRouter()
const route = useRoute()
const loginDestination = computed(() => ({ path: '/login', query: { returnTo: route.fullPath } }))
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
const addressAction = ref<'添加' | '修改' | null>(null)
const pendingOrders = ref<Record<string, string>>({})
const pendingRequests = ref<Record<string, PendingRequest>>({})
const unconfirmedRequests = computed(() => Object.fromEntries(
  Object.entries(pendingRequests.value).filter(([itemId]) => !pendingOrders.value[itemId])
))
const unreservedRequests = ref<Record<string, { owner: string; id: string }>>({})
const retryableRequests = ref<Record<string, OrderPayload>>({})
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
let orderAction: AbortController | undefined
let countdownTimer: ReturnType<typeof setInterval> | undefined
let sessionRequestVersion = 0
let stockVersion = 0
const itemPageSize = 20
const listRequestTimeout = 5000
const orderRequestTimeout = 5000
const stockInsufficient = 95010003

onMounted(() => {
  watch([() => auth.token, pendingStorageKey], () => {
    orderAction?.abort()
    orderAction = undefined
    submittingItemId.value = null
    actionMessage.value = ''
    addressAction.value = null
    pendingOrders.value = readPendingOrders(pendingStorageKey.value)
    refreshPendingRequests()
    retryableRequests.value = {}
    unreservedRequests.value = {}
  }, { immediate: true, flush: 'sync' })
  watch(() => auth.token, token => {
    sessionRequestVersion++
    sessions.value = []
    itemsBySession.value = {}
    sessionError.value = ''
    page.value = 1
    total.value = 0
    loading.value = !!token
    if (token) void fetchData()
  }, { immediate: true, flush: 'sync' })
  countdownTimer = setInterval(() => { now.value = Date.now() }, 1000)
})

onBeforeUnmount(() => {
  sessionRequestVersion++
  orderAction?.abort()
  if (countdownTimer) clearInterval(countdownTimer)
})

async function fetchData() {
  if (!auth.isLoggedIn) return
  const version = ++sessionRequestVersion
  loading.value = true
  sessionError.value = ''
  itemsBySession.value = {}
  try {
    const result = await api.get<{ code: number; message?: string; data?: { records: Session[]; total: number } }>(
      '/seckill/sessions', { page: page.value, size: size.value },
      { cache: 'no-store', signal: AbortSignal.timeout(listRequestTimeout) })
    if (version !== sessionRequestVersion) return
    if (result?.code !== 200 || !Array.isArray(result.data?.records) || result.data.records.some(row => row?.id == null)) {
      throw new Error(result?.message || '秒杀场次加载失败')
    }
    sessions.value = result.data.records
    total.value = result.data.total || 0
    for (const session of sessions.value) void loadItems(session.id)
  } catch (error) {
    if (version === sessionRequestVersion) {
      sessionError.value = listError(error, '秒杀场次')
    }
  } finally {
    if (version === sessionRequestVersion) loading.value = false
  }
}

function listError(error: unknown, label: string) {
  if (error instanceof Error && error.name === 'TimeoutError') return `${label}加载超时`
  return error instanceof Error && error.message || `${label}加载失败`
}

async function fetchItems(sessionId: Session['id'], page: number, size: number) {
  const result = await api.get<{ code: number; message?: string; data?: { records: SeckillItem[]; total: number } }>(
    '/seckill/items', { sessionId, page, size }, { cache: 'no-store', signal: AbortSignal.timeout(listRequestTimeout) })
  if (result?.code !== 200 || !Array.isArray(result.data?.records) || result.data.records.some(row => row?.id == null)) {
    throw new Error(result?.message || '秒杀商品加载失败')
  }
  return { records: result.data.records, total: Number(result.data.total) }
}

function uniqueItems(records: SeckillItem[]) {
  return [...new Map(records.map(item => [String(item.id), item])).values()]
}

async function loadItems(sessionId: Session['id']) {
  if (!auth.isLoggedIn) return
  const version = sessionRequestVersion
  itemsBySession.value[sessionId] ??= {
    records: [], page: 0, total: 0, hasMore: true, loading: false, error: '', stockChecks: {},
  }
  const state = itemsBySession.value[sessionId]
  if (state.loading || !state.hasMore) return
  const stockAtStart = stockVersion
  const nextPage = state.page + 1
  state.loading = true
  state.error = ''
  try {
    const next = await fetchItems(sessionId, nextPage, itemPageSize)
    if (version !== sessionRequestVersion) return
    let records = uniqueItems([...state.records, ...next.records])
    let total = next.total
    const loadedSize = nextPage * itemPageSize
    // New items sort first. A shifted boundary can hide items before the page just fetched.
    if (state.page && (total !== state.total || records.length < state.records.length + next.records.length)) {
      const refreshed = await fetchItems(sessionId, 1, loadedSize)
      if (version !== sessionRequestVersion) return
      records = uniqueItems(refreshed.records)
      total = refreshed.total
    }
    if (records.length !== Math.min(loadedSize, total)) throw new Error('秒杀商品列表已变化，请重试')
    // A rebuilt page may contain stock from before a concurrent rejection or detail check.
    for (const item of records) {
      const check = state.stockChecks[item.id]
      if (check && (check.pending || check.version > stockAtStart)) item.remainingCount = check.remainingCount
    }
    state.records = records
    state.total = total
    state.page = nextPage
    state.hasMore = records.length < total
  } catch (error) {
    if (version === sessionRequestVersion) {
      state.error = listError(error, '秒杀商品')
    }
  } finally {
    if (version === sessionRequestVersion) state.loading = false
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
  if (pendingRequests.value[item.id]) return '查询提交结果'
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return '未开始'
    case 'ended': return '已结束'
    case 'active': return Number(item.remainingCount) > 0 ? '立即秒杀' : '已售罄'
    default: return '暂不可参与'
  }
}

function isSeckillOrderNo(value: unknown): value is string {
  return typeof value === 'string' && /^SK[A-Za-z0-9_-]+$/.test(value)
}

function readPendingOrders(key: string | null): Record<string, string> {
  if (!key) return {}
  try {
    const orders: Record<string, unknown> = JSON.parse(sessionStorage.getItem(key) || '{}')
    return Object.fromEntries(Object.entries(orders).filter(
      (entry): entry is [string, string] => isSeckillOrderNo(entry[1])
    ))
  } catch {
    return {}
  }
}

function savePendingOrder(key: string, itemId: string, orderNo: string) {
  const orders = { ...readPendingOrders(key), [itemId]: orderNo }
  sessionStorage.setItem(key, JSON.stringify(orders))
  pendingOrders.value = orders
}

function removePendingOrder(key: string, itemId: string, orderNo: string) {
  const orders = readPendingOrders(key)
  if (orders[itemId] === orderNo) {
    delete orders[itemId]
    sessionStorage.setItem(key, JSON.stringify(orders))
  }
  return orders
}

function requestPrefix(owner: string) { return `seckill-request:${owner}:` }

function readPendingRequest(key: string): PendingRequest | null {
  try {
    return JSON.parse(sessionStorage.getItem(key) || 'null')
  } catch {
    return null
  }
}

function refreshPendingRequests() {
  const owner = accountKey.value
  const requests: Record<string, PendingRequest> = {}
  if (owner) {
    const prefix = requestPrefix(owner)
    for (let index = 0; index < sessionStorage.length; index++) {
      const key = sessionStorage.key(index)
      if (!key?.startsWith(prefix)) continue
      const itemId = key.slice(prefix.length)
      if (!/^\d+$/.test(itemId)) continue
      const pending = readPendingRequest(key)
      if (pending?.id && /^[a-z0-9_-]{1,48}$/.test(pending.id)) requests[itemId] = pending
    }
  }
  pendingRequests.value = requests
}

function originalPayload(itemId: string, pending: PendingRequest): OrderPayload | undefined {
  if (pending.payload) return String(pending.payload.itemId) === itemId ? pending.payload : undefined
  try {
    const [savedItem, , receiverName, receiverPhone, province, city, district, detail] = JSON.parse(pending.signature || 'null')
    if (String(savedItem) !== itemId || !receiverName || !receiverPhone) return
    return { itemId, receiverName, receiverPhone, receiverAddress: [province, city, district, detail].filter(Boolean).join('') }
  } catch { return undefined }
}

function startOrderAction(itemId: string) {
  const action = new AbortController()
  orderAction = action
  submittingItemId.value = itemId
  actionMessage.value = ''
  addressAction.value = null
  return action
}

function isCurrentOrderAction(action: AbortController) {
  return orderAction === action && !action.signal.aborted
}

function finishOrderAction(action: AbortController) {
  if (isCurrentOrderAction(action)) {
    orderAction = undefined
    submittingItemId.value = null
  }
}

function orderRequestSignal(action: AbortController, timeout = orderRequestTimeout) {
  return AbortSignal.any([action.signal, AbortSignal.timeout(timeout)])
}

async function refreshRejectedItemStock(itemId: string, sessionId?: string) {
  // Older saved requests predate sessionId.
  sessionId ??= Object.keys(itemsBySession.value).find(id =>
    itemsBySession.value[id].records.some(item => String(item.id) === itemId))
  if (!sessionId) return
  const state = itemsBySession.value[sessionId]
  if (!state) return
  const version = ++stockVersion
  state.stockChecks[itemId] = { version, pending: true, remainingCount: 0 }
  const item = state.records.find(record => String(record.id) === itemId)
  if (item) item.remainingCount = 0
  const result = await api.get<{ code: number; data?: { item: Item } }>(
    `/seckill/sessions/${encodeURIComponent(sessionId)}/items/${encodeURIComponent(itemId)}`,
    undefined, { cache: 'no-store', signal: AbortSignal.timeout(orderRequestTimeout) }
  ).catch(() => null)
  if (state !== itemsBySession.value[sessionId] || state.stockChecks[itemId].version !== version) return
  const fresh = result?.code === 200 ? result.data?.item : undefined
  const remainingCount = fresh && String(fresh.id) === itemId && /^\d+$/.test(String(fresh.remainingCount))
    ? fresh.remainingCount : 0
  state.stockChecks[itemId] = { version: ++stockVersion, pending: false, remainingCount }
  const current = state.records.find(record => String(record.id) === itemId)
  if (current) current.remainingCount = remainingCount
}

async function submitRequest(owner: string, pending: PendingRequest, payload: OrderPayload, action: AbortController) {
  const itemId = String(payload.itemId)
  const storageKey = `${requestPrefix(owner)}${itemId}`
  const pendingKey = `seckill-orders:${owner}`
  const signal = orderRequestSignal(action)
  const response = await api.post<{ code: number; data?: unknown; message?: string }>('/seckill/order', {
    ...payload, clientRequestId: pending.id
  }, { signal }).catch((error: Error & { status?: number; body?: { code?: number } }) => {
    if (signal.reason?.name === 'TimeoutError') throw new Error('秒杀提交超时，请查询原请求')
    if (isCurrentOrderAction(action) && error.status === 400 && error.body?.code === 400) {
      if (readPendingRequest(storageKey)?.id === pending.id) sessionStorage.removeItem(storageKey)
      refreshPendingRequests()
    }
    throw error
  })
  if (!isCurrentOrderAction(action)) return
  if (response?.code !== 200) {
    if (response && [95010001, 95010002, stockInsufficient, 95010004, 95010005, 95010006, 95010007, 95010009].includes(response.code)) {
      if (readPendingRequest(storageKey)?.id === pending.id) sessionStorage.removeItem(storageKey)
      refreshPendingRequests()
      if (response.code === stockInsufficient) void refreshRejectedItemStock(itemId, pending.sessionId)
    }
    throw new Error(response?.message || '秒杀提交结果未确认，请查询原请求')
  }
  const orderNo = response.data
  if (!isSeckillOrderNo(orderNo)) throw new Error('秒杀提交结果未确认，请查询原请求')
  savePendingOrder(pendingKey, itemId, orderNo)
  await lookupOrder(itemId, orderNo, owner, action)
}

async function defaultReceiver(action: AbortController) {
  const response = await api.get<{ code: number; message?: string; data?: Address[] }>(
    '/users/addresses', undefined, { cache: 'no-store', signal: orderRequestSignal(action) })
  if (response?.code !== 200 || !Array.isArray(response.data)) throw new Error(response?.message || '收货地址加载失败')
  const address = response.data.find(row => row.isDefault) || response.data[0]
  if (!address) return
  return {
    receiverName: address.receiverName,
    receiverPhone: address.receiverPhone,
    receiverAddress: [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
  }
}

function receiverError({ receiverName, receiverPhone, receiverAddress }: Omit<OrderPayload, 'itemId'>) {
  if (!receiverName?.trim() || receiverName.length > 64) return '收货人不能为空且不能超过 64 个字符'
  if (!receiverPhone?.trim() || !/^[0-9+() -]{6,20}$/.test(receiverPhone)) {
    return '收货电话应为 6 至 20 位，仅支持数字、加号、括号、空格和短横线'
  }
  if (!receiverAddress.trim() || receiverAddress.length > 256) return '完整收货地址不能为空且不能超过 256 个字符'
  return ''
}

function receiverText(payload: OrderPayload) {
  return `${payload.receiverName} ${payload.receiverPhone} ${payload.receiverAddress}`
}

function endRequestCheck(itemId: string) {
  const review = unreservedRequests.value[itemId]
  if (!review || submittingItemId.value !== null || review.owner !== accountKey.value
    || review.id !== unconfirmedRequests.value[itemId]?.id) return
  if (!window.confirm('原秒杀请求仍可能成功。结束核对只会移除本页记录，不会取消订单，请在我的订单中核对。确定结束核对吗？')) return
  const key = `${requestPrefix(review.owner)}${itemId}`
  if (review.owner !== accountKey.value) return
  pendingOrders.value = readPendingOrders(pendingStorageKey.value)
  if (!pendingOrders.value[itemId] && readPendingRequest(key)?.id === review.id) {
    sessionStorage.removeItem(key)
    actionMessage.value = '已结束核对，请留意我的订单。'
  } else {
    actionMessage.value = '秒杀请求已变化，请重新查询。'
  }
  delete unreservedRequests.value[itemId]
  refreshPendingRequests()
}

async function recoverRequest(itemId: string, retry = false) {
  const pending = pendingRequests.value[itemId]
  const owner = accountKey.value
  if (!pending || !owner || submittingItemId.value !== null) return
  const action = startOrderAction(itemId)
  const pendingKey = `seckill-orders:${owner}`
  delete retryableRequests.value[itemId]
  delete unreservedRequests.value[itemId]
  try {
    const response = await api.get<RequestStatus>(`/seckill/order-requests/${encodeURIComponent(pending.id)}`, { itemId }, {
      cache: 'no-store', signal: orderRequestSignal(action)
    })
    if (!isCurrentOrderAction(action)) return
    if (response?.code !== 200) throw new Error(response?.message || '暂时无法确认秒杀请求')
    const status = response.data
    if (!status || !isSeckillOrderNo(status.orderNo) || typeof status.reserved !== 'boolean'
      || typeof status.canRetry !== 'boolean' || (status.reserved && status.canRetry)) {
      actionMessage.value = '秒杀请求状态异常，请重新查询原请求。'
      return
    }
    const order = status.reserved ? null : await api.get<{ code: number; data?: { orderNo: string } }>(
      `/orders/no/${encodeURIComponent(status.orderNo)}`, undefined, { cache: 'no-store', signal: orderRequestSignal(action) }
    )
    if (!isCurrentOrderAction(action)) return
    if (owner !== accountKey.value || readPendingRequest(`${requestPrefix(owner)}${itemId}`)?.id !== pending.id) {
      refreshPendingRequests()
      actionMessage.value = '秒杀请求已变化，请重新查询。'
      return
    }
    if (status.reserved || (order?.code === 200 && order.data?.orderNo === status.orderNo)) {
      savePendingOrder(pendingKey, itemId, status.orderNo)
      await lookupOrder(itemId, status.orderNo, owner, action)
      return
    }
    if (order?.code !== 40010001) throw new Error('暂时无法确认秒杀订单')
    pendingOrders.value = removePendingOrder(pendingKey, itemId, status.orderNo)
    const payload = originalPayload(itemId, pending)
    if (status.canRetry !== true || !payload) {
      if (!status.canRetry) unreservedRequests.value[itemId] = { owner, id: pending.id }
      actionMessage.value = '暂未查到订单，当前无法重试原请求。'
    } else if (retry) {
      const current = await defaultReceiver(action)
      if (!isCurrentOrderAction(action)) return
      const changed = !current || current.receiverName !== payload.receiverName
        || current.receiverPhone !== payload.receiverPhone || current.receiverAddress !== payload.receiverAddress
      if (changed && !window.confirm(`当前默认收货信息已变更或删除，仍要使用以下原收货信息重试吗？\n${receiverText(payload)}`)) {
        retryableRequests.value[itemId] = payload
        actionMessage.value = '已取消重试，未重新提交秒杀请求。'
        return
      }
      await submitRequest(owner, pending, payload, action)
    } else {
      retryableRequests.value[itemId] = payload
      actionMessage.value = '暂未查到受理记录，可以重试原请求。'
    }
  } catch (error) {
    if (isCurrentOrderAction(action)) {
      const acceptedOrder = pendingOrders.value[itemId]
      if (acceptedOrder) {
        await lookupOrder(itemId, acceptedOrder, owner, action)
      } else {
        actionMessage.value = error instanceof Error && error.name !== 'TimeoutError' ? error.message : '查询失败，请重试'
      }
    }
  } finally {
    finishOrderAction(action)
  }
}

async function placeOrder(item: SeckillItem, session: Session) {
  const itemId = String(item.id)
  if (submittingItemId.value !== null) return
  const pendingOrder = pendingOrders.value[itemId]
  if (pendingOrder) return resumeOrder(itemId, pendingOrder)
  if (pendingRequests.value[itemId]) return recoverRequest(itemId)
  now.value = Date.now()
  if (!canPurchase(session, item, now.value)) return
  if (!auth.isLoggedIn) {
    await router.push(loginDestination.value)
    return
  }

  const owner = accountKey.value
  if (!owner) return
  const action = startOrderAction(itemId)
  try {
    const receiver = await defaultReceiver(action)
    if (!isCurrentOrderAction(action)) return
    if (!receiver) {
      addressAction.value = '添加'
      actionMessage.value = '参加秒杀前请先添加收货地址。'
      return
    }
    const invalidReceiver = receiverError(receiver)
    if (invalidReceiver) {
      addressAction.value = '修改'
      actionMessage.value = invalidReceiver
      return
    }

    if (!canPurchase(session, item, Date.now())) {
      actionMessage.value = '当前场次已无法下单。'
      return
    }
    const payload = { itemId: item.id, ...receiver }
    const id = typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID() : `sk-${Date.now()}-${Math.random().toString(36).slice(2)}`
    const pending = { id, sessionId: String(session.id), payload, name: item.name }
    sessionStorage.setItem(`${requestPrefix(owner)}${itemId}`, JSON.stringify(pending))
    refreshPendingRequests()
    await submitRequest(owner, pending, payload, action)
  } catch (error) {
    if (isCurrentOrderAction(action)) {
      actionMessage.value = error instanceof Error && error.name !== 'TimeoutError' ? error.message : '收货地址加载失败，请重试'
    }
  } finally {
    finishOrderAction(action)
  }
}

async function resumeOrder(itemId: string, orderNo: string) {
  const owner = accountKey.value
  if (!owner || submittingItemId.value !== null) return
  if (pendingRequests.value[itemId]) return recoverRequest(itemId)
  const action = startOrderAction(itemId)
  try {
    await lookupOrder(itemId, orderNo, owner, action)
  } finally {
    finishOrderAction(action)
  }
}

async function lookupOrder(itemId: string, orderNo: string, owner: string, action: AbortController) {
  const signal = orderRequestSignal(action, 8000)
  const key = `seckill-orders:${owner}`
  const token = auth.token
  const requestId = pendingRequests.value[itemId]?.id
  try {
    const encodedOrderNo = encodeURIComponent(orderNo)
    for (let attempt = 0; attempt < 10 && !signal.aborted; attempt += 1) {
      const response = await api.get<{ code: number; data?: { orderNo: string } }>(
        `/orders/no/${encodedOrderNo}`, undefined, { cache: 'no-store', signal }
      )
      if (signal.aborted || !isCurrentOrderAction(action)) break
      if (response.code === 200 && response.data?.orderNo === orderNo) {
        const requestKey = `${requestPrefix(owner)}${itemId}`
        const failure = await router.push(`/payment/${encodedOrderNo}`)
        if (failure || router.currentRoute.value.params.orderNo !== orderNo) break
        if (auth.token !== token || accountKey.value !== owner) return
        const orders = removePendingOrder(key, itemId, orderNo)
        if (requestId && readPendingRequest(requestKey)?.id === requestId) sessionStorage.removeItem(requestKey)
        if (isCurrentOrderAction(action)) {
          pendingOrders.value = orders
          refreshPendingRequests()
        }
        return
      }
      await new Promise(resolve => setTimeout(resolve, 500))
    }
  } catch {
    // The order was accepted. Keep the order number when querying or navigation fails.
  }
  if (isCurrentOrderAction(action)) actionMessage.value = '秒杀订单已受理，请继续查询订单。'
}

</script>
