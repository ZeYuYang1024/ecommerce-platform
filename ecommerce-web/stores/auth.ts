import { defineStore } from 'pinia'

export const useAuthStore = defineStore('auth', () => {
  const user = ref<any>(null)
  const token = useCookie('token')
  const username = useCookie('username')

  const isLoggedIn = computed(() => !!token.value)

  async function login(form: { username: string; password: string }) {
    const api = useApi()
    const res: any = await api.post('/auth/login', form)
    if (res.code === 200) {
      token.value = res.data.token
      username.value = res.data.username
      user.value = res.data
      return true
    }
    return false
  }

  async function register(form: { username: string; password: string }) {
    const api = useApi()
    const res: any = await api.post('/auth/register', form)
    if (res.code === 200) {
      token.value = res.data.token
      username.value = res.data.username
      user.value = res.data
      return true
    }
    throw new Error(res.message || '注册失败，请重试')
  }

  function clearSession() {
    token.value = null
    username.value = null
    user.value = null
  }

  function logout() {
    clearSession()
    navigateTo('/')
  }

  return { user, token, username, isLoggedIn, login, register, clearSession, logout }
})
