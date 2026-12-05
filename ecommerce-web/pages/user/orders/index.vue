<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">我的订单</h1>

    <p v-if="cancelError" role="alert" class="mt-4 text-sm text-red-600">{{ cancelError }}</p>

    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-400">
      登录后查看订单
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="text-amber-700">去登录</NuxtLink>
    </div>

    <p v-else-if="loading" role="status" class="mt-8 text-center py-16 text-gray-500">正在加载订单…</p>

    <div v-else-if="loadError" class="mt-8 text-center py-16 text-red-600">
      <p role="alert">{{ loadError }}</p>
      <button type="button" class="mt-2 text-amber-700" @click="fetchOrders">重试加载订单</button>
    </div>

    <div v-else-if="orders.length === 0" class="mt-8 text-center py-16 text-gray-400">
      暂无订单
      <NuxtLink to="/" class="text-amber-600">去逛逛 →</NuxtLink>
    </div>

    <div v-else class="mt-8 space-y-4">
      <article v-for="order in orders" :key="order.id" class="bg-white rounded-2xl border border-gray-100 p-6 hover:shadow-md transition-shadow">
        <NuxtLink :to="`/user/orders/${order.orderNo}`" class="block">
          <div class="flex justify-between items-center mb-4">
            <span class="text-sm text-gray-400 font-mono">订单号: {{ order.orderNo }}</span>
            <span :class="statusClass(order.status)" class="text-sm font-medium">{{ order.status === 5 ? '已退款' : order.statusText }}</span>
          </div>
          <div v-for="item in order.items" :key="item.id" class="flex items-center gap-4 py-2 border-b border-gray-50 last:border-0">
            <div class="w-14 h-14 bg-gray-50 rounded-lg overflow-hidden">
              <img :src="item.resolvedImage || '/placeholder.svg'" class="w-full h-full object-cover" />
            </div>
            <div class="flex-1 min-w-0">
              <div class="text-sm font-medium truncate">{{ item.name }}</div>
              <div class="text-xs text-gray-400">¥{{ item.price }} × {{ item.quantity }}</div>
            </div>
            <div class="text-sm font-medium">¥{{ item.totalPrice }}</div>
          </div>
        </NuxtLink>
        <div class="mt-4 flex justify-between items-center">
          <span class="text-sm text-gray-500">共 {{ orderQuantity(order) }} 件</span>
          <div>
            <span class="text-lg font-bold text-amber-600">¥{{ order.totalAmount }}</span>
            <NuxtLink v-if="order.status === 0" :to="`/payment/${order.orderNo}`" class="ml-4 text-sm px-4 py-2 bg-amber-500 hover:bg-amber-600 text-white font-medium rounded-lg transition-colors">去支付</NuxtLink>
            <button v-if="order.status === 0" type="button" :disabled="cancelling" @click="cancelOrder(order.id)" class="ml-2 text-sm text-red-400 hover:text-red-500 disabled:opacity-50">取消订单</button>
          </div>
        </div>
      </article>

      <Pagination v-model:page="page" v-model:size="size" :total="total" @change="fetchOrders" />
    </div>
  </div>
</template>

<script setup lang="ts">
const orders = ref<any[]>([])
const loading = ref(true)
const page = ref(1)
const size = ref(10)
const total = ref(0)
const cancelling = ref(false)
const cancelError = ref('')
const loadError = ref('')
const api = useApi()
const auth = useAuthStore()
const route = useRoute()
const { primeImageUrls, resolveImageUrl } = useImageUrl()
let latestOrderRequest = 0
let observedAccountToken = auth.token

watch(() => auth.token, token => {
  observedAccountToken = token
  latestOrderRequest += 1
  orders.value = []
  total.value = 0
  page.value = 1
  loadError.value = ''
  cancelError.value = ''
  cancelling.value = false
  loading.value = !!token
  if (import.meta.client && token) void fetchOrders()
}, { flush: 'sync' })

function statusClass(status: number) {
  const map: Record<number, string> = { 0: 'text-amber-600', 1: 'text-green-600', 2: 'text-blue-600', 3: 'text-gray-400', 4: 'text-red-400' }
  return map[status] || 'text-gray-400'
}

function orderQuantity(order: { items?: { quantity?: string | number }[] }) {
  return (order.items || []).reduce((sum, item) => sum + Number(item.quantity || 0), 0)
}

async function fetchOrders() {
  if (!auth.isLoggedIn) return
  const requestId = ++latestOrderRequest
  const token = auth.token
  const isCurrent = () => requestId === latestOrderRequest && token === auth.token && token === observedAccountToken
  loading.value = true
  loadError.value = ''
  try {
    const res: any = await api.get('/orders', { page: page.value, size: size.value })
    if (!isCurrent()) return
    if (res?.code !== 200) throw new Error(res?.message || '订单加载失败，请重试')
    const records = res.data?.records || []
    orders.value = records
    total.value = res.data?.total || 0
    loading.value = false
    const items = orders.value.flatMap((order: any) => order.items || [])
    await primeImageUrls(items.map((item: any) => item.image))
    if (!isCurrent()) return
    await Promise.all(items.map(async (item: any) => {
      item.resolvedImage = await resolveImageUrl(item.image)
    }))
    if (!isCurrent()) return
  } catch (error) {
    if (isCurrent()) {
      loadError.value = error instanceof Error ? error.message : '订单加载失败，请重试'
    }
  } finally {
    if (isCurrent()) loading.value = false
  }
}

async function cancelOrder(id: number | string) {
  const token = auth.token
  if (!token || cancelling.value) return
  cancelling.value = true
  cancelError.value = ''
  try {
    const result = await api.put<{ code: number; message?: string }>(`/orders/${encodeURIComponent(id)}/cancel`)
    if (token !== auth.token) return
    if (result?.code !== 200) throw new Error(result?.message || '取消订单失败，请重试')
    const order = orders.value.find(order => order.id === id)
    if (order) {
      order.status = 4
      order.statusText = '已取消'
    }
    await fetchOrders()
  } catch (error) {
    if (token === auth.token) cancelError.value = error instanceof Error ? error.message : '取消订单失败，请重试'
  } finally {
    if (token === auth.token) cancelling.value = false
  }
}

onMounted(() => fetchOrders())
</script>
