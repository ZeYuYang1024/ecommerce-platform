<template>
  <view class="page">
    <view v-if="loading" class="card state">正在查询订单…</view>
    <view v-else-if="error && !order" class="card state">
      <text>{{ error }}</text>
      <button v-if="!token" class="secondary" @click="goLogin">去登录</button>
      <button v-else class="secondary" @click="load">重试</button>
    </view>
    <view v-else-if="order" class="card">
      <text class="title">{{ paid ? '支付成功' : refunded ? '订单已退款' : refunding ? '退款中' : '订单支付' }}</text>
      <text class="muted">订单号 {{ order.orderNo }}</text>
      <text class="amount">{{ amountText }}</text>
      <text v-if="payable" class="muted">演示环境使用模拟支付，无需付款。</text>
      <text v-else-if="!paid && !refunded && !refunding && !paymentUnknown && expired && !error" class="muted">订单已超过支付时限。</text>
      <text v-else-if="!paid && !refunded && !refunding && !paymentUnknown && !error" class="muted">当前订单不可支付。</text>
      <text v-if="error" class="error" role="alert">{{ error }}</text>
      <button v-if="payable" class="primary" :disabled="submitting" @click="pay">
        {{ submitting ? '确认中…' : '确认模拟支付' }}
      </button>
      <button v-else-if="paymentUnknown || refunding" class="primary" :disabled="submitting" @click="load">
        {{ submitting ? '确认中…' : refunding ? '查询退款进度' : '查询支付结果' }}
      </button>
      <button class="secondary" :disabled="submitting" @click="viewOrder">查看订单</button>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { token } from '@/utils/session'
import { parsePlatformTime } from '@/utils/platformTime'
import { createPaymentRequestState, beginPaymentRequest, finishPaymentRequest, invalidatePaymentRequests, isCurrentPaymentRequest } from '@/utils/paymentRequestState'

const order = ref(null)
const loading = ref(true)
const submitting = ref(false)
const paid = ref(false)
const refunding = ref(false)
const paymentUnknown = ref(false)
const error = ref('')
const now = ref(Date.now())
const expiredByServer = ref(false)
const orderStatus = computed(() => parseOrderStatus(order.value?.status))
const pending = computed(() => orderStatus.value === 0)
const refunded = computed(() => orderStatus.value === 5)
const expiresAt = computed(() => {
  const deadline = order.value?.paymentExpiresAt
  return typeof deadline === 'string' ? parsePlatformTime(deadline) : NaN
})
const expired = computed(() => expiredByServer.value || (pending.value && now.value >= expiresAt.value))
const paymentAmount = computed(() => {
  const amount = order.value?.totalAmount
  if (typeof amount !== 'number' && typeof amount !== 'string') return null
  // Keep decimal strings exact when formatting and posting the order amount.
  const match = /^(\d+)(?:\.(\d{1,2})0*)?$/.exec(String(amount))
  if (!match) return null
  const cents = (match[2] || '').padEnd(2, '0')
  if (!Number.isSafeInteger(Number(match[1] + cents))) return null
  return { raw: amount, text: `¥${Number(match[1])}.${cents}` }
})
const amountText = computed(() => paymentAmount.value?.text ?? '—')
const payable = computed(() => Boolean(token.value) && !loading.value && pending.value &&
  paymentAmount.value != null && Number.isFinite(expiresAt.value) &&
  !paid.value && !refunding.value && !paymentUnknown.value && !expired.value)
const paymentNotFoundCode = 50010001
const paymentAlreadyPaidCode = 50010002
const paymentOrderNotPayableCode = 50010003
const paymentExpiredCode = 50010020
const paymentUnknownMessage = '暂未确认支付结果，请继续查询'
let orderNo = ''
let clock
let visible = false
let reloadAfterPayment = false
let paymentCheckReason = ''
let confirmedPayment = ''
const requestState = createPaymentRequestState()

onLoad(options => {
  orderNo = options?.orderNo || ''
})

onShow(() => {
  visible = true
  stopClock()
  now.value = Date.now()
  clock = setInterval(() => { now.value = Date.now() }, 1000)
  if (submitting.value) reloadAfterPayment = true
  else void load()
})
onHide(() => {
  visible = false
  stopClock()
})
onUnload(() => {
  visible = false
  stopClock()
  invalidatePaymentRequests(requestState)
})

watch(token, () => {
  invalidatePaymentRequests(requestState)
  order.value = null
  paid.value = false
  refunding.value = false
  paymentUnknown.value = false
  expiredByServer.value = false
  submitting.value = false
  loading.value = false
  reloadAfterPayment = false
  paymentCheckReason = ''
  confirmedPayment = ''
  error.value = token.value ? '' : '请先登录后查看订单'
  if (visible && token.value) void load()
}, { flush: 'sync' })

function stopClock() {
  clearInterval(clock)
}

function parseOrderStatus(status) {
  if (typeof status === 'string' && /^[0-5]$/.test(status)) return Number(status)
  return Number.isInteger(status) && status >= 0 && status <= 5 ? status : null
}

function paymentRecordStatus(record) {
  if (record?.orderNo !== orderNo) return 'unknown'
  if (record.status === 1 || record.status === '1') return 'paid'
  if (record.status === 2 || record.status === '2') return 'refunding'
  if (record.status === 3 || record.status === '3') return 'refunded'
  return 'unknown'
}

async function checkPayment() {
  try {
    const result = await request({ url: `/api/v1/payment/orders/${encodeURIComponent(orderNo)}`, timeout: 5000 })
    if (result.code === 200) return paymentRecordStatus(result.data)
    if (result.code === paymentNotFoundCode) return 'unpaid'
  } catch {
    // A failed lookup leaves the payment result unknown.
  }
  return 'unknown'
}

function applyPaymentStatus(status) {
  // This page owns one order. Stale reads cannot roll back its payment or refund.
  if (status === 'refunded' || confirmedPayment === 'refunded') confirmedPayment = 'refunded'
  else if (status === 'refunding' || confirmedPayment === 'refunding') confirmedPayment = 'refunding'
  else if (status === 'paid') confirmedPayment = 'paid'
  if (confirmedPayment) status = confirmedPayment
  paid.value = status === 'paid' && orderStatus.value !== 4
  refunding.value = status === 'refunding'
  if (status === 'refunded') order.value = { ...order.value, status: 5 }
  paymentUnknown.value = status === 'unknown'
  if (paymentUnknown.value) error.value = paymentUnknownMessage
}

function schedulePaymentCheck(reason) {
  paymentCheckReason = reason
  applyPaymentStatus('unknown')
  reloadAfterPayment = true
}

async function load() {
  if (submitting.value) return
  const requestId = beginPaymentRequest(requestState)
  const wasUnknown = paymentUnknown.value
  if (!wasUnknown && !paymentCheckReason && !confirmedPayment) order.value = null
  loading.value = true
  error.value = ''
  try {
    if (!token.value) {
      error.value = '请先登录后查看订单'
      return
    }
    if (!orderNo) {
      if (isCurrentPaymentRequest(requestState, requestId)) error.value = '缺少订单号'
      return
    }
    const result = await request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo)}` })
    if (!isCurrentPaymentRequest(requestState, requestId)) return
    if (result.code !== 200 || result.data?.orderNo !== orderNo) {
      if (order.value) applyPaymentStatus('unknown')
      else error.value = result.message || '订单加载失败'
      return
    }
    const loadedStatus = parseOrderStatus(result.data.status)
    const lookupStatus = loadedStatus === 5 ? null : await checkPayment()
    if (!isCurrentPaymentRequest(requestState, requestId)) return
    order.value = result.data
    const compensationRefundPending = loadedStatus === 4 && result.data.compensationRefundPending === true
    // An ambiguous POST may still commit. Only a later query can allow another attempt.
    const firstCheck = paymentCheckReason === 'uncertain'
    if (firstCheck) paymentCheckReason = ''
    if (loadedStatus === 5 || lookupStatus === 'refunded') {
      applyPaymentStatus('refunded')
    } else if (compensationRefundPending || lookupStatus === 'refunding') {
      applyPaymentStatus('refunding')
    } else if (paymentCheckReason === 'verify' && lookupStatus !== 'paid') {
      applyPaymentStatus('unknown')
    } else if ([1, 2, 3].includes(loadedStatus) || lookupStatus === 'paid') {
      applyPaymentStatus('paid')
    } else if (loadedStatus === 4) {
      applyPaymentStatus('closed')
    } else if (!pending.value || !Number.isFinite(expiresAt.value) || firstCheck || paymentCheckReason === 'notPayable') {
      applyPaymentStatus('unknown')
    } else if (lookupStatus === 'unpaid' && paymentAmount.value == null && !expired.value && !confirmedPayment) {
      applyPaymentStatus('unknown')
      error.value = '订单金额异常，请重新查询'
    } else {
      applyPaymentStatus(lookupStatus)
      if (wasUnknown && lookupStatus === 'unpaid' && !confirmedPayment && !expired.value) {
        error.value = '暂未查到支付记录，可重试支付'
      }
    }
  } catch {
    if (!isCurrentPaymentRequest(requestState, requestId)) return
    if (order.value) applyPaymentStatus('unknown')
    else error.value = '订单加载失败，请重试'
  } finally {
    finishPaymentRequest(requestState, requestId)
    loading.value = requestState.loading
  }
}

async function pay() {
  now.value = Date.now()
  if (!payable.value || submitting.value) return
  const requestId = requestState.requestId
  submitting.value = true
  error.value = ''
  try {
    const result = await request({
      url: '/api/v1/payment/pay',
      method: 'POST',
      timeout: 10000,
      data: { orderNo, orderId: order.value.id, amount: paymentAmount.value.raw, payMethod: 'mock' }
    }).catch(() => ({ code: -1 }))
    if (!isCurrentPaymentRequest(requestState, requestId)) return
    if (!Number.isInteger(result?.code) || result.code === paymentAlreadyPaidCode) {
      schedulePaymentCheck('verify')
    } else if (result.code === 200) {
      const status = paymentRecordStatus(result.data)
      if (status === 'unknown') schedulePaymentCheck('verify')
      else applyPaymentStatus(status)
    } else if (result.code === paymentOrderNotPayableCode) {
      schedulePaymentCheck('notPayable')
    } else if (result.code === -1 || result.code === 408 || result.code === 499 || (result.code >= 500 && result.code < 600)) {
      schedulePaymentCheck('uncertain')
    } else {
      if (result.code === paymentExpiredCode) expiredByServer.value = true
      error.value = result.message || '支付失败，请刷新订单'
    }
  } finally {
    if (isCurrentPaymentRequest(requestState, requestId)) {
      submitting.value = false
      if (reloadAfterPayment) {
        reloadAfterPayment = false
        if (visible) await load()
      }
    }
  }
}

function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

function viewOrder() {
  const pages = getCurrentPages()
  if (pages.length > 1 && pages[pages.length - 2].route === 'pages/order-detail/index') {
    uni.navigateBack()
  } else {
    uni.redirectTo({ url: `/pages/order-detail/index?orderNo=${encodeURIComponent(orderNo)}` })
  }
}
</script>

<style scoped>
.page { padding: 24rpx; }
.card { padding: 32rpx; background: #fff; border-radius: 20rpx; }
.state, .card { text-align: center; }
.title, .muted, .amount, .error { display: block; }
.title { font-size: 36rpx; font-weight: 700; }
.muted { color: #5F6B7A; font-size: 26rpx; margin-top: 12rpx; }
.amount { color: #B91C1C; font-size: 52rpx; font-weight: 700; margin: 28rpx 0; }
.error { color: #B91C1C; font-size: 26rpx; margin-top: 18rpx; }
.primary, .secondary { border-radius: 20rpx; font-size: 28rpx; margin-top: 24rpx; }
.primary { background: #B45309; color: #fff; }
.secondary { background: #F3F4F6; color: #374151; }
.primary[disabled] { background: #E5E7EB; color: #5F6B7A; }
</style>
