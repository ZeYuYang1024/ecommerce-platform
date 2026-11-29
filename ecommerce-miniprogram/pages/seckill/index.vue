<template>
  <view class="page">
    <view v-if="sessions.length" v-for="s in sessions" :key="s.id" class="session">
      <view class="session-header">
        <text class="session-title">{{ s.name }}</text>
        <text class="countdown">距结束 {{ countdown(s.endTime) }}</text>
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
        <button class="purchase-button" :disabled="submittingItemId === item.id" @click="placeOrder(item)">
          {{ submittingItemId === item.id ? '提交中…' : '立即秒杀' }}
        </button>
      </view>
    </view>
    <view v-else class="empty">暂无秒杀活动</view>
  </view>
</template>

<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { request } from '@/utils/api'

const auth = useAuthStore()
const sessions = ref([])
const itemsBySession = ref({})
const submittingItemId = ref(null)
const now = ref(Date.now())
let countdownTimer

onMounted(async () => {
  countdownTimer = setInterval(() => { now.value = Date.now() }, 1000)
  const res = await request({ url: '/api/v1/seckill/sessions?page=1&size=10' })
  if (res.code === 200) {
    sessions.value = res.data?.records || res.data || []
    for (const s of sessions.value) {
      const iRes = await request({ url: `/api/v1/seckill/items?sessionId=${s.id}&page=1&size=20` })
      if (iRes.code === 200) itemsBySession.value[s.id] = iRes.data?.records || iRes.data || []
    }
  }
})

onUnmounted(() => clearInterval(countdownTimer))

function countdown(end) {
  const diff = new Date(end).getTime() - now.value
  if (diff <= 0) return '已结束'
  const h = Math.floor(diff / 3600000), m = Math.floor((diff % 3600000) / 60000), s = Math.floor((diff % 60000) / 1000)
  return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

function progress(item) { return `${((item.stockCount - item.remainingCount) / item.stockCount * 100).toFixed(0)}%` }

function requestId(item, address) {
  const signature = [item.id, address.id, address.receiverName, address.receiverPhone,
    address.province, address.city, address.district, address.detail].join('|')
  const storageKey = 'pending-seckill-order'
  const saved = uni.getStorageSync(storageKey)
  if (saved?.signature === signature) return saved.id
  const id = [Date.now(), Math.random(), Math.random()]
    .map(value => value.toString(36).replace('.', '')).join('-')
  uni.setStorageSync(storageKey, { signature, id })
  return id
}

async function placeOrder(item) {
  if (submittingItemId.value != null) return
  if (!auth.isLogin) {
    uni.navigateTo({ url: '/pages/login/index' })
    return
  }
  submittingItemId.value = item.id
  try {
    const addressResult = await request({ url: '/api/v1/users/addresses' })
    if (addressResult.code !== 200 || !addressResult.data?.length) {
      uni.showModal({
        title: '需要收货地址',
        content: '请先添加收货地址，再参加秒杀。',
        success: ({ confirm }) => {
          if (confirm) uni.navigateTo({ url: '/pages/address/index' })
        }
      })
      return
    }
    const addresses = addressResult.data
    const address = addresses.find(row => row.isDefault === 1) || addresses[0]
    const result = await request({
      url: '/api/v1/seckill/order',
      method: 'POST',
      data: {
        itemId: item.id,
        clientRequestId: requestId(item, address),
        receiverName: address.receiverName,
        receiverPhone: address.receiverPhone,
        receiverAddress: [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
      }
    })
    if (result.code !== 200 || !result.data) {
      uni.showToast({ title: result.message || '秒杀失败，请重试', icon: 'none' })
      return
    }
    uni.removeStorageSync('pending-seckill-order')
    uni.showToast({ title: '抢购成功，订单生成中', icon: 'success' })
    await waitForOrder(result.data)
  } finally {
    submittingItemId.value = null
  }
}

async function waitForOrder(orderNo) {
  for (let attempt = 0; attempt < 10; attempt += 1) {
    const result = await request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo)}` })
    if (result.code === 200 && result.data?.orderNo) {
      uni.navigateTo({ url: `/pages/payment/index?orderNo=${encodeURIComponent(orderNo)}` })
      return
    }
    await new Promise(resolve => setTimeout(resolve, 500))
  }
  uni.navigateTo({ url: '/pages/order/list' })
}

</script>

<style scoped>
.page { padding: 24rpx; }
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
