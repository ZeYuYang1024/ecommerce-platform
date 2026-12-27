<template>
  <view class="page">
    <view v-if="!auth.isLogin" class="notice">
      <text>登录后继续结算</text>
      <button class="secondary" @click="goLogin">立即登录</button>
    </view>
    <view v-else-if="confirmedOrder" class="notice">
      <text>{{ submitError || '订单已提交，请查看订单详情' }}</text>
      <text v-if="amountNotice" class="submit-error" role="alert">{{ amountNotice }}</text>
      <button v-if="amountNotice && confirmedOrder.pay" class="secondary" :disabled="submitting || openingOrder"
        @click="confirmOrderAmount">确认金额，前往支付</button>
      <button class="secondary open-confirmed-order" :disabled="submitting || openingOrder" @click="openConfirmedOrder">查看订单</button>
      <button v-if="confirmedOrder.cartLines?.length" class="secondary retry-cart-cleanup" :disabled="submitting || openingOrder" @click="retryCartCleanup">重试购物车更新</button>
    </view>
    <view v-else-if="confirmedCheckout" class="notice">本次结算已完成，请返回后重新发起结算</view>
    <view v-if="auth.isLogin && pendingOrder" class="checkout-card">
      <text>{{ submitError || '正在确认上次下单结果' }}</text>
      <view v-if="retryOriginal && originalSummary" class="original-summary">
        <text class="label">上次提交的订单</text>
        <text>{{ originalSummary.recipient }}</text>
        <text>{{ originalSummary.products }}</text>
        <text>{{ originalSummary.coupon }}</text>
        <text v-if="originalSummary.difference" class="submit-error">{{ originalSummary.difference }}</text>
        <text>重试将使用以上内容，下方选择仅用于当前结算。</text>
      </view>
      <button class="secondary" :disabled="submitting" @click="resolvePreviousOrder(false)">查询上次订单</button>
      <button v-if="pendingOrder.issueNonce" class="secondary" :disabled="submitting" @click="resolveOrder(pendingOrder, 'close')">关闭未受理请求</button>
      <button v-if="retryOriginal" class="secondary" :disabled="submitting || loading || couponLoading || !!pendingAddressId" @click="resolvePreviousOrder(true)">重试上次提交</button>
    </view>
    <template v-if="auth.isLogin && !confirmedCheckout">
      <view v-if="loading" class="notice">正在准备订单…</view>
      <view v-else-if="error" class="notice">
        <text>{{ error }}</text>
        <button class="secondary" @click="loadCheckout">重试</button>
      </view>
      <view v-else-if="!items.length" class="notice">没有可结算的商品</view>
      <template v-else>
        <view class="checkout-card">
          <view class="address-heading">
            <text class="label">收货地址</text>
            <button class="action" :disabled="submitting" @click="chooseAddress">{{ address ? '更换' : '选择地址' }}</button>
          </view>
          <view v-if="pendingAddressId">
            <text class="submit-error" role="alert">暂未查到新增地址，请重新查询或手动选择其他地址</text>
            <button class="secondary" :disabled="submitting" @click="loadCheckout">重新查询地址</button>
          </view>
          <view v-else-if="address" class="address-summary" :class="{ locked: submitting }" @click="chooseAddress">
            <text>{{ address.receiverName }} {{ address.receiverPhone }}</text>
            <text class="address-detail">{{ fullAddress(address) }}</text>
          </view>
          <text v-else class="hint" :class="{ locked: submitting }" @click="chooseAddress">请选择收货地址</text>
          <view v-if="showAddresses" class="address-options">
            <button
              v-for="item in addresses" :key="item.id"
              :disabled="submitting"
              :class="['address-option', selectedAddressId === item.id ? 'selected' : '']"
              @click="selectAddress(item.id)"
            >
              <text>{{ item.receiverName }} {{ item.receiverPhone }}</text>
              <text class="address-detail">{{ fullAddress(item) }}</text>
            </button>
            <button class="secondary" :disabled="submitting" @click="goAddresses">新增或管理地址</button>
          </view>
        </view>

        <view class="checkout-card">
          <text class="label">商品清单</text>
          <text v-if="unavailableCount" class="hint">有 {{ unavailableCount }} 件已选商品当前不可购买</text>
          <view v-for="item in items" :key="item.skuId" class="item-row">
            <ProductImage :source="item.image" width="104rpx" height="104rpx" radius="12rpx" />
            <view class="item-info">
              <text>{{ itemDisplayName(item, items) }}</text>
              <text class="item-price">¥{{ Number(item.price).toFixed(2) }} × {{ item.quantity }}</text>
            </view>
          </view>
        </view>

        <view class="checkout-card amount-row">
          <text class="label">商品金额</text>
          <text class="amount">¥{{ total.toFixed(2) }}</text>
        </view>
        <view class="checkout-card">
          <text class="label">优惠券</text>
          <picker v-if="couponsReady" :range="couponPicker?.options || couponOptions" range-key="label"
            :value="couponPicker?.index ?? couponIndex" :disabled="submitting" @change="chooseCoupon" @cancel="cancelCouponPicker">
            <view class="hint" @tap="openCouponPicker">{{ couponOptions[couponIndex]?.label || '不使用优惠券' }}</view>
          </picker>
          <text v-if="couponLoading" class="hint">正在加载优惠券…</text>
          <view v-else-if="couponError">
            <text class="submit-error">{{ couponError }}</text>
            <button class="secondary" :disabled="submitting" @click="loadCoupons()">重试优惠券查询</button>
            <button v-if="!checkoutWithoutCoupon" class="secondary" :disabled="submitting" @click="skipCoupon">不使用优惠券，继续结算</button>
            <text v-else class="hint">本次结算不使用优惠券</text>
          </view>
          <text v-if="couponNotice" class="submit-error" role="alert">{{ couponNotice }}</text>
          <text v-if="discountCents > 0" class="hint">优惠券抵扣 ¥{{ (discountCents / 100).toFixed(2) }}</text>
        </view>
        <text v-if="submitError && !pendingOrder" class="submit-error" role="alert">{{ submitError }}</text>

        <view class="submit-bar">
          <text class="total">应付 ¥{{ (payableCents / 100).toFixed(2) }}</text>
          <button class="submit-button" :disabled="submitting || !!pendingAddressId || !canSubmitCouponChoice || (pendingOrder && !editPending)" @click="submitOrder">
            {{ submitting ? '处理中…' : couponNotice ? '确认金额并提交' : editPending ? '提交修改后的订单' : '提交订单' }}
          </button>
        </view>
      </template>
    </template>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { resolveAttempt } from '@/utils/checkoutAttempt'
import { checkoutV2Enabled } from '@/utils/checkoutConfig'
import { request } from '@/utils/api'
import { checkoutAddressSelectionKey } from '@/utils/session'
import { acceptedCartLines, checkoutSignature, retainCartSnapshots } from '@/utils/checkoutSnapshot'
import { buildCouponOptions, couponOptionLabel } from '@/utils/couponDisplay'
import { parsePlatformTime } from '@/utils/platformTime'
import { itemDisplayName, skuDisplayName } from '@/utils/skuDisplay'
import { useAuthStore } from '@/stores/auth'
import { isPurchasable, useCartStore } from '@/stores/cart'
import ProductImage from '@/components/ProductImage.vue'

const auth = useAuthStore()
const cartStore = useCartStore()
const items = ref([])
const unavailableCount = ref(0)
const addresses = ref([])
const selectedAddressId = ref(null)
const pendingAddressId = ref('')
const address = computed(() => addresses.value.find(item => item.id === selectedAddressId.value))
const lineCents = item => Math.round(Number(item.price) * 100) * item.quantity
const totalCents = computed(() => items.value.reduce((sum, item) => sum + lineCents(item), 0))
const merchantSubtotals = computed(() => {
  const subtotals = new Map()
  for (const item of items.value) {
    if (item.merchantId == null) continue
    const id = String(item.merchantId)
    subtotals.set(id, (subtotals.get(id) ?? 0) + lineCents(item))
  }
  return subtotals
})
const eligibleCouponCents = coupon =>
  coupon.merchantId == null ? totalCents.value : merchantSubtotals.value.get(String(coupon.merchantId))
const total = computed(() => totalCents.value / 100)
const coupons = ref([])
const couponRejections = new Set([70010004, 70010005, 70010006, 70010007, 70010011])
const couponsReady = ref(false)
const couponLoading = ref(false)
const couponError = ref('')
const checkoutWithoutCoupon = ref(false)
const canSubmitCouponChoice = computed(() => couponsReady.value || (!!couponError.value && checkoutWithoutCoupon.value))
const selectedCouponId = ref(null)
const couponNotice = ref('')
const couponPicker = ref(null)
const couponOptions = computed(() => {
  const eligibleCoupons = coupons.value.filter(coupon => {
    const eligible = eligibleCouponCents(coupon)
    return eligible !== undefined && eligible >= Math.round(Number(coupon.minAmount || 0) * 100)
  })
  return [{ id: null, label: '不使用优惠券' }, ...buildCouponOptions(eligibleCoupons)]
})
const couponIndex = computed(() => Math.max(0, couponOptions.value.findIndex(option => option.id === selectedCouponId.value)))
const selectedCoupon = computed(() => couponsReady.value ? couponOptions.value[couponIndex.value]?.coupon : undefined)
const discountCents = computed(() => {
  const coupon = selectedCoupon.value
  if (!coupon) return 0
  const eligible = eligibleCouponCents(coupon) ?? 0
  const discount = coupon.type === 'DISCOUNT'
    ? Math.round(eligible * (100 - Math.round(Number(coupon.discountRate ?? 1) * 100)) / 100)
    : Math.round(Number(coupon.discountAmount || 0) * 100)
  return Math.min(eligible, Math.max(0, discount))
})
const payableCents = computed(() => totalCents.value - discountCents.value)
const showAddresses = ref(false)
const loading = ref(false)
const submitting = ref(false)
const openingOrder = ref(false)
const error = ref('')
const submitError = ref('')
const confirmedCheckout = ref(null)
const confirmedOrder = computed(() => auth.isLogin && confirmedCheckout.value?.key === checkoutStorageKey()
  ? confirmedCheckout.value.order
  : null)
const amountNotice = computed(() => {
  const review = confirmedOrder.value?.amountReview
  if (!review) return ''
  if (review.actualCents == null) return '暂时无法核对订单金额，请查看订单详情'
  return `应付金额已变更，提交时 ¥${(review.expectedCents / 100).toFixed(2)}，订单实际应付 ¥${(review.actualCents / 100).toFixed(2)}`
})
const pendingOrder = ref(null)
const retryOriginal = ref(false)
const editPending = ref(false)
const originalSummary = computed(() => {
  const order = pendingOrder.value
  const payload = order && getOriginalPayload(order)
  if (!payload) return null
  const { receiverName, receiverPhone, receiverAddress, items: originalItems, userCouponId } = payload
  const current = address.value
  const changes = []
  if (!current || current.receiverName !== receiverName || current.receiverPhone !== receiverPhone ||
    fullAddress(current) !== receiverAddress) changes.push('收货信息')
  if (checkoutSignature({ items: originalItems }) !== checkoutSignature({ items: items.value })) changes.push('商品或数量')
  if (String(userCouponId ?? '') !== String(selectedCoupon.value?.userCouponId ?? '')) changes.push('优惠券')
  let difference = changes.length ? `${changes.join('、')}与当前选择不同` : ''
  if (loading.value || couponLoading.value) difference = '正在核对当前结算信息…'
  else if (error.value || couponError.value) difference = '当前结算信息不完整，请核对上次提交内容'
  return {
    recipient: `${receiverName} ${receiverPhone} ${receiverAddress}`,
    products: originalItems.map(({ skuId, quantity }, index) => {
      const name = order.itemNames?.[index]
      return `${name ? name + ' ' : ''}SKU ${skuId} × ${quantity}`
    }).join('、'),
    coupon: userCouponId == null ? '不使用优惠券' : `${order.couponLabel || '优惠券'} #${userCouponId}`,
    difference
  }
})
let pageVersion = 0
let sessionVersion = 0
let couponLoadVersion = 0
let visible = false
let buyNow
let couponTimer

// Product and coupon refreshes can finish in either order, including after a rejection.
watch([couponOptions, loading, couponLoading, submitting], checkCouponEligibility)

function clearUnavailableCoupon() {
  selectedCouponId.value = null
  couponNotice.value = '所选优惠券已过期或不可用，请重新确认应付金额'
}

function checkCouponEligibility() {
  if (!visible || loading.value || couponLoading.value || submitting.value || error.value || !couponsReady.value) return
  if (selectedCouponId.value != null && !selectedCoupon.value) clearUnavailableCoupon()
}

function syncCouponExpiry() {
  clearTimeout(couponTimer)
  const now = Date.now()
  let nextExpiry = Infinity
  const valid = coupons.value.filter(coupon => {
    if (Number(coupon.status) !== 0) return false
    const end = parsePlatformTime(coupon.endTime)
    if (end <= now) return false
    if (Number.isFinite(end)) nextExpiry = Math.min(nextExpiry, end)
    return true
  })
  if (valid.length !== coupons.value.length) coupons.value = valid
  if (visible && Number.isFinite(nextExpiry)) {
    couponTimer = setTimeout(syncCouponExpiry, Math.min(nextExpiry - now, 2 ** 31 - 1))
  }
  if (selectedCouponId.value != null && !valid.some(coupon => coupon.userCouponId === selectedCouponId.value)) {
    clearUnavailableCoupon()
  }
}

onLoad(options => {
  if (options?.spuId && options?.skuId) buyNow = { spuId: options.spuId, skuId: options.skuId }
})
onShow(() => {
  visible = true
  syncCouponExpiry()
  void loadCheckout()
})
let attemptTimer
function leaveCheckout() {
  clearTimeout(attemptTimer)
  visible = false
  cancelCouponPicker()
  clearTimeout(couponTimer)
  pageVersion++
  loading.value = false
  couponLoading.value = false
}
onHide(leaveCheckout)
onUnload(leaveCheckout)
watch(() => auth.token, () => {
  sessionVersion++
  cancelCouponPicker()
  items.value = []
  addresses.value = []
  selectedAddressId.value = null
  pendingAddressId.value = ''
  unavailableCount.value = 0
  submitError.value = ''
  showAddresses.value = false
  pendingOrder.value = null
  retryOriginal.value = false
  editPending.value = false
  submitting.value = false
  loading.value = false
  clearTimeout(couponTimer)
  coupons.value = []
  couponNotice.value = ''
  selectedCouponId.value = null
  couponsReady.value = false
  couponLoading.value = false
  couponError.value = ''
  checkoutWithoutCoupon.value = false
  if (visible && auth.isLogin) void loadCheckout()
})

function captureCheckoutView() {
  const version = pageVersion
  const currentSession = captureCheckoutSession(checkoutStorageKey())
  return () => visible && version === pageVersion && currentSession()
}

async function loadItems(currentView) {
  if (!buyNow) {
    const res = await cartStore.fetchCart()
    if (res.code === 200 && currentView()) {
      items.value = [...cartStore.checkedItems]
      unavailableCount.value = cartStore.items.filter(item => item.checked && !isPurchasable(item)).length
    }
    return res
  }

  const res = await request({ url: `/api/v1/products/${encodeURIComponent(buyNow.spuId)}` })
  if (!currentView()) return res
  if (res.code !== 200) return res
  const spu = res.data?.spu
  const skus = (res.data?.skus || []).filter(item => item.id != null && item.price != null)
  const sku = skus.find(item => String(item.id) === String(buyNow.skuId))
  if (Number(spu?.status) !== 1 || !sku) return { code: 404, message: '商品规格已不可用' }
  items.value = [{
    skuId: sku.id, spuId: spu.id, merchantId: spu.merchantId, name: skuDisplayName(spu, sku, skus),
    image: sku.image || spu.mainImage, price: sku.price, quantity: 1
  }]
  return res
}

async function loadCheckout() {
  if (!auth.isLogin || confirmedCheckout.value || submitting.value || loading.value || openingOrder.value) return
  const key = checkoutStorageKey()
  let saved
  let confirmed
  try {
    saved = uni.getStorageSync(key)
    confirmed = confirmedOrderNo(saved)
    if (!confirmed) pendingAddressId.value = uni.getStorageSync(checkoutAddressSelectionKey()) || ''
  } catch {
    pendingOrder.value = null
    selectedAddressId.value = null
    error.value = '无法读取结算信息和所选地址，请重试'
    return
  }
  if (confirmed) {
    pendingOrder.value = null
    confirmedCheckout.value = { key, order: saved }
    if (saved.cartLines?.length) {
      submitError.value = '订单已提交，购物车尚未更新'
    } else if (visible) {
      openOrder(key, saved)
    }
    return
  }
  pendingOrder.value = saved?.id ? saved : null
  if (pendingAddressId.value) selectedAddressId.value = null
  retryOriginal.value = false
  editPending.value = false
  loading.value = true
  const currentView = captureCheckoutView()
  error.value = ''
  if (pendingOrder.value) void resolvePreviousOrder(false)
  void loadCoupons()
  try {
    const [itemsRes, addressRes] = await Promise.all([loadItems(currentView), request({ url: '/api/v1/users/addresses' })])
    if (!currentView()) return
    if (itemsRes.code !== 200 || addressRes.code !== 200) {
      error.value = (itemsRes.code !== 200 ? itemsRes.message : addressRes.message) || '结算信息加载失败'
      return
    }
    if (!Array.isArray(addressRes.data) || !addressRes.data.every(item =>
      typeof item?.id === 'string' ? item.id.trim() : Number.isSafeInteger(item?.id) && item.id > 0)) {
      error.value = '收货地址加载失败'
      return
    }
    addresses.value = addressRes.data
    if (pendingAddressId.value) {
      const savedAddress = addresses.value.find(item => String(item.id) === pendingAddressId.value)
      if (savedAddress) applyAddress(savedAddress.id)
    } else if (!address.value) {
      selectedAddressId.value = (addresses.value.find(item => Number(item.isDefault) === 1) || addresses.value[0])?.id ?? null
    }
  } finally {
    if (currentView()) loading.value = false
  }
}

async function loadCoupons({ refresh = false } = {}) {
  if (!auth.isLogin || (couponLoading.value && !refresh)) return
  const version = ++couponLoadVersion
  const sameView = captureCheckoutView()
  const currentView = () => version === couponLoadVersion && sameView()
  if (couponPicker.value) {
    cancelCouponPicker()
    couponNotice.value = '优惠券列表已更新，请重新选择并确认应付金额'
  }
  couponLoading.value = true
  couponsReady.value = false
  couponError.value = ''
  try {
    const res = await request({ url: '/api/v1/coupons/mine/summaries', timeout: 8000 })
    if (!currentView()) return
    if (res.code === 401) {
      auth.logout()
      return
    }
    if (res.code === 200 && Array.isArray(res.data)) {
      coupons.value = res.data
      syncCouponExpiry()
      couponsReady.value = true
      checkoutWithoutCoupon.value = false
    } else {
      couponError.value = res.message || '优惠券加载失败'
    }
  } catch {
    if (currentView()) couponError.value = '优惠券加载失败'
  } finally {
    if (currentView()) couponLoading.value = false
  }
}

function skipCoupon() {
  if (submitting.value) return
  selectedCouponId.value = null
  couponNotice.value = ''
  checkoutWithoutCoupon.value = true
}

function openCouponPicker() {
  if (!visible || submitting.value || !couponsReady.value) return
  // The native picker returns only an index, even if the expiry timer changed the live list.
  couponPicker.value = { options: couponOptions.value, index: couponIndex.value }
}

function cancelCouponPicker() {
  couponPicker.value = null
}

function chooseCoupon(event) {
  const picker = couponPicker.value
  cancelCouponPicker()
  if (!picker || !visible || submitting.value || !couponsReady.value) return
  const choice = picker.options[Number(event.detail.value)]
  syncCouponExpiry()
  if (!choice || !couponOptions.value.some(option => option.id === choice.id)) {
    clearUnavailableCoupon()
    return
  }
  selectedCouponId.value = choice.id
  couponNotice.value = ''
}

function fullAddress(item) {
  return [item.province, item.city, item.district, item.detail].filter(Boolean).join(' ')
}

function addressTooLong(value) {
  return Array.from(value ?? '').length > 256
}

const addressLengthError = '收货地址（含省市区和空格）不能超过256个字符，请修改或更换地址'

function chooseAddress() {
  if (submitting.value) return
  if (!addresses.value.length) goAddresses()
  else showAddresses.value = !showAddresses.value
}

function selectAddress(id) {
  if (!visible || submitting.value || loading.value || !addresses.value.some(item => item.id === id)) return
  applyAddress(id)
}

function applyAddress(id) {
  if (pendingAddressId.value) {
    const key = checkoutAddressSelectionKey()
    try {
      if (uni.getStorageSync(key) !== pendingAddressId.value) return
      uni.removeStorageSync(key)
    } catch {
      error.value = '无法确认所选地址，请重试'
      return
    }
    pendingAddressId.value = ''
  }
  selectedAddressId.value = id
  showAddresses.value = false
  if (!pendingOrder.value) submitError.value = ''
}

const legacyCheckoutStorageKey = 'pending-checkout'
const checkoutReadError = '无法读取结算记录，请重试'

function checkoutStorageKey() {
  const buyer = auth.userInfo
  return `${legacyCheckoutStorageKey}:${buyer?.userId ?? buyer?.username ?? ''}`
}

function captureCheckoutSession(key) {
  const session = sessionVersion
  const token = auth.token
  return () => session === sessionVersion && token === auth.token && key === checkoutStorageKey()
}

function validOrderNo(value) {
  return typeof value === 'string' && /^[a-zA-Z0-9_-]+$/.test(value)
}

function parseOrderStatus(status) {
  if (typeof status === 'string' && /^[0-5]$/.test(status)) return Number(status)
  return Number.isInteger(status) && status >= 0 && status <= 5 ? status : null
}

function confirmedOrderNo(record) {
  if (!record?.id || !validOrderNo(record.orderNo) || typeof record.pay !== 'boolean') return null
  // Older confirmations only stored the payment decision.
  if (record.status !== undefined) {
    const status = parseOrderStatus(record.status)
    if (status === null || (record.pay && status !== 0)) return null
  }
  return record.orderNo
}

function ownsCheckoutRecord(key, order) {
  const saved = uni.getStorageSync(key)
  return saved?.id && saved.id === order?.id && saved.revision === order.revision
    && saved.issuedId === order.issuedId && saved.issueNonce === order.issueNonce
    && confirmedOrderNo(saved) === confirmedOrderNo(order)
    && saved.reviewRequired === order.reviewRequired
    && Boolean(saved.cartLines?.length) === Boolean(order.cartLines?.length)
}

function checkCheckoutOwnership(key, order) {
  try {
    if (ownsCheckoutRecord(key, order)) return true
  } catch {
    submitError.value = checkoutReadError
    return false
  }
  // Retire this page after another page advanced or consumed its checkout.
  pendingOrder.value = null
  confirmedCheckout.value = { key, order: null }
  submitError.value = ''
  return false
}

function getOriginalPayload(order) {
  if (order.payload) return order.payload
  if (!order.signature) return null
  try {
    const [receiverName, receiverPhone, receiverAddress, userCouponId, items] = JSON.parse(order.signature)
    if (!Array.isArray(items)) return null
    return {
      receiverName, receiverPhone, receiverAddress, userCouponId: userCouponId || null,
      items: items.map(([skuId, quantity]) => ({ skuId, quantity }))
    }
  } catch {
    return null
  }
}

function createPendingOrder(recipient, purchased, legacy) {
  const legacySignature = JSON.stringify([recipient.id, ...purchased.map(item => [String(item.skuId), item.quantity]).sort()])
  const legacyId = legacy?.signature === legacySignature ? legacy.id : null
  const previous = pendingOrder.value
  const payload = {
    receiverName: recipient.receiverName,
    receiverPhone: recipient.receiverPhone,
    receiverAddress: fullAddress(recipient),
    items: purchased.map(({ skuId, quantity }) => ({ skuId, quantity })),
    userCouponId: selectedCoupon.value?.userCouponId ?? null
  }
  const lines = buyNow ? [] : purchased.map(item => ({
    skuId: item.skuId, quantity: item.quantity, lineId: item.lineId ?? '', addedCount: item.addedCount ?? 0
  }))
  const revision = [Date.now(), Math.random(), Math.random()].map(value => value.toString(36).replace('.', '')).join('-')
  const order = {
    id: previous?.id || legacyId || revision,
    revision,
    expectedCents: payableCents.value,
    payload,
    itemNames: purchased.map(item => item.name),
    couponLabel: selectedCoupon.value ? couponOptionLabel(selectedCoupon.value) : '',
    ...retainCartSnapshots(previous, previous ? getOriginalPayload(previous) : null, payload, legacyId ? undefined : lines)
  }
  if (!previous && !legacyId && checkoutV2Enabled) order.issueNonce = revision
  if (legacyId) order.legacy = true
  return order
}

function openOrder(key, order, destination = 'auto') {
  if (openingOrder.value || !visible) return
  if (order.amountReview && destination === 'auto') return
  const version = pageVersion
  const currentSession = captureCheckoutSession(key)
  const canNavigate = () => visible && currentSession() && version === pageVersion
  openingOrder.value = true
  const detail = `/pages/order-detail/index?orderNo=${encodeURIComponent(order.orderNo)}`
  // A checkout page can be restored after its original page stack has gone away.
  // redirectTo then fails; navigateTo is safe for both a fresh and restored stack.
  const success = () => {
    openingOrder.value = false
    if (!currentSession() || order.cartLines?.length) return
    try {
      if (!ownsCheckoutRecord(key, order)) return
      uni.removeStorageSync(key)
      if (order.amountReview) {
        // Once opened, the order detail remains accessible on return without another payment prompt.
        confirmedCheckout.value = { key, order: { ...order, amountReview: null, pay: false } }
      }
    } catch {
      submitError.value = '订单已提交，无法读取或清理结算记录，请重试'
    }
  }
  const fail = () => {
    if (canNavigate()) submitError.value = '订单已提交，打开失败，请重试'
    openingOrder.value = false
  }
  if (order.pay && destination !== 'detail') {
    uni.navigateTo({
      url: `/pages/payment/index?orderNo=${encodeURIComponent(order.orderNo)}`,
      success,
      fail: () => {
        if (canNavigate()) uni.navigateTo({ url: detail, success, fail })
        else openingOrder.value = false
      }
    })
  } else {
    uni.navigateTo({ url: detail, success, fail })
  }
}

function openConfirmedOrder() {
  const order = confirmedOrder.value
  if (!order || submitting.value) return
  if (!order.cartLines?.length) submitError.value = ''
  openOrder(checkoutStorageKey(), order, order.amountReview ? 'detail' : 'auto')
}

function confirmOrderAmount() {
  const order = confirmedOrder.value
  if (!visible || submitting.value || !order?.pay || !order.amountReview) return
  const key = checkoutStorageKey()
  if (checkCheckoutOwnership(key, order)) openOrder(key, order, 'payment')
}

async function cleanConfirmedCart(key, order, currentSession) {
  if (!checkCheckoutOwnership(key, order)) return false
  if (!order.cartLines?.length) return true
  const result = await request({
    url: `/api/v1/orders/no/${encodeURIComponent(order.orderNo)}/cart-cleanup`,
    method: 'POST',
    requireBusinessCode: true,
    data: { lines: order.cartLines }
  })
  if (!currentSession() || !checkCheckoutOwnership(key, order)) return false
  if (result.code !== 200) {
    submitError.value = '订单已提交，购物车更新失败'
    return false
  }
  const updated = { ...order, cartLines: [] }
  uni.setStorageSync(key, updated)
  confirmedCheckout.value = { key, order: updated }
  void cartStore.fetchCart()
  return true
}

async function retryCartCleanup() {
  const order = confirmedOrder.value
  if (submitting.value || openingOrder.value || !order?.cartLines?.length) return
  const version = pageVersion
  const key = checkoutStorageKey()
  const currentSession = captureCheckoutSession(key)
  submitting.value = true
  submitError.value = ''
  try {
    if (!await cleanConfirmedCart(key, order, currentSession)) return
    if (!currentSession() || !visible || version !== pageVersion) return
    if (checkCheckoutOwnership(key, confirmedOrder.value)) openOrder(key, confirmedOrder.value)
  } catch {
    if (currentSession() && checkCheckoutOwnership(key, confirmedOrder.value)) submitError.value = '订单已提交，购物车更新失败'
  } finally {
    if (currentSession()) submitting.value = false
  }
}

async function submitOrder() {
  if (!visible || loading.value || error.value || submitting.value || !auth.isLogin || !items.value.length
    || confirmedCheckout.value || pendingAddressId.value || !canSubmitCouponChoice.value
    || (pendingOrder.value && !editPending.value)) return
  const couponId = selectedCouponId.value
  syncCouponExpiry()
  checkCouponEligibility()
  if (couponId !== selectedCouponId.value) return
  const recipient = address.value
  if (!recipient) {
    submitError.value = '请选择收货地址后再提交'
    return
  }
  if (addressTooLong(fullAddress(recipient))) {
    submitError.value = addressLengthError
    return
  }
  const session = sessionVersion
  const version = pageVersion
  if (unavailableCount.value) {
    submitting.value = true
    const confirmed = await new Promise(resolve => uni.showModal({
      title: '部分商品无法购买',
      content: '是否继续结算其余已选商品？',
      success: ({ confirm }) => resolve(confirm),
      fail: () => resolve(false)
    }))
    if (session !== sessionVersion) return
    submitting.value = false
    if (!confirmed || version !== pageVersion) return
    syncCouponExpiry()
    checkCouponEligibility()
    if (couponId !== selectedCouponId.value) return
  }
  const key = checkoutStorageKey()
  const previous = pendingOrder.value
  if (previous && !checkCheckoutOwnership(key, previous)) return
  let legacy
  try {
    if (!previous && uni.getStorageSync(key)?.id) return loadCheckout()
    legacy = uni.getStorageSync(legacyCheckoutStorageKey)
  } catch {
    submitError.value = checkoutReadError
    return
  }
  const action = previous ? 'update' : 'submit'
  const order = createPendingOrder(recipient, items.value, legacy)
  if (order.issueNonce && key === legacyCheckoutStorageKey + ":") {
    submitError.value = "无法确认买家身份，请重新登录"
    return
  }
  try {
    uni.setStorageSync(key, order)
    if (order.legacy) uni.removeStorageSync(legacyCheckoutStorageKey)
  } catch {
    submitError.value = '无法保存本次结算请求，请重试'
    return
  }
  couponNotice.value = ''
  pendingOrder.value = order
  await resolveOrder(order, order.legacy ? 'retry' : action)
}

function resolvePreviousOrder(retry) {
  if (!visible || !pendingOrder.value) return
  if (retry && (loading.value || couponLoading.value || pendingAddressId.value || pendingOrder.value.reviewRequired)) return
  return resolveOrder(pendingOrder.value, retry && retryOriginal.value ? 'retry' : 'lookup')
}

function lookupCheckoutOrder(id) {
  return request({ url: `/api/v1/orders/checkout/${encodeURIComponent(id)}` })
}

// 独立保存确认结果，避免微信编译后的局部变量遮蔽请求模块。
function saveCheckoutConfirmation(key, pending, order, posted, status) {
  // A legacy confirmation has already selected its cart lines and discarded the original payload.
  const legacyConfirmation = typeof pending.pay === 'boolean' && !pending.payload && !pending.signature && !pending.cartSnapshots
  const confirmation = {
    id: pending.id,
    revision: pending.revision,
    orderNo: order.orderNo,
    status,
    pay: status === 0,
    cartLines: [4, 5].includes(status) ? [] : acceptedCartLines(pending, order, posted || legacyConfirmation)
  }
  const expectedCents = pending.expectedCents ?? pending.amountReview?.expectedCents
  if (confirmation.pay && expectedCents != null) {
    const amount = order.totalAmount
    const cents = Math.round(Number(amount) * 100)
    const valid = (typeof amount === 'number' || (typeof amount === 'string' && amount.trim()))
      && Number.isSafeInteger(cents) && cents >= 0
    if (!valid || cents !== expectedCents) {
      confirmation.amountReview = { expectedCents, actualCents: valid ? cents : null }
      confirmation.pay = Boolean(valid)
    }
  }
  uni.setStorageSync(key, confirmation)
  pendingOrder.value = null
  confirmedCheckout.value = { key, order: confirmation }
}

function isCheckoutRejection({ code, uncertain }) {
  return !uncertain && Number.isSafeInteger(code) && code !== 408 && code !== 499
    && code >= 400 && (code < 500 || code >= 600)
}

async function handleOrderRejection(order, action, result, version) {
  const key = checkoutStorageKey()
  const rejectedCoupon = couponRejections.has(result.code)
  submitError.value = result.message || '下单失败，请重试'
  if (action === 'submit') {
    uni.removeStorageSync(key)
    pendingOrder.value = null
  } else {
    retryOriginal.value = !rejectedCoupon
    editPending.value = true
    if (rejectedCoupon) {
      // Preserve the request ID and snapshots for reconciliation without replaying the rejected coupon.
      const review = { ...order, reviewRequired: true, couponRejection: result.message }
      try {
        uni.setStorageSync(key, review)
        pendingOrder.value = review
      } catch {
        submitError.value += '，未能保存优惠券状态'
      }
    }
  }
  if (!rejectedCoupon) return
  checkoutWithoutCoupon.value = false
  const { userCouponId } = getOriginalPayload(order)
  if (String(selectedCouponId.value) === String(userCouponId)) selectedCouponId.value = null
  submitError.value += '，请核对商品和优惠券后重新提交'
  if (!visible || version !== pageVersion) return
  const currentView = captureCheckoutView()
  const refreshItems = result.code === 70010007 || result.code === 70010011
  const [, itemsResult] = await Promise.all([
    loadCoupons({ refresh: true }),
    refreshItems ? loadItems(currentView).catch(() => ({ code: -1 })) : null
  ])
  if (currentView() && refreshItems && itemsResult?.code !== 200) {
    error.value = itemsResult?.message || '商品信息刷新失败，请重试'
  }
}

async function resolveOrder(order, action) {
  if (submitting.value || !auth.isLogin) return
  const version = pageVersion
  const key = checkoutStorageKey()
  const currentSession = captureCheckoutSession(key)
  clearTimeout(attemptTimer)
  const stillPending = () => currentSession() && checkCheckoutOwnership(key, order)
  if (!stillPending()) return
  submitting.value = true
  retryOriginal.value = false
  if (action !== 'lookup') editPending.value = false
  submitError.value = ''
  try {
    const payload = getOriginalPayload(order)
    let posted = false
    let res
    if (order.issueNonce) {
      const current = () => visible && version === pageVersion && stillPending()
      const decision = await resolveAttempt(order, action,
        (method, path, data, header) => request({
          url: '/api/v1' + path, method, data, header, timeout: 10000, requireBusinessCode: true
        }),
        issuedId => {
          const saved = { ...order, id: issuedId, issuedId }
          uni.setStorageSync(key, saved)
          order = saved
          pendingOrder.value = saved
        }, current)
      if (!current()) return
      if (decision.state === 'ABORT') {
        uni.removeStorageSync(key)
        pendingOrder.value = null
        submitError.value = '本次请求已终止（' + decision.reasonCode + '），请重新确认后提交新订单'
        return
      }
      if (decision.state === 'REGISTERED') {
        retryOriginal.value = true
        submitError.value = '尚未受理，可重试原请求或关闭'
        return
      }
      if (decision.state === 'OPEN') {
        submitError.value = '订单处理中，正在查询'
        attemptTimer = setTimeout(() => {
          if (current()) void resolvePreviousOrder(false)
        }, 3000)
        return
      }
      res = { code: 200, data: decision.receipt }
    } else {
      const submittingOrder = action === 'submit' || action === 'update'
      res = submittingOrder ? null : await lookupCheckoutOrder(order.id)
      if (!stillPending()) return
      if (res?.code === 40010001 && addressTooLong(payload?.receiverAddress)) {
        editPending.value = true
        submitError.value = addressLengthError
        return
      }
      if (submittingOrder || (action === 'retry' && res?.code === 40010001 && payload && visible && version === pageVersion)) {
        res = await request({ url: '/api/v1/orders', method: 'POST', data: { ...payload, clientRequestId: order.id } })
        if (!stillPending()) return
        if (res.code === 40010020) {
          res = await lookupCheckoutOrder(order.id)
          if (!stillPending()) return
        } else {
          posted = res.code === 200
          if (isCheckoutRejection(res)) {
            await handleOrderRejection(order, action, res, version)
            return
          }
        }
      }
    }

    const status = parseOrderStatus(res?.data?.status)
    if (res?.code === 200 && validOrderNo(res.data?.orderNo) && status !== null) {
      if (posted && [4, 5].includes(status)) {
        uni.removeStorageSync(key)
        pendingOrder.value = null
        submitError.value = '上次结算的订单已关闭，请重新提交'
        return
      }
      saveCheckoutConfirmation(key, order, res.data, posted, status)
      if (!await cleanConfirmedCart(key, confirmedOrder.value, currentSession)) return
      if (!currentSession() || !visible || version !== pageVersion) return
      if (checkCheckoutOwnership(key, confirmedOrder.value)) openOrder(key, confirmedOrder.value)
      return
    }
    if (res?.code === 40010001) {
      retryOriginal.value = Boolean(payload) && !order.reviewRequired
      editPending.value ||= !retryOriginal.value
      submitError.value = order.reviewRequired ? `${order.couponRejection || '暂未查到上次订单'}，请核对商品和优惠券后提交修改后的订单`
        : payload ? '暂未查到上次订单，可继续查询或重试上次提交' : '暂未查到上次订单，可使用原请求提交当前订单'
    } else {
      submitError.value = '暂未确认下单结果，请查询上次订单'
    }
  } catch {
    if (currentSession() && checkCheckoutOwnership(key, confirmedOrder.value || order)) {
      submitError.value = confirmedOrder.value
        ? '订单已提交，购物车更新失败'
        : '暂未确认下单结果，请查询上次订单'
    }
  } finally {
    if (currentSession()) {
      submitting.value = false
      if (visible && version !== pageVersion && !confirmedCheckout.value) void loadCheckout()
    }
  }
}

function goAddresses() {
  if (submitting.value) return
  uni.navigateTo({ url: '/pages/address/index?fromCheckout=1' })
}
function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }
</script>

<style scoped>
.page { padding: 24rpx; padding-bottom: 148rpx; }
.checkout-card { background: #fff; border-radius: 20rpx; padding: 26rpx; margin-bottom: 16rpx; }
.address-heading, .amount-row, .submit-bar { display: flex; justify-content: space-between; align-items: center; gap: 16rpx; }
.label { font-size: 30rpx; font-weight: 600; display: block; }
.original-summary { display: flex; flex-direction: column; gap: 10rpx; margin-top: 16rpx; font-size: 26rpx; overflow-wrap: anywhere; }
.locked { pointer-events: none; opacity: .6; }
.action { margin: 0; padding: 0 16rpx; font-size: 26rpx; color: #92400E; background: #FFF4DF; }
.address-summary, .hint { display: block; margin-top: 16rpx; font-size: 27rpx; }
.address-detail { display: block; margin-top: 8rpx; color: #5F6B7A; font-size: 25rpx; }
.hint, .notice { color: #5F6B7A; }
.address-options { margin-top: 20rpx; }
.address-option { margin-bottom: 12rpx; border: 2rpx solid #E2E8F0; background: #fff; text-align: left; padding: 16rpx; font-size: 27rpx; line-height: 1.4; }
.address-option.selected { border-color: #B45309; background: #FFF4DF; }
.item-row { display: flex; align-items: center; gap: 16rpx; margin-top: 20rpx; }
.item-info { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.item-price { display: block; font-size: 26rpx; font-weight: 600; color: #B91C1C; margin-top: 8rpx; }
.amount { color: #B91C1C; font-weight: 700; }
.notice { text-align: center; padding: 96rpx 24rpx; }
.secondary { margin-top: 18rpx; font-size: 27rpx; color: #78350F; background: #FDEBC7; }
.submit-error { display: block; padding: 16rpx 4rpx; color: #B91C1C; font-size: 27rpx; }
.submit-bar { position: fixed; bottom: 0; left: 0; right: 0; padding: 16rpx 24rpx; padding-bottom: calc(16rpx + env(safe-area-inset-bottom)); background: #fff; border-top: 1px solid #E5E7EB; }
.total { font-size: 28rpx; font-weight: 700; }
.submit-button { margin: 0; height: 88rpx; line-height: 88rpx; padding: 0 36rpx; background: #B45309; color: #fff; border-radius: 20rpx; font-size: 28rpx; }
.submit-button[disabled] { background: #E5E7EB; color: #5F6B7A; }
.action::after, .address-option::after, .submit-button::after { border: 0; }
</style>
