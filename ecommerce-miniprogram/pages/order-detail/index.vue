<template>
  <view v-if="!token" class="page">
    <text>请登录后查看订单详情</text>
    <button class="btn-cancel" @click="goLogin">去登录</button>
  </view>
  <view v-else-if="loading" class="page text-muted">加载订单中…</view>
  <view v-else class="page">
    <text v-if="!order">{{ loadError || '订单不存在' }}</text>
    <template v-else>
      <view class="card">
        <text v-if="refunding" class="status-text">退款中</text>
        <text v-else-if="statusLoading || statusError" class="status-text">订单状态待更新</text>
        <text v-else class="status-text">{{ orderStatusLabel(order.status, order.statusText) }}</text>
        <text class="order-no">订单号 {{ order.orderNo }}</text>
        <button v-if="refunding" class="btn-cancel" @click="viewRefund">查询退款进度</button>
      </view>
      <view class="card">
        <text class="label">收货信息</text>
        <text>{{ order.receiverName }} {{ order.receiverPhone }}</text>
        <text class="text-muted">{{ order.receiverAddress }}</text>
      </view>
      <view class="card">
        <text class="label">商品明细</text>
        <view v-for="item in order.items" :key="item.id" class="item-row">
          <ProductImage :source="item.image" width="80rpx" height="80rpx" radius="8rpx" />
          <view class="item-info">
            <text>{{ itemDisplayName(item, order.items) }}</text>
            <text class="text-muted">¥{{ item.price }} × {{ item.quantity }}</text>
          </view>
          <text class="item-total">¥{{ item.totalPrice }}</text>
        </view>
        <view v-for="row in amountDetails" :key="row.label" class="amount-detail">
          <text>{{ row.label }}</text>
          <text>{{ row.value }}</text>
        </view>
        <view class="total-row">
          <text>合计</text>
          <text class="amount">{{ formatAmount(order.totalAmount) }}</text>
        </view>
      </view>
    </template>
    <view v-if="afterSale?.application || canApplyAfterSale" class="card">
      <text class="label">售后</text>
      <template v-if="afterSale.application">
        <text class="after-sale-status">{{ afterSaleStatuses[afterSale.application.status] }}</text>
        <text class="text-muted">退款金额 ¥{{ afterSale.application.amount }}</text>
        <text class="text-muted">申请原因 {{ afterSale.application.reason }}</text>
        <text v-if="afterSale.application.reviewNote" class="text-muted">审核说明 {{ afterSale.application.reviewNote }}</text>
        <text v-if="afterSale.application.failureReason" class="text-muted">{{ afterSale.application.failureReason }}</text>
        <text v-if="afterSale.application.refundNo" class="text-muted">退款单号 {{ afterSale.application.refundNo }}</text>
        <button v-if="!afterSaleError && ['PENDING', 'REFUNDING', 'FAILED'].includes(afterSale.application.status)"
          class="btn-cancel" :disabled="afterSaleLoading" @click="loadAfterSale">刷新进度</button>
        <text v-if="statusLoading" class="text-muted">正在更新订单状态…</text>
        <template v-else-if="statusError">
          <text class="error" role="alert">{{ statusError }}</text>
          <button class="btn-cancel" @click="refreshOrderStatus">重试订单查询</button>
        </template>
      </template>
      <template v-else-if="applying">
        <text class="text-muted">{{ refundLabel }} ¥{{ afterSale.refundableAmount ?? order.totalAmount }}</text>
        <textarea v-model="reason" :disabled="orderActionBusy" class="reason" placeholder="填写退款原因" maxlength="256" />
        <button class="btn-primary" :disabled="!canSubmitAfterSale" @click="submitAfterSale">提交退款申请</button>
        <button class="btn-cancel" :disabled="orderActionBusy" @click="applying = false">返回</button>
      </template>
      <button v-else class="btn-cancel" :disabled="!canSubmitAfterSale" @click="applying = true">{{ refundLabel }}</button>
    </view>
    <view v-else-if="afterSaleLoading" class="card text-muted">售后信息加载中…</view>
    <view v-if="afterSaleError" class="card">
      <text class="text-muted">{{ afterSaleError }}</text>
      <button v-if="pendingAction !== 'refund'" class="btn-cancel" @click="loadAfterSale">重试售后查询</button>
    </view>
    <text v-if="actionError" class="error" role="alert">{{ actionError }}</text>
    <button v-if="pendingAction || !order" class="btn-cancel" :disabled="recheckDisabled"
      @click="recheckAction">{{ pendingAction ? '重新查询结果' : '重试' }}</button>
    <view v-if="order?.status === 0" class="actions">
      <button class="btn-primary" :disabled="!canPay" @click="pay">{{ paymentExpired ? '已超支付时限' : '去支付' }}</button>
      <button class="btn-cancel" :disabled="!canCancel" @click="cancel">{{ cancelling ? '取消中…' : '取消订单' }}</button>
    </view>
    <view v-if="[2, 3].includes(order?.status)" class="actions">
      <button class="btn-primary" @click="viewLogistics">查看物流</button>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { itemDisplayName } from '@/utils/skuDisplay'
import { orderStatusLabel } from '@/utils/orderStatus'
import { parsePlatformTime } from '@/utils/platformTime'
import { token } from '@/utils/session'
import ProductImage from '@/components/ProductImage.vue'

const order = ref(null)
function formatAmount(value) {
  return value != null && Number.isFinite(Number(value)) ? `¥${Number(value).toFixed(2)}` : '—'
}
const amountDetails = computed(() => {
  if (!order.value) return []
  const { originalAmount, couponDiscountAmount, pointsDeductionAmount } = order.value
  const rows = []
  if (originalAmount != null) rows.push({ label: '商品金额', value: formatAmount(originalAmount) })
  if (Number(couponDiscountAmount) > 0) rows.push({ label: '优惠券抵扣', value: '-' + formatAmount(couponDiscountAmount) })
  if (Number(pointsDeductionAmount) > 0) rows.push({ label: '积分抵扣', value: '-' + formatAmount(pointsDeductionAmount) })
  return rows
})
const afterSale = ref(null)
const loading = ref(true)
const loadError = ref('')
const afterSaleError = ref('')
const afterSaleLoading = ref(false)
const statusError = ref('')
const statusLoading = ref(false)
const applying = ref(false)
const submitting = ref(false)
const cancelling = ref(false)
const reason = ref('')
const actionFailure = ref('')
const refundRetryHint = ref('')
const pendingAction = ref('')
const refunding = computed(() => Number(order.value?.status) === 4 && order.value.compensationRefundPending === true)
const orderActionBusy = computed(() => Boolean(pendingAction.value || cancelling.value || submitting.value))
const now = ref(Date.now())
const expiresAt = computed(() => parsePlatformTime(order.value?.paymentExpiresAt))
const paymentExpired = computed(() => now.value >= expiresAt.value)
const canCancel = computed(() => Boolean(token.value) && order.value?.status === 0 && !orderActionBusy.value)
const canPay = computed(() => canCancel.value && !paymentExpired.value)
const canApplyAfterSale = computed(() => Boolean(token.value) && !loading.value && !afterSaleLoading.value &&
  order.value?.status === 1 && afterSale.value?.canApply === true && !afterSale.value.application)
const canSubmitAfterSale = computed(() => canApplyAfterSale.value && !orderActionBusy.value)
const recheckDisabled = computed(() => loading.value || cancelling.value || submitting.value ||
  (pendingAction.value === 'refund' && afterSaleLoading.value))
const actionError = computed(() => {
  if (pendingAction.value === 'cancel') return '暂未确认取消结果，请重新查询'
  if (pendingAction.value === 'refund') return '暂未确认退款申请结果，请重新查询'
  return actionFailure.value || refundRetryHint.value
})
const refundLabel = computed(() => Number(afterSale.value?.refundableAmount ?? order.value?.totalAmount) < Number(order.value?.totalAmount)
  ? '申请退回剩余金额' : '申请全额退款')
const afterSaleStatuses = {
  PENDING: '待审核', REJECTED: '已拒绝', REFUNDING: '退款处理中', REFUNDED: '已退款', FAILED: '退款失败'
}
let orderVersion = 0
let afterSaleVersion = 0
let statusVersion = 0
let sessionVersion = 0
let orderNo = ''
let visible = false
let paymentTimer

function syncPaymentClock() {
  clearTimeout(paymentTimer)
  now.value = Date.now()
  const remaining = expiresAt.value - now.value
  if (visible && order.value?.status === 0 && remaining > 0) {
    // Longer delays overflow the signed 32-bit timer limit.
    paymentTimer = setTimeout(syncPaymentClock, Math.min(remaining, 2 ** 31 - 1))
  }
}

function setOrder(value) {
  order.value = value
  syncPaymentClock()
}

onLoad(options => { orderNo = options?.orderNo || '' })
onShow(() => { visible = true; syncPaymentClock(); void load() })
onHide(() => { visible = false; clearTimeout(paymentTimer) })
onUnload(() => { visible = false; resetOrder() })
watch(token, () => {
  resetOrder()
  if (visible && token.value) void load()
}, { flush: 'sync' })

function resetStatusRefresh() {
  statusVersion++
  statusError.value = ''
  statusLoading.value = false
}

function resetOrder() {
  sessionVersion++
  orderVersion++
  afterSaleVersion++
  resetStatusRefresh()
  setOrder(null)
  afterSale.value = null
  loadError.value = ''
  afterSaleError.value = ''
  actionFailure.value = ''
  refundRetryHint.value = ''
  pendingAction.value = ''
  reason.value = ''
  applying.value = false
  loading.value = false
  afterSaleLoading.value = false
  submitting.value = false
  cancelling.value = false
}

async function load({ allowCancellationRetry = false } = {}) {
  if (!token.value) return
  const version = ++orderVersion
  afterSaleVersion++
  if (afterSale.value?.canApply && !afterSale.value.application) afterSale.value = null
  resetStatusRefresh()
  afterSaleLoading.value = false
  loading.value = true
  loadError.value = ''
  try {
    if (!orderNo) return
    const res = await request({ url: `/api/v1/orders/no/${encodeURIComponent(orderNo)}` })
    if (version !== orderVersion) return
    setOrder(res.code === 200 && res.data?.orderNo === orderNo ? res.data : null)
    const status = order.value?.status
    if (pendingAction.value === 'cancel' && order.value?.orderNo === orderNo && orderStatusLabel(status) &&
      (status !== 0 || allowCancellationRetry)) {
      pendingAction.value = ''
      if (status === 0) actionFailure.value = '订单仍待支付，可重新取消'
      else if (status !== 4) actionFailure.value = '订单状态已更新，当前无法取消'
    }
    if (order.value) void loadAfterSale()
    else loadError.value = res.message || '订单加载失败'
  } finally {
    if (version === orderVersion) loading.value = false
  }
}

function afterSaleUrl() { return `/api/v1/orders/no/${encodeURIComponent(orderNo)}/after-sale` }

async function readRefundProgress(url) {
  try {
    return await request({ url, timeout: 8000 })
  } catch {
    return { code: -1 }
  }
}

function confirmApplication(application) {
  if (pendingAction.value === 'refund') pendingAction.value = ''
  refundRetryHint.value = ''
  applying.value = false
  reason.value = ''
  if (application.status === 'REFUNDED' && Number(order.value?.status) !== 5) void refreshOrderStatus()
}

async function loadAfterSale() {
  if (!token.value) return
  const version = ++afterSaleVersion
  afterSaleError.value = ''
  afterSaleLoading.value = true
  const result = await readRefundProgress(afterSaleUrl())
  if (version !== afterSaleVersion) return
  afterSaleLoading.value = false
  const application = result.data?.application
  const confirmed = afterSale.value?.application
  if (result.code !== 200 || !result.data || (application && application.orderNo !== orderNo)
    || (confirmed && !application)) {
    if (!confirmed) afterSale.value = null
    afterSaleError.value = result.code === 200 ? '售后信息与当前申请不符，请重试' : result.message || '售后状态加载失败'
    return
  }
  afterSale.value = result.data
  if (application) {
    confirmApplication(application)
  } else if (pendingAction.value === 'refund' && typeof result.data.canApply === 'boolean') {
    pendingAction.value = ''
    refundRetryHint.value = canApplyAfterSale.value ? '未查询到退款申请，可重新提交' : '当前订单不可申请退款'
  }
}

async function refreshOrderStatus() {
  if (!token.value || statusLoading.value) return
  const version = ++statusVersion
  statusLoading.value = true
  statusError.value = ''
  const res = await readRefundProgress(`/api/v1/orders/no/${encodeURIComponent(orderNo)}`)
  if (version !== statusVersion) return
  statusLoading.value = false
  if (res.code !== 200 || res.data?.orderNo !== orderNo) {
    statusError.value = '订单状态查询失败，请重试'
  } else if (Number(res.data.status) !== 5) {
    statusError.value = '退款已完成，订单状态尚未同步，请稍后重试'
  } else {
    setOrder(res.data)
    loadError.value = ''
  }
}

function recheckAction() {
  if (recheckDisabled.value) return
  return pendingAction.value === 'refund' ? loadAfterSale() : load({ allowCancellationRetry: true })
}

function isUncertain(code) {
  if (code === 200) return false
  return !Number.isSafeInteger(code) || code < 400 || code === 408 || code === 499 || (code >= 500 && code < 600)
}

async function submitAfterSale() {
  if (!canSubmitAfterSale.value) return
  refundRetryHint.value = ''
  const session = sessionVersion
  const value = reason.value.trim()
  if (!value) {
    actionFailure.value = '请填写退款原因'
    return
  }
  submitting.value = true
  actionFailure.value = ''
  try {
    const result = await request({
      url: afterSaleUrl(), method: 'POST', data: { reason: value }, requireBusinessCode: true
    })
    if (session !== sessionVersion) return
    if (result.code === 200 && result.data?.orderNo === orderNo) {
      afterSaleVersion++
      afterSaleError.value = ''
      afterSaleLoading.value = false
      afterSale.value = { canApply: false, application: result.data }
      confirmApplication(result.data)
    } else {
      if (result.code === 200 || isUncertain(result.code)) pendingAction.value = 'refund'
      else actionFailure.value = result.message || '提交退款申请失败'
      await loadAfterSale()
    }
  } finally { if (session === sessionVersion) submitting.value = false }
}

function pay() {
  now.value = Date.now()
  if (!canPay.value) return
  uni.navigateTo({ url: `/pages/payment/index?orderNo=${encodeURIComponent(orderNo)}` })
}

function viewRefund() {
  if (!token.value || !refunding.value) return
  uni.navigateTo({ url: `/pages/payment/index?orderNo=${encodeURIComponent(orderNo)}` })
}

async function cancel() {
  if (!canCancel.value) return
  const orderToCancel = order.value
  const session = sessionVersion
  cancelling.value = true
  resetStatusRefresh()
  actionFailure.value = ''
  refundRetryHint.value = ''
  try {
    const res = await request({
      url: `/api/v1/orders/${orderToCancel.id}/cancel`, method: 'PUT', requireBusinessCode: true
    })
    if (session !== sessionVersion) return
    if (res.code === 200) {
      orderVersion++
      afterSaleVersion++
      resetStatusRefresh()
      setOrder({ ...(order.value || orderToCancel), status: 4, statusText: '已取消' })
      loadError.value = ''
      loading.value = false
      afterSaleLoading.value = false
      return
    }
    if (isUncertain(res.code)) pendingAction.value = 'cancel'
    else actionFailure.value = res.message || '取消订单失败'
    await load()
  } finally {
    if (session === sessionVersion) cancelling.value = false
  }
}

function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

function viewLogistics() {
  uni.navigateTo({ url: `/pages/logistics/detail?orderNo=${encodeURIComponent(orderNo)}` })
}
</script>

<style scoped>
.page { padding: 24rpx; padding-bottom: 140rpx; }
.card { background: #fff; border-radius: 20rpx; padding: 24rpx; margin-bottom: 16rpx; }
.status-text { font-size: 32rpx; font-weight: bold; color: #F59E0B; display: block; margin-bottom: 8rpx; }
.order-no { font-size: 24rpx; color: #9CA3AF; }
.label { font-size: 28rpx; font-weight: 600; display: block; margin-bottom: 12rpx; }
.item-row { display: flex; gap: 12rpx; padding: 12rpx 0; border-top: 1px solid #F3F4F6; align-items: center; }
.item-info { flex: 1; min-width: 0; overflow-wrap: anywhere; font-size: 26rpx; }
.item-total { font-size: 26rpx; font-weight: 500; }
.amount-detail { display: flex; justify-content: space-between; padding: 8rpx 0; font-size: 26rpx; }
.total-row { display: flex; justify-content: space-between; padding-top: 16rpx; border-top: 1px solid #F3F4F6; font-size: 30rpx; font-weight: bold; margin-top: 8rpx; }
.amount { color: #EF4444; }
.actions { display: flex; gap: 16rpx; position: fixed; bottom: 0; left: 0; right: 0; padding: 16rpx 24rpx; padding-bottom: calc(16rpx + env(safe-area-inset-bottom)); background: #fff; }
.btn-cancel { flex: 1; background: #F3F4F6; color: #6B7280; border-radius: 40rpx; font-size: 28rpx; border: none; height: 80rpx; line-height: 80rpx; }
.after-sale-status { font-size: 30rpx; font-weight: 600; display: block; }
.text-muted { display: block; margin-top: 8rpx; overflow-wrap: anywhere; }
.reason { width: 100%; min-height: 140rpx; box-sizing: border-box; padding: 16rpx; margin: 16rpx 0; background: #F3F4F6; border-radius: 12rpx; }
.error { display: block; color: #B91C1C; font-size: 26rpx; }
</style>
