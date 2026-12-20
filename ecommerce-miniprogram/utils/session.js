import { shallowRef } from 'vue'

export const token = shallowRef('')
export const userInfo = shallowRef(null)
export let sessionVersion = 0

function validSession(credential, buyer) {
  const id = buyer?.userId
  return typeof credential === 'string' && credential.trim() !== '' &&
    (typeof id === 'string' ? id.trim() !== '' : Number.isSafeInteger(id) && id > 0)
}

function removeStoredSession() {
  for (const key of ['token', 'userInfo']) {
    try {
      uni.removeStorageSync(key)
    } catch {
      // Try both keys. A lone credential or profile cannot restore a session.
    }
  }
}

function restoreSession() {
  try {
    const credential = uni.getStorageSync('token')
    const buyer = uni.getStorageSync('userInfo')
    if (validSession(credential, buyer)) {
      token.value = credential
      userInfo.value = buyer
    } else if (credential || buyer) {
      removeStoredSession()
    }
  } catch {
    // Storage may be temporarily unreadable. Start signed out.
  }
}

restoreSession()

export function saveSession(user) {
  if (!validSession(user?.token, user)) return false
  const buyer = { username: user.username, userId: user.userId }
  try {
    // Write the token last so an interrupted account switch cannot mix buyers.
    if (token.value) uni.removeStorageSync('token')
    uni.setStorageSync('userInfo', buyer)
    uni.setStorageSync('token', user.token)
  } catch {
    clearSession()
    return false
  }
  sessionVersion++
  token.value = user.token
  userInfo.value = buyer
  return true
}

export function clearSession() {
  sessionVersion++
  token.value = ''
  userInfo.value = null
  removeStoredSession()
}

export function checkoutAddressSelectionKey() {
  const buyer = userInfo.value
  return `checkoutAddressId:${buyer?.userId ?? buyer?.username ?? ''}`
}
