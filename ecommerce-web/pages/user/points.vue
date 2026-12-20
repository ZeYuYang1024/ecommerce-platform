<template>
  <div class="max-w-2xl mx-auto px-4 py-8">
    <div class="flex items-center justify-between gap-4">
      <h1 class="text-2xl font-bold text-gray-900">积分明细</h1>
      <NuxtLink to="/user" class="text-sm text-amber-700 hover:underline">返回个人中心</NuxtLink>
    </div>

    <div v-if="!auth.isLoggedIn" class="mt-6 rounded-2xl border border-gray-100 bg-white p-6 text-center text-gray-500">
      登录后查看积分明细
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="ml-2 text-amber-700 hover:underline">去登录</NuxtLink>
    </div>
    <p v-else-if="loading" role="status" class="mt-6 text-center text-gray-500">积分明细加载中…</p>
    <div v-else-if="loadError" class="mt-6 text-center">
      <p role="alert" class="text-sm text-red-600">{{ loadError }}</p>
      <button type="button" class="mt-3 rounded-lg border border-amber-300 px-4 py-2 text-sm text-amber-700" @click="fetchTransactions">
        重新加载
      </button>
    </div>
    <p v-else-if="!records.length" class="mt-6 text-center text-gray-500">暂无积分明细</p>
    <ul v-else class="mt-6 divide-y divide-gray-100 rounded-2xl border border-gray-100 bg-white px-5">
      <li v-for="record in records" :key="record.id" class="flex items-start justify-between gap-4 py-4">
        <div>
          <p class="font-medium text-gray-900">{{ record.remark || directionLabels[record.direction] }}</p>
          <p class="mt-1 text-sm text-gray-500">{{ formatTime(record.createdAt) }}</p>
          <p v-if="record.expireAt" class="mt-1 text-xs text-gray-500">有效期至 {{ formatTime(record.expireAt) }}</p>
        </div>
        <div class="shrink-0 text-right">
          <p class="font-semibold" :class="record.direction === 'EARN' ? 'text-emerald-700' : 'text-gray-900'">
            {{ record.direction === 'EARN' ? '+' : '−' }}{{ record.amount }}
          </p>
          <p class="mt-1 text-sm text-gray-500">余额 {{ record.balanceAfter }}</p>
        </div>
      </li>
    </ul>
    <Pagination v-if="auth.isLoggedIn" v-model:page="page" v-model:size="size" :total="total" @change="fetchTransactions" />
  </div>
</template>

<script setup lang="ts">
interface PointsTransaction {
  id: string | number
  direction: 'EARN' | 'SPEND' | 'EXPIRE'
  amount: number
  balanceAfter: number
  remark?: string
  expireAt?: string
  createdAt?: string
}

interface TransactionsResponse {
  code: number
  message?: string
  data?: { records: PointsTransaction[]; total: number | string }
}

const auth = useAuthStore()
const api = useApi()
const route = useRoute()
const directionLabels = { EARN: '积分增加', SPEND: '积分扣减', EXPIRE: '积分过期' }
const records = ref<PointsTransaction[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const loading = ref(true)
const loadError = ref('')
const transactionsTimeout = 5000
let request: AbortController | undefined

onMounted(() => {
  watch(() => auth.sessionVersion, () => {
    records.value = []
    total.value = 0
    page.value = 1
    void fetchTransactions()
  }, { immediate: true, flush: 'sync' })
})
onUnmounted(() => request?.abort())

async function fetchTransactions() {
  request?.abort()
  loadError.value = ''
  loading.value = auth.isLoggedIn
  if (!auth.isLoggedIn) return

  const controller = new AbortController()
  request = controller
  const timeout = AbortSignal.timeout(transactionsTimeout)
  const signal = AbortSignal.any([controller.signal, timeout])
  try {
    const response = await api.get<TransactionsResponse>('/member/points/transactions',
      { page: page.value, size: size.value }, { cache: 'no-store', signal })
    signal.throwIfAborted()
    if (response?.code !== 200) throw new Error(response?.message || '积分明细加载失败')
    const { records: rows, total: raw } = response.data ?? {}
    const count = typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : raw
    if (!Array.isArray(rows) || rows.some(row => !row || typeof row !== 'object' || Array.isArray(row)
      || (row.createdAt != null && typeof row.createdAt !== 'string')
      || (row.expireAt != null && typeof row.expireAt !== 'string'))
      || typeof count !== 'number' || !Number.isSafeInteger(count) || count < 0) {
      throw new Error('积分明细加载失败')
    }
    records.value = rows
    total.value = count
  } catch (error) {
    if (!controller.signal.aborted) {
      loadError.value = timeout.aborted ? '积分明细加载超时' : error instanceof Error ? error.message : '积分明细加载失败'
    }
  } finally {
    if (!controller.signal.aborted) {
      request = undefined
      loading.value = false
    }
  }
}

function formatTime(value?: string) {
  return value?.replace('T', ' ').slice(0, 19) || '—'
}
</script>
