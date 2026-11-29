<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">限时秒杀</h1>

    <div v-if="loading" class="text-center py-8 text-gray-400">加载中...</div>

    <div v-else-if="sessions.length===0" class="text-center py-16 text-gray-400">
      暂无秒杀活动
      <NuxtLink to="/products" class="text-amber-600 block mt-2">逛逛商品 →</NuxtLink>
    </div>

    <div v-else v-for="s in sessions" :key="s.id" class="mb-12">
      <div class="flex items-center justify-between mb-4">
        <h2 class="text-lg font-semibold text-gray-800">{{ s.name }}</h2>
        <span class="text-sm text-red-500 font-mono">距结束 {{ countdown(s.endTime) }}</span>
      </div>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-4">
        <div v-for="item in itemsBySession[s.id]" :key="item.id" class="bg-white rounded-2xl border border-red-100 p-4 hover:shadow-lg transition-shadow">
          <div class="text-sm font-medium truncate mb-2">{{ item.name }}</div>
          <div class="flex items-baseline gap-2 mb-3">
            <span class="text-xl font-bold text-red-500">¥{{ item.seckillPrice }}</span>
            <span class="text-xs text-gray-400 line-through">¥{{ item.originalPrice }}</span>
          </div>
          <div class="text-xs text-gray-400 mb-3">剩余 {{ item.remainingCount }} 件</div>
          <button
            class="rounded-lg bg-red-500 px-4 py-2 text-sm font-medium text-white hover:bg-red-600 disabled:cursor-not-allowed disabled:bg-gray-300"
            :disabled="submittingItemId !== null || Number(item.remainingCount) <= 0"
            @click="placeOrder(item)"
          >
            {{ submittingItemId === String(item.id) ? '提交中...' : Number(item.remainingCount) <= 0 ? '已售罄' : '立即秒杀' }}
          </button>
        </div>
      </div>
    </div>

    <p v-if="actionMessage" role="alert" class="mb-4 text-center text-sm text-red-600">{{ actionMessage }}</p>
    <NuxtLink v-if="needsAddress" to="/checkout" class="mb-4 block text-center text-sm text-amber-700">
      前往结算页添加收货地址
    </NuxtLink>
    <Pagination v-model:page="page" v-model:size="size" :total="total" @change="fetchData" />
  </div>
</template>

<script setup lang="ts">
const sessions = ref<any[]>([])
const itemsBySession = ref<Record<string,any[]>>({})
const loading = ref(true)
const page = ref(1)
const size = ref(20)
const total = ref(0)
const now = ref(Date.now())
const submittingItemId = ref<string | null>(null)
const actionMessage = ref('')
const needsAddress = ref(false)
let countdownTimer: ReturnType<typeof setInterval> | undefined

onMounted(() => {
  countdownTimer = setInterval(() => { now.value = Date.now() }, 1000)
  fetchData()
})

onUnmounted(() => {
  if (countdownTimer) clearInterval(countdownTimer)
})

async function fetchData() {
  loading.value = true
  try {
    const api = useApi()
    const sRes: any = await api.get('/seckill/sessions', { page: page.value, size: size.value })
    if (sRes.code === 200) {
      sessions.value = sRes.data?.records || []
      total.value = sRes.data?.total || 0
      const iMap: Record<string,any[]> = {}
      await Promise.all(sessions.value.map(async (s: any) => {
        const iRes: any = await api.get('/seckill/items', { sessionId: s.id, page: 1, size: 20 })
        iMap[String(s.id)] = iRes.code === 200 ? (iRes.data?.records || []) : []
      }))
      itemsBySession.value = iMap
    }
  } finally { loading.value = false }
}

function countdown(end: string) {
  const diff = new Date(end).getTime() - now.value
  if (diff <= 0) return '已结束'
  const h = Math.floor(diff/3600000), m = Math.floor((diff%3600000)/60000), s = Math.floor((diff%60000)/1000)
  return `${h}:${String(m).padStart(2,'0')}:${String(s).padStart(2,'0')}`
}

function requestId(itemId: string | number, address: any) {
  const key = `seckill-request:${itemId}`
  const signature = JSON.stringify([itemId, address.id, address.receiverName, address.receiverPhone,
    address.province, address.city, address.district, address.detail])
  const saved = sessionStorage.getItem(key)
  if (saved) {
    try {
      const parsed = JSON.parse(saved)
      if (parsed.signature === signature) return { key, id: parsed.id as string }
    } catch {
      sessionStorage.removeItem(key)
    }
  }

  const id = typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `sk-${Date.now()}-${Math.random().toString(36).slice(2)}`
  sessionStorage.setItem(key, JSON.stringify({ signature, id }))
  return { key, id }
}

async function placeOrder(item: any) {
  if (submittingItemId.value) return
  if (!useAuthStore().isLoggedIn) {
    await navigateTo('/login')
    return
  }

  submittingItemId.value = String(item.id)
  actionMessage.value = ''
  needsAddress.value = false
  try {
    const api = useApi()
    const addressResponse: any = await api.get('/users/addresses')
    if (addressResponse.code !== 200) throw new Error(addressResponse.message || '收货地址加载失败')
    const addresses = addressResponse.data || []
    const address = addresses.find((row: any) => row.isDefault) || addresses[0]
    if (!address) {
      needsAddress.value = true
      actionMessage.value = '参加秒杀前请先添加收货地址。'
      return
    }

    const receiverAddress = [address.province, address.city, address.district, address.detail].filter(Boolean).join('')
    const request = requestId(item.id, address)
    const response: any = await api.post('/seckill/order', {
      itemId: item.id,
      clientRequestId: request.id,
      receiverName: address.receiverName,
      receiverPhone: address.receiverPhone,
      receiverAddress
    })
    if (response.code !== 200 || !response.data) throw new Error(response.message || '秒杀失败，请重试')

    sessionStorage.removeItem(request.key)
    const orderNo = String(response.data)
    for (let attempt = 0; attempt < 10; attempt += 1) {
      const orderResponse: any = await api.get(`/orders/no/${encodeURIComponent(orderNo)}`)
      if (orderResponse.code === 200 && orderResponse.data?.orderNo) {
        await navigateTo(`/payment/${encodeURIComponent(orderNo)}`)
        return
      }
      await new Promise(resolve => setTimeout(resolve, 500))
    }
    await navigateTo('/user/orders')
  } catch (error) {
    actionMessage.value = error instanceof Error ? error.message : '秒杀失败，请重试'
  } finally {
    submittingItemId.value = null
  }
}

</script>
