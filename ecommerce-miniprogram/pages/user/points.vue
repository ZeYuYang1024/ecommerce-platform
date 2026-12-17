<template>
  <view class="page">
    <view v-if="!auth.isLogin" class="state-card">
      <text class="state-text">登录后查看积分明细</text>
      <button class="action-button" @click="goLogin">去登录</button>
    </view>

    <view v-else-if="loading && !records.length" class="state-text">加载中...</view>
    <view v-else-if="loadError && !records.length" class="state-card">
      <text class="state-text">{{ loadError }}</text>
      <button class="action-button" @click="refresh">重新加载</button>
    </view>
    <view v-else-if="!records.length" class="state-text">暂无积分明细</view>

    <view v-else>
      <view v-for="record in records" :key="record.id" class="record-card">
        <view class="record-description">
          <text class="record-remark">{{ record.remark || directionLabel(record.direction) }}</text>
          <text class="record-time">{{ formatTime(record.createdAt) }}</text>
          <text v-if="record.expireAt" class="record-expiry">有效期至 {{ formatTime(record.expireAt) }}</text>
        </view>
        <view class="record-balance">
          <text :class="['record-amount', record.direction === 'EARN' ? 'earned' : '']">
            {{ record.direction === 'EARN' ? '+' : '−' }}{{ record.amount }}
          </text>
          <text class="record-time">余额 {{ record.balanceAfter }}</text>
        </view>
      </view>

      <view class="load-footer">
        <text v-if="loading">加载中...</text>
        <view v-else-if="loadError" class="load-error">
          <text>{{ loadError }}</text>
          <button size="mini" class="retry-button" @click="loadMore">重试</button>
        </view>
        <text v-else-if="records.length >= total">没有更多了</text>
        <text v-else @click="loadMore">点击加载更多</text>
      </view>
    </view>
  </view>
</template>

<script setup>
import { ref, watch } from 'vue'
import { onHide, onReachBottom, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { useAuthStore } from '@/stores/auth'
import { createPointsRequestState, beginPointsRefresh } from '@/utils/pointsRequestState'

const auth = useAuthStore()
const records = ref([])
const page = ref(0)
const total = ref(0)
const loading = ref(false)
const loadError = ref('')
const pageSize = 20
let requestVersion = 0
let recheckFromStart = false
const requestState = createPointsRequestState()

let visible = false
let firstPageRequest
onShow(() => {
  if (visible && loading.value && !page.value) return firstPageRequest
  visible = true
  return refresh()
})
onHide(() => { visible = false })
onUnload(() => {
  visible = false
  resetRecords()
})
onReachBottom(loadMore)
watch(() => auth.token, refresh, { flush: 'sync' })

function goLogin() {
  uni.navigateTo({ url: '/pages/login/index' })
}

function resetRecords() {
  requestVersion = beginPointsRefresh(requestState)
  recheckFromStart = false
  loading.value = false
  records.value = []
  page.value = 0
  total.value = 0
  loadError.value = ''
}

function refresh() {
  resetRecords()
  if (!visible || !auth.isLogin) return
  firstPageRequest = loadPage(1)
  return firstPageRequest
}

async function loadPage(nextPage) {
  if (!auth.isLogin || loading.value) return
  const token = auth.token
  const version = ++requestVersion
  requestState.version = version
  requestState.loading = true
  loading.value = true
  loadError.value = ''
  try {
    // Keep the visible range intact until all pages agree, including on retry.
    let index = recheckFromStart ? 1 : nextPage
    const rows = index === 1 ? [] : [...records.value]
    const ids = new Set(rows.map(record => String(record.id)))
    let count = total.value
    while (index <= nextPage) {
      const res = await request({
        url: `/api/v1/member/points/transactions?page=${index}&size=${pageSize}`
      })
      if (version !== requestVersion || token !== auth.token) return
      if (res.code !== 200 || !Array.isArray(res.data?.records)) {
        loadError.value = res.message || '积分明细加载失败，请重试'
        return
      }
      const currentTotal = Number(res.data.total)
      if (index === 1) count = currentTotal
      rows.push(...res.data.records)
      for (const record of res.data.records) ids.add(String(record.id))
      if (count !== currentTotal || rows.length !== Math.min(index * pageSize, count) || ids.size !== rows.length) {
        if (recheckFromStart) {
          loadError.value = '积分明细已变化，请重试'
          return
        }
        recheckFromStart = true
        index = 1
        rows.length = 0
        ids.clear()
        continue
      }
      if (rows.length === count || index === nextPage) break
      index++
    }
    records.value = rows
    page.value = index
    total.value = count
    recheckFromStart = false
  } catch {
    if (version === requestVersion && token === auth.token) loadError.value = '积分明细加载失败，请重试'
  } finally {
    if (version === requestVersion) {
      loading.value = false
      requestState.loading = false
    }
  }
}

function loadMore() {
  if (!visible || loading.value || !auth.isLogin || records.value.length >= total.value) return
  return loadPage(page.value + 1)
}

function directionLabel(direction) {
  return { EARN: '积分增加', SPEND: '积分扣减', EXPIRE: '积分过期' }[direction] || '积分变动'
}

function formatTime(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '—'
}
</script>

<style scoped>
.page { padding: 24rpx; }
.state-card { display: flex; flex-direction: column; align-items: center; gap: 24rpx; padding: 80rpx 24rpx; background: #fff; border-radius: 20rpx; }
.state-text { display: block; padding: 80rpx 24rpx; color: #9CA3AF; text-align: center; }
.action-button, .retry-button { margin: 0; background: #F59E0B; color: #fff; border: none; border-radius: 32rpx; font-size: 26rpx; }
.action-button { padding: 0 40rpx; }
.record-card { display: flex; justify-content: space-between; gap: 24rpx; margin-bottom: 16rpx; padding: 24rpx; background: #fff; border-radius: 16rpx; }
.record-description { flex: 1; min-width: 0; }
.record-remark, .record-time, .record-expiry { display: block; }
.record-remark { color: #111827; font-size: 28rpx; }
.record-time, .record-expiry { margin-top: 8rpx; color: #9CA3AF; font-size: 22rpx; }
.record-balance { flex: none; text-align: right; }
.record-amount { display: block; color: #111827; font-size: 30rpx; font-weight: 600; }
.record-amount.earned { color: #059669; }
.load-footer { padding: 24rpx; color: #9CA3AF; font-size: 24rpx; text-align: center; }
.load-error { display: flex; align-items: center; justify-content: center; gap: 16rpx; }
.retry-button { padding: 0 20rpx; font-size: 22rpx; }
</style>
