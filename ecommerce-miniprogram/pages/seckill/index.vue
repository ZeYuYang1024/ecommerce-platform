<template>
  <view class="page">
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
      <button v-if="!targetUnavailable" size="mini" @click="loadSessions">重试</button>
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
        <button class="purchase-button" :disabled="submittingItemId !== null || !canPurchase(s, item, now)" @click="placeOrder(item, s)">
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
  </view>
</template>

<script setup>
import { ref, onUnmounted } from 'vue'
import { onHide, onLoad, onUnload } from '@dcloudio/uni-app'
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
const now = ref(Date.now())
const sessionPageSize = 10
const itemPageSize = 20
let loadVersion = 0
let pageVersion = 0
let countdownTimer

onLoad(options => {
  if (options?.sessionId && options?.itemId) {
    target.value = { sessionId: options.sessionId, itemId: options.itemId }
  }
  countdownTimer = setInterval(() => { now.value = Date.now() }, 1000)
  void loadSessions()
})

function invalidateOrderLookup() {
  pageVersion++
}

onHide(invalidateOrderLookup)
onUnload(invalidateOrderLookup)
onUnmounted(() => {
  loadVersion++
  clearInterval(countdownTimer)
})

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

async function loadSessions() {
  const version = ++loadVersion
  loading.value = true
  loadError.value = ''
  targetUnavailable.value = false
  sessions.value = []
  itemsBySession.value = {}
  itemPages.value = {}
  try {
    if (target.value) {
      const { sessionId, itemId } = target.value
      const result = await request({
        url: `/api/v1/seckill/sessions/${encodeURIComponent(sessionId)}/items/${encodeURIComponent(itemId)}`
      })
      if (version !== loadVersion) return
      if (result.code !== 200 || !result.data?.session || !result.data?.item) {
        targetUnavailable.value = [95010001, 95010002].includes(result.code)
        throw new Error(result.message || '秒杀商品加载失败')
      }
      const { session, item } = result.data
      itemsBySession.value[session.id] = [item]
      sessions.value = [session]
      return
    }

    const result = await request({
      url: `/api/v1/seckill/sessions?page=${sessionPage.value}&size=${sessionPageSize}&activeOnly=${activeOnly.value}`
    })
    if (version !== loadVersion) return
    if (result.code !== 200) throw new Error(result.message || '秒杀场次加载失败')
    const records = result.data?.records || []
    sessionPages.value = Math.ceil(Number(result.data?.total || 0) / sessionPageSize)
    if (sessionPage.value > Math.max(1, sessionPages.value)) {
      sessionPage.value = Math.max(1, sessionPages.value)
      return loadSessions()
    }
    sessions.value = records
    for (const session of records) void loadItems(session.id)
  } catch (error) {
    if (version === loadVersion) loadError.value = error.message || '秒杀场次加载失败'
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

async function loadItems(sessionId) {
  const version = loadVersion
  itemPages.value[sessionId] ??= { page: 0, hasMore: true, loading: false, error: '' }
  const state = itemPages.value[sessionId]
  if (state.loading || !state.hasMore) return
  const page = state.page + 1
  state.loading = true
  state.error = ''
  try {
    const result = await request({
      url: `/api/v1/seckill/items?sessionId=${encodeURIComponent(sessionId)}&page=${page}&size=${itemPageSize}`
    })
    if (version !== loadVersion) return
    if (result.code !== 200) throw new Error(result.message || '秒杀商品加载失败')
    const records = result.data?.records || []
    itemsBySession.value[sessionId] = [...(itemsBySession.value[sessionId] || []), ...records]
    state.page = page
    state.hasMore = page * itemPageSize < Number(result.data?.total || 0)
  } catch (error) {
    if (version === loadVersion) state.error = error.message || '秒杀商品加载失败'
  } finally {
    if (version === loadVersion) state.loading = false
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
  switch (sessionPhase(session, now.value)) {
    case 'upcoming': return '未开始'
    case 'ended': return '已结束'
    case 'active': return Number(item.remainingCount) > 0 ? '立即秒杀' : '已售罄'
    default: return '暂不可参与'
  }
}

function progress(item) { return `${((item.stockCount - item.remainingCount) / item.stockCount * 100).toFixed(0)}%` }

function requestId(item, address) {
  const signature = [item.id, address.id, address.receiverName, address.receiverPhone,
    address.province, address.city, address.district, address.detail].join('|')
  const owner = auth.userInfo?.userId ?? auth.userInfo?.username ?? auth.token
  const storageKey = `pending-seckill-order:${encodeURIComponent(String(owner))}:${encodeURIComponent(String(item.id))}`
  const saved = uni.getStorageSync(storageKey)
  if (saved?.signature === signature && saved?.id) return { id: saved.id, storageKey }

  const legacyStorageKey = 'pending-seckill-order'
  const legacy = uni.getStorageSync(legacyStorageKey)
  if (legacy?.signature === signature && legacy?.id) {
    uni.setStorageSync(storageKey, legacy)
    uni.removeStorageSync(legacyStorageKey)
    return { id: legacy.id, storageKey }
  }

  const id = [Date.now(), Math.random(), Math.random()]
    .map(value => value.toString(36).replace('.', '')).join('-')
  uni.setStorageSync(storageKey, { signature, id })
  return { id, storageKey }
}

async function placeOrder(item, session) {
  now.value = Date.now()
  if (submittingItemId.value !== null || !canPurchase(session, item, now.value)) return
  if (!auth.isLogin) {
    uni.navigateTo({ url: '/pages/login/index' })
    return
  }
  const token = auth.token
  const version = pageVersion
  submittingItemId.value = item.id
  try {
    const addressResult = await request({ url: '/api/v1/users/addresses' })
    if (auth.token !== token || version !== pageVersion) return
    if (addressResult.code !== 200) {
      uni.showToast({ title: addressResult.message || '收货地址加载失败，请重试', icon: 'none' })
      return
    }
    const addresses = addressResult.data || []
    if (!addresses.length) {
      uni.showModal({
        title: '需要收货地址',
        content: '请先添加收货地址，再参加秒杀。',
        success: ({ confirm }) => {
          if (confirm && version === pageVersion && token === auth.token) {
            uni.navigateTo({ url: '/pages/address/index' })
          }
        }
      })
      return
    }
    const address = addresses.find(row => row.isDefault === 1) || addresses[0]
    now.value = Date.now()
    if (!canPurchase(session, item, now.value)) {
      uni.showToast({ title: '当前场次已无法下单', icon: 'none' })
      return
    }
    const pendingRequest = requestId(item, address)
    const result = await request({
      url: '/api/v1/seckill/order',
      method: 'POST',
      data: {
        itemId: item.id,
        clientRequestId: pendingRequest.id,
        receiverName: address.receiverName,
        receiverPhone: address.receiverPhone,
        receiverAddress: [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
      }
    })
    if (auth.token !== token) return
    if (result.code === 200 && result.data) uni.removeStorageSync(pendingRequest.storageKey)
    if (version !== pageVersion) return
    if (result.code !== 200 || !result.data) {
      uni.showToast({ title: result.message || '秒杀失败，请重试', icon: 'none' })
      return
    }
    uni.showToast({ title: '抢购成功，订单生成中', icon: 'success' })
    await waitForOrder(result.data, token, version)
  } finally {
    submittingItemId.value = null
  }
}

async function waitForOrder(orderNo, token, version) {
  const canContinue = () => auth.token === token && version === pageVersion
  for (let attempt = 0; attempt < 10 && canContinue(); attempt += 1) {
    const result = await request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo)}` })
    if (!canContinue()) return
    if (result.code === 200 && result.data?.orderNo) {
      uni.navigateTo({ url: `/pages/payment/index?orderNo=${encodeURIComponent(orderNo)}` })
      return
    }
    await new Promise(resolve => setTimeout(resolve, 500))
  }
  if (canContinue()) uni.navigateTo({ url: '/pages/order/list' })
}

</script>

<style scoped>
.page { padding: 24rpx; }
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
