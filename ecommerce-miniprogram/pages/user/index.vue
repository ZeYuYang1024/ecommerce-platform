<template>
  <view class="page">
    <view class="header">
      <view class="avatar">U</view>
      <text class="nickname">{{ auth.isLogin ? (auth.userInfo && auth.userInfo.username) || '用户' : '未登录' }}</text>
      <button v-if="!auth.isLogin" class="btn-login" @click="login">登录</button>

      <view v-if="auth.isLogin" class="member-card">
        <text v-if="memberStatus === 'loading'" class="member-status">会员资料加载中…</text>
        <view v-else-if="memberStatus === 'error'" class="member-status">
          <text>会员资料加载失败</text>
          <button class="status-retry" size="mini" @click="fetchMember">重试</button>
        </view>
        <template v-else>
          <view class="member-row">
            <view class="member-level">
              <text class="level-icon">{{ levelIcon }}</text>
              <text class="level-name">{{ member.level ? member.level.name : '普通会员' }}</text>
            </view>
            <view class="member-points">
              <text class="points-num">{{ member.availablePoints }}</text>
              <text class="points-label">积分</text>
            </view>
          </view>
          <view v-if="showGrowth" class="growth-bar">
            <text class="growth-text">成长值 {{ member.growthValue }}/{{ member.nextLevelGrowth }}</text>
            <progress :percent="progressPercent" stroke-width="6" activeColor="#F59E0B" backgroundColor="#FDE68A" border-radius="4" />
          </view>
        </template>
      </view>
    </view>

    <view v-if="auth.isLogin" class="checkin-bar">
      <text v-if="checkInStatus === 'loading'">签到状态加载中…</text>
      <text v-else-if="checkInStatus === 'confirming'">正在确认签到结果…</text>
      <template v-else-if="checkInStatus === 'unconfirmed'">
        <text>签到结果待确认</text>
        <button class="status-retry" size="mini" @click="fetchCheckInStatus">重试查询签到状态</button>
      </template>
      <template v-else-if="checkInStatus === 'error'">
        <text>签到状态加载失败</text>
        <button class="status-retry" size="mini" @click="fetchCheckInStatus">重试</button>
      </template>
      <text v-else-if="checkedIn">今日已签到</text>
      <button v-else class="checkin-action" :disabled="checkInStatus === 'submitting'" @click="doCheckIn">
        {{ checkInStatus === 'submitting' ? '签到中…' : '每日签到领积分' }}
      </button>
    </view>

    <view class="order-bar">
      <text class="bar-title">我的订单</text>
      <view class="order-grid">
        <view v-for="o in orderLinks" :key="o.label" class="order-item" @click="goOrder(o.status)">
          <text class="order-icon">{{ o.icon }}</text>
          <text>{{ o.label }}</text>
        </view>
      </view>
    </view>

    <view class="menu">
      <view v-for="m in menus" :key="m.label" class="menu-item" @click="m.action">
        <text>{{ m.label }}</text>
        <text class="arrow">→</text>
      </view>
    </view>

    <view v-if="auth.isLogin" class="menu">
      <view class="menu-item" @click="auth.logout">
        <text class="logout">退出登录</text>
      </view>
    </view>
  </view>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import { useAuthStore } from '@/stores/auth'
import { request } from '@/utils/api'

const auth = useAuthStore()

const member = ref(null)
const memberStatus = ref('loading')
const checkInStatus = ref('loading')
const checkedIn = ref(false)
const alreadyCheckedInCode = 10020003
const concurrentCheckInCode = 10020007
const checkInTimeout = 5000
let checkInStatusVersion = 0
let memberVersion = 0
let visible = false
let checkInTimer
let nextCheckInDay = 0

const orderLinks = [
  { icon: '💳', label: '待付款', status: 0 },
  { icon: '📦', label: '待发货', status: 1 },
  { icon: '🚚', label: '待收货', status: 2 },
  { icon: '✅', label: '已完成', status: 3 }
]

const menus = [
  { label: '积分明细', action: () => uni.navigateTo({ url: '/pages/user/points' }) },
  { label: '优惠券', action: () => uni.navigateTo({ url: '/pages/coupon/index' }) },
  { label: '收货地址', action: () => uni.navigateTo({ url: '/pages/address/index' }) },
  { label: '关于我们', action: () => uni.showToast({ title: '品质商城 v1.0', icon: 'none' }) }
]

const levelIcon = computed(() => {
  const map = { REGULAR: '🥉', SILVER: '🥈', GOLD: '🥇', DIAMOND: '💎' }
  return map[member.value?.level?.levelCode] || '🥉'
})

function validCount(value) {
  if (typeof value === 'string' && /^\d+$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= 0
}

const showGrowth = computed(() => validCount(member.value?.growthValue) &&
  validCount(member.value?.nextLevelGrowth) && Number(member.value.nextLevelGrowth) > 0)

const progressPercent = computed(() => showGrowth.value
  ? Math.min(100, Math.round(member.value.growthValue / member.value.nextLevelGrowth * 100))
  : 0)

function login() {
  uni.navigateTo({ url: '/pages/login/index' })
}

function goOrder(status) {
  uni.navigateTo({ url: `/pages/order/list?status=${status}` })
}

async function fetchMember() {
  if (!auth.isLogin) return
  const version = ++memberVersion
  memberStatus.value = 'loading'
  try {
    const res = await request({ url: '/api/v1/member/profile', method: 'GET' })
    if (version !== memberVersion) return
    if (res.code === 200 && validCount(res.data?.availablePoints)) {
      member.value = res.data
      memberStatus.value = 'ready'
      return
    }
  } catch {
    // Network failures use the same retry state as failed responses.
  }
  if (version === memberVersion) {
    member.value = null
    memberStatus.value = 'error'
  }
}

function scheduleCheckInRefresh(now) {
  clearTimeout(checkInTimer)
  // The platform day starts at midnight in Shanghai, regardless of device timezone.
  const day = 24 * 60 * 60 * 1000
  const delay = day - (now + 8 * 60 * 60 * 1000) % day
  nextCheckInDay = now + delay
  checkInTimer = setTimeout(fetchCheckInStatus, delay)
}

async function fetchCheckInStatus() {
  if (!visible || !auth.isLogin || checkInStatus.value === 'submitting') return
  const now = Date.now()
  const newDay = now >= nextCheckInDay
  if (checkInStatus.value === 'confirming') {
    if (!newDay) return
    // Yesterday's confirmation can no longer describe today's check-in.
    void fetchMember()
  }
  const recovering = checkInStatus.value === 'error'
  const confirming = !newDay && checkInStatus.value === 'unconfirmed'
  scheduleCheckInRefresh(now)
  const version = ++checkInStatusVersion
  checkInStatus.value = confirming ? 'confirming' : 'loading'
  const res = await request({ url: '/api/v1/member/check-in/status', method: 'GET', timeout: checkInTimeout })
    .catch(() => null)
  if (version !== checkInStatusVersion) return
  if (Date.now() >= nextCheckInDay) return fetchCheckInStatus()
  if (res?.code !== 200 || typeof res.data?.checkedToday !== 'boolean') {
    checkInStatus.value = confirming ? 'unconfirmed' : 'error'
    return
  }
  checkedIn.value = res.data.checkedToday
  checkInStatus.value = 'ready'
  if (confirming) {
    showCheckInResult(checkedIn.value
      ? checkInSuccessMessage(res.data.pointsAwardedToday)
      : '今日尚未签到，可以重新签到')
  } else if (recovering && checkedIn.value && visible) {
    await fetchMember()
  }
}

function checkInSuccessMessage(points) {
  return Number.isFinite(points) ? `签到成功 +${points}积分` : '今日已签到'
}

function showCheckInResult(title) {
  if (!visible || !auth.isLogin) return
  if (checkedIn.value) void fetchMember()
  uni.showToast({ title, icon: 'none' })
}

async function doCheckIn() {
  if (!visible || !auth.isLogin || checkInStatus.value !== 'ready' || checkedIn.value) return
  if (Date.now() >= nextCheckInDay) return fetchCheckInStatus()
  const version = ++checkInStatusVersion
  checkInStatus.value = 'submitting'
  const res = await request({ url: '/api/v1/member/check-in', method: 'POST', timeout: checkInTimeout })
    .catch(() => null)
  if (version !== checkInStatusVersion) return
  const now = Date.now()
  if (now >= nextCheckInDay) {
    // Wait for the write to settle before querying the new day.
    checkInStatus.value = 'loading'
    if (visible) void fetchMember()
    return fetchCheckInStatus()
  }

  // The page may have been hidden and shown again while the POST was locked.
  if (visible) scheduleCheckInRefresh(now)
  const code = res?.code
  const points = res?.data?.pointsAwardedToday
  if (code === alreadyCheckedInCode || (code === 200 && res.data?.checkedToday === true && Number.isFinite(points))) {
    checkedIn.value = true
    checkInStatus.value = 'ready'
    showCheckInResult(code === 200 ? checkInSuccessMessage(points) : res.message || '今日已签到')
  } else if (Number.isInteger(code) && code >= 400 && (code < 500 || code >= 600) &&
      code !== 408 && code !== 499 && code !== concurrentCheckInCode) {
    checkInStatus.value = 'ready'
    showCheckInResult(res.message || '签到失败，请重试')
  } else {
    checkInStatus.value = 'unconfirmed'
    await fetchCheckInStatus()
  }
}

function refreshMemberPage() {
  if (!auth.isLogin) return
  void fetchMember()
  void fetchCheckInStatus()
}

onShow(() => {
  visible = true
  refreshMemberPage()
})

onHide(() => {
  visible = false
  clearTimeout(checkInTimer)
  // Keep a pending POST locked, but restart confirmation on the next show.
  if (checkInStatus.value === 'confirming') {
    checkInStatusVersion++
    checkInStatus.value = 'unconfirmed'
  }
})

onUnload(() => {
  visible = false
  clearTimeout(checkInTimer)
  checkInStatusVersion++
  memberVersion++
})

watch(() => auth.token, () => {
  clearTimeout(checkInTimer)
  nextCheckInDay = 0
  memberVersion++
  checkInStatusVersion++
  member.value = null
  memberStatus.value = 'loading'
  checkInStatus.value = 'loading'
  checkedIn.value = false
  if (visible) refreshMemberPage()
}, { flush: 'sync' })
</script>

<style scoped>
.header { text-align: center; padding: 60rpx 0 20rpx; background: linear-gradient(135deg, #F59E0B, #F97316); }
.avatar { width: 120rpx; height: 120rpx; background: rgba(255,255,255,0.3); border-radius: 50%; display: flex; align-items: center; justify-content: center; font-size: 48rpx; color: #fff; margin: 0 auto 16rpx; }
.nickname { font-size: 34rpx; color: #fff; font-weight: 600; display: block; }
.btn-login { margin-top: 16rpx; background: #fff; color: #F59E0B; border-radius: 32rpx; font-size: 26rpx; border: none; padding: 8rpx 48rpx; display: inline-block; }

.member-card { background: rgba(255,255,255,0.2); border-radius: 16rpx; margin: 20rpx 32rpx 0; padding: 20rpx; }
.member-row { display: flex; justify-content: space-between; align-items: center; }
.member-level { display: flex; align-items: center; gap: 8rpx; }
.level-icon { font-size: 36rpx; }
.level-name { font-size: 26rpx; color: #fff; }
.member-points { text-align: right; }
.points-num { font-size: 40rpx; color: #fff; font-weight: 700; display: block; }
.points-label { font-size: 20rpx; color: rgba(255,255,255,0.7); }
.growth-bar { margin-top: 16rpx; }
.growth-text { font-size: 22rpx; color: rgba(255,255,255,0.8); margin-bottom: 8rpx; display: block; }
.member-status { font-size: 26rpx; color: #fff; }
.status-retry { margin-left: 12rpx; }

.checkin-bar { background: #fff; border-radius: 20rpx; margin: -20rpx 24rpx 24rpx; padding: 24rpx; text-align: center; font-size: 28rpx; color: #F59E0B; font-weight: 600; position: relative; z-index: 1; }
.checkin-action { padding: 0; line-height: inherit; font-size: inherit; font-weight: inherit; color: inherit; background: transparent; }
.checkin-action::after { border: none; }

.order-bar { background: #fff; border-radius: 20rpx; margin: 0 24rpx 24rpx; padding: 24rpx; }
.bar-title { font-size: 30rpx; font-weight: 600; display: block; margin-bottom: 20rpx; }
.order-grid { display: flex; justify-content: space-around; }
.order-item { display: flex; flex-direction: column; align-items: center; font-size: 24rpx; gap: 8rpx; }
.order-icon { font-size: 40rpx; }
.menu { background: #fff; border-radius: 20rpx; margin: 0 24rpx 24rpx; overflow: hidden; }
.menu-item { display: flex; justify-content: space-between; padding: 28rpx 24rpx; font-size: 28rpx; border-bottom: 1px solid #F3F4F6; }
.menu-item:last-child { border-bottom: none; }
.arrow { color: #D1D5DB; }
.logout { color: #EF4444; }
</style>
