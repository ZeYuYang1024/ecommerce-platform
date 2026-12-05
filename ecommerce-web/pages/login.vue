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

onMounted(() => { ready.value = true })

async function doLogin() {
  if (loading.value) return
  if (!form.username.trim() || !form.password.trim()) {
    error.value = '请输入用户名和密码'
    return
  }
  error.value = ''
  loading.value = true
  try {
    const ok = await auth.login(form)
    if (ok) await router.push(authDestination(route.query))
    else error.value = '登录失败，请检查用户名和密码'
  } catch (failure) {
    const response = failure as { status?: number; body?: { message?: string } } | null
    const status = response?.status
    const message = response?.body?.message
    if (status === undefined) {
      error.value = '网络错误，请稍后重试'
    } else if (status >= 500) {
      error.value = '登录服务暂不可用，请稍后重试'
    } else {
      error.value = typeof message === 'string' && message.trim() ? message : '登录失败，请检查用户名和密码'
    }
  } finally {
    loading.value = false
  }
}
</script>
