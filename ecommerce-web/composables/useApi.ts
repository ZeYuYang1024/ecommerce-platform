const MAX_SAFE = 9007199254740991

// JSON reviver: convert large integers to strings (Snowflake IDs)
function parseBigInt(text: string): any {
  return JSON.parse(text, (key: string, value: any) => {
    if (typeof value === 'number' && Number.isInteger(value) && (value > MAX_SAFE || value < -MAX_SAFE)) {
      return String(value)
    }
    return value
  })
}

function parseBody(text: string): any {
  if (!text.trim()) {
    return null
  }

  try {
    return parseBigInt(text)
  } catch {
    return text
  }
}

export const useApi = () => {
  const config = useRuntimeConfig()
  const base = config.public.apiBase as string
  const auth = useAuthStore()

  async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      ...(options.headers as Record<string, string> || {}),
    }
    const requestToken = auth.token
    const requestSession = auth.sessionVersion
    if (requestToken) {
      headers['Authorization'] = `Bearer ${requestToken}`
    }
    const res = await fetch(`${base}${path}`, { credentials: 'omit', ...options, headers })
    const text = await res.text()
    const body = parseBody(text)

    if (!res.ok) {
      if (res.status === 401 && requestToken && auth.sessionVersion === requestSession) {
        auth.clearSession()
      }
      const error = new Error(typeof body === 'object' && body?.message ? body.message : `HTTP ${res.status}`) as Error & {
        status: number
        body: any
      }
      error.status = res.status
      error.body = body
      throw error
    }

    return body as T
  }

  return {
    get: <T>(path: string, params?: Record<string, any>, options?: RequestInit) => {
      let url = path
      if (params) {
        const qs = Object.entries(params)
          .filter(([, v]) => v !== undefined && v !== null)
          .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
          .join('&')
        if (qs) url += (path.includes('?') ? '&' : '?') + qs
      }
      return request<T>(url, options)
    },
    post: <T>(path: string, body?: any, options?: RequestInit) =>
      request<T>(path, { ...options, method: 'POST', body: JSON.stringify(body) }),
    put: <T>(path: string, body?: any, options?: RequestInit) =>
      request<T>(path, { ...options, method: 'PUT', body: JSON.stringify(body) }),
    delete: <T>(path: string, options?: RequestInit) => request<T>(path, { ...options, method: 'DELETE' }),
  }
}

export type OrderStatus = { status: number; statusText?: string; compensationRefundPending?: boolean }

export function isCompensationRefundPending(order: OrderStatus) {
  return order.status === 4 && order.compensationRefundPending === true
}

type Cancellation =
  | { phase: 'submitting' }
  | { phase: 'checking' | 'unconfirmed'; conflict: boolean }
  | { phase: 'rejected'; message: string }
  | { phase: 'confirmed'; status: OrderStatus }
type CancellationResult = { code: number; message?: string }
type Cancellations = Record<string, Cancellation | undefined>
const orderNotPending = 40010002

function isCancellationRejection(code: number | undefined) {
  return code !== undefined && (
    (code >= 400 && code < 500 && code !== 408 && code !== 499) || [40010001, 40010003, 40010007].includes(code)
  )
}

export function useOrderCancellation() {
  const api = useApi()
  const auth = useAuthStore()
  const session = useState<{ token: string | null; orders: Cancellations }>('order-cancellations', () => ({
    token: null, orders: {},
  }))
  if (import.meta.client) {
    watch(() => auth.token || null, token => {
      if (token !== session.value.token) session.value = { token, orders: {} }
    }, { immediate: true, flush: 'sync' })
  }
  const cancellations = computed(() => session.value.orders)
  const isCurrent = (orders: Cancellations) => !!auth.token && auth.token === session.value.token && orders === cancellations.value

  async function checkCancellation(orderNo: string, automatic = false, conflict = false) {
    const orders = cancellations.value
    const cancellation = orders[orderNo]
    if (!isCurrent(orders) || cancellation?.phase !== (automatic ? 'submitting' : 'unconfirmed')) return
    const statusConflict = conflict || (cancellation.phase === 'unconfirmed' && cancellation.conflict)
    orders[orderNo] = { phase: 'checking', conflict: statusConflict }
    const result = await api.get<{ code: number; data?: OrderStatus & { orderNo: string } }>(
      `/orders/no/${encodeURIComponent(orderNo)}`, undefined, { cache: 'no-store', signal: AbortSignal.timeout(5000) },
    ).catch(() => null)
    if (!isCurrent(orders)) return

    const latest = result?.code === 200 ? result.data : undefined
    // A pending result cannot resolve a status conflict or the first lookup after a timeout.
    if (latest?.orderNo !== orderNo || ![0, 1, 2, 3, 4, 5].includes(latest.status)
      || ((automatic || statusConflict) && latest.status === 0)) {
      orders[orderNo] = { phase: 'unconfirmed', conflict: statusConflict }
    } else if (latest.status === 0) {
      delete orders[orderNo]
    } else {
      const { status, statusText, compensationRefundPending } = latest
      orders[orderNo] = { phase: 'confirmed', status: { status, statusText, compensationRefundPending } }
    }
  }

  async function cancelOrder(order: { id: number | string; orderNo: string; status: number }) {
    const { id, orderNo } = order
    const orders = cancellations.value
    const phase = orders[orderNo]?.phase
    if (!isCurrent(orders) || order.status !== 0 || (phase && phase !== 'rejected')) return false
    orders[orderNo] = { phase: 'submitting' }
    const response = await api.put<CancellationResult>(`/orders/${encodeURIComponent(id)}/cancel`, undefined, {
      signal: AbortSignal.timeout(5000),
    }).catch((error: { status?: number; body?: CancellationResult; message?: string }) => ({
      code: error?.body?.code === orderNotPending ? orderNotPending : error?.status,
      message: error?.message,
    }))
    if (!isCurrent(orders)) return false

    if (response?.code === 200) {
      orders[orderNo] = { phase: 'confirmed', status: { status: 4, statusText: 'CANCELLED' } }
      return true
    }
    if (isCancellationRejection(response?.code)) {
      orders[orderNo] = { phase: 'rejected', message: response?.message || '取消订单失败，请重试' }
    } else {
      await checkCancellation(orderNo, true, response?.code === orderNotPending)
    }
    return false
  }

  function applyCancellation<T extends { orderNo: string; status: number }>(order: T): T {
    const cancellation = cancellations.value[order.orderNo]
    return order.status === 0 && cancellation?.phase === 'confirmed' ? { ...order, ...cancellation.status } : order
  }

  function cancellationStatus(order: { orderNo: string; status: number }) {
    if (order.status !== 0) return ''
    const phase = cancellations.value[order.orderNo]?.phase
    if (phase === 'submitting') return '正在取消订单…'
    if (phase === 'checking') return '正在确认取消结果…'
    if (phase === 'unconfirmed') return '取消结果待确认'
    return ''
  }

  return { cancellations, cancelOrder, checkCancellation, applyCancellation, cancellationStatus }
}
