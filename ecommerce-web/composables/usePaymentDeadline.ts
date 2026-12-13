import { parsePlatformTime } from '~/utils/platformTime'

type PaymentOrder = { status: number; paymentExpiresAt?: string | null }

function deadline(order: PaymentOrder) {
  return order.status === 0 && typeof order.paymentExpiresAt === 'string'
    ? parsePlatformTime(order.paymentExpiresAt)
    : NaN
}

export function usePaymentDeadline(orders: () => PaymentOrder[]) {
  const now = ref(Date.now())
  const deadlines = computed(() => orders().map(deadline))
  let timer: ReturnType<typeof setTimeout> | undefined

  function refresh() {
    clearTimeout(timer)
    now.value = Date.now()
    // One timer covers the entire page, including orders with identical deadlines.
    const next = Math.min(...deadlines.value.filter(time => time > now.value))
    if (Number.isFinite(next)) {
      timer = setTimeout(refresh, Math.min(next - now.value, 2_147_483_647))
    }
  }

  function onVisibilityChange() {
    if (!document.hidden) refresh()
  }

  onMounted(() => {
    watch(deadlines, refresh, { immediate: true })
    document.addEventListener('visibilitychange', onVisibilityChange)
    window.addEventListener('pageshow', refresh)
  })
  onBeforeUnmount(() => {
    clearTimeout(timer)
    document.removeEventListener('visibilitychange', onVisibilityChange)
    window.removeEventListener('pageshow', refresh)
  })

  // Missing or invalid timestamps leave the payment page to verify eligibility.
  return (order: PaymentOrder) => now.value >= deadline(order)
}
