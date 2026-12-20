import { defineStore } from 'pinia'

type Credentials = { username: string; password: string }
type AuthResponse = { code: number; message?: string; data?: { token: string; username: string } | null }

export const useAuthStore = defineStore('auth', () => {
  const user = ref<any>(null)
  const token = useCookie('token')
  // Keep literal names like "Null" and "undefined". Nuxt also encodes deletions for other tabs.
  const username = useCookie<string | null | undefined>('username', {
    encode: value => encodeURIComponent(value ?? ''),
    decode: value => value ? decodeURIComponent(value) : null,
  })
  const sessionVersion = ref(0)
  let authRequest: AbortController | undefined

  const isLoggedIn = computed(() => !!token.value)

  watch(token, () => { sessionVersion.value++ }, { flush: 'sync' })

  function startSession(data: { token: string; username: string }) {
    const reusedToken = token.value === data.token
    token.value = data.token
    username.value = data.username
    user.value = data
    if (reusedToken) sessionVersion.value++
  }

  function beginAuthRequest() {
    authRequest?.abort()
    authRequest = new AbortController()
    return authRequest
  }

  async function authenticate(action: 'login' | 'register', form: Credentials, request: AbortController) {
    if (request !== authRequest || request.signal.aborted) return
    const version = sessionVersion.value
    const signal = AbortSignal.any([request.signal, AbortSignal.timeout(5000)])
    // Release the form even if the transport ignores cancellation and responds later.
    const cancelled = new Promise<never>((_, reject) => {
      signal.addEventListener('abort', () => reject(signal.reason), { once: true })
    })
    let response: AuthResponse
    try {
      response = await Promise.race([useApi().post<AuthResponse>(`/auth/${action}`, form, { signal }), cancelled])
      signal.throwIfAborted()
    } catch (error) {
      if (request.signal.aborted) return
      if (signal.aborted) return { timedOut: true }
      throw error
    }
    if (request !== authRequest || sessionVersion.value !== version) return
    if (response?.code !== 200) {
      if (action === 'register') throw new Error(response?.message || '注册失败，请重试')
      return { errorCode: response?.code }
    }
    const data = response.data
    if (typeof data?.token !== 'string' || !data.token.trim()
      || typeof data.username !== 'string' || !data.username.trim()) {
      return { invalidSession: true }
    }
    startSession(data)
    return { sessionVersion: version + 1 }
  }

  function login(form: Credentials, request: AbortController) {
    return authenticate('login', form, request)
  }

  function register(form: Credentials, request: AbortController) {
    return authenticate('register', form, request)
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

  return { user, token, username, isLoggedIn, sessionVersion, beginAuthRequest, login, register, clearSession, logout }
})
