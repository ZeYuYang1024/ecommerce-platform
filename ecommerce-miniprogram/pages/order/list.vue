<template>
  <view class="page">
    <view v-if="!token" class="empty">
      <text>登录后查看订单</text>
      <button size="mini" class="retry-button" @click="goLogin">立即登录</button>
    </view>
    <template v-else>
      <view class="tabs">
        <view v-for="(t,i) in tabs" :key="i" :class="['tab', activeTab === i ? 'active' : '']" @click="switchTab(i)">{{ t }}</view>
      </view>

      <scroll-view v-if="orders.length" scroll-y class="order-scroll" @scrolltolower="!loadError && loadMore()">
        <view class="total-info">共 {{ total }} 笔订单</view>
        <view v-for="o in orders" :key="o.id" class="order-card" @click="goDetail(o.orderNo)">
          <view class="order-header">
            <text class="order-no">{{ o.orderNo }}</text>
            <text v-if="isRefunding(o)" class="status amber">退款中</text>
            <text v-else :class="['status', statusClass(o.status)]">{{ orderStatusLabel(o.status, o.statusText) }}</text>
          </view>
          <view v-for="item in o.items" :key="item.id" class="order-item">
            <ProductImage :source="item.image" width="100rpx" height="100rpx" radius="8rpx" />
            <view class="item-info">
              <text class="item-name">{{ itemDisplayName(item, o.items) }}</text>
              <text>¥{{ item.price }} × {{ item.quantity }}</text>
            </view>
          </view>
          <view class="order-footer">
            <text>共 {{ orderQuantity(o) }} 件</text>
            <text class="amount">合计 ¥{{ o.totalAmount }}</text>
          </view>
          <button v-if="isRefunding(o)" size="mini" class="retry-button" @click.stop="viewRefund(o)">查询退款进度</button>
        </view>
        <view class="load-tip">
          <text v-if="loading" class="text-muted">加载中...</text>
          <view v-else-if="loadError">
            <text class="text-muted">{{ loadError }}</text>
            <button size="mini" class="retry-button" @click="loadMore">重试</button>
          </view>
          <text v-else-if="noMore" class="text-muted">没有更多了</text>
        </view>
      </scroll-view>
      <view v-else-if="loading" class="empty">加载中...</view>
      <view v-else-if="loadError" class="empty">
        <text>{{ loadError }}</text>
        <button size="mini" class="retry-button" @click="refreshOrders">重试</button>
      </view>
      <view v-else class="empty">
        <image src="/static/empty_order.png" mode="aspectFit" class="empty-img" />
        <text>暂无订单</text>
      </view>
    </template>
  </view>
</template>

<script setup>
import { ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { itemDisplayName } from '@/utils/skuDisplay'
import { orderStatusLabel } from '@/utils/orderStatus'
import { token } from '@/utils/session'
import ProductImage from '@/components/ProductImage.vue'

const tabs = ['全部','待付款','待发货','待收货','已完成']
const statusMap = [null, 0, 1, 2, 3]
const activeTab = ref(0)
const orders = ref([])
const page = ref(1)
const size = 10
const total = ref(0)
const loading = ref(true)
const loadError = ref('')
const noMore = ref(false)
let requestVersion = 0
let recheckFromStart = false
let visible = false

onLoad((query = {}) => {
  const status = Number(query.status)
  const tabIndex = statusMap.findIndex(value => value === status)
  if (tabIndex > 0) activeTab.value = tabIndex
})
onShow(() => {
  visible = true
  void refreshOrders()
})
onHide(() => { visible = false })
onUnload(() => {
  visible = false
  requestVersion++
})

watch(token, () => {
  resetOrders()
  if (visible && token.value) void fetchOrderPage(1)
}, { flush: 'sync' })

async function fetchOrderPage(nextPage) {
  if (!token.value) return
  const version = ++requestVersion
  loading.value = true
  loadError.value = ''
  try {
    const status = statusMap[activeTab.value]
    const query = status === null ? '' : `&status=${status}`
    // Offset pagination can shift beneath us. Publish only a consistent range,
    // and restart from page one at most once per load-more attempt.
    let index = recheckFromStart ? 1 : nextPage
    let rows = index === 1 ? [] : [...orders.value]
    let count = total.value
    const ids = new Set(rows.map(order => String(order.id)))
    while (index <= nextPage) {
      const res = await request({ url: `/api/v1/orders?page=${index}&size=${size}${query}` })
      if (version !== requestVersion) return
      if (res.code !== 200 || !res.data) throw new Error(res.message || '订单加载失败，请重试')
      const records = res.data.records || []
      const currentTotal = Number(res.data.total)
      if (index === 1) count = currentTotal
      rows.push(...records)
      for (const record of records) ids.add(String(record.id))
      const expectedRows = Math.min(index * size, count)
      if (count !== currentTotal || rows.length !== expectedRows || ids.size !== rows.length) {
        if (recheckFromStart) throw new Error('订单列表已变化，请重试')
        recheckFromStart = true
        index = 1
        rows = []
        ids.clear()
        continue
      }
      if (rows.length >= count || index === nextPage) break
      index++
    }
    orders.value = rows
    page.value = index
    total.value = count
    noMore.value = rows.length >= count
    recheckFromStart = false
  } catch (error) {
    if (version === requestVersion) loadError.value = error.message || '订单加载失败，请重试'
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

function loadMore() {
  if (loading.value || noMore.value) return
  return fetchOrderPage(page.value + 1)
}

function resetOrders() {
  requestVersion++
  recheckFromStart = false
  page.value = 1
  orders.value = []
  total.value = 0
  noMore.value = false
  loadError.value = ''
  loading.value = false
}

function refreshOrders() {
  resetOrders()
  return fetchOrderPage(1)
}

function switchTab(i) {
  activeTab.value = i
  return refreshOrders()
}

function statusClass(s) { return { 0: 'amber', 1: 'green', 2: 'blue', 3: 'gray', 4: 'red' }[s] || '' }
function isRefunding(order) {
  return Number(order.status) === 4 && order.compensationRefundPending === true
}
function viewRefund(order) {
  if (!token.value || !isRefunding(order)) return
  uni.navigateTo({ url: `/pages/payment/index?orderNo=${encodeURIComponent(order.orderNo)}` })
}
function orderQuantity(order) {
  return (order.items || []).reduce((sum, item) => sum + Number(item.quantity || 0), 0)
}
function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }
function goDetail(orderNo) { uni.navigateTo({ url: `/pages/order-detail/index?orderNo=${orderNo}` }) }
</script>

<style scoped>
.page { padding: 24rpx; }
.tabs { display: flex; background: #fff; border-radius: 16rpx; margin-bottom: 24rpx; }
.tab { flex: 1; text-align: center; padding: 20rpx; font-size: 26rpx; color: #6B7280; }
.tab.active { color: #F59E0B; font-weight: 600; }
.order-card { background: #fff; border-radius: 20rpx; padding: 20rpx; margin-bottom: 16rpx; }
.order-header { display: flex; justify-content: space-between; margin-bottom: 16rpx; }
.order-no { font-size: 24rpx; color: #9CA3AF; }
.status { font-size: 24rpx; }
.status.amber { color: #F59E0B; } .status.green { color: #10B981; } .status.blue { color: #3B82F6; } .status.gray { color: #9CA3AF; } .status.red { color: #EF4444; }
.order-item { display: flex; gap: 12rpx; padding: 12rpx 0; border-top: 1px solid #F3F4F6; }
.item-info { flex: 1; min-width: 0; overflow-wrap: anywhere; font-size: 24rpx; }
.item-name { font-size: 26rpx; display: block; margin-bottom: 4rpx; }
.order-footer { display: flex; justify-content: space-between; padding-top: 12rpx; border-top: 1px solid #F3F4F6; font-size: 26rpx; }
.amount { font-weight: bold; }
.order-scroll { height: calc(100vh - 160rpx); }
.load-tip { text-align: center; padding: 24rpx; }
.retry-button { display: block; margin: 16rpx auto 0; }
.text-muted { font-size: 24rpx; color: #9CA3AF; }
.empty { text-align: center; padding: 150rpx 0; color: #9CA3AF; }
.empty-img { width: 300rpx; height: 200rpx; margin-bottom: 24rpx; }
.total-info { font-size: 24rpx; color: #9CA3AF; padding: 8rpx 0 16rpx; }
</style>
