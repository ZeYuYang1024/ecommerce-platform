<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">优惠券中心</h1>
    <p v-if="claimOutcomeUnknown" role="status" class="mb-4 text-sm text-amber-700">
      {{ claiming !== null ? '领取结果暂未确认，正在刷新优惠券。' : '领取结果暂未确认，请查看「我的优惠券」。' }}
    </p>

    <section class="mb-12">
      <h2 class="text-lg font-semibold text-gray-800 mb-4">可领取优惠券</h2>
      <div v-if="availableLoading" class="text-center py-8 text-gray-400">加载中...</div>
      <div v-else-if="availableError" class="text-center py-8 text-red-600">
        <span role="alert">{{ availableError }}</span>
        <button @click="fetchAvailable" class="ml-2 text-amber-700">重试</button>
      </div>
      <div v-else-if="available.length===0" class="text-center py-8 text-gray-400">暂无可领取的优惠券</div>
      <div v-else class="grid gap-4">
        <div v-for="t in available" :key="t.id" class="bg-white rounded-2xl border border-gray-100 p-5 flex justify-between items-center">
          <div>
            <div class="font-medium text-gray-900">{{ t.name }}</div>
            <div class="text-sm text-gray-400 mt-1">{{ typeLabel(t.type) }} · {{ discountText(t) }}</div>
            <div class="text-xs text-gray-300 mt-1">有效期至 {{ t.endTime?.substring(0,10) }}</div>
          </div>
          <button :disabled="t.claimLimitReached || claiming !== null" @click="claim(t.id)"
            class="px-5 py-2 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-300 text-white text-sm font-medium rounded-lg">
            {{ t.claimLimitReached ? '已达领取上限' : claiming === t.id ? (claimOutcomeUnknown ? '核对中…' : '领取中…') : '立即领取' }}
          </button>
        </div>
      </div>
      <Pagination v-model:page="availablePage" v-model:size="availableSize" :total="availableTotal" @change="fetchAvailable" />
    </section>

    <section>
      <h2 class="text-lg font-semibold text-gray-800 mb-4">我的优惠券</h2>
      <div v-if="!auth.isLoggedIn" class="text-center py-8 text-gray-400">请先登录</div>
      <div v-else-if="myLoading" class="text-center py-8 text-gray-400">加载中...</div>
      <div v-else-if="myError" class="text-center py-8 text-red-600">
        <span role="alert">{{ myError }}</span>
        <button @click="fetchMy" class="ml-2 text-amber-700">重试</button>
      </div>
      <div v-else-if="myCoupons.length===0" class="text-center py-8 text-gray-400">暂无优惠券</div>
      <div v-else class="grid gap-4">
        <div v-for="c in myCoupons" :key="c.userCouponId" class="bg-white rounded-2xl border border-gray-100 p-5 flex justify-between items-center" :class="{'opacity-50': c.status !== 0}">
          <div>
            <div class="font-medium text-gray-900">{{ c.name }}</div>
            <div class="text-sm text-gray-400 mt-1">{{ discountText(c) }}</div>
            <div class="text-xs mt-1" :class="c.status===0?'text-green-500':'text-gray-300'">{{ statusLabel(c.status) }}</div>
          </div>
        </div>
      </div>
      <Pagination v-model:page="myPage" v-model:size="mySize" :total="myTotal" @change="fetchMy" />
    </section>
  </div>
</template>

<script setup lang="ts">
const auth = useAuthStore()
const api = useApi()
const route = useRoute()
const available = ref<any[]>([])
const myCoupons = ref<any[]>([])

const availablePage = ref(1)
const availableSize = ref(10)
const availableTotal = ref(0)
const availableLoading = ref(true)
const availableError = ref('')
let availableRequest = 0
const claiming = ref<string | number | null>(null)
const claimOutcomeUnknown = ref(false)
let claimRequest = 0
const couponRequestTimeout = 5000
const staleClaimCodes = new Set([70010001, 70010002, 70010003, 70010004, 70010005])
type ClaimResult = { code?: number; message?: string }

const myPage = ref(1)
const mySize = ref(10)
const myTotal = ref(0)
const myLoading = ref(true)
const myError = ref('')
let myRequest = 0

function typeLabel(t: string) { return {FULL_REDUCTION:'满减',DISCOUNT:'折扣',FLAT:'立减'}[t]||t }
function discountText(c: any) {
  if (c.type==='FLAT') return `立减 ¥${c.discountAmount}`
  if (c.type==='DISCOUNT') return `${Number((c.discountRate * 10).toFixed(2))}折`
  return `满${c.minAmount}减${c.discountAmount}`
}
function statusLabel(s: number) { return ['可使用','已使用','已过期','不可使用'][s]||'' }

watch(() => auth.token, () => {
  myCoupons.value = []
  myTotal.value = 0
  myPage.value = 1
  if (import.meta.client) {
    available.value = []
    claimRequest++
    claiming.value = null
    claimOutcomeUnknown.value = false
    void fetchAvailable()
    void fetchMy()
  }
}, { immediate: true })

async function fetchAvailable() {
  const request = ++availableRequest
  const token = auth.token
  const isCurrent = () => request === availableRequest && token === auth.token
  const page = availablePage.value
  const size = availableSize.value
  const signal = AbortSignal.timeout(couponRequestTimeout)
  availableLoading.value = true
  availableError.value = ''
  try {
    const res: any = await api.get(token ? '/coupons/available/me' : '/coupons/available', { page, size }, { cache: 'no-store', signal })
    if (!isCurrent()) return
    if (res?.code !== 200) throw new Error(res?.message || '可领取优惠券加载失败')
    availableTotal.value = Number(res.data?.total || 0)
    const lastPage = Math.max(1, Math.ceil(availableTotal.value / size))
    if (page > lastPage) {
      availablePage.value = lastPage
      if (availableTotal.value > 0) {
        await fetchAvailable()
        return
      }
    }
    available.value = res.data?.records || []
  } catch (error) {
    if (isCurrent()) availableError.value = signal.aborted ? '可领取优惠券加载超时' : error instanceof Error ? error.message : '可领取优惠券加载失败'
  } finally {
    if (isCurrent()) availableLoading.value = false
  }
}

async function fetchMy() {
  const request = ++myRequest
  const token = auth.token
  if (!token) return
  const signal = AbortSignal.timeout(couponRequestTimeout)
  myLoading.value = true
  myError.value = ''
  try {
    const res: any = await api.get('/coupons/mine', { page: myPage.value, size: mySize.value }, { cache: 'no-store', signal })
    if (request !== myRequest || token !== auth.token) return
    if (res?.code !== 200) throw new Error(res?.message || '我的优惠券加载失败')
    myCoupons.value = res.data?.records || []
    myTotal.value = res.data?.total || 0
  } catch (error) {
    if (request === myRequest && token === auth.token) {
      myError.value = signal.aborted ? '我的优惠券加载超时' : error instanceof Error ? error.message : '我的优惠券加载失败'
    }
  } finally {
    if (request === myRequest && token === auth.token) myLoading.value = false
  }
}

async function claim(templateId: string | number) {
  if (!auth.isLoggedIn) { await navigateTo({ path: '/login', query: { returnTo: route.fullPath } }); return }
  if (claiming.value !== null || available.value.find(t => t.id === templateId)?.claimLimitReached) return
  const token = auth.token
  const request = ++claimRequest
  const isCurrent = () => request === claimRequest && token === auth.token
  claiming.value = templateId
  claimOutcomeUnknown.value = false
  try {
    const res = await api.post<ClaimResult>(`/coupons/claim?templateId=${templateId}`, undefined, {
      signal: AbortSignal.timeout(couponRequestTimeout),
    })
      .catch((error: { status?: number; body?: ClaimResult } | null) => {
        const status = error?.status
        if (status === undefined || status < 400 || status >= 500 || status === 408) return
        const code = error?.body?.code
        return { code: typeof code === 'number' && code !== 200 ? code : status, message: error?.body?.message }
      })
    if (!isCurrent()) return
    const code = res?.code
    if (code === 200) {
      alert('领取成功')
    } else if (typeof code !== 'number' || !Number.isInteger(code) || code === 408 || (code >= 500 && code < 600)) {
      claimOutcomeUnknown.value = true
    } else {
      if (staleClaimCodes.has(code)) await fetchAvailable()
      if (isCurrent()) alert(res?.message || '领取失败')
      return
    }
    await Promise.all([fetchAvailable(), fetchMy()])
  } finally {
    if (isCurrent()) claiming.value = null
  }
}
</script>
