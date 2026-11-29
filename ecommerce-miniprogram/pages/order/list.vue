<template>
  <view class="page">
    <view class="tabs">
      <view v-for="(t,i) in tabs" :key="i" :class="['tab', activeTab === i ? 'active' : '']" @click="switchTab(i)">{{ t }}</view>
    </view>

    <scroll-view v-if="filteredOrders.length" scroll-y class="order-scroll" @scrolltolower="loadMore">
      <view class="total-info">共 {{ total }} 笔订单</view>
      <view v-for="o in filteredOrders" :key="o.id" class="order-card" @click="goDetail(o.orderNo)">
        <view class="order-header">
          <text class="order-no">{{ o.orderNo }}</text>
          <text :class="['status', statusClass(o.status)]">{{ o.status === 5 ? '已退款' : o.statusText }}</text>
        </view>
        <view v-for="item in o.items" :key="item.id" class="order-item">
          <ProductImage :source="item.image" width="100rpx" height="100rpx" radius="8rpx" />
          <view class="item-info">
            <text class="item-name">{{ item.name }}</text>
            <text>¥{{ item.price }} × {{ item.quantity }}</text>
          </view>
        </view>
        <view class="order-footer">
          <text>共 {{ o.items ? o.items.length : 0 }} 件</text>
          <text class="amount">合计 ¥{{ o.totalAmount }}</text>
        </view>
      </view>
      <view class="load-tip">
        <text v-if="loading" class="text-muted">加载中...</text>
        <text v-else-if="noMore" class="text-muted">没有更多了</text>
      </view>
    </scroll-view>
    <view v-else class="empty">
      <image src="/static/empty_order.png" mode="aspectFit" class="empty-img" />
      <text>暂无订单</text>
    </view>
  </view>
</template>

<script setup>
import { ref, computed } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import ProductImage from '@/components/ProductImage.vue'

const tabs = ['全部','待付款','待发货','待收货','已完成']
const statusMap = [null, 0, 1, 2, 3]
const activeTab = ref(0)
const orders = ref([])
const page = ref(1)
const size = 10
const total = ref(0)
const loading = ref(false)
const noMore = ref(false)
const filteredOrders = computed(() => orders.value)
let requestVersion = 0

onLoad((query = {}) => {
  const status = Number(query.status)
  const tabIndex = statusMap.findIndex(value => value === status)
  if (tabIndex > 0) activeTab.value = tabIndex
  fetchOrders()
})

async function fetchOrders() {
  const version = ++requestVersion
  loading.value = true
  try {
    const status = statusMap[activeTab.value]
    const query = status === null ? '' : `&status=${status}`
    const res = await request({ url: `/api/v1/orders?page=${page.value}&size=${size}${query}` })
    if (version !== requestVersion) return
    if (res.code === 200) {
      orders.value = res.data?.records || []
      total.value = res.data?.total || 0
      noMore.value = orders.value.length >= total.value
    }
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

async function loadMore() {
  if (loading.value || noMore.value) return
  loading.value = true
  const nextPage = page.value + 1
  const status = statusMap[activeTab.value]
  const query = status === null ? '' : `&status=${status}`
  const version = requestVersion
  try {
    const res = await request({ url: `/api/v1/orders?page=${nextPage}&size=${size}${query}` })
    if (version !== requestVersion) return
    if (res.code === 200) {
      const records = res.data?.records || []
      orders.value.push(...records)
      page.value = nextPage
      total.value = res.data?.total || 0
      noMore.value = orders.value.length >= total.value
    }
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

function switchTab(i) {
  activeTab.value = i
  page.value = 1
  orders.value = []
  total.value = 0
  noMore.value = false
  fetchOrders()
}

function statusClass(s) { return { 0: 'amber', 1: 'green', 2: 'blue', 3: 'gray', 4: 'red' }[s] || '' }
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
.item-info { flex: 1; font-size: 24rpx; }
.item-name { font-size: 26rpx; display: block; margin-bottom: 4rpx; }
.order-footer { display: flex; justify-content: space-between; padding-top: 12rpx; border-top: 1px solid #F3F4F6; font-size: 26rpx; }
.amount { font-weight: bold; }
.order-scroll { height: calc(100vh - 160rpx); }
.load-tip { text-align: center; padding: 24rpx; }
.text-muted { font-size: 24rpx; color: #9CA3AF; }
.empty { text-align: center; padding: 150rpx 0; color: #9CA3AF; }
.empty-img { width: 300rpx; height: 200rpx; margin-bottom: 24rpx; }
.total-info { font-size: 24rpx; color: #9CA3AF; padding: 8rpx 0 16rpx; }
</style>
