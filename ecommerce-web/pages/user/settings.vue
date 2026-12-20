<template>
  <div class="max-w-2xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">账号设置</h1>

    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-400">
      请先登录后查看个人资料
      <NuxtLink :to="{ path: '/login', query: { returnTo: '/user/settings' } }" class="ml-2 text-amber-600">去登录</NuxtLink>
    </div>
    <div v-else-if="loading" class="mt-8 text-center py-16 text-gray-400">加载中...</div>
    <div v-else-if="loadError" role="alert" class="mt-8 text-center py-8 text-red-600">
      <p>{{ loadError }}</p>
      <button type="button" class="mt-3 rounded-lg bg-amber-500 px-4 py-2 text-white" @click="loadProfile">重试</button>
    </div>
    <div v-else-if="profile" class="mt-8 bg-white rounded-2xl border border-gray-100 p-8 space-y-6">
      <div class="text-center">
        <div class="w-20 h-20 bg-amber-100 rounded-full flex items-center justify-center mx-auto text-amber-700 text-2xl font-bold">
          {{ profile.username?.charAt(0)?.toUpperCase() }}
        </div>
        <h2 class="text-lg font-bold mt-4">{{ profile.username }}</h2>
        <p class="text-sm text-gray-400">注册时间: {{ profile.createdAt }}</p>
      </div>

      <div class="border-t border-gray-100 pt-6">
        <label class="block text-sm font-medium text-gray-700 mb-2">手机号</label>
        <input v-model="phone" class="w-full h-11 px-4 rounded-xl border border-gray-200 text-sm focus:outline-none focus:ring-2 focus:ring-amber-300" placeholder="输入手机号" />
      </div>

      <div>
        <label class="block text-sm font-medium text-gray-700 mb-2">头像 URL</label>
        <input v-model="avatar" class="w-full h-11 px-4 rounded-xl border border-gray-200 text-sm focus:outline-none focus:ring-2 focus:ring-amber-300" placeholder="输入头像链接" />
      </div>

      <button @click="save" :disabled="saving || !hasChanges" class="w-full h-11 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 text-white font-medium rounded-xl transition-colors">
        {{ saving ? '保存中...' : '保存' }}
      </button>
      <p v-if="saved" class="text-center text-green-600 text-sm">保存成功</p>
      <p v-if="saveError" role="alert" class="text-center text-red-600 text-sm">{{ saveError }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">
const api = useApi()
const auth = useAuthStore()
const profile = ref<any>(null)
const phone = ref('')
const avatar = ref('')
const saving = ref(false)
const loading = ref(true)
const loadError = ref('')
const confirmedFields = ref<{ phone: string; avatar: string } | null>(null)
const saved = computed(() => confirmedFields.value?.phone === phone.value && confirmedFields.value?.avatar === avatar.value)
const saveError = ref('')
const unconfirmedUnbind = '未确认手机号已解绑，请刷新后核对个人资料'
let sessionVersion = 0
let sessionRequests = new AbortController()

function profileSignal() {
  return AbortSignal.any([sessionRequests.signal, AbortSignal.timeout(5000)])
}

function normalizePhone(value?: string | null) {
  // Java also treats U+001C–U+001F as whitespace, and MySQL includes NEL.
  return !value || /^[\s\u001c-\u001f\u0085]*$/u.test(value) ? '' : value.trim()
}

async function loadProfile() {
  if (!auth.isLoggedIn) return
  const session = sessionVersion
  const signal = profileSignal()
  loading.value = true
  loadError.value = ''
  try {
    const res: any = await api.get('/auth/me', undefined, { signal })
    signal.throwIfAborted()
    if (session !== sessionVersion) return
    if (res.code !== 200 || !res.data) throw new Error(res.message || '个人资料加载失败，请重试')
    profile.value = res.data
    phone.value = res.data.phone || ''
    avatar.value = res.data.avatar || ''
  } catch (error) {
    if (session !== sessionVersion) return
    loadError.value = signal.aborted
      ? '个人资料加载超时，请重试'
      : error instanceof Error ? error.message : '网络错误，请重试'
  } finally {
    if (session === sessionVersion) loading.value = false
  }
}

onMounted(() => {
  watch(() => auth.sessionVersion, () => {
    sessionVersion++
    sessionRequests.abort()
    sessionRequests = new AbortController()
    profile.value = null
    phone.value = ''
    avatar.value = ''
    loading.value = false
    saving.value = false
    loadError.value = ''
    saveError.value = ''
    confirmedFields.value = null
    if (auth.isLoggedIn) void loadProfile()
  }, { immediate: true, flush: 'sync' })
})
onBeforeUnmount(() => {
  sessionVersion++
  sessionRequests.abort()
})

// Another tab may have updated either field since this profile was loaded.
const changes = computed(() => {
  const fields: { phone?: string; avatar?: string } = {}
  const number = normalizePhone(phone.value)
  if (number !== normalizePhone(profile.value?.phone)) fields.phone = number
  if (avatar.value !== (profile.value?.avatar ?? '')) fields.avatar = avatar.value
  return fields
})
const hasChanges = computed(() => Object.keys(changes.value).length > 0)

async function save() {
  if (!auth.isLoggedIn || !profile.value || saving.value || !hasChanges.value) return
  const session = sessionVersion
  const signal = profileSignal()
  phone.value = normalizePhone(phone.value)
  const submittedFields = { phone: phone.value, avatar: avatar.value }
  const updates = changes.value
  const unbinding = updates.phone === ''
  saving.value = true
  confirmedFields.value = null
  saveError.value = ''
  try {
    const res = await api.put<{ code: number; message?: string; data?: { phone: string | null; avatar: string | null } }>(
      '/auth/me', updates, { signal },
    )
    signal.throwIfAborted()
    if (session !== sessionVersion) return
    if (res?.code !== 200) throw new Error(res?.message || '保存失败，请重试')
    if (!res.data || ('avatar' in updates && res.data.avatar === undefined)
      || ('phone' in updates && res.data.phone === undefined)) {
      throw new Error('未收到完整保存结果，请先核对个人资料是否已更新')
    }
    if (unbinding && res.data.phone !== null) throw new Error(unconfirmedUnbind)
    profile.value = { ...profile.value, ...res.data }
    const confirmed = { phone: normalizePhone(profile.value.phone), avatar: profile.value.avatar ?? '' }
    if (phone.value === submittedFields.phone) phone.value = confirmed.phone
    if (avatar.value === submittedFields.avatar) avatar.value = confirmed.avatar
    confirmedFields.value = confirmed
  } catch (error) {
    if (session !== sessionVersion) return
    const status = error instanceof Error && 'status' in error ? error.status : undefined
    if (signal.aborted) {
      saveError.value = '保存超时，请先核对个人资料是否已更新，再决定是否重新保存'
    } else if (unbinding && typeof status === 'number' && status >= 500) {
      saveError.value = unconfirmedUnbind
    } else {
      saveError.value = error instanceof Error ? error.message : '保存失败，请重试'
    }
  } finally {
    if (session === sessionVersion) saving.value = false
  }
}
</script>
