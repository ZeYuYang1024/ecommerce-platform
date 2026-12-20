import { postJsonSse } from '../../../frontend-shared/chatSse.mjs'

const idleTimeoutMs = 60_000

export async function postChatStream(url, payload, onEvent, callerSignal) {
  const headers = {}
  const token = localStorage.getItem('token')
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }

  const idle = new AbortController()
  const signal = callerSignal ? AbortSignal.any([callerSignal, idle.signal]) : idle.signal
  let timer
  function resetTimeout() {
    clearTimeout(timer)
    timer = setTimeout(() => idle.abort(new DOMException('问答响应超时', 'TimeoutError')), idleTimeoutMs)
  }

  resetTimeout()
  try {
    await postJsonSse({
      url,
      payload,
      headers,
      signal,
      onEvent(frame) {
        signal.throwIfAborted()
        resetTimeout()
        onEvent(frame)
      },
    })
  } finally {
    clearTimeout(timer)
    // 读取响应体时浏览器可能只返回 AbortError，保留触发取消的原始原因。
    signal.throwIfAborted()
  }
}
