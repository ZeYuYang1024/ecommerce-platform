<template>
  <div class="max-w-sm mx-auto px-4 py-20">
    <h1 class="text-2xl font-bold text-center text-gray-900">登录</h1>
    <div class="mt-8 space-y-4">
      <input v-model="form.username" :disabled="!ready" placeholder="用户名" class="w-full h-12 px-4 rounded-xl border border-gray-200 text-sm" />
      <input v-model="form.password" :disabled="!ready" type="password" placeholder="密码" class="w-full h-12 px-4 rounded-xl border border-gray-200 text-sm" />
      <button @click="doLogin" :disabled="!ready || loading" class="w-full h-12 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 text-white font-medium rounded-xl transition-colors">
        {{ loading ? '登录中...' : '登录' }}
      </button>
      <p v-if="error" role="alert" class="text-sm text-red-500 text-center">{{ error }}</p>
      <p class="text-sm text-gray-400 text-center">
        还没有账号？<NuxtLink :to="{ path: '/register', query: authDestinationQuery(route.query) }" class="text-amber-600">立即注册</NuxtLink>
      </p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { authDestination, authDestinationQuery } from '~/utils/authDestination'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const ready = ref(false)
const loading = ref(false)
const error = ref('')
const form = reactive({ username: '', password: '' })
const disabledAccountCode = 10001006
const credentialError = '登录失败，请检查用户名和密码'
const disabledAccountError = '账号已被禁用，请联系管理员'
let submission: AbortController | undefined

onMounted(() => { ready.value = true })
onBeforeUnmount(() => submission?.abort())
watch(router.currentRoute, () => {
  submission?.abort()
  submission = undefined
  loading.value = false
  error.value = ''
}, { flush: 'sync' })

async function doLogin() {
  if (loading.value) return
  if (!form.username.trim() || !form.password.trim()) {
    error.value = '请输入用户名和密码'
    return
  }
  const destination = authDestination(router.currentRoute.value.query)
  const request = auth.beginAuthRequest()
  submission = request
  error.value = ''
  loading.value = true
  try {
    const result = await auth.login(form, request)
    if (request.signal.aborted || !result) return
    if ('timedOut' in result) {
      error.value = '登录超时，请重试'
    } else if ('invalidSession' in result) {
      error.value = '登录失败，请重试'
    } else if ('errorCode' in result) {
      error.value = result.errorCode === disabledAccountCode ? disabledAccountError : credentialError
    } else if (result.sessionVersion === auth.sessionVersion) {
      await router.push(destination)
    }
  } catch (failure) {
    if (request.signal.aborted) return
    const response = failure as { status?: number; body?: { code?: number; message?: string } } | null
    const status = response?.status
    const code = response?.body?.code
    const message = response?.body?.message
    if (code === disabledAccountCode) {
      error.value = disabledAccountError
    } else if (code === 10001001 || code === 10001003) {
      error.value = credentialError
    } else if (status === undefined) {
      error.value = '网络错误，请稍后重试'
    } else if (status >= 500) {
      error.value = '登录服务暂不可用，请稍后重试'
    } else {
      error.value = typeof message === 'string' && message.trim() ? message : credentialError
    }
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
}
</script>
