<template>
  <view class="page">
    <view v-if="!auth.isLogin" class="empty">
      <text>登录后查看秒杀活动</text>
      <button size="mini" @click="goLogin">去登录</button>
    </view>
    <template v-else>
      <view v-for="(pending, itemId) in pendingRequests" :key="itemId" class="pending-request">
        <text>{{ pending.name || `商品 ${itemId}` }}的秒杀提交待确认</text>
        <button size="mini" :disabled="submittingItemId !== null" @click="recoverRequest(itemId)">
          {{ pending.orderNo ? '继续查询订单' : '查询提交结果' }}
        </button>
        <template v-if="!pending.orderNo && retryableRequests[itemId] === pending.id">
          <text class="original-recipient">重试将使用原收货信息，之后的地址修改不会生效。{{ originalRecipient(itemId, pending) }}</text>
          <button size="mini" :disabled="submittingItemId !== null" @click="recoverRequest(itemId, true)">重试原请求</button>
        </template>
        <button v-if="finishableRequests[itemId]?.id === pending.id" size="mini"
          :disabled="submittingItemId !== null" @click="finishRequest(itemId)">结束核对</button>
      </view>
      <text v-if="recoveryMessage" class="empty recovery-message">{{ recoveryMessage }}</text>
      <view class="session-filters">
        <button v-if="target" size="mini" @click="browseSessions(true)">查看秒杀场次</button>
        <template v-else>
          <button size="mini" :disabled="activeOnly" @click="browseSessions(true)">进行中</button>
          <button size="mini" :disabled="!activeOnly" @click="browseSessions(false)">全部场次</button>
        </template>
      </view>
      <view v-if="loading" class="empty">加载中…</view>
      <view v-else-if="loadError" class="empty">
        <text>{{ loadError }}</text>
        <button v-if="!targetUnavailable" size="mini" @click="loadSessions()">重试</button>
      </view>
      <view v-else-if="!sessions.length" class="empty">{{ activeOnly ? '暂无进行中的秒杀活动' : '暂无秒杀活动' }}</view>
      <view v-for="s in sessions" :key="s.id" class="session">
        <view class="session-header">
          <text class="session-title">{{ s.name }}</text>
          <text class="countdown">{{ sessionTiming(s) }}</text>
        </view>
        <view v-for="item in itemsBySession[s.id]" :key="item.id" class="seckill-card">
          <view class="card-left">
            <text class="price">¥{{ item.seckillPrice }}</text>
            <text class="original">¥{{ item.originalPrice }}</text>
          </view>
          <view class="card-mid">
            <text class="name">{{ item.name }}</text>
            <view class="progress-bar">
              <view class="progress-fill" :style="{width: progress(item)}"></view>
            </view>
            <text class="stock">剩余 {{ item.remainingCount }} 件</text>
          </view>
          <button class="purchase-button" :disabled="submittingItemId !== null || (!pendingRequests[item.id] && !canPurchase(s, item, now))" @click="placeOrder(item, s)">
            {{ purchaseLabel(s, item) }}
          </button>
        </view>
        <view v-if="!target" class="item-pagination">
          <text v-if="itemPages[s.id]?.error">{{ itemPages[s.id].error }}</text>
          <button v-if="itemPages[s.id]?.error || itemPages[s.id]?.hasMore" size="mini"
            :loading="itemPages[s.id]?.loading" :disabled="itemPages[s.id]?.loading" @click="loadItems(s.id)">
            {{ itemPages[s.id]?.error ? '重试' : '加载更多商品' }}
          </button>
          <text v-else-if="itemPages[s.id]?.loading">商品加载中…</text>
          <text v-else-if="!itemsBySession[s.id]?.length">暂无秒杀商品</text>
        </view>
      </view>
      <view v-if="!target && sessionPages > 1" class="session-pagination">
        <button size="mini" :disabled="loading || sessionPage <= 1" @click="changeSessionPage(-1)">上一页</button>
        <text>{{ sessionPage }} / {{ sessionPages }}</text>
        <button size="mini" :disabled="loading || sessionPage >= sessionPages" @click="changeSessionPage(1)">下一页</button>
      </view>
    </template>
  </view>
</template>

<script setup>
import { ref, onUnmounted, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { useAuthStore } from '@/stores/auth'
import { request } from '@/utils/api'
import { parsePlatformTime } from '@/utils/platformTime'

const auth = useAuthStore()
const sessions = ref([])
const itemsBySession = ref({})
const itemPages = ref({})
const activeOnly = ref(true)
const sessionPage = ref(1)
const sessionPages = ref(0)
const loading = ref(true)
const loadError = ref('')
const target = ref(null)
const targetUnavailable = ref(false)
const submittingItemId = ref(null)
const pendingRequests = ref({})
const retryableRequests = ref({})
const finishableRequests = ref({})
const recoveryMessage = ref('')
const now = ref(Date.now())
const sessionRefreshInterval = 15000
const sessionPageSize = 10
const itemPageSize = 20
let loadVersion = 0
let stockVersion = 0
const stockChecks = new WeakMap()
let pageVersion = 0
let countdownTimer
let refreshingSessions = false
let sessionsCheckedAt = 0
let visible = false

onLoad(options => {
  if (options?.sessionId && options?.itemId) {
    target.value = { sessionId: options.sessionId, itemId: options.itemId }
  }
})

function invalidateOrderLookup() {
  pageVersion++
  submittingItemId.value = null
  finishableRequests.value = {}
}

function leavePage() {
  visible = false
  loadVersion++
  clearInterval(countdownTimer)
  invalidateOrderLookup()
}

onHide(leavePage)
onUnload(leavePage)
onUnmounted(leavePage)
onShow(() => {
  visible = true
  now.value = Date.now()
  clearInterval(countdownTimer)
  countdownTimer = setInterval(tick, 1000)
  refreshPendingRequests()
  void loadSessions()
})
watch([() => auth.token, () => auth.userInfo], () => {
  invalidateOrderLookup()
  retryableRequests.value = {}
  recoveryMessage.value = ''
  refreshPendingRequests()
}, { flush: 'sync' })
watch(() => auth.token, () => {
  if (visible) void loadSessions()
}, { flush: 'sync' })

function tick() {
  now.value = Date.now()
  if (!visible || !auth.isLogin || loading.value || refreshingSessions || loadError.value || submittingItemId.value !== null) return
  const sessionChanged = sessions.value.some(session =>
    sessionPhase(session, sessionsCheckedAt) !== sessionPhase(session, now.value))
  const shouldPoll = (!target.value && activeOnly.value)
    || sessions.value.some(session => sessionPhase(session, now.value) === 'active')
  if (sessionChanged || (shouldPoll && now.value - sessionsCheckedAt >= sessionRefreshInterval)) {
    void loadSessions({ background: true })
  }
}

function browseSessions(onlyActive) {
  target.value = null
  activeOnly.value = onlyActive
  sessionPage.value = 1
  sessionPages.value = 0
  void loadSessions()
}

function changeSessionPage(delta) {
  const page = sessionPage.value + delta
  if (loading.value || page < 1 || page > sessionPages.value) return
  sessionPage.value = page
  void loadSessions()
}

async function loadSessions({ background = false, page = sessionPage.value } = {}) {
  const version = background ? loadVersion : ++loadVersion
  const buyerVersion = pageVersion
  const stock = stockVersion
  const canApplyRefresh = () => version === loadVersion && buyerVersion === pageVersion
    && stock === stockVersion && submittingItemId.value === null
  sessionsCheckedAt = Date.now()
  refreshingSessions = background
  if (!background) {
    loading.value = true
    loadError.value = ''
    targetUnavailable.value = false
    sessions.value = []
    itemsBySession.value = {}
    itemPages.value = {}
  }
  try {
    if (!auth.isLogin) return
    if (target.value) {
      const { sessionId, itemId } = target.value
      const result = await readItemDetail(sessionId, itemId)
      if (background ? !canApplyRefresh() : version !== loadVersion) return
      if (result.code !== 200 || !result.data?.session || !result.data?.item) {
        const unavailable = [95010001, 95010002].includes(result.code)
        if (background && !unavailable) return
        targetUnavailable.value = unavailable
        itemsBySession.value = {}
        sessions.value = []
        loadError.value = result.message || '秒杀商品加载失败'
        return
      }
      const { session, item } = result.data
      itemsBySession.value = { [session.id]: [item] }
      sessions.value = [session]
      return
    }

    const result = await request({
      url: `/api/v1/seckill/sessions?page=${page}&size=${sessionPageSize}&activeOnly=${activeOnly.value}`
    })
    if (background ? !canApplyRefresh() : version !== loadVersion) return
    if (result.code !== 200) throw new Error(result.message || '秒杀场次加载失败')
    const records = result.data?.records || []
    const pages = Math.ceil(Number(result.data?.total || 0) / sessionPageSize)
    const lastPage = Math.max(1, pages)
    if (page > lastPage) return await loadSessions({ background, page: lastPage })
    sessionPage.value = page
    sessionPages.value = pages
    if (background) {
      const sessionIds = new Set(records.map(session => String(session.id)))
      for (const id of Object.keys(itemPages.value)) {
        if (sessionIds.has(id)) continue
        delete itemPages.value[id]
        delete itemsBySession.value[id]
      }
    }
    sessions.value = records
    const itemRefreshes = []
    for (const session of records) {
      const state = itemPages.value[session.id]
      if (!state || !state.page) void loadItems(session.id)
      else if (background && sessionPhase(session, now.value) === 'active') {
        itemRefreshes.push(refreshItems(session.id, state, canApplyRefresh))
      }
    }
    if (background) await Promise.all(itemRefreshes)
  } catch (error) {
    if (!background && version === loadVersion) loadError.value = error.message || '秒杀场次加载失败'
  } finally {
    if (version === loadVersion) {
      refreshingSessions = false
      loading.value = false
    }
  }
}

async function requestItemPage(sessionId, page) {
  const result = await request({ url: `/api/v1/seckill/items?sessionId=${encodeURIComponent(sessionId)}&page=${page}&size=${itemPageSize}` })
  const { records, total } = result.data || {}
  if (result.code !== 200 || !Array.isArray(records) || !records.every(item => item?.id != null)
    || total == null || !Number.isSafeInteger(Number(total)) || Number(total) < records.length) {
    throw new Error(result.message || '秒杀商品加载失败')
  }
  return { records, total: Number(total) }
}

function readLoadedPages(sessionId, count) {
  return Promise.all(Array.from({ length: count }, (_, index) =>
    requestItemPage(sessionId, index + 1).catch(() => null)))
}

function mergeItems(cards, records, replace, stock) {
  const existing = new Map(cards.map(item => [String(item.id), item]))
  const merged = replace ? new Map() : new Map(existing)
  for (const fresh of records) {
    const id = String(fresh.id)
    const item = merged.get(id) || existing.get(id)
    if (item && (stockChecks.get(item) ?? 0) <= stock) {
      // A newer list response supersedes any outstanding detail check for this card.
      stockChecks.delete(item)
      Object.assign(item, fresh, {
        stockCount: fresh.stockCount ?? item.stockCount,
        remainingCount: fresh.remainingCount ?? item.remainingCount
      })
    }
    merged.set(id, item || fresh)
  }
  cards.splice(0, cards.length, ...merged.values())
}

function applyItemPages(cards, state, page, pages, stock) {
  const total = pages[0]?.total
  const records = pages.flatMap(part => part?.records || [])
  const replace = pages.length === page
  // Only an unshifted append can count existing cards toward the expected number of items.
  const ids = new Set(records.map(item => String(item.id)))
  const complete = pages.every(part => part && part.total === total)
    && ids.size === records.length
    && ids.size + (replace ? 0 : cards.length) === Math.min(page * itemPageSize, total)
  mergeItems(cards, records, replace && complete, stock)
  if (!complete) {
    state.retryPage = page
    state.hasMore = true
    state.error = '商品列表未完整更新，请重试'
    return
  }
  state.total = total
  state.page = Math.min(page, Math.max(1, Math.ceil(total / itemPageSize)))
  state.hasMore = state.page * itemPageSize < total
  if (state.retryPage || !state.hasMore) state.error = ''
  state.retryPage = null
}

async function refreshItems(sessionId, state, canApplyRefresh) {
  const { page, retryPage } = state
  const count = retryPage || page
  const pages = await readLoadedPages(sessionId, count)
  if (!canApplyRefresh() || itemPages.value[sessionId] !== state || state.loading
    || state.page !== page || state.retryPage !== retryPage) return
  applyItemPages(itemsBySession.value[sessionId], state, count, pages, stockVersion)
}

async function loadItems(sessionId) {
  const version = loadVersion
  const stock = stockVersion
  itemPages.value[sessionId] ??= { page: 0, retryPage: null, hasMore: true, loading: false, error: '' }
  const state = itemPages.value[sessionId]
  if (state.loading || !state.hasMore) return
  const page = state.retryPage || state.page + 1
  state.loading = true
  state.error = ''
  const isCurrent = () => version === loadVersion && itemPages.value[sessionId] === state
  try {
    const next = await requestItemPage(sessionId, page)
    if (!isCurrent()) return
    itemsBySession.value[sessionId] ??= []
    const cards = itemsBySession.value[sessionId]
    const ids = new Set(cards.map(item => String(item.id)))
    // Rebuild the full range after a partial merge or a shift across page boundaries.
    const reloadPrevious = page > 1 && (state.retryPage !== null || next.total !== state.total
      || next.records.some(item => ids.has(String(item.id))))
    const previous = reloadPrevious ? await readLoadedPages(sessionId, page - 1) : []
    if (!isCurrent()) return
    applyItemPages(cards, state, page, [...previous, next], stock)
  } catch (error) {
    if (isCurrent()) state.error = error.message || '秒杀商品加载失败'
  } finally {
    if (isCurrent()) state.loading = false
  }
}

function countdown(diff) {
  const h = Math.floor(diff / 3600000), m = Math.floor((diff % 3600000) / 60000), s = Math.floor((diff % 60000) / 1000)
  return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

function sessionPhase(session, time) {
  const start = parsePlatformTime(session.startTime)
  const end = parsePlatformTime(session.endTime)
  if (Number(session.status) === 2 || time > end) return 'ended'
  if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return 'unavailable'
  return time < start ? 'upcoming' : 'active'
}

function sessionTiming(session) {
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return `距开始 ${countdown(parsePlatformTime(session.startTime) - now.value)}`
    case 'active': return `距结束 ${countdown(parsePlatformTime(session.endTime) - now.value)}`
    case 'ended': return '已结束'
    default: return '场次时间不可用'
  }
}

function canPurchase(session, item, time) {
  return Number(item.remainingCount) > 0 && sessionPhase(session, time) === 'active'
}

function purchaseLabel(session, item) {
  if (submittingItemId.value === item.id) return '提交中…'
  if (pendingRequests.value[item.id]) return '查询提交结果'
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return '未开始'
    case 'ended': return '已结束'
    case 'active': return Number(item.remainingCount) > 0 ? '立即秒杀' : '已售罄'
    default: return '暂不可参与'
  }
}

function progress(item) {
  const stock = Number(item.stockCount)
  const remaining = Number(item.remainingCount)
  if (!Number.isFinite(stock) || stock <= 0 || !Number.isFinite(remaining)) return '0%'
  return `${Math.min(100, Math.max(0, (stock - remaining) / stock * 100)).toFixed(0)}%`
}

function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

function requestPrefix() {
  if (!auth.isLogin) return ''
  const buyer = auth.userInfo?.userId ?? auth.userInfo?.username ?? auth.token
  return `pending-seckill-order:${encodeURIComponent(String(buyer))}:`
}

function seckillOrderNo(value) {
  const orderNo = typeof value === 'string' ? value.trim() : ''
  // Older clients could persist a stringified receipt instead of an order number.
  return orderNo === '[object Object]' ? '' : orderNo
}

function readPendingRequest(key) {
  const pending = uni.getStorageSync(key)
  if (!pending?.orderNo) return pending
  const orderNo = seckillOrderNo(pending.orderNo)
  return orderNo === pending.orderNo ? pending : { ...pending, orderNo }
}

function refreshPendingRequests() {
  const prefix = requestPrefix()
  const requests = {}
  if (prefix) {
    for (const key of uni.getStorageInfoSync().keys || []) {
      if (!key.startsWith(prefix)) continue
      const itemId = key.slice(prefix.length)
      if (!/^\d+$/.test(itemId)) continue
      const pending = readPendingRequest(key)
      if (pending?.id && /^[a-z0-9_-]{1,48}$/.test(pending.id)) requests[itemId] = pending
    }
  }
  for (const [itemId, id] of Object.entries(retryableRequests.value)) {
    if (requests[itemId]?.id !== id || requests[itemId]?.orderNo) delete retryableRequests.value[itemId]
  }
  for (const [itemId, checked] of Object.entries(finishableRequests.value)) {
    if (requests[itemId]?.id !== checked.id || requests[itemId]?.orderNo) delete finishableRequests.value[itemId]
  }
  pendingRequests.value = requests
}

function originalPayload(itemId, pending) {
  if (pending.payload) return pending.payload
  const parts = pending.signature?.split('|')
  if (!parts || parts.length !== 8 || parts[0] !== String(itemId)) return
  const [, , receiverName, receiverPhone, ...address] = parts
  if (receiverName && receiverPhone) return { itemId, receiverName, receiverPhone, receiverAddress: address.join('') }
}

function originalRecipient(itemId, pending) {
  const payload = originalPayload(itemId, pending)
  return payload ? [payload.receiverName, payload.receiverPhone, payload.receiverAddress].join(' ') : ''
}

function readOrder(orderNo) {
  return request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo)}` })
}

function readRequestStatus(id, itemId) {
  return request({ url: `/api/v1/seckill/order-requests/${encodeURIComponent(id)}?itemId=${encodeURIComponent(itemId)}` })
}

function captureRequest(itemId) {
  const token = auth.token
  const prefix = requestPrefix()
  const version = pageVersion
  const key = `${prefix}${itemId}`
  const sameBuyer = () => auth.token === token && requestPrefix() === prefix
  const current = () => sameBuyer() && version === pageVersion
  const owns = pending => {
    const stored = readPendingRequest(key)
    return stored?.id === pending.id && stored.orderNo === pending.orderNo
      && (!stored.payload || String(stored.payload.itemId) === String(itemId))
  }
  return { key, itemId, current, sameBuyer, owns }
}

function readItemDetail(sessionId, itemId) {
  return request({ url: `/api/v1/seckill/sessions/${encodeURIComponent(sessionId)}/items/${encodeURIComponent(itemId)}` })
}

async function refreshSoldOutItem(itemId, sessionId, originalItem) {
  const matches = item => String(item.id) === String(itemId)
  sessionId ??= Object.keys(itemsBySession.value).find(id => itemsBySession.value[id].some(matches))
  const card = itemsBySession.value[sessionId]?.find(matches) || originalItem
  if (!card) return
  card.remainingCount = 0
  const stock = ++stockVersion
  stockChecks.set(card, stock)
  if (sessionId == null) return
  const version = loadVersion
  const buyerVersion = pageVersion
  let result
  try {
    result = await readItemDetail(sessionId, itemId)
  } catch {
    return
  }
  if (version !== loadVersion || buyerVersion !== pageVersion || stockChecks.get(card) !== stock || result?.code !== 200) return
  const { session, item } = result.data || {}
  if (String(session?.id) !== String(sessionId) || !item || !matches(item)) return
  const remaining = Number(item.remainingCount)
  if (Number.isSafeInteger(remaining) && remaining >= 0) card.remainingCount = remaining
}

async function submitPending(context, pending, payload, originalItem) {
  const { key, itemId, current, sameBuyer, owns } = context
  if (!current() || !owns(pending) || pending.orderNo || String(payload.itemId) !== String(itemId)) return
  const result = await request({ url: '/api/v1/seckill/order', method: 'POST', data: { ...payload, clientRequestId: pending.id } })
  // A late POST can settle its own saved request even after the page or buyer changes.
  if (!owns(pending)) return
  const syncPage = current() || (visible && sameBuyer())
  const orderNo = seckillOrderNo(result.data)
  if (result.code !== 200 || !orderNo) {
    const rejected = [400, 95010001, 95010002, 95010003, 95010004, 95010005, 95010006, 95010007, 95010009].includes(result.code)
    if (rejected) {
      uni.removeStorageSync(key)
      if (syncPage) {
        refreshPendingRequests()
        if (result.code === 95010003) void refreshSoldOutItem(itemId, pending.sessionId, originalItem)
      }
    }
    if (current()) {
      const fallback = result.code === 95010003 ? '秒杀库存不足' : '秒杀提交结果未确认，请查询原请求'
      recoveryMessage.value = result.uncertain || result.code === 200 ? fallback : result.message || fallback
    }
    return
  }
  const confirmed = { id: pending.id, name: pending.name || '', orderNo }
  uni.setStorageSync(key, confirmed)
  if (syncPage) refreshPendingRequests()
  if (current()) await waitForOrder(confirmed.orderNo, context, confirmed)
}

function finishRequest(itemId) {
  const checked = finishableRequests.value[itemId]
  if (!checked || submittingItemId.value !== null) return
  uni.showModal({
    title: '结束秒杀核对？',
    content: '暂未查到订单，可能只是临时缺货。结束核对将移除本机记录，不会取消订单，请留意我的订单。',
    confirmText: '结束核对',
    success: ({ confirm }) => {
      if (confirm && finishableRequests.value[itemId] === checked) {
        void recoverRequest(itemId, false, checked)
      }
    }
  })
}

async function recoverRequest(itemId, retry = false, finish = null) {
  const pending = pendingRequests.value[itemId]
  if (!pending || !auth.isLogin || submittingItemId.value !== null) return
  if (finish && pending.id !== finish.id) return
  const context = captureRequest(itemId)
  const { current, owns } = context
  const canRecover = () => current() && owns(pending)
  submittingItemId.value = itemId
  recoveryMessage.value = ''
  delete retryableRequests.value[itemId]
  delete finishableRequests.value[itemId]
  try {
    if (!canRecover()) return
    if (pending.orderNo) return await waitForOrder(pending.orderNo, context, pending)
    const response = await readRequestStatus(pending.id, itemId)
    if (!canRecover()) return
    if (response.code !== 200) throw new Error(response.message || '暂时无法确认秒杀请求')
    const status = response.data
    const orderNo = seckillOrderNo(status?.orderNo)
    if (!orderNo || typeof status.reserved !== 'boolean' || typeof status.canRetry !== 'boolean'
      || (status.reserved && status.canRetry) || (finish && orderNo !== finish.orderNo)) {
      throw new Error('暂时无法确认秒杀请求，请查询原请求')
    }
    if (status.reserved) return await waitForOrder(orderNo, context, pending)
    const order = await readOrder(orderNo)
    if (!canRecover()) return
    if (order.code === 200 && order.data?.orderNo === orderNo) {
      return await waitForOrder(orderNo, context, pending)
    }
    if (order.code !== 40010001) throw new Error('暂时无法确认秒杀订单')
    const payload = originalPayload(itemId, pending)
    if (!status.canRetry) {
      // Stock can recover. Only forget the request after an explicit confirmation and a fresh lookup.
      if (finish) {
        uni.removeStorageSync(context.key)
        recoveryMessage.value = '已结束核对，请留意我的订单。'
      } else {
        finishableRequests.value[itemId] = { id: pending.id, orderNo }
        recoveryMessage.value = '暂未查到订单，当前无法重试原请求。'
      }
    } else if (!payload || String(payload.itemId) !== String(itemId)) {
      recoveryMessage.value = '暂未查到订单，当前无法重试原请求。'
    } else if (retry) {
      await submitPending(context, pending, payload)
    } else {
      retryableRequests.value[itemId] = pending.id
      recoveryMessage.value = '暂未查到受理记录，可以重试原请求。'
    }
  } catch (error) {
    if (canRecover()) recoveryMessage.value = error.message || '查询失败，请重试'
  } finally {
    if (current()) {
      submittingItemId.value = null
      refreshPendingRequests()
    }
  }
}

function recipientError({ receiverName, receiverPhone, receiverAddress }) {
  if (!receiverName?.trim() || receiverName.length > 64) return '收货人姓名不能为空且不能超过 64 个字符。'
  if (!receiverPhone?.trim() || !/^[0-9+() -]{6,20}$/.test(receiverPhone)) {
    return '收货电话需为 6 至 20 个字符，仅支持数字、加号、英文括号、空格和短横线。'
  }
  if (!receiverAddress.trim() || receiverAddress.length > 256) {
    return '收货地址不能为空，省市区和详细地址合计不能超过 256 个字符。'
  }
  return ''
}

function promptAddressChange(title, content, confirmText, current) {
  uni.showModal({
    title, content, confirmText,
    success: ({ confirm }) => {
      if (confirm && current()) uni.navigateTo({ url: '/pages/address/index' })
    }
  })
}

async function placeOrder(item, session) {
  if (pendingRequests.value[item.id]) return recoverRequest(item.id)
  now.value = Date.now()
  if (submittingItemId.value !== null || !canPurchase(session, item, now.value)) return
  if (!auth.isLogin) {
    goLogin()
    return
  }
  const context = captureRequest(item.id)
  const { key, current } = context
  submittingItemId.value = item.id
  recoveryMessage.value = ''
  try {
    const addressResult = await request({ url: '/api/v1/users/addresses' })
    if (!current()) return
    if (addressResult.code !== 200) {
      uni.showToast({ title: addressResult.message || '收货地址加载失败，请重试', icon: 'none' })
      return
    }
    const addresses = addressResult.data || []
    if (!addresses.length) {
      promptAddressChange('需要收货地址', '请先添加收货地址，再参加秒杀。', '添加地址', current)
      return
    }
    const address = addresses.find(row => row.isDefault === 1) || addresses[0]
    now.value = Date.now()
    if (!canPurchase(session, item, now.value)) {
      uni.showToast({ title: '当前场次已无法下单', icon: 'none' })
      return
    }
    const payload = {
      itemId: item.id,
      receiverName: address.receiverName,
      receiverPhone: address.receiverPhone,
      receiverAddress: [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
    }
    if (uni.getStorageSync(key)?.id) return
    const legacyKey = 'pending-seckill-order'
    const legacy = uni.getStorageSync(legacyKey)
    const signature = [item.id, address.id, address.receiverName, address.receiverPhone,
      address.province, address.city, address.district, address.detail].join('|')
    if (legacy?.id && legacy.signature === signature) {
      uni.setStorageSync(key, { id: legacy.id, payload, sessionId: session.id, name: item.name || '' })
      uni.removeStorageSync(legacyKey)
      recoveryMessage.value = '找到上次秒杀请求，请先查询提交结果。'
      return
    }
    const message = recipientError(payload)
    if (message) {
      promptAddressChange('请修改收货地址', message, '修改地址', current)
      return
    }
    const id = [Date.now(), Math.random(), Math.random()]
      .map(value => value.toString(36).replace('.', '')).join('-')
    const pending = { id, payload, sessionId: session.id, name: item.name || '' }
    uni.setStorageSync(key, pending)
    refreshPendingRequests()
    await submitPending(context, pending, payload, item)
  } catch (error) {
    if (current()) recoveryMessage.value = error.message || '秒杀提交结果未确认'
  } finally {
    if (current()) {
      submittingItemId.value = null
      refreshPendingRequests()
    }
  }
}

async function waitForOrder(orderNo, context, pending) {
  const { key, current, owns } = context
  const canContinue = () => current() && owns(pending)
  for (let attempt = 0; attempt < 10 && canContinue(); attempt += 1) {
    const result = await readOrder(orderNo)
    if (!canContinue()) return
    if (result.code === 200 && result.data?.orderNo === orderNo) {
      const confirmed = { id: pending.id, name: pending.name || '', orderNo }
      if (!pending.orderNo) uni.setStorageSync(key, confirmed)
      uni.navigateTo({
        url: `/pages/payment/index?orderNo=${encodeURIComponent(orderNo)}`,
        success: () => {
          if (owns(confirmed)) uni.removeStorageSync(key)
        },
        fail: () => { if (current() && owns(confirmed)) recoveryMessage.value = '订单已生成，打开失败，请重试' }
      })
      return
    }
    if (result.code !== 40010001) {
      recoveryMessage.value = '暂时无法确认秒杀订单，请重试。'
      return
    }
    if (attempt < 9) await new Promise(resolve => setTimeout(resolve, 500))
  }
  if (canContinue()) recoveryMessage.value = '秒杀订单生成中，请稍后继续查询。'
}

</script>

<style scoped>
.page { padding: 24rpx; }
.pending-request { display: flex; flex-wrap: wrap; align-items: center; gap: 10rpx; margin-bottom: 16rpx; font-size: 26rpx; }
.pending-request button { margin: 0; }
.original-recipient { width: 100%; color: #92400E; word-break: break-all; }
.recovery-message { display: block; padding: 14rpx 0; }
.session-filters, .session-pagination, .item-pagination { display: flex; justify-content: center; align-items: center; gap: 16rpx; margin-bottom: 24rpx; }
.session-filters button, .session-pagination button, .item-pagination button { margin: 0; }
.session { margin-bottom: 32rpx; }
.session-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16rpx; }
.session-title { font-size: 34rpx; font-weight: bold; }
.countdown { font-size: 24rpx; color: #EF4444; background: #FEE2E2; padding: 6rpx 16rpx; border-radius: 20rpx; }
.seckill-card { display: flex; align-items: center; gap: 16rpx; background: #fff; border-radius: 20rpx; padding: 20rpx; margin-bottom: 12rpx; }
.card-left { text-align: center; min-width: 160rpx; }
.price { font-size: 40rpx; color: #EF4444; font-weight: bold; display: block; }
.original { font-size: 24rpx; color: #9CA3AF; text-decoration: line-through; }
.card-mid { flex: 1; }
.name { font-size: 28rpx; display: block; margin-bottom: 8rpx; }
.progress-bar { height: 8rpx; background: #F3F4F6; border-radius: 4rpx; margin-bottom: 4rpx; }
.progress-fill { height: 100%; background: #EF4444; border-radius: 4rpx; }
.stock { font-size: 22rpx; color: #9CA3AF; }
.purchase-button { margin: 0; padding: 0 20rpx; height: 64rpx; line-height: 64rpx; color: #fff; background: #EF4444; font-size: 24rpx; white-space: nowrap; }
.purchase-button[disabled] { opacity: .6; }
.empty { text-align: center; padding: 200rpx 0; color: #9CA3AF; }
</style>
