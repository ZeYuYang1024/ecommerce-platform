<template>
  <div class="max-w-3xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">优惠券中心</h1>
    <div v-for="(review, id) in claimSession.pending" :key="id" class="mb-4 text-sm text-amber-700">
      <p role="status">
        {{ review.name }} ·
        <template v-if="claimSession.claiming === id">领取结果暂未确认，正在刷新优惠券。</template>
        <template v-else-if="review.foundNewCoupon">已查到新券，本次领取结果待确认</template>
        <template v-else>领取结果待确认</template>
      </p>
      <button type="button" :disabled="claimSession.claiming !== null" class="mt-1" @click="checkClaim(id)">查询领取结果</button>
      <button v-if="review.checked && claimableTemplate(id)" type="button" :disabled="claimSession.claiming !== null"
        class="mt-1 ml-4" @click="claim(id, true)">结束核对并另领一张</button>
      <button v-else-if="review.checked" type="button" :disabled="claimSession.claiming !== null"
        class="mt-1 ml-4" @click="finishCheck(id)">结束核对</button>
    </div>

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
            <div class="font-medium text-gray-900">{{ t.name || '优惠券' }}</div>
            <div class="text-sm text-gray-400 mt-1">{{ couponTerms(t) }}</div>
            <div v-if="t.endTime" class="text-xs text-gray-300 mt-1">有效期至 {{ t.endTime.substring(0,10) }}</div>
          </div>
          <button :disabled="t.expiresAt <= couponNow || t.claimLimitReached || claimSession.claiming !== null || !!claimSession.pending[String(t.id)]" @click="claim(String(t.id))"
            class="px-5 py-2 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-300 text-white text-sm font-medium rounded-lg">
            {{ claimLabel(t) }}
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
            <div class="font-medium text-gray-900">{{ c.name || '优惠券' }}</div>
            <div class="text-sm text-gray-400 mt-1">{{ couponTerms(c) }}</div>
            <div v-if="c.endTime" class="text-xs text-gray-300 mt-1">有效期至 {{ c.endTime.substring(0,10) }}</div>
            <div class="text-xs mt-1" :class="c.status===0?'text-green-500':'text-gray-300'">{{ statusLabel(c.status) }}</div>
          </div>
        </div>
      </div>
      <Pagination v-model:page="myPage" v-model:size="mySize" :total="myTotal" @change="fetchMy" />
    </section>
  </div>
</template>

<script setup lang="ts">
import { couponTerms } from '~/utils/couponDisplay'
import { parsePlatformTime } from '~/utils/platformTime'

const auth = useAuthStore()
const api = useApi()
const route = useRoute()
const available = ref<any[]>([])
const owned = ref<any[]>([])
const couponNow = ref(Date.now())
let couponTimer: ReturnType<typeof setTimeout> | undefined

function withExpiry<T extends { endTime?: string | null }>(coupon: T) {
  return { ...coupon, expiresAt: coupon.endTime == null ? Infinity : parsePlatformTime(coupon.endTime) }
}

const myCoupons = computed(() => owned.value.map(coupon =>
  coupon.status === 0 && coupon.expiresAt <= couponNow.value ? { ...coupon, status: 2 } : coupon))

function refreshCouponTime() {
  clearTimeout(couponTimer)
  couponNow.value = Date.now()
  let nextExpiry = Infinity
  for (const coupon of [...available.value, ...owned.value]) {
    if (coupon.expiresAt > couponNow.value) nextExpiry = Math.min(nextExpiry, coupon.expiresAt)
  }
  if (Number.isFinite(nextExpiry)) {
    couponTimer = setTimeout(refreshCouponTime, Math.min(nextExpiry - couponNow.value, 2 ** 31 - 1))
  }
}

watch([available, owned], refreshCouponTime)
onMounted(() => document.addEventListener('visibilitychange', refreshCouponTime))

const availablePage = ref(1)
const availableSize = ref(10)
const availableTotal = ref(0)
const availableLoading = ref(true)
const availableError = ref('')
let availableRequest = 0
const couponRequestTimeout = 5000
const staleClaimCodes = new Set([70010001, 70010002, 70010003, 70010004, 70010005])
type ClaimResult = { code?: number; message?: string }
type ClaimRecord = { requestId: string; name: string; baseline: string[] }
type ClaimReview = ClaimRecord & { checked: boolean; foundNewCoupon: boolean }
type ClaimSession = {
  version: number
  username?: string | null
  storageKey: string | null
  claiming: string | null
  pending: Record<string, ClaimReview>
  confirmed: Record<string, boolean>
  refreshVersion: number
}
const newClaimSession = (version: number): ClaimSession => ({
  version, username: auth.username, storageKey: null, claiming: null, pending: {}, confirmed: {}, refreshVersion: 0,
})
const claimSession = useState('coupon-claims', () => newClaimSession(-1))
let active = true
onBeforeUnmount(() => {
  active = false
  clearTimeout(couponTimer)
  document.removeEventListener('visibilitychange', refreshCouponTime)
})
const isCurrentSession = (session: ClaimSession) => session === claimSession.value && session.version === auth.sessionVersion && session.username === auth.username

const myPage = ref(1)
const mySize = ref(10)
const myTotal = ref(0)
const myLoading = ref(true)
const myError = ref('')
let myRequest = 0
let claimRefresh: Promise<void[]> | undefined

function statusLabel(s: number) { return ['可使用','已使用','已过期','不可使用'][s]||'' }

async function claimStorageKey(token: string) {
  try {
    const claims = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')
    const buyerId = JSON.parse(atob(claims)).sub
    if (typeof buyerId === 'string' && buyerId) return `coupon-claims:buyer:${buyerId}`
  } catch {
    // Older sessions may only expose a username or an opaque token.
  }
  if (auth.username) return `coupon-claims:name:${auth.username}`
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token))
  return `coupon-claims:session:${btoa(String.fromCharCode(...new Uint8Array(digest)))}`
}

function storedClaims(key: string): Record<string, ClaimRecord> {
  const records = JSON.parse(sessionStorage.getItem(key) ?? '{}')
  if (!records || typeof records !== 'object' || Array.isArray(records)) throw new Error('领取核对记录格式异常')
  return records
}

function restoreClaims(session: ClaimSession, key: string) {
  const pending: Record<string, ClaimReview> = {}
  for (const [id, record] of Object.entries(storedClaims(key))) {
    if (!validCouponId(id) || typeof record?.requestId !== 'string' || !record.requestId
      || !Array.isArray(record.baseline) || !record.baseline.every(validCouponId)) {
      throw new Error('领取核对记录不完整')
    }
    pending[id] = { ...record, checked: false, foundNewCoupon: false }
  }
  session.pending = pending
  session.storageKey = key
}

// Replace or remove only the exact attempt the buyer reviewed.
function updateClaim(session: ClaimSession, id: string, previousId?: string, next?: ClaimRecord) {
  const key = session.storageKey
  if (!isCurrentSession(session) || !key) return false
  try {
    const records = storedClaims(key)
    if (records[id]?.requestId !== previousId) {
      restoreClaims(session, key)
      return false
    }
    if (next) records[id] = next
    else delete records[id]
    if (Object.keys(records).length) sessionStorage.setItem(key, JSON.stringify(records))
    else sessionStorage.removeItem(key)
    delete session.pending[id]
    return true
  } catch {
    if (active) alert('无法保存领取核对记录，请检查浏览器存储后重试')
    return false
  }
}

watch([() => auth.sessionVersion, () => auth.username], async () => {
  owned.value = []
  myTotal.value = 0
  myPage.value = 1
  if (import.meta.client) {
    available.value = []
    availableLoading.value = true
    if (!isCurrentSession(claimSession.value) || !claimSession.value.storageKey) {
      claimSession.value = newClaimSession(auth.sessionVersion)
      const session = claimSession.value
      if (auth.token) {
        const token = auth.token
        try {
          const key = await claimStorageKey(token)
          if (!active || !isCurrentSession(session) || token !== auth.token) return
          restoreClaims(session, key)
        } catch {
          // Keep writes disabled if the previous attempt cannot be read.
        }
      }
    }
    void fetchAvailable()
    void fetchMy()
  }
}, { immediate: true, flush: 'sync' })

watch(() => claimSession.value.refreshVersion, version => {
  if (!active || !version || !isCurrentSession(claimSession.value)) return
  claimRefresh = Promise.all([fetchAvailable(), fetchMy()])
}, { flush: 'sync' })

function refreshClaimLists(session: ClaimSession) {
  session.refreshVersion++
  return active ? claimRefresh : undefined
}

function couponPage(data: { records?: unknown; total?: unknown } | undefined, message: string) {
  const { records, total: raw } = data ?? {}
  const total = typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : raw
  if (!Array.isArray(records) || records.some(row => !row || typeof row !== 'object' || Array.isArray(row)
    || (row.endTime != null && typeof row.endTime !== 'string'))
    || typeof total !== 'number' || !Number.isSafeInteger(total) || total < 0) {
    throw new Error(message)
  }
  return { records: records.map(withExpiry), total }
}

async function fetchAvailable() {
  const request = ++availableRequest
  const token = auth.token
  const isCurrent = () => active && request === availableRequest && token === auth.token
  const page = availablePage.value
  const size = availableSize.value
  const signal = AbortSignal.timeout(couponRequestTimeout)
  availableLoading.value = true
  availableError.value = ''
  try {
    const res: any = await api.get(token ? '/coupons/available/me' : '/coupons/available', { page, size }, { cache: 'no-store', signal })
    if (!isCurrent()) return
    if (res?.code !== 200) throw new Error(res?.message || '可领取优惠券加载失败')
    const { records, total } = couponPage(res.data, '可领取优惠券加载失败')
    availableTotal.value = total
    const lastPage = Math.max(1, Math.ceil(availableTotal.value / size))
    if (page > lastPage) {
      availablePage.value = lastPage
      if (availableTotal.value > 0) {
        await fetchAvailable()
        return
      }
    }
    available.value = records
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
  const isCurrent = () => active && request === myRequest && token === auth.token
  const signal = AbortSignal.timeout(couponRequestTimeout)
  myLoading.value = true
  myError.value = ''
  try {
    const res: any = await api.get('/coupons/mine', { page: myPage.value, size: mySize.value }, { cache: 'no-store', signal })
    if (!isCurrent()) return
    if (res?.code !== 200) throw new Error(res?.message || '我的优惠券加载失败')
    const { records, total } = couponPage(res.data, '我的优惠券加载失败')
    owned.value = records
    myTotal.value = total
  } catch (error) {
    if (isCurrent()) {
      myError.value = signal.aborted ? '我的优惠券加载超时' : error instanceof Error ? error.message : '我的优惠券加载失败'
    }
  } finally {
    if (isCurrent()) myLoading.value = false
  }
}

function claimableTemplate(templateId: string) {
  if (availableLoading.value || availableError.value) return
  return available.value.find(template => String(template.id) === templateId
    && !template.claimLimitReached && template.expiresAt > couponNow.value)
}

function claimLabel(template: { id: string | number; claimLimitReached?: boolean; expiresAt: number }) {
  const id = String(template.id)
  const session = claimSession.value
  if (template.claimLimitReached) return '已达领取上限'
  if (session.claiming === id) return session.pending[id] ? '核对中…' : '领取中…'
  if (session.pending[id]) return '领取结果待确认'
  if (template.expiresAt <= couponNow.value) return '已过期'
  return session.confirmed[id] ? '再领一张' : '立即领取'
}

function validCouponId(id: unknown) {
  if (typeof id === 'string') return /^[1-9]\d*$/.test(id)
  return typeof id === 'number' && Number.isSafeInteger(id) && id > 0
}

async function claimHoldings(templateId: string) {
  const res = await api.get<{ code: number; data?: ({ id?: unknown; userCouponId?: unknown } | null)[] }>(
    '/coupons/mine/summaries', undefined, { cache: 'no-store', signal: AbortSignal.timeout(couponRequestTimeout) },
  ).catch(() => null)
  if (res?.code !== 200 || !Array.isArray(res.data)) return null
  const holdings: string[] = []
  for (const coupon of res.data) {
    if (!coupon || !validCouponId(coupon.id) || !validCouponId(coupon.userCouponId)) return null
    if (String(coupon.id) === templateId) holdings.push(String(coupon.userCouponId))
  }
  return holdings
}

async function reconcileClaim(session: ClaimSession, templateId: string, review: ClaimReview) {
  const [holdings] = await Promise.all([
    claimHoldings(templateId),
    active ? refreshClaimLists(session) : undefined,
  ])
  if (!isCurrentSession(session)) return
  if (!active) refreshClaimLists(session)
  session.pending[templateId] = {
    ...review,
    checked: holdings !== null,
    foundNewCoupon: holdings?.some(id => !review.baseline.includes(id)) ?? review.foundNewCoupon,
  }
}

async function checkClaim(templateId: string) {
  const session = claimSession.value
  const review = session.pending[templateId]
  if (!isCurrentSession(session) || !review || session.claiming !== null) return
  session.claiming = templateId
  try {
    await reconcileClaim(session, templateId, review)
  } finally {
    if (isCurrentSession(session)) session.claiming = null
  }
}

function finishCheck(templateId: string) {
  const session = claimSession.value
  if (isCurrentSession(session) && session.claiming === null && session.pending[templateId]?.checked) {
    updateClaim(session, templateId, session.pending[templateId].requestId)
  }
}

async function claim(templateId: string, another = false) {
  refreshCouponTime()
  const template = claimableTemplate(templateId)
  if (!template) return
  if (!auth.isLoggedIn) { await navigateTo({ path: '/login', query: { returnTo: route.fullPath } }); return }
  const session = claimSession.value
  const pending = session.pending[templateId]
  if (!isCurrentSession(session) || session.claiming !== null) return
  if (!session.storageKey) {
    alert('无法读取领取核对记录，请检查浏览器存储后刷新')
    return
  }
  if (pending && (!another || !pending.checked || !confirm('上次领取仍可能成功。结束核对后，将另外提交一次领取。继续吗？'))) return
  session.claiming = templateId
  try {
    const baseline = await claimHoldings(templateId)
    if (!isCurrentSession(session) || !active) return
    refreshCouponTime()
    if (!claimableTemplate(templateId)) return
    if (!baseline) {
      alert('暂时无法核对已持有的优惠券，请重试')
      return
    }
    const record = {
      requestId: Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join(''),
      name: template.name || '优惠券', baseline,
    }
    if (!updateClaim(session, templateId, pending?.requestId, record)) return
    const res = await api.post<ClaimResult>(`/coupons/claim?templateId=${encodeURIComponent(templateId)}`, undefined, {
      signal: AbortSignal.timeout(couponRequestTimeout),
    })
      .catch((error: { status?: number; body?: ClaimResult } | null) => {
        const status = error?.status
        if (status === undefined || status < 400 || status >= 500 || status === 408 || status === 499) return
        const code = error?.body?.code
        return { code: typeof code === 'number' && code !== 200 ? code : status, message: error?.body?.message }
      })
    if (!isCurrentSession(session)) return
    const code = res?.code
    const rejected = typeof code === 'number' && Number.isInteger(code)
      && ((code >= 400 && code < 500 && code !== 408 && code !== 499) || staleClaimCodes.has(code))
    if (code !== 200 && !rejected) {
      const review = { ...record, checked: false, foundNewCoupon: false }
      session.pending[templateId] = review
      await reconcileClaim(session, templateId, review)
      return
    }
    if (!updateClaim(session, templateId, record.requestId)) return
    if (code === 200) {
      session.confirmed[templateId] = true
      if (active) alert('领取成功')
      await refreshClaimLists(session)
    } else {
      if (staleClaimCodes.has(code)) await refreshClaimLists(session)
      if (active && isCurrentSession(session)) alert(res?.message || '领取失败')
    }
  } finally {
    if (isCurrentSession(session)) session.claiming = null
  }
}
</script>
