<template>
  <div class="max-w-sm mx-auto px-4 py-20">
    <h1 class="text-2xl font-bold text-center text-gray-900">登录</h1>
    <div class="mt-8 space-y-4">
      <input v-model="form.username" :disabled="!ready" placeholder="用户名" class="w-full h-12 px-4 rounded-xl border border-gray-200 text-sm" />
      <input v-model="form.password" :disabled="!ready" type="password" placeholder="密码" class="w-full h-12 px-4 rounded-xl border border-gray-200 text-sm" />
      <button @click="doLogin" :disabled="!ready || loading" class="w-full h-12 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 text-white font-medium rounded-xl transition-colors">
        {{ loading ? '登录中...' : '登录' }}
      </button>
      <p v-if="error" class="text-sm text-red-500 text-center">{{ error }}</p>
      <p class="text-sm text-gray-400 text-center">
        还没有账号？<NuxtLink to="/register" class="text-amber-600">立即注册</NuxtLink>
      </p>
    </div>
  </div>
</template>

<script setup lang="ts">
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const ready = ref(false)
const loading = ref(false)
const error = ref('')
const form = reactive({ username: '', password: '' })

onMounted(() => { ready.value = true })

function safeReturnTo(value: unknown): string | null {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//') || value.includes('\\\\')) return null
  try {
    const target = new URL(value, window.location.origin)
    if (target.origin !== window.location.origin || target.pathname === '/login' || target.pathname.startsWith('/login/')) return null
    return `${target.pathname}${target.search}${target.hash}`
  } catch {
    return null
  }
}

async function doLogin() {
  error.value = ''
  loading.value = true
  try {
    const ok = await auth.login(form)
    if (ok) {
      const { product, sku, returnTo } = route.query
      const destination = safeReturnTo(returnTo)
      if (destination) {
        await router.push(destination)
      } else if (typeof product === 'string' && /^\d+$/.test(product)) {
        await router.push({ path: `/products/${product}`, query: typeof sku === 'string' && /^\d+$/.test(sku) ? { sku } : {} })
      } else {
        await router.push('/')
      }
    }
    else error.value = '登录失败，请检查用户名和密码'
  } catch { error.value = '网络错误' }
  finally { loading.value = false }
}
</script>
