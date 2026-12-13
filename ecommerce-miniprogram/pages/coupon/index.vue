<template>
  <view class="page">
    <view class="tabs">
      <view :class="['tab', tab === 0 ? 'active' : '']" @click="tab = 0">可领取</view>
      <view :class="['tab', tab === 1 ? 'active' : '']" @click="tab = 1">我的券</view>
    </view>

    <view v-if="pendingClaims.size" class="claim-state">
      <text role="status">领取结果待确认</text>
      <button class="state-action" :disabled="claiming !== null || checkingClaims" @click="retryClaimResults">
        {{ checkingClaims ? '查询中…' : '查询领取结果' }}
      </button>
    </view>

    <view v-if="tab === 0">
      <view v-for="t in activeList.rows" :key="t.id" class="coupon-card">
        <view class="card-left">
          <text class="amount">{{ discountText(t) }}</text>
          <text class="condition">{{ conditionText(t) }}</text>
        </view>
        <view class="card-right">
          <text class="name">{{ t.name }}</text>
          <text class="valid">有效期至 {{ t.endTime ? t.endTime.substring(0, 10) : '' }}</text>
          <button class="btn-claim" :disabled="t.claimLimitReached || hasPendingClaim(t.id) || claiming !== null || checkingClaims" @click="claim(t.id)">
            {{ hasPendingClaim(t.id) ? '待确认' : t.claimLimitReached ? '已达领取上限' : claiming === t.id ? '领取中…' : '立即领取' }}
          </button>
        </view>
      </view>
    </view>

    <view v-else>
      <view v-for="c in activeList.rows" :key="c.userCouponId" class="coupon-card" :class="{ used: c.status !== 0 }">
        <view class="card-left">
          <text class="amount">{{ discountText(c) }}</text>
        </view>
        <view class="card-right">
          <text class="name">{{ c.name }}</text>
          <text :class="['status', c.status === 0 ? 'active' : '']">{{ ['可使用','已使用','已过期','不可使用'][c.status] || '' }}</text>
        </view>
      </view>
    </view>
    <view v-if="tab === 1 && !auth.isLogin" class="list-state">
      <text>登录后查看优惠券</text>
      <button class="state-action" @click="goLogin">立即登录</button>
    </view>
    <view v-else-if="activeList.loading" class="list-state">正在加载优惠券…</view>
    <view v-else-if="activeList.failure" class="list-state">
      <text role="alert">{{ activeList.failure.message }}</text>
      <button class="state-action" @click="retryList">重试</button>
    </view>
    <view v-else-if="activeList.page && !activeList.rows.length" class="list-state">
      {{ tab === 0 ? '暂无可领取的优惠券' : '暂无优惠券' }}
    </view>
  </view>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { onHide, onShow, onReachBottom, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const tab = ref(0)
const claiming = ref(null)
const pendingClaims = reactive(new Map())
const checkingClaims = ref(false)
const lists = reactive([createList(), createList()])
const activeList = computed(() => lists[tab.value])
const size = 20
let sessionVersion = 0
let visible = false
let ownedFirstPage

function createList() {
  return { rows: [], page: 0, total: 0, loading: false, failure: null, requestId: 0 }
}

async function load(kind, page = 1) {
  const token = auth.token
  if (kind === 1 && !token) return
  const list = lists[kind]
  const session = sessionVersion
  const requestId = ++list.requestId
  const isCurrent = () => session === sessionVersion && requestId === list.requestId
  const route = kind === 0 ? (token ? 'available/me' : 'available') : 'mine'
  list.loading = true
  list.failure = null
  try {
    const res = await request({ url: `/api/v1/coupons/${route}?page=${page}&size=${size}`, auth: Boolean(token) })
    if (!isCurrent()) return
    if (token && res.code === 401) {
      auth.logout()
      return
    }
    if (res.code !== 200) throw new Error(res.message || '优惠券加载失败')
    const rows = res.data?.records
    if (!Array.isArray(rows)) throw new Error('优惠券加载失败')
    list.rows = page === 1 ? rows : [...list.rows, ...rows]
    list.page = page
    list.total = Number(res.data?.total || 0)
    if (kind === 1 && page === 1) reconcileClaims(rows)
    return rows
  } catch (error) {
    if (isCurrent()) list.failure = { page, message: error?.message || '优惠券加载失败' }
  } finally {
    if (isCurrent()) list.loading = false
  }
}

function loadOwnedFirstPage(reuseInFlight = true) {
  const session = sessionVersion
  if (reuseInFlight && ownedFirstPage?.session === session) return ownedFirstPage.promise
  const promise = load(1).finally(() => {
    if (ownedFirstPage?.promise === promise) ownedFirstPage = null
  })
  ownedFirstPage = { session, promise }
  return promise
}

function refreshLists(reuseOwnedRequest = true) {
  return Promise.all([load(0), loadOwnedFirstPage(reuseOwnedRequest)])
}

function retryList() {
  const page = activeList.value.failure?.page
  if (tab.value === 1 && page === 1) return loadOwnedFirstPage()
  if (page) return load(tab.value, page)
}

function retryClaimResults() {
  if (claiming.value === null && !checkingClaims.value && pendingClaims.size) return checkClaimResults()
}

function couponIdsForTemplate(coupons, templateId) {
  return coupons.filter(coupon => String(coupon.id) === String(templateId) && coupon.userCouponId != null)
    .map(coupon => String(coupon.userCouponId))
}

function hasPendingClaim(templateId) {
  return pendingClaims.has(String(templateId))
}

function reconcileClaims(ownedCoupons) {
  let found = false
  for (const [templateId, previousIds] of pendingClaims) {
    if (couponIdsForTemplate(ownedCoupons, templateId).some(id => !previousIds.has(id))) {
      pendingClaims.delete(templateId)
      found = true
    }
  }
  if (found && visible) {
    tab.value = 1
    uni.showToast({ title: '已查到新优惠券', icon: 'success' })
  }
}

async function checkClaimResults() {
  const session = sessionVersion
  checkingClaims.value = true
  try {
    // Supersede any owned-coupon read started before the POST settled.
    await refreshLists(false)
  } finally {
    if (session === sessionVersion) checkingClaims.value = false
  }
}

onShow(() => {
  visible = true
  return refreshLists()
})
onHide(() => { visible = false })
onUnload(() => {
  visible = false
  sessionVersion++
})
onReachBottom(() => {
  const list = activeList.value
  if (list.page && !list.loading && !list.failure && list.rows.length < list.total) {
    return load(tab.value, list.page + 1)
  }
})

watch(() => auth.token, () => {
  sessionVersion++
  lists[0] = createList()
  lists[1] = createList()
  claiming.value = null
  pendingClaims.clear()
  checkingClaims.value = false
  if (visible) void refreshLists()
}, { flush: 'sync' })

function discountText(c) {
  if (c.type === 'FLAT') return `¥${c.discountAmount}`
  if (c.type === 'DISCOUNT') return `${Number((c.discountRate * 10).toFixed(2))}折`
  return `¥${c.discountAmount}`
}
function conditionText(t) { return t.minAmount > 0 ? `满${t.minAmount}可用` : '无门槛' }
function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

async function claim(templateId) {
  if (!auth.isLogin) { goLogin(); return }
  if (!visible || claiming.value !== null || checkingClaims.value || hasPendingClaim(templateId) ||
    lists[0].rows.find(template => String(template.id) === String(templateId))?.claimLimitReached) return
  const session = sessionVersion
  claiming.value = templateId
  try {
    const ownedCoupons = await loadOwnedFirstPage()
    if (session !== sessionVersion || !visible) return
    if (!ownedCoupons) {
      uni.showToast({ title: '我的券加载失败，请重试领取', icon: 'none' })
      return
    }
    const previousIds = new Set(couponIdsForTemplate(ownedCoupons, templateId))
    const res = await request({ url: `/api/v1/coupons/claim?templateId=${encodeURIComponent(templateId)}`, method: 'POST' })
      .catch(() => ({ code: -1 }))
    if (session !== sessionVersion) return
    if (res.code === 200) {
      if (visible) uni.showToast({ title: '领取成功', icon: 'success' })
      tab.value = 1
      await refreshLists(false)
    } else if (res.code === -1 || res.code === 408 || res.code === 499 || (res.code >= 500 && res.code < 600)) {
      pendingClaims.set(String(templateId), previousIds)
      await checkClaimResults()
    } else {
      if (res.code >= 70010001 && res.code <= 70010005) void load(0)
      if (visible) uni.showToast({ title: res.message || '领取失败', icon: 'none' })
    }
  } finally {
    if (session === sessionVersion) claiming.value = null
  }
}
</script>

<style scoped>
.page { padding: 24rpx; }
.tabs { display: flex; margin-bottom: 24rpx; background: #fff; border-radius: 16rpx; overflow: hidden; }
.tab { flex: 1; text-align: center; padding: 20rpx; font-size: 28rpx; color: #6B7280; }
.tab.active { color: #F59E0B; font-weight: 600; border-bottom: 4rpx solid #F59E0B; }
.coupon-card { display: flex; background: #fff; border-radius: 20rpx; overflow: hidden; margin-bottom: 16rpx; }
.coupon-card.used { opacity: 0.5; }
.card-left { width: 200rpx; background: linear-gradient(135deg, #FEF3C7, #FDE68A); padding: 24rpx; display: flex; flex-direction: column; align-items: center; justify-content: center; }
.amount { font-size: 40rpx; font-weight: bold; color: #D97706; }
.condition { font-size: 22rpx; color: #92400E; margin-top: 4rpx; }
.card-right { flex: 1; padding: 24rpx; }
.name { font-size: 28rpx; display: block; margin-bottom: 8rpx; }
.valid { font-size: 22rpx; color: #9CA3AF; display: block; }
.status { font-size: 22rpx; color: #9CA3AF; }
.status.active { color: #10B981; }
.btn-claim { margin-top: 12rpx; height: 56rpx; line-height: 56rpx; background: #F59E0B; color: #fff; border-radius: 28rpx; font-size: 24rpx; border: none; padding: 0 24rpx; }
.list-state { text-align: center; padding: 64rpx 0; color: #6B7280; }
.claim-state { text-align: center; margin-bottom: 24rpx; color: #6B7280; }
.state-action { margin: 16rpx auto 0; width: 220rpx; font-size: 26rpx; color: #78350F; background: #FDEBC7; }
</style>
