import { postJsonSse } from '../../frontend-shared/chatSse.mjs'

const idleTimeoutMs = 60_000

type ChatStreamEvent = {
  event: string
  data: unknown
}

type ChatStreamPayload = {
  question: string
  sessionId?: string
}

type ChatStreamHandlers = {
  onEvent?: (event: ChatStreamEvent) => void
  signal?: AbortSignal
}

export const useChatStream = () => {
  const config = useRuntimeConfig()
  const base = config.public.apiBase as string
  const auth = useAuthStore()

  async function streamKnowledgeChat(payload: ChatStreamPayload, handlers: ChatStreamHandlers = {}) {
    const headers: Record<string, string> = {}
    const token = auth.token
    if (token) {
      headers.Authorization = `Bearer ${token}`
    }

    const idle = new AbortController()
    const signal = handlers.signal ? AbortSignal.any([handlers.signal, idle.signal]) : idle.signal
    let timer: ReturnType<typeof setTimeout> | undefined
    function resetTimeout() {
      clearTimeout(timer)
      timer = setTimeout(() => idle.abort(new DOMException('客服响应超时', 'TimeoutError')), idleTimeoutMs)
    }

    resetTimeout()
    try {
      await postJsonSse({
        url: `${base}/knowledge/chat/stream`,
        payload,
        headers,
        signal,
        onEvent: (event: ChatStreamEvent) => {
          signal.throwIfAborted()
          resetTimeout()
          handlers.onEvent?.(event)
        },
      })
    } catch (error) {
      // Reading an aborted response body can mask the idle timeout as AbortError.
      signal.throwIfAborted()
      throw error
    } finally {
      clearTimeout(timer)
    }
  }

  return {
    streamKnowledgeChat,
  }
}
