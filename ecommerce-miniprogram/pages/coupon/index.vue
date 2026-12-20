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
      <view v-for="record in pendingRecords" :key="record.id">
        <text>{{ record.name || '优惠券' }} #{{ record.templateId }}</text>
        <button class="state-action" :disabled="claiming !== null || checkingClaims" @click="endClaimCheck(record)">结束核对</button>
      </view>
    </view>

    <view v-for="c in couponCards" :key="c.key" class="coupon-card" :class="{ used: tab === 1 && c.status !== 0 }">
      <view v-if="c.display.discount || c.display.condition" class="card-left">
        <text v-if="c.display.discount" class="amount">{{ c.display.discount }}</text>
        <text v-if="c.display.condition" class="condition">{{ c.display.condition }}</text>
      </view>
      <view class="card-right">
        <text class="name">{{ c.display.name }}</text>
        <text v-if="c.display.scope" class="valid">{{ c.display.scope }}</text>
        <text class="valid">{{ c.display.validity }}</text>
        <button v-if="tab === 0" class="btn-claim" :disabled="c.expired || c.claimLimitReached || hasPendingClaim(c.id) || claiming !== null || checkingClaims" @click="claim(c.id)">
          {{ hasPendingClaim(c.id) ? '待确认' : c.expired ? '已过期' : c.claimLimitReached ? '已达领取上限' : claiming === c.id ? '领取中…' : '立即领取' }}
        </button>
        <text v-else :class="['status', c.status === 0 ? 'active' : '']">{{ ['可使用','已使用','已过期','不可使用'][c.status] || '' }}</text>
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
import { parsePlatformTime } from '@/utils/platformTime'
import { couponDisplay } from '@/utils/couponDisplay'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const tab = ref(0)
const claiming = ref(null)
const pendingClaims = reactive(new Map())
const pendingRecords = computed(() => Array.from(pendingClaims.values()))
const checkingClaims = ref(false)
const lists = reactive([createList(), createList()])
const activeList = computed(() => lists[tab.value])
const now = ref(Date.now())
const couponCards = computed(() => activeList.value.rows.map(coupon => {
  const expired = parsePlatformTime(coupon.endTime) <= now.value
  return {
    ...coupon,
    expired,
    status: expired && coupon.status === 0 ? 2 : coupon.status,
    key: tab.value === 0 ? `template-${coupon.id}` : `owned-${coupon.userCouponId}`,
    display: couponDisplay(coupon)
  }
}))
const size = 20
let sessionVersion = 0
let visible = false
let ownedFirstPage
let expiryTimer

function syncCouponExpiry() {
  clearTimeout(expiryTimer)
  if (!visible) return
  now.value = Date.now()
  let nextExpiry = Infinity
  for (const list of lists) {
    for (const coupon of list.rows) {
      const end = parsePlatformTime(coupon.endTime)
      if (end > now.value) nextExpiry = Math.min(nextExpiry, end)
    }
  }
  if (Number.isFinite(nextExpiry)) {
    expiryTimer = setTimeout(syncCouponExpiry, Math.min(nextExpiry - now.value, 2 ** 31 - 1))
  }
}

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
  const key = kind === 0 ? 'id' : 'userCouponId'
  let rebuilding = page > 1 && list.failure?.rebuilding === true
  list.loading = true
  list.failure = null
  try {
    let index = rebuilding ? 1 : page
    const rows = index === 1 ? [] : [...list.rows]
    const ids = new Set(rows.map(coupon => String(coupon[key])))
    let count = list.total
    while (index <= page) {
      const res = await request({ url: `/api/v1/coupons/${route}?page=${index}&size=${size}`, auth: Boolean(token) })
      if (!isCurrent()) return
      if (token && res.code === 401) {
        auth.logout()
        return
      }
      if (res.code !== 200) throw new Error(res.message || '优惠券加载失败')
      const records = res.data?.records
      if (!Array.isArray(records)) throw new Error('优惠券加载失败')
      const currentTotal = Number(res.data.total)
      if (index === 1) count = currentTotal
      rows.push(...records)
      for (const coupon of records) ids.add(String(coupon[key]))
      if (count !== currentTotal || ids.size !== rows.length || rows.length > count ||
          (!records.length && rows.length < count)) {
        if (rebuilding) throw new Error('优惠券列表已变化，请重试')
        rebuilding = true
        index = 1
        rows.length = 0
        ids.clear()
        continue
      }
      if (rows.length === count || index === page) break
      index++
    }
    list.rows = rows
    list.page = index
    list.total = count
    syncCouponExpiry()
  } catch (error) {
    if (isCurrent()) list.failure = { page, rebuilding, message: error?.message || '优惠券加载失败' }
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
  if (tab.value === 1 && page === 1) {
    if (canCheckClaims()) return checkClaimResults({ ownedOnly: true })
    return loadOwnedFirstPage()
  }
  if (page) return load(tab.value, page)
}

function canCheckClaims() {
  return claiming.value === null && !checkingClaims.value && pendingClaims.size > 0
}

function retryClaimResults() {
  if (canCheckClaims()) return checkClaimResults()
}

// A paginated list can omit both an older coupon and a newly issued one.
async function readOwnedSnapshot() {
  const session = sessionVersion
  const res = await request({ url: '/api/v1/coupons/mine/summaries', timeout: 8000 })
    .catch(() => null)
  if (session !== sessionVersion) return
  if (res?.code === 401) {
    auth.logout()
    return
  }
  if (res?.code !== 200 || !Array.isArray(res.data)) return
  if (res.data.some(coupon => coupon?.id == null || coupon.userCouponId == null)) return
  return res.data
}

function couponIdsForTemplate(coupons, templateId) {
  return coupons.filter(coupon => String(coupon.id) === String(templateId))
    .map(coupon => String(coupon.userCouponId))
}

function hasPendingClaim(templateId) {
  return pendingClaims.has(String(templateId))
}

function claimStorageKey() {
  const buyer = auth.userInfo?.userId
  return auth.isLogin && buyer != null && buyer !== '' ? `pending-coupon-claims:${buyer}` : ''
}

function readClaims(key) {
  return key ? uni.getStorageSync(key) || [] : []
}

function restoreClaims() {
  try {
    const saved = readClaims(claimStorageKey())
    pendingClaims.clear()
    for (const record of saved) pendingClaims.set(record.templateId, record)
  } catch {
    uni.showToast({ title: '领取记录读取失败，请重试', icon: 'none' })
  }
}

function saveClaim(key, record) {
  try {
    const saved = readClaims(key)
    const existing = saved.find(item => item.templateId === record.templateId)
    if (existing) {
      pendingClaims.set(existing.templateId, existing)
      return false
    }
    uni.setStorageSync(key, [...saved, record])
    pendingClaims.set(record.templateId, record)
    return true
  } catch {
    uni.showToast({ title: '无法保存领取记录，请重试', icon: 'none' })
    return false
  }
}

// Another page may have finished the check and started a new claim for this template.
function clearClaim(key, record) {
  try {
    const saved = readClaims(key)
    const remaining = saved.filter(item => item.templateId !== record.templateId || item.id !== record.id)
    if (remaining.length === saved.length) return false
    if (remaining.length) uni.setStorageSync(key, remaining)
    else uni.removeStorageSync(key)
    if (key === claimStorageKey() && pendingClaims.get(record.templateId)?.id === record.id) {
      pendingClaims.delete(record.templateId)
    }
    return true
  } catch {
    return false
  }
}

function endClaimCheck(record) {
  if (!visible || !canCheckClaims()) return
  const session = sessionVersion
  uni.showModal({
    title: '结束领取核对？',
    content: '原请求仍可能领取成功，再次领取可能消耗额外名额。请先查看我的券。',
    confirmText: '结束核对',
    success: ({ confirm }) => {
      if (!confirm || !visible || session !== sessionVersion || !canCheckClaims()) return
      if (!clearClaim(claimStorageKey(), record)) restoreClaims()
    }
  })
}

function reconcileClaims(ownedCoupons, records) {
  let found = false
  for (const record of records) {
    const previousIds = new Set(record.previousIds)
    if (couponIdsForTemplate(ownedCoupons, record.templateId).some(id => !previousIds.has(id))) {
      if (clearClaim(claimStorageKey(), record)) found = true
    }
  }
  if (found && visible) {
    tab.value = 1
    // A different device may have claimed the same template.
    uni.showToast({ title: '已查到新优惠券', icon: 'none' })
  }
}

async function checkClaimResults({ ownedOnly = false } = {}) {
  const session = sessionVersion
  const records = pendingRecords.value
  checkingClaims.value = true
  try {
    const [, snapshot] = await Promise.all([
      ownedOnly ? loadOwnedFirstPage(false) : refreshLists(false),
      readOwnedSnapshot()
    ])
    if (session !== sessionVersion) return
    if (snapshot) reconcileClaims(snapshot, records)
    // A late POST in another page may have settled one of these records.
    restoreClaims()
  } finally {
    if (session === sessionVersion) checkingClaims.value = false
  }
}

function refreshCoupons() {
  restoreClaims()
  if (canCheckClaims()) return checkClaimResults()
  return refreshLists()
}

onShow(() => {
  visible = true
  syncCouponExpiry()
  return refreshCoupons()
})
onHide(() => {
  visible = false
  clearTimeout(expiryTimer)
})
onUnload(() => {
  visible = false
  clearTimeout(expiryTimer)
  sessionVersion++
})
onReachBottom(() => {
  const list = activeList.value
  if (list.page && !list.loading && !list.failure && list.rows.length < list.total) {
    return load(tab.value, list.page + 1)
  }
})

watch(() => [auth.token, auth.userInfo?.userId], async () => {
  clearTimeout(expiryTimer)
  sessionVersion++
  lists[0] = createList()
  lists[1] = createList()
  claiming.value = null
  pendingClaims.clear()
  checkingClaims.value = false
  // saveSession assigns the token before the buyer profile.
  const session = sessionVersion
  await Promise.resolve()
  if (visible && session === sessionVersion) void refreshCoupons()
}, { flush: 'sync' })

function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

function claimBlocked(template) {
  now.value = Date.now()
  return template?.claimLimitReached || parsePlatformTime(template?.endTime) <= now.value
}

function isUncertain(code) {
  if (code === 200) return false
  return !Number.isSafeInteger(code) || code < 400 || code === 408 || code === 499 || (code >= 500 && code < 600)
}

async function claim(templateId) {
  if (!auth.isLogin) { goLogin(); return }
  if (!visible || claiming.value !== null || checkingClaims.value || hasPendingClaim(templateId)) return
  const key = claimStorageKey()
  if (!key) {
    uni.showToast({ title: '请重新登录后领取', icon: 'none' })
    return
  }
  const findTemplate = () => lists[0].rows.find(template => String(template.id) === String(templateId))
  const template = findTemplate()
  if (claimBlocked(template)) return
  const session = sessionVersion
  claiming.value = templateId
  try {
    const ownedCoupons = await readOwnedSnapshot()
    if (session !== sessionVersion || !visible) return
    if (!ownedCoupons) {
      uni.showToast({ title: '我的券加载失败，请重试领取', icon: 'none' })
      return
    }
    const current = findTemplate()
    if ((template && !current) || claimBlocked(current)) return
    const record = {
      id: `${Date.now()}-${Math.random()}`,
      templateId: String(templateId),
      name: current?.name,
      previousIds: couponIdsForTemplate(ownedCoupons, templateId)
    }
    if (!saveClaim(key, record)) {
      if (hasPendingClaim(templateId)) await checkClaimResults()
      return
    }
    const res = await request({
      url: `/api/v1/coupons/claim?templateId=${encodeURIComponent(templateId)}`,
      method: 'POST',
      requireBusinessCode: true
    }).catch(() => ({ code: -1 }))
    const uncertain = isUncertain(res.code)
    const settled = !uncertain && clearClaim(key, record)
    if (session !== sessionVersion) return
    if (res.code === 401) {
      auth.logout()
      return
    }
    if (!uncertain && !settled) {
      restoreClaims()
      return
    }
    if (res.code === 200) {
      if (visible) uni.showToast({ title: '领取成功', icon: 'success' })
      tab.value = 1
      await refreshLists(false)
    } else if (uncertain) {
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
.card-right { flex: 1; min-width: 0; overflow-wrap: anywhere; padding: 24rpx; }
.name { font-size: 28rpx; display: block; margin-bottom: 8rpx; }
.valid { font-size: 22rpx; color: #9CA3AF; display: block; }
.status { font-size: 22rpx; color: #9CA3AF; }
.status.active { color: #10B981; }
.btn-claim { margin-top: 12rpx; height: 56rpx; line-height: 56rpx; background: #F59E0B; color: #fff; border-radius: 28rpx; font-size: 24rpx; border: none; padding: 0 24rpx; }
.list-state { text-align: center; padding: 64rpx 0; color: #6B7280; }
.claim-state { text-align: center; margin-bottom: 24rpx; color: #6B7280; }
.state-action { margin: 16rpx auto 0; width: 220rpx; font-size: 26rpx; color: #78350F; background: #FDEBC7; }
</style>
