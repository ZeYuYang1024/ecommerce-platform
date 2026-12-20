<template>
  <div class="max-w-2xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">个人中心</h1>

    <div v-if="member" class="mt-6 bg-gradient-to-r from-amber-50 to-orange-50 rounded-2xl border border-amber-100 p-6">
      <div class="flex items-center justify-between mb-3">
        <div class="flex items-center gap-3">
          <span class="text-2xl">{{ levelIcon }}</span>
          <div>
            <span class="text-sm text-amber-700 font-semibold">{{ member.level?.name || '普通会员' }}</span>
            <div class="text-xs text-amber-500 mt-0.5">积分倍率 {{ member.level?.pointsMultiplier ?? '1.00' }}x</div>
          </div>
        </div>
        <div class="text-right">
          <div class="text-2xl font-bold text-amber-700">{{ member.availablePoints }}</div>
          <div class="text-xs text-amber-500">可用积分</div>
        </div>
      </div>

      <div v-if="progressPercent !== null" class="mt-3">
        <div class="flex justify-between text-xs text-amber-600 mb-1">
          <span>成长值 {{ member.growthValue || 0 }}</span>
          <span>下一等级 {{ member.nextLevelGrowth }}</span>
        </div>
        <div class="w-full bg-amber-200 rounded-full h-2">
          <div class="bg-amber-500 h-2 rounded-full transition-all" :style="{ width: progressPercent + '%' }"></div>
        </div>
      </div>
    </div>
    <div v-else-if="auth.isLoggedIn" class="mt-6 rounded-2xl border border-amber-100 p-6 text-sm">
      <template v-if="memberError">
        <p role="alert" class="text-red-600">{{ memberError }}</p>
        <button type="button" class="mt-2 text-amber-700" @click="fetchMember">重试加载会员资料</button>
      </template>
      <p v-else role="status" class="text-gray-500">会员资料加载中…</p>
    </div>

    <div v-if="auth.isLoggedIn" class="mt-3 text-right text-sm">
      <template v-if="checkInStatusError">
        <p role="alert" class="text-red-600">{{ checkInStatusError }}</p>
        <button type="button" class="mt-2 text-amber-700" @click="refreshCheckIn">重试查询签到状态</button>
      </template>
      <p v-else-if="checkedIn === null" role="status" class="text-gray-500">{{ confirmingCheckIn ? '正在确认签到结果…' : '签到状态查询中…' }}</p>
      <button
        v-else
        type="button"
        class="text-sm px-4 py-2 rounded-lg border border-amber-300 text-amber-700 hover:bg-amber-50 transition-colors disabled:opacity-60 disabled:cursor-not-allowed"
        :disabled="checkedIn || checkingIn"
        @click="doCheckIn"
      >
        {{ checkedIn ? '今日已签到' : checkingIn ? '签到中…' : '每日签到' }}
      </button>
      <p v-if="checkedIn && checkInPoints > 0" class="mt-2 text-amber-700">今日签到获得 {{ checkInPoints }} 积分</p>
    </div>
    <p v-if="checkInError" role="alert" class="mt-2 text-right text-sm text-red-600">{{ checkInError }}</p>

    <div class="mt-6 bg-white rounded-2xl border border-gray-100 p-6 space-y-4">
      <div class="flex items-center justify-between py-2">
        <span class="text-gray-500">用户名</span>
        <span class="font-medium">{{ auth.username }}</span>
      </div>
      <div class="border-t border-gray-50 pt-4 space-y-3">
        <NuxtLink to="/user/orders" class="flex items-center justify-between py-2 hover:text-amber-600 transition-colors">
          <span>我的订单</span>
          <span class="text-gray-300">→</span>
        </NuxtLink>
        <NuxtLink to="/user/points" class="flex items-center justify-between py-2 hover:text-amber-600 transition-colors">
          <span>积分明细</span>
          <span class="text-gray-300">→</span>
        </NuxtLink>
        <NuxtLink v-if="auth.isLoggedIn" to="/user/settings" class="flex items-center justify-between py-2 hover:text-amber-600 transition-colors">
          <span>账号设置</span>
          <span class="text-gray-300">→</span>
        </NuxtLink>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
const auth = useAuthStore()
const api = useApi()

interface MemberProfile {
  level?: { name: string; levelCode: string; sortOrder: number; pointsMultiplier: number | string }
  growthValue: number
  totalGrowthValue: number
  nextLevelGrowth: number | string | null
  availablePoints: number
}

interface CheckInStatus {
  checkedToday: boolean
  pointsAwardedToday: number
}

const member = ref<MemberProfile | null>(null)
const memberError = ref('')
const lastStatus = ref<CheckInStatus | null>(null)
const loadingStatus = ref(false)
const checkingIn = ref(false)
const confirmingCheckIn = ref(false)
const checkInStatusError = ref('')
const checkedIn = computed(() => loadingStatus.value || checkInStatusError.value ? null : lastStatus.value?.checkedToday ?? null)
const checkInPoints = computed(() => lastStatus.value?.pointsAwardedToday ?? 0)
const checkInError = ref('')
const alreadyCheckedInCode = 10020003
const concurrentCheckInCode = 10020007
const memberRequestTimeout = 5000
let memberVersion = 0
let checkInStatusVersion = 0
let sessionVersion = 0
let checkInTimer: ReturnType<typeof setTimeout> | undefined
let nextCheckInDay = 0

function refreshCheckIn() {
  if (!checkingIn.value) void fetchCheckInStatus()
}

function onVisibilityChange() {
  if (!document.hidden) refreshCheckIn()
}

function scheduleCheckInRefresh() {
  clearTimeout(checkInTimer)
  // The platform day rolls over at midnight in Shanghai, regardless of browser timezone.
  const day = 24 * 60 * 60 * 1000
  const now = Date.now()
  const delay = day - (now + 8 * 60 * 60 * 1000) % day
  nextCheckInDay = now + delay
  checkInTimer = setTimeout(refreshCheckIn, delay)
}

const levelIcon = computed(() => {
  const map: Record<string, string> = {
    REGULAR: '🥉',
    SILVER: '🥈',
    GOLD: '🥇',
    DIAMOND: '💎'
  }
  return map[member.value?.level?.levelCode || ''] || '🥉'
})

const progressPercent = computed(() => {
  const threshold = Number(member.value?.nextLevelGrowth)
  if (!Number.isFinite(threshold) || threshold <= 0) return null
  const growth = Number(member.value?.growthValue ?? 0)
  if (!Number.isFinite(growth)) return null
  return Math.max(0, Math.min(100, Math.round(growth / threshold * 100)))
})

async function fetchMember() {
  if (!auth.isLoggedIn) return
  const version = ++memberVersion
  const signal = AbortSignal.timeout(memberRequestTimeout)
  member.value = null
  memberError.value = ''
  try {
    const res = await api.get<{ code: number; data?: MemberProfile }>('/member/profile', undefined, { cache: 'no-store', signal })
    if (version !== memberVersion) return
    if (res?.code !== 200 || res.data?.availablePoints == null) {
      throw new Error('会员资料加载失败')
    }
    member.value = res.data
  } catch {
    if (version === memberVersion) {
      memberError.value = signal.aborted ? '会员资料加载超时' : '会员资料加载失败'
    }
  }
}

async function fetchCheckInStatus(source: 'initial' | 'refresh' = 'refresh') {
  if (!auth.isLoggedIn) return
  scheduleCheckInRefresh()
  const session = sessionVersion
  const version = ++checkInStatusVersion
  const isCurrent = () => session === sessionVersion && version === checkInStatusVersion
  loadingStatus.value = true
  checkInError.value = ''
  checkInStatusError.value = ''
  try {
    const res = await api.get<{ code: number; data?: CheckInStatus }>('/member/check-in/status', undefined, {
      cache: 'no-store', signal: AbortSignal.timeout(memberRequestTimeout),
    })
    if (!isCurrent()) return
    if (res?.code !== 200 || typeof res.data?.checkedToday !== 'boolean' || !Number.isFinite(res.data.pointsAwardedToday)) {
      throw new Error('签到状态查询失败')
    }
    const previous = lastStatus.value
    lastStatus.value = res.data
    // The initial query already runs alongside a profile read. A later first success may reflect a new check-in.
    const refreshProfile = previous
      ? previous.checkedToday !== res.data.checkedToday || previous.pointsAwardedToday !== res.data.pointsAwardedToday
      : source === 'refresh' && res.data.checkedToday
    if (refreshProfile) void fetchMember()
    if (confirmingCheckIn.value) {
      confirmingCheckIn.value = false
      if (!res.data.checkedToday) checkInError.value = '今日尚未签到，可以重新签到'
    }
  } catch {
    if (isCurrent()) {
      checkInStatusError.value = confirmingCheckIn.value ? '签到结果待确认，请重试查询签到状态' : '签到状态查询失败'
    }
  } finally {
    if (isCurrent()) loadingStatus.value = false
  }
}

type CheckInResult = { code?: number; message?: string; data?: CheckInStatus }

function isCheckInRejection(code?: number) {
  return code !== undefined && code !== alreadyCheckedInCode && code !== concurrentCheckInCode
    && ((code >= 400 && code < 500 && code !== 408 && code !== 499) || code >= 600)
}

async function doCheckIn() {
  if (!auth.isLoggedIn || checkedIn.value !== false || checkingIn.value) return
  const session = sessionVersion
  checkInStatusVersion++
  checkingIn.value = true
  checkInError.value = ''
  try {
    const result = await api.post<CheckInResult>('/member/check-in', undefined, { signal: AbortSignal.timeout(memberRequestTimeout) })
      .catch((error: { status?: number; body?: CheckInResult; message?: string }): CheckInResult => ({
        code: error.body?.code ?? error.status,
        message: error.message,
      }))
    if (session !== sessionVersion) return
    if (result?.code === 200 && result.data?.checkedToday === true && Number.isFinite(result.data.pointsAwardedToday)) {
      lastStatus.value = result.data
      void fetchMember()
    } else if (isCheckInRejection(result?.code)) {
      checkInError.value = result?.message || '签到失败，请重试'
    } else {
      confirmingCheckIn.value = true
      await fetchCheckInStatus()
    }
  } finally {
    if (session === sessionVersion) {
      checkingIn.value = false
      // A write or its confirmation may have spanned midnight.
      if (Date.now() >= nextCheckInDay) refreshCheckIn()
    }
  }
}

onMounted(() => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  watch(() => auth.sessionVersion, () => {
    clearTimeout(checkInTimer)
    memberVersion++
    sessionVersion++
    member.value = null
    memberError.value = ''
    lastStatus.value = null
    loadingStatus.value = false
    checkingIn.value = false
    confirmingCheckIn.value = false
    checkInStatusError.value = ''
    checkInError.value = ''
    if (auth.isLoggedIn) {
      void fetchMember()
      void fetchCheckInStatus('initial')
    }
  }, { immediate: true, flush: 'sync' })
})
onBeforeUnmount(() => {
  clearTimeout(checkInTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  memberVersion++
  sessionVersion++
})
</script>
