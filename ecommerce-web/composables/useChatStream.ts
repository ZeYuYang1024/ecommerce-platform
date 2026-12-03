import { postJsonSse } from '../../frontend-shared/chatSse.mjs'

type ChatStreamEvent = {
  event: string
  data: any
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

    await postJsonSse({
      url: `${base}/knowledge/chat/stream`,
      payload,
      headers,
      signal: handlers.signal,
      onEvent: (event) => handlers.onEvent?.(event as ChatStreamEvent),
    })
  }

  return {
    streamKnowledgeChat,
  }
}
