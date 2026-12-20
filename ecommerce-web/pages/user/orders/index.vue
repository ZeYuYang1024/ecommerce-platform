<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">我的订单</h1>

    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-400">
      登录后查看订单
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="text-amber-700">去登录</NuxtLink>
    </div>

    <p v-else-if="loading" role="status" class="mt-8 text-center py-16 text-gray-500">正在加载订单…</p>

    <div v-else-if="loadError" class="mt-8 text-center py-16 text-red-600">
      <p role="alert">{{ loadError }}</p>
      <button type="button" class="mt-2 text-amber-700" @click="fetchOrders">重试加载订单</button>
    </div>

    <div v-else-if="orders.length === 0 && total === 0" class="mt-8 text-center py-16 text-gray-400">
      暂无订单
      <NuxtLink to="/" class="text-amber-600">去逛逛 →</NuxtLink>
    </div>

    <div v-else class="mt-8 space-y-4">
      <p v-if="orders.length === 0" class="py-16 text-center text-gray-400">当前页暂无订单</p>
      <article v-for="{ order, cancellation, pendingStatus, refundPending } in orders" :key="order.id" class="bg-white rounded-2xl border border-gray-100 p-6 hover:shadow-md transition-shadow">
        <NuxtLink :to="{ path: `/user/orders/${encodeURIComponent(order.orderNo)}`, query: paginationQuery(page, size) }" class="block">
          <div class="flex justify-between items-center mb-4">
            <span class="text-sm text-gray-400 font-mono">订单号: {{ order.orderNo }}</span>
            <span v-if="pendingStatus" role="status" class="text-sm text-amber-700">{{ pendingStatus }}</span>
            <span v-else-if="refundPending" role="status" class="text-sm text-amber-700">退款中</span>
            <span v-else :class="statusClass(order.status)" class="text-sm font-medium">{{ formatOrderStatus(order.status, order.statusText) }}</span>
          </div>
          <div v-for="{ item, displayName } in orderItemsForDisplay(order.items)" :key="item.id" class="flex items-center gap-4 py-2 border-b border-gray-50 last:border-0">
            <div class="w-14 h-14 bg-gray-50 rounded-lg overflow-hidden">
              <ResolvedImage :source="item.image" :alt="displayName" class="w-full h-full object-cover" />
            </div>
            <div class="flex-1 min-w-0">
              <div class="text-sm font-medium break-words">{{ displayName }}</div>
              <div class="text-xs text-gray-400">¥{{ item.price }} × {{ item.quantity }}</div>
            </div>
            <div class="text-sm font-medium">¥{{ item.totalPrice }}</div>
          </div>
        </NuxtLink>
        <p v-if="cancellation?.phase === 'rejected'" role="alert" class="mt-4 text-sm text-red-600">{{ cancellation.message }}</p>
        <div class="mt-4 flex justify-between items-center">
          <span class="text-sm text-gray-500">共 {{ orderQuantity(order) }} 件</span>
          <div>
            <span class="text-lg font-bold text-amber-600">¥{{ order.totalAmount }}</span>
            <template v-if="order.status === 0 && !pendingStatus">
              <template v-if="paymentExpired(order)">
                <span class="ml-4 text-sm text-gray-500">已超过支付时限</span>
                <NuxtLink :to="`/payment/${order.orderNo}`" class="ml-2 text-sm text-amber-700">查询支付结果</NuxtLink>
              </template>
              <NuxtLink v-else :to="`/payment/${order.orderNo}`" class="ml-4 text-sm px-4 py-2 bg-amber-500 hover:bg-amber-600 text-white font-medium rounded-lg transition-colors">去支付</NuxtLink>
              <button type="button" @click="cancelAndRefresh(order)" class="ml-2 text-sm text-red-400 hover:text-red-500">取消订单</button>
            </template>
            <button v-else-if="pendingStatus && cancellation?.phase === 'unconfirmed'" type="button" @click="checkCancellation(order.orderNo)" class="ml-2 text-sm text-amber-700">重新查询订单</button>
            <NuxtLink v-else-if="refundPending" :to="`/payment/${encodeURIComponent(order.orderNo)}`" class="ml-4 text-sm text-amber-700">查询退款进度</NuxtLink>
          </div>
        </div>
      </article>

      <Pagination v-model:page="page" v-model:size="size" :total="total" @change="changePage" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { orderItemsForDisplay } from '~/utils/orderItemDisplay'
import { isCompensationRefundPending, useOrderCancellation } from '~/composables/useApi'
import { formatOrderStatus } from '../../../../frontend-shared/orderStatus.mjs'

const loadedOrders = ref<any[]>([])
const paymentExpired = usePaymentDeadline(() => loadedOrders.value)
const loading = ref(true)
const page = ref(1)
const size = ref(10)
const total = ref(0)
const loadError = ref('')
const api = useApi()
const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const { cancellations, cancelOrder, checkCancellation, applyCancellation, cancellationStatus } = useOrderCancellation()
const orders = computed(() => loadedOrders.value.map(loaded => {
  const order = applyCancellation(loaded)
  return {
    order,
    cancellation: cancellations.value[order.orderNo],
    pendingStatus: cancellationStatus(order),
    refundPending: isCompensationRefundPending(order),
  }
}))
let latestOrderRequest = 0
let active = true

function queryNumber(value: unknown) {
  return typeof value === 'string' && /^\d+$/.test(value.trim()) ? Number(value) : 0
}

const routePage = computed(() => {
  const value = queryNumber(route.query.page)
  return value > 0 && value <= 2147483647 ? value : 1
})
const routeSize = computed(() => {
  const value = queryNumber(route.query.size)
  return [10, 12, 20, 50, 100].includes(value) ? value : 10
})

function paginationQuery(nextPage: number, nextSize: number) {
  return {
    page: nextPage === 1 ? undefined : String(nextPage),
    size: nextSize === 10 ? undefined : String(nextSize),
  }
}

function listLocation(nextPage: number) {
  return { query: { ...route.query, ...paginationQuery(nextPage, size.value) }, hash: route.hash }
}

function changePage() {
  return router.push(listLocation(page.value))
}

onMounted(() => {
  watch([routePage, routeSize], ([nextPage, nextSize]) => {
    // A zero total already answers the request for the corrected first page.
    const correctedEmpty = nextPage === 1 && nextSize === size.value && !loading.value
      && !loadError.value && total.value === 0
    page.value = nextPage
    size.value = nextSize
    if (!correctedEmpty) void fetchOrders()
  }, { immediate: true })

  watch(() => auth.sessionVersion, () => {
    latestOrderRequest++
    loadedOrders.value = []
    total.value = 0
    loadError.value = ''
    loading.value = auth.isLoggedIn
    if (!auth.isLoggedIn) return
    if (routePage.value !== 1) void router.replace(listLocation(1))
    else void fetchOrders()
  }, { flush: 'sync' })
})

function statusClass(status: number) {
  const map: Record<number, string> = { 0: 'text-amber-600', 1: 'text-green-600', 2: 'text-blue-600', 3: 'text-gray-400', 4: 'text-red-400' }
  return map[status] || 'text-gray-400'
}

function orderQuantity(order: { items?: { quantity?: string | number }[] }) {
  return (order.items || []).reduce((sum, item) => sum + Number(item.quantity || 0), 0)
}

async function fetchOrders(): Promise<void> {
  if (!auth.isLoggedIn) return
  const requestId = ++latestOrderRequest
  const requestedPage = page.value
  const pageSize = size.value
  const signal = AbortSignal.timeout(5000)
  const isCurrent = () => requestId === latestOrderRequest
  loading.value = true
  loadError.value = ''
  try {
    const res = await api.get<{ code: number; message?: string; data?: { records?: unknown; total?: number | string } }>(
      '/orders', { page: requestedPage, size: pageSize }, { cache: 'no-store', signal },
    )
    if (!isCurrent()) return
    if (res?.code !== 200) throw new Error(res?.message || '订单加载失败，请重试')
    const { records, total: rawTotal } = res.data ?? {}
    const orderTotal = typeof rawTotal === 'string' && /^\d+$/.test(rawTotal) ? Number(rawTotal) : rawTotal
    if (!Array.isArray(records) || records.some(order => !order || typeof order !== 'object' || Array.isArray(order))
      || typeof orderTotal !== 'number' || !Number.isSafeInteger(orderTotal) || orderTotal < 0) {
      throw new Error('订单加载失败，请重试')
    }
    const lastPage = Math.max(1, Math.ceil(orderTotal / pageSize))
    if (records.length === 0 && requestedPage > lastPage) {
      if (orderTotal > 0) {
        await router.replace(listLocation(lastPage))
        return
      }
      void router.replace(listLocation(1))
    }
    loadedOrders.value = records
    total.value = orderTotal
  } catch (error) {
    if (isCurrent()) {
      loadError.value = signal.aborted ? '订单加载超时，请重试' : error instanceof Error ? error.message : '订单加载失败，请重试'
    }
  } finally {
    if (isCurrent()) loading.value = false
  }
}

async function cancelAndRefresh(order: { id: string | number; orderNo: string; status: number }) {
  const session = cancellations.value
  if (await cancelOrder(order) && active && session === cancellations.value) {
    await fetchOrders()
  }
}

onBeforeUnmount(() => {
  active = false
  latestOrderRequest++
})
</script>
