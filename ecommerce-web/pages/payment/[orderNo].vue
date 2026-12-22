<template>
  <div class="max-w-4xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">确认支付</h1>

    <div v-if="order" class="mt-8 grid md:grid-cols-3 gap-8">
      <div class="md:col-span-2 min-w-0 space-y-6">
        <div class="bg-white rounded-2xl border border-gray-100 p-6">
          <h3 class="font-medium text-gray-900 mb-4">订单信息</h3>
          <div class="text-sm text-gray-400 font-mono">订单号: {{ order.orderNo }}</div>
          <div v-for="{ item, displayName } in orderItemsForDisplay(order.items)" :key="item.id" class="flex items-center gap-4 py-3 border-b border-gray-50 last:border-0">
            <div class="w-12 h-12 bg-gray-50 rounded-lg overflow-hidden flex-shrink-0">
              <ResolvedImage :source="item.image" :alt="displayName" class="w-full h-full object-cover" />
            </div>
            <div class="flex-1 min-w-0">
              <div class="text-sm font-medium break-words">{{ displayName }}</div>
              <div class="text-xs text-gray-400">¥{{ item.price }} x {{ item.quantity }}</div>
            </div>
            <div class="text-sm font-medium">¥{{ item.totalPrice }}</div>
          </div>
        </div>
      </div>

      <div class="bg-white rounded-2xl border border-gray-100 p-6 h-fit sticky top-20">
        <div class="text-sm text-gray-500 flex justify-between py-2">
          <span>订单金额</span><span v-if="validAmount">¥{{ order.totalAmount }}</span><span v-else>—</span>
        </div>
        <div class="border-t border-gray-100 mt-2 pt-4 flex justify-between">
          <span class="font-medium">{{ paymentStatus }}</span>
          <span v-if="canPay" class="text-xl font-bold text-amber-600">¥{{ order.totalAmount }}</span>
        </div>
        <button v-if="canPay" @click="doPay" :disabled="paying" class="mt-6 w-full h-12 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 text-white font-medium rounded-xl transition-colors">
          {{ paying ? '支付中...' : '确认支付' }}
        </button>
        <div v-else class="mt-4 text-center">
          <div v-if="paid" class="text-green-600 text-lg font-bold">支付成功！</div>
          <NuxtLink to="/user/orders" class="text-sm text-amber-600 hover:text-amber-700 mt-2 inline-block">查看订单 →</NuxtLink>
        </div>
        <div v-if="errorMsg" class="mt-4 text-center text-red-500 text-sm">{{ errorMsg }}</div>
        <button v-if="paymentUnknown || compensationRefundPending" type="button" :disabled="checkingPayment" class="mt-3 text-sm text-amber-700" @click="checkPaymentResult('manual')">
          {{ checkingPayment ? '查询中…' : '查询支付结果' }}
        </button>
      </div>
    </div>

    <div v-else-if="loadError" class="mt-8 text-center py-16">
      <p role="alert" class="text-gray-400 text-lg">{{ loadError }}</p>
      <NuxtLink v-if="!auth.isLoggedIn" :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="mt-4 inline-block text-amber-600 hover:text-amber-700 font-medium">去登录</NuxtLink>
      <template v-else>
        <button v-if="canRetryLoad" type="button" class="mt-4 mr-4 text-amber-700 font-medium" @click="loadOrder">重试加载订单</button>
        <NuxtLink to="/user/orders" class="mt-4 inline-block text-amber-600 hover:text-amber-700 font-medium">查看我的订单 →</NuxtLink>
      </template>
    </div>

    <p v-else role="status" class="mt-8 text-center py-16 text-gray-400">正在加载订单…</p>
  </div>
</template>

<script setup lang="ts">
import { amountCents } from '~/utils/checkoutSnapshot'
import type { OrderStatus } from '~/composables/useApi'
import { orderItemsForDisplay } from '~/utils/orderItemDisplay'
import { parsePlatformTime } from '~/utils/platformTime'

type PaymentResponse = {
  code: number
  message?: string
  data?: { orderNo: string; status: number }
}

function receiptStatus(response: PaymentResponse | null, orderNo: string) {
  if (response?.code !== 200 || response.data?.orderNo !== orderNo) return
  const status = response.data.status
  if (status === 1 || status === 2 || status === 3) return status
}

const route = useRoute()
const api = useApi()
const auth = useAuthStore()
const order = ref<any>(null)
const paying = ref(false)
const paid = ref(false)
const checkingPayment = ref(false)
const paymentUnknown = ref(false)
const refunding = ref(false)
const orderNotFoundCode = 40010001
const paymentNotFoundCode = 50010001
const alreadyPaidCode = 50010002
const orderNotPayableCode = 50010003
const paymentExpiredCode = 50010020
const now = ref(0)
const expiredByServer = ref(false)
let paymentRejection: number | undefined
let paymentRetryBlocked = false
const orderStatus = computed(() => order.value?.status)
const compensationRefundPending = computed(() => orderStatus.value === 4 && order.value.compensationRefundPending === true)
const expiresAt = computed(() => {
  const deadline = order.value?.paymentExpiresAt
  return typeof deadline === 'string' ? parsePlatformTime(deadline) : NaN
})
const expired = computed(() => expiredByServer.value || (orderStatus.value === 0 && now.value >= expiresAt.value))
const validAmount = computed(() => amountCents(order.value?.totalAmount) !== undefined)
const canPay = computed(() => auth.isLoggedIn && validAmount.value && orderStatus.value === 0 && !paid.value && !checkingPayment.value && !paymentUnknown.value && !expired.value)
const paymentStatus = computed(() => {
  if (compensationRefundPending.value) return '退款中'
  if (checkingPayment.value) return '正在确认支付状态…'
  if (paid.value) return '已支付'
  if (refunding.value) return '退款中'
  if (paymentUnknown.value) return '支付结果待确认'
  if (expired.value) return '订单已超过支付时限'
  return ({ 0: '待支付', 4: '已取消', 5: '已退款' } as Record<number, string>)[orderStatus.value] || '当前订单不可支付'
})
const errorMsg = ref('')
const loadError = ref('')
const canRetryLoad = ref(false)

let paymentClock: ReturnType<typeof setInterval> | undefined
let paymentContext = 0

onBeforeUnmount(() => {
  paymentContext++
  clearInterval(paymentClock)
})

onMounted(() => {
  now.value = Date.now()
  paymentClock = setInterval(() => { now.value = Date.now() }, 1000)
  watch([() => auth.sessionVersion, () => route.params.orderNo], loadOrder, { immediate: true, flush: 'sync' })
})

async function loadOrder() {
  const context = ++paymentContext
  order.value = null
  paid.value = false
  paying.value = false
  checkingPayment.value = false
  paymentUnknown.value = false
  refunding.value = false
  paymentRejection = undefined
  paymentRetryBlocked = false
  expiredByServer.value = false
  errorMsg.value = ''
  loadError.value = ''
  canRetryLoad.value = false
  if (!auth.isLoggedIn) {
    loadError.value = '请先登录后查看订单'
    return
  }
  const orderNo = route.params.orderNo
  if (typeof orderNo !== 'string' || !orderNo) {
    loadError.value = '缺少订单号'
    return
  }
  const res: any = await api.get(`/orders/no/${encodeURIComponent(orderNo)}`, undefined, {
    cache: 'no-store', signal: AbortSignal.timeout(5000),
  }).catch((error: { body?: { code?: number; message?: string } }) => ({
    code: error?.body?.code, message: error?.body?.message,
  }))
  if (context !== paymentContext) return
  if (res?.code === 200 && res.data?.orderNo === orderNo) {
    order.value = res.data
    if (compensationRefundPending.value || [0, 1, 2, 3].includes(res.data.status)) await checkPaymentResult('initial')
  } else {
    canRetryLoad.value = res?.code !== orderNotFoundCode
    loadError.value = canRetryLoad.value ? res?.message || '订单加载失败，请重试' : '订单不存在'
  }
}

async function checkPaymentResult(mode: 'initial' | 'automatic' | 'manual') {
  if (!auth.isLoggedIn || checkingPayment.value || !order.value) return
  const context = paymentContext
  const orderNo = encodeURIComponent(order.value.orderNo)
  checkingPayment.value = true
  errorMsg.value = ''

  const res = await api.get<PaymentResponse>(
    `/payment/orders/${orderNo}`, undefined, { cache: 'no-store', signal: AbortSignal.timeout(5000) }
  ).catch(() => null)
  if (context !== paymentContext) return

  const status = receiptStatus(res, order.value.orderNo)
  const notFound = res?.code === paymentNotFoundCode
  if (status === 1 || status === 2) paymentRetryBlocked = true
  // A stale paid receipt or missing record cannot reverse an observed refund.
  const refundInProgress = refunding.value || status === 2
  // Only the initial lookup already has a fresh order. Compensation can follow a charge.
  let orderConfirmed = mode === 'initial'
  if (status === 3) {
    order.value.status = 5
  } else if (paymentRejection || (status === 1 && !orderConfirmed) || (mode === 'manual' && notFound)) {
    const latest = await api.get<{ code: number; data?: OrderStatus & { orderNo: string; paymentExpiresAt?: string; totalAmount?: unknown } }>(
      `/orders/no/${orderNo}`, undefined, { cache: 'no-store', signal: AbortSignal.timeout(5000) }
    ).catch(() => null)
    if (context !== paymentContext) return
    const current = latest?.code === 200 ? latest.data : undefined
    // A pending order may lag the payment event, but cannot resolve an explicit conflict.
    if (current && current.orderNo === order.value.orderNo
      && ([1, 2, 3, 4, 5].includes(current.status) || (!paymentRejection && orderStatus.value === 0 && current.status === 0))
      && ((!compensationRefundPending.value && !refundInProgress) || current.status === 5)) {
      order.value.totalAmount = current.totalAmount
      order.value.status = current.status
      order.value.compensationRefundPending = current.compensationRefundPending
      order.value.paymentExpiresAt = current.paymentExpiresAt
      orderConfirmed = true
    }
  }
  const closed = orderStatus.value === 4 || orderStatus.value === 5
  refunding.value = refundInProgress && !closed
  paid.value = status === 1 && orderConfirmed && !closed && !refunding.value
  // The original submission may still commit after the automatic lookup.
  const noPayment = mode !== 'automatic' && notFound && orderConfirmed && validAmount.value && orderStatus.value === 0
    && Number.isFinite(expiresAt.value) && !order.value.compensationRefundPending && !paymentRejection && !paymentRetryBlocked
  paymentUnknown.value = !paid.value && !closed && !noPayment
  now.value = Date.now()
  if (paymentUnknown.value && !refunding.value) {
    errorMsg.value = orderStatus.value === 0 && !validAmount.value
      ? '订单金额异常，请重新查询' : '暂未确认支付结果，请继续查询'
  } else if (mode === 'manual' && noPayment && !expired.value) {
    errorMsg.value = '暂未查到支付记录，可重试支付'
  }
  checkingPayment.value = false
}

async function doPay() {
  now.value = Date.now()
  if (!canPay.value || paying.value) return
  const context = paymentContext
  paying.value = true
  errorMsg.value = ''
  try {
    const res = await api.post<PaymentResponse>('/payment/pay', {
      orderNo: order.value.orderNo,
      orderId: order.value.id,
      amount: order.value.totalAmount,
      payMethod: 'wx_jsapi'
    }, { signal: AbortSignal.timeout(10000) }).catch((error: { body?: { code?: number } }) => {
      const code = error?.body?.code
      if (code === paymentExpiredCode || code === alreadyPaidCode || code === orderNotPayableCode) {
        return { code, message: undefined }
      }
      return null
    })
    if (context !== paymentContext) return
    const code = res?.code
    if (code === 200) {
      // Even a malformed success receipt may represent a committed charge.
      paymentRetryBlocked = true
      const status = receiptStatus(res, order.value.orderNo)
      if (status === 1) {
        paid.value = true
      } else if (status === 2) {
        refunding.value = true
        paymentUnknown.value = true
      } else if (status === 3) {
        order.value.status = 5
      } else {
        await checkPaymentResult('automatic')
      }
    } else if (code === paymentExpiredCode) {
      expiredByServer.value = true
    } else if (code === alreadyPaidCode || code === orderNotPayableCode) {
      paymentRejection = code
      await checkPaymentResult('automatic')
    } else if (code == null || code === 408 || code === 499 || (code >= 500 && code < 600)) {
      await checkPaymentResult('automatic')
    } else {
      errorMsg.value = res?.message || '支付失败'
    }
  } finally {
    if (context === paymentContext) paying.value = false
  }
}
</script>
