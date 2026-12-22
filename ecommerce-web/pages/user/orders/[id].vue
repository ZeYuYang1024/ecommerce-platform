<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <NuxtLink :to="{ path: '/user/orders', query: { page: route.query.page, size: route.query.size } }" class="text-sm text-gray-400 hover:text-amber-600 mb-6 inline-block">← 返回订单列表</NuxtLink>
    <h1 class="text-2xl font-bold text-gray-900">订单详情</h1>
    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-500">
      <p>请登录后查看订单详情</p>
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="mt-2 inline-block text-amber-700">去登录</NuxtLink>
    </div>
    <p v-else-if="loading" role="status" class="mt-8 text-center py-16 text-gray-400">正在加载订单…</p>
    <div v-else-if="errorMsg" class="mt-8 text-center py-16 text-red-600">
      <p role="alert">{{ errorMsg }}</p>
      <button v-if="canRetryLoad" type="button" class="mt-2 text-amber-700" @click="fetchOrder">重试加载订单</button>
    </div>
    <div v-else-if="order" class="mt-8 space-y-6">
      <div class="bg-white rounded-2xl border border-gray-100 p-6">
        <div class="flex justify-between items-center mb-4">
          <span class="text-sm text-gray-400 font-mono">订单号: {{ order.orderNo }}</span>
          <span v-if="refundCheck === 'checking'" role="status" class="text-sm text-amber-700">正在核对订单状态…</span>
          <div v-else-if="refundCheck === 'unconfirmed'" class="text-right text-sm">
            <p role="alert" class="text-red-600">暂未确认订单状态</p>
            <button type="button" class="mt-2 text-amber-700" @click="showRefunded">重试查询订单状态</button>
          </div>
          <span v-else-if="pendingStatus" role="status" class="text-sm text-amber-700">{{ pendingStatus }}</span>
          <span v-else-if="refundPending" role="status" class="text-sm text-amber-700">退款中</span>
          <span v-else :class="statusClass(order.status)" class="text-sm font-medium">{{ formatOrderStatus(order.status, order.statusText) }}</span>
        </div>
        <div class="text-sm text-gray-500 space-y-1">
          <div>收货人: {{ order.receiverName }} {{ order.receiverPhone }}</div>
          <div>收货地址: {{ order.receiverAddress }}</div>
          <div>下单时间: {{ order.createdAt }}</div>
        </div>
      </div>

      <div class="bg-white rounded-2xl border border-gray-100 p-6">
        <h3 class="font-medium text-gray-900 mb-4">商品明细</h3>
        <div v-for="{ item, displayName } in orderItemsForDisplay(order.items)" :key="item.id" class="flex items-center gap-4 py-3 border-b border-gray-50 last:border-0">
          <div class="w-14 h-14 bg-gray-50 rounded-lg overflow-hidden">
            <ResolvedImage :source="item.image" :alt="displayName" class="w-full h-full object-cover" />
          </div>
          <div class="flex-1 min-w-0">
            <div class="text-sm font-medium break-words">{{ displayName }}</div>
            <div class="text-xs text-gray-400">¥{{ item.price }} × {{ item.quantity }}</div>
          </div>
          <div class="text-sm font-medium">¥{{ item.totalPrice }}</div>
        </div>
        <div class="mt-4 pt-4 border-t border-gray-100 flex justify-between">
          <span class="font-medium">合计</span>
          <span class="text-xl font-bold text-amber-600">¥{{ order.totalAmount }}</span>
        </div>
        <p v-if="cancellation?.phase === 'rejected'" role="alert" class="mt-4 text-sm text-red-600">{{ cancellation.message }}</p>
        <div v-if="refundCheck === 'idle' && order.status === 0 && !pendingStatus" class="mt-4 flex gap-3">
          <div v-if="paymentExpired(order)" class="flex-1 py-3 text-sm text-gray-500">
            已超过支付时限
            <NuxtLink :to="`/payment/${order.orderNo}`" class="ml-2 text-amber-700">查询支付结果</NuxtLink>
          </div>
          <NuxtLink v-else :to="`/payment/${order.orderNo}`" class="flex-1 text-center py-3 bg-amber-500 text-white font-medium rounded-xl hover:bg-amber-600 transition-colors">去支付</NuxtLink>
          <button type="button" @click="cancelOrder(order)" class="px-6 py-3 text-red-400 hover:text-red-500 font-medium">取消订单</button>
        </div>
        <button v-else-if="pendingStatus && cancellation?.phase === 'unconfirmed'" type="button" @click="checkCancellation(order.orderNo)" class="mt-4 text-sm text-amber-700">重新查询订单</button>
        <NuxtLink v-else-if="refundPending" :to="`/payment/${encodeURIComponent(order.orderNo)}`" class="mt-4 inline-block text-sm text-amber-700">查询退款进度</NuxtLink>
      </div>
      <OrderTracking v-if="[2, 3].includes(Number(order.status))" :key="order.orderNo" :order-no="order.orderNo" />
      <OrderAfterSale :key="order.orderNo" :order-no="order.orderNo" :order-status="order.status" :amount="order.totalAmount" @refunded="showRefunded" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { orderItemsForDisplay } from '~/utils/orderItemDisplay'
import { isCompensationRefundPending, useOrderCancellation, type OrderStatus } from '~/composables/useApi'
import { formatOrderStatus } from '../../../../frontend-shared/orderStatus.mjs'

const route = useRoute()
const api = useApi()
const auth = useAuthStore()
const loadedOrder = ref<any>(null)
const loading = ref(true)
const errorMsg = ref('')
const canRetryLoad = ref(false)
const { cancellations, cancelOrder, checkCancellation, applyCancellation, cancellationStatus } = useOrderCancellation()
const order = computed(() => loadedOrder.value && applyCancellation(loadedOrder.value))
const paymentExpired = usePaymentDeadline(() => order.value ? [order.value] : [])
const cancellation = computed(() => cancellations.value[order.value?.orderNo])
const pendingStatus = computed(() => order.value ? cancellationStatus(order.value) : '')
const refundPending = computed(() => order.value && isCompensationRefundPending(order.value))
const refundCheck = ref<'idle' | 'checking' | 'unconfirmed'>('idle')
const orderNotFoundCode = 40010001

let requestId = 0

async function fetchOrder() {
  const currentRequest = ++requestId
  const id = route.params.id
  refundCheck.value = 'idle'
  errorMsg.value = ''
  canRetryLoad.value = false
  loadedOrder.value = null
  if (!auth.isLoggedIn || typeof id !== 'string' || !id) {
    loading.value = false
    return
  }
  loading.value = true
  try {
    const res: any = await api.get(`/orders/no/${encodeURIComponent(id)}`, undefined, {
      cache: 'no-store', signal: AbortSignal.timeout(5000),
    }).catch((error: { body?: { code?: number; message?: string } }) => ({
      code: error?.body?.code, message: error?.body?.message,
    }))
    if (currentRequest !== requestId) return
    if (res?.code === 200 && res.data?.orderNo === id) {
      loadedOrder.value = res.data
    } else {
      canRetryLoad.value = res?.code !== orderNotFoundCode
      errorMsg.value = canRetryLoad.value ? (res?.code !== 200 && res?.message) || '订单加载失败，请重试' : '订单不存在'
    }
  } finally {
    if (currentRequest === requestId) loading.value = false
  }
}

onMounted(() => {
  watch([() => route.params.id, () => auth.token], fetchOrder, { immediate: true, flush: 'sync' })
})
onUnmounted(() => { requestId++ })

function statusClass(status: number) {
  const map: Record<number, string> = { 0: 'text-amber-600', 1: 'text-green-600', 2: 'text-blue-600', 3: 'text-gray-400', 4: 'text-red-400' }
  return map[status] || 'text-gray-400'
}

async function showRefunded() {
  const current = loadedOrder.value
  if (!current || !auth.isLoggedIn || order.value.status === 5 || refundCheck.value === 'checking') return
  const currentRequest = requestId
  refundCheck.value = 'checking'
  const result = await api.get<{ code: number; data?: OrderStatus & { orderNo: string } }>(
    `/orders/no/${encodeURIComponent(current.orderNo)}`, undefined, {
      cache: 'no-store', signal: AbortSignal.timeout(5000),
    }).catch(() => null)
  if (currentRequest !== requestId) return
  // The order may lag behind the confirmed after-sale refund.
  const latest = result?.code === 200 ? result.data : undefined
  if (!latest || latest.orderNo !== current.orderNo || latest.status !== 5) {
    refundCheck.value = 'unconfirmed'
    return
  }
  current.status = latest.status
  current.statusText = latest.statusText
  current.compensationRefundPending = latest.compensationRefundPending
  refundCheck.value = 'idle'
}
</script>
