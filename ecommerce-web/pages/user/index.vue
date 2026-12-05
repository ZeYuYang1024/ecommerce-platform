<template>
  <div class="max-w-2xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">个人中心</h1>

    <div v-if="member" class="mt-6 bg-gradient-to-r from-amber-50 to-orange-50 rounded-2xl border border-amber-100 p-6">
      <div class="flex items-center justify-between mb-3">
        <div class="flex items-center gap-3">
          <span class="text-2xl">{{ levelIcon }}</span>
          <div>
            <span class="text-sm text-amber-700 font-semibold">{{ member.level?.name || '普通会员' }}</span>
            <div class="text-xs text-amber-500 mt-0.5">积分倍率 {{ member.level?.pointsMultiplier || '1.00' }}x</div>
          </div>
        </div>
        <div class="text-right">
          <div class="text-2xl font-bold text-amber-700">{{ member.availablePoints }}</div>
          <div class="text-xs text-amber-500">可用积分</div>
        </div>
      </div>

      <div v-if="member.nextLevelGrowth" class="mt-3">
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
        <button type="button" class="mt-2 text-amber-700" @click="fetchCheckInStatus">重试查询签到状态</button>
      </template>
      <p v-else-if="checkedIn === null" role="status" class="text-gray-500">签到状态查询中…</p>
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
  nextLevelGrowth: number | null
  availablePoints: number
}

interface CheckInStatus {
  checkedToday: boolean
  pointsAwardedToday: number
}

const member = ref<MemberProfile | null>(null)
const memberError = ref('')
const checkedIn = ref<boolean | null>(null)
const checkInPoints = ref(0)
const checkingIn = ref(false)
const checkInStatusError = ref('')
const checkInError = ref('')
const alreadyCheckedInCode = 10020003
let memberVersion = 0
let sessionVersion = 0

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
  if (!member.value?.nextLevelGrowth) return 100
  return Math.min(100, Math.round(((member.value.growthValue || 0) / member.value.nextLevelGrowth) * 100))
})

async function fetchMember() {
  if (!auth.isLoggedIn) return
  const version = ++memberVersion
  memberError.value = ''
  try {
    const res = await api.get<{ code: number; data?: MemberProfile }>('/member/profile')
    if (version !== memberVersion) return
    if (res?.code !== 200 || res.data?.availablePoints == null) {
      throw new Error('会员资料加载失败')
    }
    member.value = res.data
  } catch {
    if (version === memberVersion) {
      member.value = null
      memberError.value = '会员资料加载失败'
    }
  }
}

async function fetchCheckInStatus() {
  if (!auth.isLoggedIn) return
  const session = sessionVersion
  checkInStatusError.value = ''
  try {
    const res = await api.get<{ code: number; data?: CheckInStatus }>('/member/check-in/status', undefined, { cache: 'no-store' })
    if (session !== sessionVersion) return
    if (res?.code !== 200 || typeof res.data?.checkedToday !== 'boolean') {
      throw new Error('签到状态查询失败')
    }
    checkedIn.value = res.data.checkedToday
    checkInPoints.value = res.data.pointsAwardedToday
  } catch {
    if (session === sessionVersion) checkInStatusError.value = '签到状态查询失败'
  }
}

async function doCheckIn() {
  if (!auth.isLoggedIn || checkedIn.value !== false || checkingIn.value) return
  const session = sessionVersion
  checkingIn.value = true
  checkInError.value = ''
  try {
    const data = await api.post<{ code: number; message?: string; data?: CheckInStatus }>('/member/check-in')
    if (session !== sessionVersion) return
    if (data?.code === 200 || data?.code === alreadyCheckedInCode) {
      checkedIn.value = true
      checkInPoints.value = data.data?.pointsAwardedToday ?? 0
      if (data.code === alreadyCheckedInCode) void fetchCheckInStatus()
      void fetchMember()
    } else {
      checkInError.value = data?.message || '签到失败，请重试'
    }
  } catch (error) {
    if (session === sessionVersion) checkInError.value = error instanceof Error ? error.message : '签到失败，请重试'
  } finally {
    if (session === sessionVersion) checkingIn.value = false
  }
}

onMounted(() => {
  watch(() => auth.token, token => {
    memberVersion++
    sessionVersion++
    member.value = null
    memberError.value = ''
    checkedIn.value = null
    checkInPoints.value = 0
    checkingIn.value = false
    checkInStatusError.value = ''
    checkInError.value = ''
    if (token) {
      void fetchMember()
      void fetchCheckInStatus()
    }
  }, { immediate: true, flush: 'sync' })
})
onBeforeUnmount(() => {
  memberVersion++
  sessionVersion++
})
</script>
