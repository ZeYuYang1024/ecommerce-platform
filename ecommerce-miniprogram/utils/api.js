import { clearSession, sessionVersion, token } from './session'

let defaultBase = ''
// #ifdef MP-WEIXIN
defaultBase = 'http://127.0.0.1:8080'
// #endif
export const API_BASE = (import.meta.env.VITE_API_BASE_URL || defaultBase).replace(/\/+$/, '')

export function request(options) {
  const requestToken = options.auth === false ? '' : token.value
  const requestSession = sessionVersion
  return new Promise((resolve) => {
    uni.request({
      url: API_BASE + options.url,
      method: options.method || 'GET',
      data: options.data,
      ...(options.timeout ? { timeout: options.timeout } : {}),
      header: {
        'Content-Type': 'application/json',
        ...(requestToken ? { Authorization: `Bearer ${requestToken}` } : {}),
        ...(options.header || {})
      },
      success({ statusCode, data }) {
        if (statusCode === 401 && requestToken && requestSession === sessionVersion) clearSession()
        if (statusCode >= 400) {
          // A gateway error cannot tell us whether a write reached the service.
          const uncertain = statusCode === 408 || statusCode === 499 || (statusCode >= 500 && statusCode < 600)
          const businessCode = data?.code
          resolve({
            statusCode,
            businessCode,
            uncertain,
            code: uncertain || statusCode === 401 || businessCode === 200 ? statusCode : businessCode || statusCode,
            message: data?.message || (statusCode === 401 ? '请先登录' : '请求失败，请稍后重试'),
            data: null
          })
        } else if (options.requireBusinessCode && !Number.isSafeInteger(data?.code)) {
          resolve({ statusCode, code: -1, uncertain: true, message: '请求结果待确认', data: null })
        } else {
          resolve({ ...(data || { code: statusCode, message: '', data: null }), statusCode })
        }
      },
      fail() {
        resolve({ code: -1, message: '网络开小差了，请重试', data: null })
      }
    })
  })
}

export default { request }
