import { request } from '@/utils/api'
import { clearSession, saveSession, token, userInfo } from '@/utils/session'

let activeLogin = null

function isCurrentLogin(attempt) {
  return Boolean(attempt && attempt === activeLogin && attempt.token === token.value)
}

function logout() {
  activeLogin = null
  clearSession()
}

export function useAuthStore() {
  let loginAttempt = null

  async function login(username, password) {
    const attempt = { token: token.value }
    loginAttempt = attempt
    activeLogin = attempt
    const res = await request({
      url: '/api/v1/auth/login',
      method: 'POST',
      data: { username, password },
      auth: false
    })
    if (isCurrentLogin(attempt) && res.code === 200) {
      const saved = saveSession(res.data)
      attempt.token = token.value
      if (!saved) return { code: -1, message: '登录失败' }
    }
    return res
  }

  function cancelLogin() {
    if (loginAttempt === activeLogin) activeLogin = null
    loginAttempt = null
  }

  return {
    get token() { return token.value },
    get userInfo() { return userInfo.value },
    get isLogin() { return Boolean(token.value) },
    login,
    isCurrentLogin: () => isCurrentLogin(loginAttempt),
    cancelLogin,
    logout
  }
}
