<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <NuxtLink to="/user/orders" class="text-sm text-gray-400 hover:text-amber-600 mb-6 inline-block">← 返回订单列表</NuxtLink>
    <h1 class="text-2xl font-bold text-gray-900">订单详情</h1>
    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-500">
      <p>请登录后查看订单详情</p>
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="mt-2 inline-block text-amber-700">去登录</NuxtLink>
    </div>
    <div v-else-if="loading" class="mt-8 text-center py-16 text-gray-400">加载中...</div>
    <div v-else-if="errorMsg" class="mt-8 text-center py-16 text-red-400">{{ errorMsg }}</div>
    <div v-else-if="order" class="mt-8 space-y-6">
      <div class="bg-white rounded-2xl border border-gray-100 p-6">
        <div class="flex justify-between items-center mb-4">
          <span class="text-sm text-gray-400 font-mono">订单号: {{ order.orderNo }}</span>
          <span :class="statusClass(order.status)" class="text-sm font-medium">{{ order.statusText }}</span>
        </div>
        <div class="text-sm text-gray-500 space-y-1">
          <div>收货人: {{ order.receiverName }} {{ order.receiverPhone }}</div>
          <div>收货地址: {{ order.receiverAddress }}</div>
          <div>下单时间: {{ order.createdAt }}</div>
        </div>
      </div>

      <div class="bg-white rounded-2xl border border-gray-100 p-6">
        <h3 class="font-medium text-gray-900 mb-4">商品明细</h3>
        <div v-for="item in order.items" :key="item.id" class="flex items-center gap-4 py-3 border-b border-gray-50 last:border-0">
          <div class="w-14 h-14 bg-gray-50 rounded-lg overflow-hidden">
            <img :src="item.resolvedImage || '/placeholder.svg'" class="w-full h-full object-cover" />
          </div>
          <div class="flex-1 min-w-0">
            <div class="text-sm font-medium truncate">{{ item.name }}</div>
            <div class="text-xs text-gray-400">¥{{ item.price }} × {{ item.quantity }}</div>
          </div>
          <div class="text-sm font-medium">¥{{ item.totalPrice }}</div>
        </div>
        <div class="mt-4 pt-4 border-t border-gray-100 flex justify-between">
          <span class="font-medium">合计</span>
          <span class="text-xl font-bold text-amber-600">¥{{ order.totalAmount }}</span>
        </div>
        <p v-if="cancelError" role="alert" class="mt-4 text-sm text-red-600">{{ cancelError }}</p>
        <div v-if="order.status === 0" class="mt-4 flex gap-3">
          <NuxtLink :to="`/payment/${order.orderNo}`" class="flex-1 text-center py-3 bg-amber-500 text-white font-medium rounded-xl hover:bg-amber-600 transition-colors">去支付</NuxtLink>
          <button type="button" :disabled="cancelling" @click="cancel" class="px-6 py-3 text-red-400 hover:text-red-500 font-medium disabled:opacity-50">取消订单</button>
        </div>
      </div>
      <OrderTracking v-if="[2, 3].includes(Number(order.status))" :key="order.orderNo" :order-no="order.orderNo" />
      <OrderAfterSale :key="order.orderNo" :order-no="order.orderNo" :amount="order.totalAmount" @refunded="showRefunded" />
    </div>
  </div>
</template>

<script setup lang="ts">
const route = useRoute()
const api = useApi()
const auth = useAuthStore()
const order = ref<any>(null)
const loading = ref(true)
const errorMsg = ref('')
const cancelling = ref(false)
const cancelError = ref('')
const { resolveImageUrl } = useImageUrl()

let requestId = 0

async function fetchOrder(id?: string | string[]) {
  const currentRequest = ++requestId
  loading.value = auth.isLoggedIn
  errorMsg.value = ''
  order.value = null
  cancelError.value = ''
  cancelling.value = false
  if (!auth.isLoggedIn || !id) return
  try {
    const res: any = await api.get(`/orders/no/${encodeURIComponent(String(id))}`)
    if (currentRequest !== requestId) return
    if (res.code === 200) {
      const loadedOrder = res.data
      order.value = loadedOrder
      for (const item of order.value?.items || []) {
        void resolveImageUrl(item.image).then(url => {
          if (currentRequest === requestId) item.resolvedImage = url
        })
      }
    } else {
      errorMsg.value = res.message || '订单不存在'
    }
  } catch (e: any) {
    if (currentRequest === requestId) errorMsg.value = e.message || '网络错误'
  } finally {
    if (currentRequest === requestId) loading.value = false
  }
}

onMounted(() => {
  watch([() => route.params.id, () => auth.token], ([id]) => {
    void fetchOrder(id)
  }, { immediate: true, flush: 'sync' })
})
onUnmounted(() => { requestId++ })

function statusClass(status: number) {
  const map: Record<number, string> = { 0: 'text-amber-600', 1: 'text-green-600', 2: 'text-blue-600', 3: 'text-gray-400', 4: 'text-red-400' }
  return map[status] || 'text-gray-400'
}

async function cancel() {
  if (cancelling.value || order.value?.status !== 0) return
  const current = order.value
  const version = requestId
  cancelling.value = true
  cancelError.value = ''
  try {
    const result = await api.put<{ code: number; message?: string }>(`/orders/${encodeURIComponent(current.id)}/cancel`)
    if (version !== requestId) return
    if (result?.code !== 200) throw new Error(result?.message || '取消订单失败，请重试')
    current.status = 4
    current.statusText = '已取消'
  } catch (error) {
    if (version === requestId) cancelError.value = error instanceof Error ? error.message : '取消订单失败，请重试'
  } finally {
    if (version === requestId) cancelling.value = false
  }
}

async function showRefunded() {
  const current = order.value
  if (!current || !auth.isLoggedIn) return
  try {
    const result = await api.get<{ code: number; data?: { status: number; statusText?: string } }>(
      `/orders/no/${encodeURIComponent(current.orderNo)}`)
    if (order.value === current && result.code === 200 && result.data) {
      current.status = result.data.status
      current.statusText = result.data.statusText
    }
  } catch {
    // The separately displayed refund status remains available on request failure.
  }
}
</script>
