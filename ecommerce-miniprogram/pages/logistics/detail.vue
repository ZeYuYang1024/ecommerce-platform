<template>
  <view class="tracking-page">
    <view v-if="loading" class="loading"><text>查询中...</text></view>
    <view v-else-if="loadError" class="empty">
      <text class="empty-text">{{ loadError }}</text>
      <button v-if="!token && orderNo" class="retry" size="mini" @click="goLogin">去登录</button>
      <button v-else-if="orderNo" class="retry" size="mini" @click="fetchTracking">重试</button>
    </view>
    <template v-else-if="tracking">
      <view class="header-card">
        <view class="provider-info">
          <text class="provider-name">{{ tracking.providerName || '物流公司' }}</text>
          <text class="tracking-no">运单号: {{ tracking.trackingNo }}</text>
        </view>
        <view class="status-tag" :class="'status-' + (tracking.shippingStatus || 0)">
          {{ tracking.shippingStatusText || '状态待更新' }}
        </view>
      </view>
      <view class="timeline" v-if="tracks.length">
        <view class="timeline-item" v-for="(node, idx) in tracks" :key="idx"
          :class="{ active: idx === 0 }">
          <view class="dot" :class="{ active: idx === 0 }" />
          <view class="timeline-content">
            <text class="desc" :class="{ active: idx === 0 }">{{ node.desc }}</text>
            <text class="time">{{ formatTime(node.time) }}</text>
            <text class="location" v-if="node.location">{{ node.location }}</text>
          </view>
        </view>
      </view>
      <view class="empty" v-else>
        <text class="empty-text">暂无物流轨迹</text>
      </view>
    </template>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { token } from '@/utils/session'

const loading = ref(false)
const tracking = ref(null)
const tracks = computed(() => tracking.value?.tracks || [])
const loadError = ref('')
const orderNo = ref('')
let requestVersion = 0
let visible = false

async function fetchTracking() {
  if (!visible || loading.value) return
  if (!orderNo.value) {
    loadError.value = '缺少订单号'
    return
  }
  if (!token.value) {
    loadError.value = '请先登录后查看物流'
    return
  }
  const version = ++requestVersion
  loading.value = true
  loadError.value = ''
  try {
    const res = await request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo.value)}/logistics` })
    if (version !== requestVersion) return
    if (res.code !== 200 || !res.data) throw new Error(res.message || '物流查询失败')
    tracking.value = res.data
  } catch (error) {
    if (version === requestVersion) loadError.value = error?.message || '物流查询失败'
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

const formatTime = (time) => {
  if (!time) return ''
  return time.replace('T', ' ').substring(0, 19)
}

onLoad(options => {
  orderNo.value = options?.orderNo || ''
})
onShow(() => {
  visible = true
  void fetchTracking()
})
onHide(hideTracking)
onUnload(hideTracking)
watch(token, () => {
  resetTracking()
  if (visible) void fetchTracking()
}, { flush: 'sync' })

function resetTracking() {
  requestVersion++
  tracking.value = null
  loading.value = false
  loadError.value = ''
}

function hideTracking() {
  visible = false
  resetTracking()
}

function goLogin() {
  uni.navigateTo({ url: '/pages/login/index' })
}
</script>

<style scoped>
.tracking-page { min-height: 100vh; background: #f5f5f5; padding: 20rpx; }
.header-card { background: #fff; border-radius: 20rpx; padding: 30rpx; display: flex; justify-content: space-between; align-items: center; margin-bottom: 20rpx; }
.provider-name { font-size: 32rpx; font-weight: bold; color: #333; display: block; }
.tracking-no { font-size: 24rpx; color: #999; margin-top: 8rpx; display: block; }
.status-tag { padding: 10rpx 24rpx; border-radius: 30rpx; font-size: 24rpx; color: #fff; background: #475569; }
.status-0 { background: #92400E; }
.status-1, .status-2, .status-3 { background: #1D4ED8; }
.status-4 { background: #047857; }
.status-5, .status-6 { background: #B91C1C; }
.status-7 { background: #52525B; }
.timeline { padding: 30rpx; }
.timeline-item { display: flex; padding-bottom: 40rpx; position: relative; }
.timeline-item:not(:last-child)::before { content: ''; position: absolute; left: 11rpx; top: 24rpx; bottom: 0; width: 2rpx; background: #E5E7EB; }
.dot { width: 24rpx; height: 24rpx; border-radius: 50%; background: #D1D5DB; flex-shrink: 0; margin-right: 24rpx; margin-top: 4rpx; }
.dot.active { background: #3B82F6; }
.timeline-content { flex: 1; }
.desc { font-size: 28rpx; color: #666; display: block; }
.desc.active { color: #111; font-weight: bold; }
.time { font-size: 22rpx; color: #999; margin-top: 6rpx; display: block; }
.location { font-size: 22rpx; color: #999; margin-top: 2rpx; display: block; }
.empty { text-align: center; padding: 100rpx 0; }
.empty-text { color: #999; font-size: 28rpx; margin-top: 20rpx; }
.retry { display: block; width: fit-content; margin: 24rpx auto 0; }
.loading { text-align: center; padding: 100rpx; color: #999; }
</style>
