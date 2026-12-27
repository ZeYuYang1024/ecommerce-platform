<template>
  <div class="max-w-4xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">确认订单</h1>

    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16 text-gray-400">
      请先登录 <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="text-amber-600">去登录</NuxtLink>
    </div>

    <div v-else class="mt-8 grid md:grid-cols-3 gap-8">
      <div class="md:col-span-2 min-w-0 space-y-6">
        <!-- Address: default compact, click to expand -->
        <div class="bg-white rounded-2xl border border-gray-100 p-6">
          <h3 class="font-medium text-gray-900 mb-3">收货地址</h3>
          <p v-if="addressesLoading" class="mb-3 text-sm text-gray-500" role="status">正在加载收货地址…</p>

          <!-- Default address: compact view -->
          <div v-if="!showAddrList && selectedAddr" class="flex items-center justify-between p-3 bg-amber-50 rounded-xl border border-amber-200">
            <div>
              <div>
                <span class="font-medium text-gray-900">{{ selectedAddr.receiverName }}</span>
                <span class="text-gray-400 ml-3">{{ selectedAddr.receiverPhone }}</span>
                <span v-if="selectedAddr.isDefault" class="ml-2 text-xs bg-amber-200 text-amber-800 px-2 py-0.5 rounded-full font-medium">默认</span>
              </div>
              <div class="text-sm text-gray-400 mt-1">{{ fullAddress(selectedAddr) }}</div>
            </div>
            <button @click="showAddrList = true" class="text-sm text-amber-600 hover:text-amber-700 font-medium flex-shrink-0 ml-4">管理地址</button>
          </div>

          <!-- First-time: no address -->
          <div v-else-if="addressesReady && !showAddrList && addresses.length === 0" class="text-center py-6 text-gray-400 text-sm">
            暂无地址，请添加收货地址
            <button @click="openAddressForm()" :disabled="!canChangeAddress" class="ml-2 text-amber-600 font-medium">+ 新建</button>
          </div>

          <!-- Expanded: address list + new form -->
          <div v-if="showAddrList">
            <div v-if="addresses.length > 0" class="space-y-2 mb-4">
              <div v-for="addr in addresses" :key="addr.id"
                :class="['block p-3 rounded-xl border-2 transition-all',
                  !newAddressDirty && selectedAddr?.id === addr.id ? 'border-amber-400 bg-amber-50' : 'border-gray-100 hover:border-gray-200']">
                <label class="flex gap-2 cursor-pointer">
                  <input type="radio" :value="addr.id" :checked="!newAddressDirty && selectedAddrId === addr.id" :disabled="submitting || !addressListReady || !addressIsConfirmed(addr)" @change="selectAddress(addr)" />
                <div class="flex justify-between">
                  <div>
                    <span class="font-medium text-sm text-gray-900">{{ addr.receiverName }}</span>
                    <span class="text-gray-400 ml-2 text-sm">{{ addr.receiverPhone }}</span>
                    <span v-if="addr.isDefault" class="ml-2 text-xs bg-amber-200 text-amber-800 px-1.5 py-0.5 rounded-full">默认</span>
                  </div>
                </div>
                </label>
                <div class="text-xs text-gray-600 mt-1">{{ fullAddress(addr) }}</div>
                <div class="flex gap-4 mt-2 text-sm text-amber-700">
                  <button @click="openAddressForm(addr)" :disabled="!canChangeAddress || addressDraftBlocksOrder">编辑</button>
                  <button @click="deleteAddress(addr)" :disabled="!canChangeAddress">删除</button>
                  <button v-if="!addr.isDefault" @click="setDefaultAddress(addr)" :disabled="!canChangeAddress">设为默认</button>
                </div>
              </div>
            </div>

            <button @click="showAddressForm ? cancelAddressForm() : openAddressForm()" :disabled="!canChangeAddress" class="text-sm text-amber-600 hover:text-amber-700 font-medium">
              {{ showAddressForm ? '取消' : '+ 新建地址' }}
            </button>

          <!-- New Address Form -->
          <fieldset v-if="showAddressForm" :disabled="!canChangeAddress" class="space-y-3">
            <div class="grid grid-cols-2 gap-3">
              <input v-model="newAddr.receiverName" placeholder="收货人" class="h-11 px-4 rounded-xl border border-gray-200 text-sm" />
              <input v-model="newAddr.receiverPhone" placeholder="手机号" class="h-11 px-4 rounded-xl border border-gray-200 text-sm" />
            </div>
            <div class="grid grid-cols-3 gap-3">
              <input v-model="newAddr.province" placeholder="省" class="h-11 px-4 rounded-xl border border-gray-200 text-sm" />
              <input v-model="newAddr.city" placeholder="市" class="h-11 px-4 rounded-xl border border-gray-200 text-sm" />
              <input v-model="newAddr.district" placeholder="区" class="h-11 px-4 rounded-xl border border-gray-200 text-sm" />
            </div>
            <input v-model="newAddr.detail" placeholder="详细地址（街道/门牌号）" class="w-full h-11 px-4 rounded-xl border border-gray-200 text-sm" />
            <p v-if="draftAddressError" role="alert" class="text-sm text-red-600">{{ draftAddressError }}</p>
            <button @click="saveAddress" class="w-full h-11 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 text-white font-medium rounded-xl transition-colors text-sm">
              {{ savingAddr ? '保存中...' : '保存地址' }}
            </button>
          </fieldset>
          <p v-if="addressDraftBlocksOrder && !pendingAddressChange" role="status" class="mt-3 text-sm text-amber-800">
            <template v-if="newAddressDirty">新建收货地址尚未保存，请保存、取消或选择已确认地址后再提交。</template>
            <template v-else>所选收货地址有未保存的修改，请保存、取消编辑或选择其他地址后再提交。</template>
          </p>
          </div> <!-- end showAddrList -->
          <div v-if="addressError || selectionMissing" class="mt-3 text-sm text-red-600">
            <span role="alert">{{ addressError || '暂未查到所选地址，请选择收货地址或重试加载' }}</span>
            <button v-if="!addressesReady || pendingAddressChange || selectionMissing" type="button" :disabled="savingAddr || addressesLoading || submitting" @click="loadAddresses()" class="ml-2 text-amber-700">重试加载收货地址</button>
            <button v-if="canEndAddressCheck" type="button" @click="endAddressCheck" class="ml-2 text-amber-700">
              {{ pendingAddressChange?.kind === 'delete' ? '结束核对' : '结束核对并保留草稿' }}
            </button>
            <button v-if="confirmedAddressOption && !addressReadyForOrder" type="button" :disabled="savingAddr || submitting" @click="useConfirmedAddress" class="ml-2 text-amber-700">使用已确认地址继续结算</button>
          </div>
          <p v-else-if="selectedAddressError && !(showAddrList && showAddressForm)" role="alert" class="mt-3 text-sm text-red-600">
            {{ selectedAddressError }}，请编辑或选择其他地址
          </p>
        </div> <!-- end address section -->

        <!-- Order Items -->
        <div class="bg-white rounded-2xl border border-gray-100 p-6">
          <h3 class="font-medium text-gray-900 mb-4">商品明细</h3>
          <p v-if="!cartReady" class="text-sm text-gray-600" role="status">
            {{ cart.loadError || '正在加载购物车…' }}
            <button v-if="cart.loadError" @click="cart.fetchCart" class="text-amber-700">重试</button>
          </p>
          <p v-else-if="!checkedItems.length" class="text-sm text-gray-600">没有可结算的商品 <NuxtLink to="/cart" class="text-amber-700">返回购物车</NuxtLink></p>
          <label v-if="cartReady && unavailableItems.length && checkedItems.length" class="flex gap-2 mb-3 text-sm text-amber-800">
            <input type="checkbox" v-model="acceptAvailableItems" />
            {{ unavailableItems.length }} 件已选商品无法购买，我要继续结算其余商品
          </label>
          <div v-for="{ item, displayName } in orderItemsForDisplay(cartReady ? checkedItems : [])" :key="item.skuId" class="flex items-center gap-4 py-3 border-b border-gray-50 last:border-0">
            <div class="w-12 h-12 bg-gray-50 rounded-lg overflow-hidden flex-shrink-0">
              <ResolvedImage :source="item.image" :alt="displayName" class="w-full h-full object-cover" />
            </div>
            <div class="flex-1 min-w-0">
              <div class="text-sm font-medium break-words">{{ displayName }}</div>
              <div class="text-xs text-gray-400">¥{{ item.price }} x {{ item.quantity }}</div>
            </div>
            <div class="text-sm font-medium">¥{{ (item.price * item.quantity).toFixed(2) }}</div>
          </div>
        </div>
      </div>

      <!-- Summary -->
      <div class="bg-white rounded-2xl border border-gray-100 p-6 h-fit sticky top-20">
        <div class="text-sm text-gray-500 flex justify-between py-2">
          <span>商品金额</span><span>{{ cartReady ? `¥${totalPrice}` : '—' }}</span>
        </div>
        <div v-if="auth.isLoggedIn" class="py-3 border-t border-gray-100">
          <label for="checkout-coupon" class="block text-sm text-gray-500 mb-2">优惠券</label>
          <select v-if="couponsReady" id="checkout-coupon" v-model="selectedUserCouponId" :disabled="submitting || !cartReady" @change="couponReviewRequired = false" class="w-full h-10 px-3 rounded-lg border border-gray-200 text-sm">
            <option :value="null">不使用优惠券</option>
            <option v-for="coupon in couponOptions" :key="coupon.userCouponId" :value="coupon.userCouponId">
              {{ coupon.label }}
            </option>
          </select>
          <p v-if="couponsLoading" class="mt-2 text-xs text-gray-500" role="status">正在加载优惠券…</p>
          <div v-else-if="couponError" class="mt-2 text-sm text-red-600">
            <span role="alert">{{ couponError }}</span>
            <button type="button" :disabled="submitting" @click="loadCoupons" class="ml-2 text-amber-700">重试优惠券查询</button>
            <button v-if="!checkoutWithoutCoupon" type="button" :disabled="submitting" @click="checkoutWithoutCoupon = true" class="ml-2 text-amber-700">不使用优惠券，继续结算</button>
            <p v-else class="mt-1 text-gray-600" role="status">本次结算不使用优惠券</p>
          </div>
          <div v-else-if="couponReviewRequired" class="mt-2 text-sm text-amber-800">
            <p role="alert">所选优惠券已过期，请重新选券或核对应付金额后确认无券结算。</p>
            <button type="button" :disabled="submitting || !cartReady" class="mt-1 text-amber-700" @click="couponReviewRequired = false">确认无券结算</button>
          </div>
          <p v-else-if="couponsReady && cartReady && !applicableCoupons.length" class="mt-2 text-xs text-gray-400">当前订单没有可用优惠券</p>
        </div>
        <div v-if="cartReady && couponDiscountCents > 0" class="text-sm text-green-600 flex justify-between py-2">
          <span>优惠券抵扣</span><span>-¥{{ (couponDiscountCents / 100).toFixed(2) }}</span>
        </div>
        <div class="border-t border-gray-100 mt-2 pt-4 flex justify-between">
          <span class="font-medium">商品应付金额</span>
          <span class="text-xl font-bold text-amber-600">{{ cartReady && canSubmitCouponChoice ? `¥${amountAfterCoupon}` : '—' }}</span>
        </div>
        <button @click="submitOrder" :disabled="!canSubmit" class="mt-6 w-full h-12 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 disabled:text-gray-400 text-white font-medium rounded-xl transition-colors">
          {{ submitting ? '处理中…' : !hasAddress ? '请选择收货地址' : canUpdatePending ? '提交修改后的订单' : '提交订单' }}
        </button>
        <p v-if="orderError" class="mt-2 text-sm text-red-500 text-center">{{ orderError }}</p>
        <section v-if="pendingSummary && !submitting" aria-labelledby="pending-title" class="mt-3 rounded-xl bg-amber-50 p-3 text-sm text-gray-800">
          <h3 id="pending-title" class="font-medium">上次提交内容</h3>
          <p class="mt-1 whitespace-pre-line break-words">{{ pendingSummary }}</p>
          <p v-if="canRetryPending && retryNotice" class="mt-2 text-amber-800">{{ retryNotice }}重试将使用上次提交的内容。</p>
        </section>
        <p v-if="!pendingCheckout?.issueNonce && pendingOrderMissing && pendingAddressInvalid" class="mt-2 text-sm text-amber-800">上次提交的收货地址已变更或无法确认，请核对后提交修改后的订单。</p>
        <p v-if="!pendingCheckout?.issueNonce && pendingOrderMissing && pendingCouponInvalid" class="mt-2 text-sm text-amber-800">上次提交的优惠券已失效或无法确认，请核对应付金额后提交修改后的订单。</p>
        <p v-if="amountReview && !submitting" role="alert" class="mt-3 text-sm text-amber-800">
          订单金额已变化，提交时应付 ¥{{ (amountReview.expected / 100).toFixed(2) }}，实际应付 ¥{{ (amountReview.actual / 100).toFixed(2) }}。请核对后再支付。
        </p>
        <div v-if="pendingCheckout" class="mt-3 flex flex-wrap justify-center gap-x-4 gap-y-2 text-sm text-amber-700">
          <button type="button" :disabled="submitting" @click="checkPendingCheckout">查询上次订单</button>
          <button v-if="pendingCheckout?.issueNonce" type="button" :disabled="submitting" @click="resolveCheckout(pendingCheckout, 'close')">关闭未受理请求</button>
          <button v-if="canRetryPending" type="button" :disabled="submitting || !savedAddressReadyForOrder" @click="retryPendingCheckout">重试上次提交</button>
          <NuxtLink v-if="confirmedOrderPath && !submitting" :to="confirmedOrderPath">查看已生成的订单</NuxtLink>
          <NuxtLink v-if="legacyCartReview" to="/cart">核对购物车</NuxtLink>
          <span v-else-if="cartReview === 'cleanup-failed'">
            请在新窗口<NuxtLink to="/cart" target="_blank" class="underline">核对购物车</NuxtLink>，只移除不再需要的已购商品，再查询上次订单。
          </span>
          <button v-if="legacyCartReview || amountReview?.path" type="button" :disabled="submitting" @click="finishReview">
            {{ legacyCartReview ? '已核对购物车' : '确认金额并去支付' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { acceptedCartSnapshot, amountCents, checkoutSignature, retainCartSnapshots, type CartSnapshot } from '~/utils/checkoutSnapshot'
import { resolveAttempt } from '~/utils/checkoutAttempt'
import { checkoutCouponOptions } from '~/utils/couponDisplay'
import { orderItemName, orderItemsForDisplay } from '~/utils/orderItemDisplay'
import { parsePlatformTime } from '~/utils/platformTime'

const auth = useAuthStore()
const cart = useCartStore()
const route = useRoute()
const router = useRouter()
const api = useApi()
const checkoutV2Enabled = String(useRuntimeConfig().public.checkoutV2Enabled) === 'true'
let attemptTimer: ReturnType<typeof setTimeout> | undefined

const submitting = ref(false)
const orderError = ref('')
type CheckoutPayload = {
  receiverName: string
  receiverPhone: string
  receiverAddress: string
  items: { skuId: string | number; quantity: number }[]
  userCouponId: string | number | null
}
type CartLine = CheckoutPayload['items'][number] & { lineId: string; addedCount: string | number }
type PendingCheckout = {
  issueNonce?: string
  issuedId?: string
  id: string
  payload?: CheckoutPayload
  itemNames?: (string | null)[]
  couponLabel?: string
  addressId?: Address['id']
  signature?: string
  cartLines?: CartLine[]
  cartSnapshots?: CartSnapshot[]
  reviewRequired?: boolean
  expectedCents?: number
  confirmedOrderNo?: string
}
type CheckoutResult = { code: number; message?: string; data?: Partial<CheckoutPayload> & { orderNo: string; status: number; totalAmount?: unknown } }
const orderNotFound = 40010001
const checkoutConflict = 40010020
const itemUnavailable = 40010016
const couponRejections = new Set([70010004, 70010005, 70010006, 70010007, 70010011])
const couponCartRejections = new Set([70010007, 70010011])
const checkoutRequestTimeout = 5000
const confirmedLookupError = '订单已生成，暂时无法查询。可重试查询或先查看订单。'
const isUncertainCheckoutCode = (code?: number) => code === 408 || code === 499
  || (code !== undefined && code >= 500 && code < 600)

const pendingCheckout = shallowRef<PendingCheckout | null>(null)
const pendingOrderMissing = ref(false)
const allowPendingCorrection = ref(false)
const confirmedOrderPath = ref('')
const cartReview = ref<'legacy' | 'cleanup-failed' | null>(null)
const legacyCartReview = computed(() => cartReview.value === 'legacy')
const amountReview = ref<{ expected: number; actual: number; path?: string } | null>(null)
let active = true
let checkoutSession = 0
const checkoutStorageKey = computed(() => {
  if (!auth.token) return null
  if (auth.username) return `pending-checkout:${auth.username}`
  try {
    const payload = auth.token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')
    const userId = JSON.parse(atob(payload)).sub
    return userId ? `pending-checkout:buyer:${userId}` : null
  } catch {
    return null
  }
})
const savingAddr = ref(false)
const showAddrList = ref(false)
const showAddressForm = ref(false)
const addresses = ref<Address[]>([])
type Address = {
  id: string | number
  receiverName: string
  receiverPhone: string
  province?: string | null
  city?: string | null
  district?: string | null
  detail: string
  isDefault: number
}
const selectedAddrId = ref<Address['id'] | null>(null)
const editingAddress = ref<Address | null>(null)
const addressError = ref('')
const addressesLoading = ref(false)
const addressesReady = ref(false)
let addressRequest = 0
const addressNotFound = 10010002
const missingAddressIds = new Set<Address['id']>()
const emptyAddress = { receiverName: '', receiverPhone: '', province: '', city: '', district: '', detail: '' }
type AddressFields = typeof emptyAddress
type AddressChange =
  | { kind: 'create'; fields: AddressFields; existingIds: Set<Address['id']> }
  | { kind: 'edit'; id: Address['id']; fields: AddressFields }
  | { kind: 'delete' | 'default'; id: Address['id'] }
type AddressResult = { code: number; message?: string; data?: Address }
const pendingAddressChange = shallowRef<AddressChange | null>(null)
const acceptedAddressId = ref<Address['id'] | null>(null)
const addressListReady = computed(() => addressesReady.value && !addressesLoading.value && !savingAddr.value)
const canChangeAddress = computed(() => addressListReady.value && !pendingAddressChange.value && !submitting.value)
const newAddr = reactive({ ...emptyAddress })
const validateDraft = ref(false)
const draftAddressError = computed(() => validateDraft.value ? validateAddress(newAddr) : '')
const acceptAvailableItems = ref(false)
const coupons = ref<any[]>([])
const couponsLoading = ref(false)
let couponRequest = 0
const couponsReady = ref(false)
const couponError = ref('')
const checkoutWithoutCoupon = ref(false)
const canSubmitCouponChoice = computed(() => couponsReady.value || (!!couponError.value && checkoutWithoutCoupon.value))
const selectedUserCouponId = ref<string | number | null>(null)
const couponReviewRequired = ref(false)
const couponNow = ref(0)
let couponTimer: ReturnType<typeof setTimeout> | undefined

function refreshCouponTime() {
  couponNow.value = Date.now()
}

watch([coupons, couponNow], () => {
  clearTimeout(couponTimer)
  let nextExpiry = Infinity
  for (const coupon of coupons.value) {
    if (coupon.expiresAt > couponNow.value) nextExpiry = Math.min(nextExpiry, coupon.expiresAt)
  }
  if (Number.isFinite(nextExpiry)) {
    couponTimer = setTimeout(refreshCouponTime, Math.min(nextExpiry - couponNow.value, 2 ** 31 - 1))
  }
})

const checkedItems = computed(() => cart.items.filter(item => item.checked && item.available !== false))
const unavailableItems = computed(() => cart.items.filter(item => item.checked && item.available === false))
watch(() => unavailableItems.value.map(item => item.skuId).sort().join(','), () => {
  acceptAvailableItems.value = false
})
const lineCents = (item: { price: number | string; quantity: number }) => Math.round(Number(item.price) * 100) * item.quantity
const totalCents = computed(() => checkedItems.value.reduce((sum, item) => sum + lineCents(item), 0))
const totalPrice = computed(() => (totalCents.value / 100).toFixed(2))
const merchantSubtotals = computed(() => {
  const subtotals = new Map<string, number>()
  for (const item of checkedItems.value) {
    if (item.merchantId == null) continue
    const id = String(item.merchantId)
    subtotals.set(id, (subtotals.get(id) ?? 0) + lineCents(item))
  }
  return subtotals
})
const eligibleCouponCents = (coupon: { merchantId?: string | number | null }) =>
  coupon.merchantId == null ? totalCents.value : merchantSubtotals.value.get(String(coupon.merchantId))
const activeCoupons = computed(() => coupons.value.filter(coupon =>
  Number(coupon.status) === 0 && coupon.expiresAt > couponNow.value))
const applicableCoupons = computed(() => activeCoupons.value.filter(coupon => {
  const eligible = eligibleCouponCents(coupon)
  return eligible !== undefined && eligible >= Math.round(Number(coupon.minAmount || 0) * 100)
}))
const couponOptions = computed(() => cartReady.value ? checkoutCouponOptions(applicableCoupons.value) : [])
const selectedCoupon = computed(() => couponsReady.value
  ? applicableCoupons.value.find(coupon => coupon.userCouponId === selectedUserCouponId.value) : undefined)
watch(applicableCoupons, available => {
  if (selectedUserCouponId.value != null && !available.some(coupon => coupon.userCouponId === selectedUserCouponId.value)) {
    const previous = coupons.value.find(coupon => coupon.userCouponId === selectedUserCouponId.value)
    if (previous && previous.expiresAt <= couponNow.value) couponReviewRequired.value = true
    selectedUserCouponId.value = null
  }
}, { flush: 'sync' })
const couponDiscountCents = computed(() => {
  const coupon = selectedCoupon.value
  if (!coupon) return 0
  const eligible = eligibleCouponCents(coupon) ?? 0
  // The stored discount rate has two decimal places. Round the resulting discount to cents.
  const discountCents = coupon.type === 'DISCOUNT'
    ? Math.round(eligible * (100 - Math.round(Number(coupon.discountRate ?? 1) * 100)) / 100)
    : Math.round(Number(coupon.discountAmount || 0) * 100)
  return Math.min(eligible, Math.max(0, discountCents))
})
const amountAfterCoupon = computed(() => ((totalCents.value - couponDiscountCents.value) / 100).toFixed(2))
const selectedAddr = computed(() => addresses.value.find(a => a.id === selectedAddrId.value))
const newAddressDirty = computed(() => showAddressForm.value && !editingAddress.value
  && Object.values(newAddr).some(value => value.trim() !== ''))
const addressDraftBlocksOrder = computed(() => newAddressDirty.value || (showAddressForm.value && !!editingAddress.value
  && editingAddress.value.id === selectedAddrId.value && !addressFieldsMatch(editingAddress.value, newAddr)))
const selectedAddressError = computed(() => selectedAddr.value && validateAddress(selectedAddr.value))
const selectionMissing = computed(() => addressListReady.value && !pendingAddressChange.value
  && selectedAddrId.value != null && !selectedAddr.value)
const confirmedAddressOption = computed(() => {
  if (!pendingAddressChange.value || !addressesReady.value) return
  const confirmed = addresses.value.filter(addressIsConfirmed)
  return confirmed.find(address => address.id === selectedAddrId.value) ?? defaultAddress(confirmed)
})
const addressReadyForOrder = computed(() => addressListReady.value && !addressDraftBlocksOrder.value && (!pendingAddressChange.value
  || (acceptedAddressId.value !== null && selectedAddr.value?.id === acceptedAddressId.value && addressIsConfirmed(selectedAddr.value))))
const pendingPayload = computed(() => pendingCheckout.value && savedPayload(pendingCheckout.value))
const savedAddress = computed(() => {
  const pending = pendingCheckout.value
  const payload = pendingPayload.value
  if (!pending || !payload) return
  const id = pending.addressId ?? legacyCheckoutSignature(pending)?.[0]
  return addresses.value.find(address => (id == null || String(address.id) === String(id))
    && addressIsConfirmed(address) && !validateAddress(address) && address.receiverName === payload.receiverName
    && address.receiverPhone === payload.receiverPhone && fullAddress(address) === payload.receiverAddress)
})
const pendingAddressInvalid = computed(() => addressListReady.value && !savedAddress.value)
const pendingCouponInvalid = computed(() => {
  const id = pendingPayload.value?.userCouponId
  if (id == null || !canSubmitCouponChoice.value) return false
  return !activeCoupons.value.some(coupon => String(coupon.userCouponId) === String(id))
})
const savedAddressReadyForOrder = computed(() => {
  const address = savedAddress.value
  return addressListReady.value && !selectionMissing.value && !addressDraftBlocksOrder.value && !!address
    && (!pendingAddressChange.value || acceptedAddressId.value === address.id)
})
const canRetryPending = computed(() => pendingOrderMissing.value && !!pendingPayload.value
  && (pendingPayload.value.userCouponId == null || (couponsReady.value && !pendingCouponInvalid.value))
  && !pendingAddressInvalid.value && !pendingCheckout.value?.reviewRequired)
const canUpdatePending = computed(() => !pendingCheckout.value?.issueNonce && pendingOrderMissing.value
  && (pendingAddressInvalid.value || pendingCouponInvalid.value || allowPendingCorrection.value || !!pendingCheckout.value?.reviewRequired))
const hasAddress = computed(() => !!selectedAddr.value)
const cartReady = computed(() => cart.ready && !cart.loading)
const pendingSummary = computed(() => {
  const pending = pendingCheckout.value
  const payload = pendingPayload.value
  if (!pending || !payload) return ''
  const coupon = payload.userCouponId == null ? '不使用优惠券'
    : `${pending.couponLabel || '优惠券'}（券 ID ${payload.userCouponId}）`
  return [
    `${payload.receiverName} ${payload.receiverPhone}`, payload.receiverAddress,
    ...payload.items.map(({ skuId, quantity }, index) =>
      `${orderItemName({ skuId, name: pending.itemNames?.[index] }, true)} × ${quantity}`),
    coupon,
  ].join('\n')
})
const retryNotice = computed(() => {
  const addr = selectedAddr.value
  const payload = pendingPayload.value
  if (!addr || addr.id !== savedAddress.value?.id) return '当前收货地址与上次提交不同。'
  if (!cartReady.value) return '暂时无法核对当前购物车。'
  return payload && checkoutSignature(currentPayload(addr)) !== checkoutSignature(payload)
    ? '当前商品或优惠券与上次提交不同。' : ''
})

const canSubmit = computed(() => !submitting.value && (!pendingCheckout.value || canUpdatePending.value)
  && auth.isLoggedIn && !cart.pendingMutations && cartReady.value && hasAddress.value && addressReadyForOrder.value
  && !selectedAddressError.value && canSubmitCouponChoice.value && !couponReviewRequired.value
  && checkedItems.value.length > 0 && (!unavailableItems.value.length || acceptAvailableItems.value))

watch(() => auth.token, () => { checkoutSession++ }, { flush: 'sync' })
onMounted(() => {
  window.addEventListener('pageshow', refreshCouponTime)
  window.addEventListener('focus', refreshCouponTime)
  document.addEventListener('visibilitychange', refreshCouponTime)
  if (auth.isLoggedIn) void cart.fetchCart()
  watch([() => auth.token, checkoutStorageKey], () => {
    checkoutSession++
    pendingCheckout.value = null
    pendingOrderMissing.value = false
    allowPendingCorrection.value = false
    confirmedOrderPath.value = ''
    cartReview.value = null
    amountReview.value = null
    submitting.value = false
    orderError.value = ''
    coupons.value = []
    couponsReady.value = false
    couponsLoading.value = false
    couponError.value = ''
    checkoutWithoutCoupon.value = false
    couponReviewRequired.value = false
    selectedUserCouponId.value = null
    acceptAvailableItems.value = false
    missingAddressIds.clear()
    addresses.value = []
    addressesLoading.value = false
    addressesReady.value = false
    savingAddr.value = false
    pendingAddressChange.value = null
    acceptedAddressId.value = null
    editingAddress.value = null
    selectedAddrId.value = null
    showAddrList.value = false
    showAddressForm.value = false
    addressError.value = ''
    if (!auth.isLoggedIn) return
    const key = checkoutStorageKey.value
    if (key) {
      pendingCheckout.value = readPendingCheckout(key)
      if (pendingCheckout.value?.confirmedOrderNo) {
        confirmedOrderPath.value = `/user/orders/${encodeURIComponent(pendingCheckout.value.confirmedOrderNo)}`
      }
      if (pendingCheckout.value) void checkPendingCheckout()
    }
    void loadAddresses()
    void loadCoupons()
  }, { immediate: true })
})
onBeforeUnmount(() => {
  active = false
  clearTimeout(attemptTimer)
  clearTimeout(couponTimer)
  window.removeEventListener('pageshow', refreshCouponTime)
  window.removeEventListener('focus', refreshCouponTime)
  document.removeEventListener('visibilitychange', refreshCouponTime)
})

async function loadAddresses(notice = '') {
  const session = checkoutSession
  const request = ++addressRequest
  const isCurrent = () => active && session === checkoutSession && request === addressRequest
  const signal = AbortSignal.timeout(checkoutRequestTimeout)
  addressesLoading.value = true
  addressesReady.value = false
  addressError.value = notice
  try {
    const res = await api.get<{ code: number; message?: string; data?: Address[] }>('/users/addresses', undefined, { cache: 'no-store', signal })
    if (!isCurrent()) return
    if (res?.code !== 200 || !Array.isArray(res.data)) throw new Error(res?.message || '收货地址加载失败')
    addresses.value = res.data.filter(address => !missingAddressIds.has(address.id))
    const pending = pendingAddressChange.value
    if (pending) {
      const result = confirmAddressChange(pending, addresses.value)
      if (!result) {
        addressesReady.value = true
        addressError.value = '地址操作结果待确认，请重新查询收货地址'
        return
      }
      selectedAddrId.value = acceptedAddressId.value ?? result.preferredId ?? selectedAddrId.value
      finishAddressChange(pending)
    }
    // A missing selection may be a newly created address that has not appeared in the list yet.
    if (selectedAddrId.value == null) selectedAddrId.value = defaultAddress(addresses.value)?.id ?? null
    else if (!selectedAddr.value) showAddrList.value = true
    addressesReady.value = true
  } catch (error) {
    if (!isCurrent()) return
    const message = signal.aborted ? '收货地址查询超时' : error instanceof Error ? error.message : '收货地址加载失败'
    addressError.value = notice ? `${notice}。${message}` : message
  } finally {
    if (isCurrent()) addressesLoading.value = false
  }
}

function defaultAddress(list: Address[]) {
  return list.find(address => address.isDefault) || list[0]
}

function addressIsConfirmed(address: Address) {
  const pending = pendingAddressChange.value
  if (!pending) return true
  return pending.kind === 'create' ? pending.existingIds.has(address.id) : pending.id !== address.id
}

function useConfirmedAddress() {
  const address = confirmedAddressOption.value
  if (address) selectAddress(address)
}

function selectAddress(address: Address) {
  if (!addressListReady.value || submitting.value || !addressIsConfirmed(address)) return
  selectedAddrId.value = address.id
  if (pendingAddressChange.value) acceptedAddressId.value = address.id
  cancelAddressForm()
  showAddrList.value = false
}

function cancelAddressForm() {
  showAddressForm.value = false
  editingAddress.value = null
  if (!pendingAddressChange.value) addressError.value = ''
}

function openAddressForm(address: Address | null = null) {
  if (!canChangeAddress.value) return
  editingAddress.value = address
  addressError.value = ''
  validateDraft.value = false
  for (const key of Object.keys(emptyAddress) as (keyof typeof emptyAddress)[]) {
    newAddr[key] = address?.[key] || ''
  }
  showAddrList.value = true
  showAddressForm.value = true
}

function addressFieldsMatch(address: Address, fields: AddressFields) {
  return (Object.keys(fields) as (keyof AddressFields)[]).every(key => (address[key] ?? '') === fields[key])
}

function createdAddressMatches(change: Extract<AddressChange, { kind: 'create' }>, latest: Address[]) {
  return latest.filter(address => !change.existingIds.has(address.id) && addressFieldsMatch(address, change.fields))
}

const canEndAddressCheck = computed(() => {
  const change = pendingAddressChange.value
  if (!change || !addressListReady.value || submitting.value) return false
  if (change.kind === 'create') return createdAddressMatches(change, addresses.value).length === 0
  return change.kind === 'edit' || change.kind === 'delete'
})

function endAddressCheck() {
  const change = pendingAddressChange.value
  if (!change || !canEndAddressCheck.value) return
  const warning = change.kind === 'create' ? '暂未查到新增地址，原操作仍可能生效。结束核对会保留草稿，再次保存可能产生重复地址。'
    : change.kind === 'edit' ? '暂未查到地址修改，原操作仍可能生效。结束核对会保留编辑草稿。'
    : '该地址仍在列表中，原删除操作仍可能生效。请在下单前核对收货地址。'
  if (!window.confirm(warning + '确定结束核对吗？')) return
  pendingAddressChange.value = null
  acceptedAddressId.value = null
  showAddrList.value = true
  if (change.kind === 'delete') {
    addressError.value = '已结束删除核对，原操作仍可能生效，请在下单前核对收货地址。'
    return
  }
  if (change.kind === 'edit') {
    editingAddress.value = addresses.value.find(address => address.id === change.id) ?? null
  }
  showAddressForm.value = true
  addressError.value = '已保留草稿，原操作仍可能生效，请在再次保存前核对收货地址。'
}

function confirmAddressChange(change: AddressChange, latest: Address[]): { preferredId?: Address['id'] } | undefined {
  if (change.kind === 'create') {
    const matches = createdAddressMatches(change, latest)
    if (matches.length === 1) return { preferredId: matches[0].id }
    return
  }
  const address = latest.find(address => address.id === change.id)
  if (!address) return {}
  if (change.kind === 'edit' && addressFieldsMatch(address, change.fields)) return {}
  if (change.kind === 'default' && address.isDefault) return {}
}

function finishAddressChange(change: AddressChange) {
  pendingAddressChange.value = null
  acceptedAddressId.value = null
  if (change.kind === 'create' || change.kind === 'edit') {
    showAddressForm.value = false
  }
  if (change.kind === 'delete') removeAddress(change.id)
}

function removeAddress(id: Address['id']) {
  addresses.value = addresses.value.filter(address => address.id !== id)
  if (selectedAddrId.value === id) selectedAddrId.value = null
  if (editingAddress.value?.id === id) {
    editingAddress.value = null
    showAddressForm.value = false
  }
}

async function changeAddress(change: AddressChange, write: (signal: AbortSignal) => Promise<AddressResult>) {
  if (!canChangeAddress.value) return
  const session = checkoutSession
  const isCurrent = () => active && session === checkoutSession
  savingAddr.value = true
  addressError.value = ''
  try {
    const response = await write(AbortSignal.timeout(checkoutRequestTimeout)).catch((error: Error & { status?: number; body?: AddressResult }) => ({
      code: error.body?.code ?? error.status, message: error.message, data: undefined,
    }))
    if (!isCurrent()) return
    const createdId = change.kind === 'create' ? response?.data?.id : undefined
    if (response?.code === 200 && (change.kind !== 'create' || createdId != null)) {
      if (createdId != null) selectedAddrId.value = createdId
      finishAddressChange(change)
      await loadAddresses()
    } else if (response?.code === addressNotFound && change.kind !== 'create') {
      missingAddressIds.add(change.id)
      removeAddress(change.id)
      showAddrList.value = true
      await loadAddresses(response.message || '地址不存在')
    } else if (response?.code !== undefined && [400, 422, 10010003].includes(response.code)) {
      addressError.value = response.message || '地址操作失败'
    } else {
      pendingAddressChange.value = change
      await loadAddresses()
    }
  } finally {
    if (isCurrent()) savingAddr.value = false
  }
}

type AddressInput = Pick<Address, keyof AddressFields>

function fullAddress(addr: AddressInput) {
  const region = [addr.province, addr.city, addr.district].filter(Boolean).join('')
  return [region, addr.detail].filter(Boolean).join(' ')
}

function validateAddress(addr: AddressInput) {
  if (!addr.receiverName?.trim() || !addr.receiverPhone?.trim() || !addr.detail?.trim()) {
    return '请填写收货人、手机号和详细地址'
  }
  for (const [label, value, limit] of [
    ['收货人', addr.receiverName, 64], ['手机号', addr.receiverPhone, 20],
    ['省', addr.province, 64], ['市', addr.city, 64], ['区', addr.district, 64],
    ['详细地址', addr.detail, 256], ['完整收货地址', fullAddress(addr), 256],
  ] as const) {
    if (value && Array.from(value).length > limit) return `${label}不能超过 ${limit} 个字符`
  }
  return ''
}

async function saveAddress() {
  if (!canChangeAddress.value) return
  addressError.value = ''
  validateDraft.value = true
  if (draftAddressError.value) return
  const editing = editingAddress.value
  const fields = { ...newAddr }
  if (editing) {
    await changeAddress({ kind: 'edit', id: editing.id, fields },
      signal => api.put(`/users/addresses/${editing.id}`, fields, { signal }))
  } else {
    await changeAddress({ kind: 'create', fields, existingIds: new Set(addresses.value.map(address => address.id)) },
      signal => api.post('/users/addresses', fields, { signal }))
  }
}

async function deleteAddress(address: Address) {
  if (!canChangeAddress.value || !window.confirm('删除此收货地址？')) return
  await changeAddress({ kind: 'delete', id: address.id }, signal => api.delete(`/users/addresses/${address.id}`, { signal }))
}

async function setDefaultAddress(address: Address) {
  await changeAddress({ kind: 'default', id: address.id }, signal => api.put(`/users/addresses/${address.id}/default`, undefined, { signal }))
}

function readPendingCheckout(key: string): PendingCheckout | null {
  try {
    const saved = JSON.parse(localStorage.getItem('v2:' + key) || sessionStorage.getItem(key) || 'null') as PendingCheckout | null
    return saved && typeof saved.id === 'string' ? saved : null
  } catch {
    return null
  }
}

type LegacyCheckoutItem = [skuId: string | number, quantity: number]
type LegacyCheckoutSignature = [
  addressId: Address['id'], receiverName: string, receiverPhone: string,
  province: string, city: string, district: string, detail: string,
  couponOrItem: CheckoutPayload['userCouponId'] | LegacyCheckoutItem, ...items: LegacyCheckoutItem[]
]

function legacyCheckoutSignature(pending: PendingCheckout): LegacyCheckoutSignature | undefined {
  if (!pending.signature) return
  try {
    const signature = JSON.parse(pending.signature)
    if (Array.isArray(signature) && signature.length >= 8) return signature as LegacyCheckoutSignature
  } catch {
    return undefined
  }
}

function savedPayload(pending: PendingCheckout): CheckoutPayload | undefined {
  if (pending.payload) return pending.payload
  const signature = legacyCheckoutSignature(pending)
  if (!signature) return
  const [, receiverName, receiverPhone, province, city, district, detail, couponOrItem, ...rest] = signature
  const items = Array.isArray(couponOrItem) ? [couponOrItem, ...rest] : rest
  if (!items.length || !items.every(Array.isArray)) return
  return {
    receiverName, receiverPhone, receiverAddress: `${province}${city}${district} ${detail}`,
    userCouponId: Array.isArray(couponOrItem) ? null : couponOrItem,
    items: items.map(([skuId, quantity]) => ({ skuId, quantity }))
  }
}

function clearPendingCheckout(key: string | null, id: string) {
  if (key && readPendingCheckout(key)?.id === id) {
    if (pendingCheckout.value?.issueNonce) localStorage.removeItem('v2:' + key)
    else sessionStorage.removeItem(key)
  }
  pendingCheckout.value = null
  pendingOrderMissing.value = false
  allowPendingCorrection.value = false
  confirmedOrderPath.value = ''
  cartReview.value = null
  amountReview.value = null
}

async function finishReview() {
  const pending = pendingCheckout.value
  if (submitting.value || !pending || (!legacyCartReview.value && !amountReview.value?.path)) return
  if (legacyCartReview.value && amountReview.value) {
    cartReview.value = null
    orderError.value = ''
    return
  }
  const key = checkoutStorageKey.value
  submitting.value = true
  try {
    const failure = await router.push(amountReview.value?.path ?? confirmedOrderPath.value)
    if (pendingCheckout.value !== pending) return
    if (failure) orderError.value = '订单已生成，打开失败，请重试查询'
    else clearPendingCheckout(key, pending.id)
  } finally {
    if (pendingCheckout.value === pending || !pendingCheckout.value) submitting.value = false
  }
}

async function loadCoupons() {
  if (!auth.isLoggedIn) return
  const session = checkoutSession
  const request = ++couponRequest
  const isCurrent = () => active && session === checkoutSession && request === couponRequest
  const signal = AbortSignal.timeout(checkoutRequestTimeout)
  couponsLoading.value = true
  couponsReady.value = false
  couponError.value = ''
  checkoutWithoutCoupon.value = false
  try {
    const response: any = await api.get('/coupons/mine/summaries', undefined, { cache: 'no-store', signal })
    if (!isCurrent()) return
    if (response?.code !== 200 || !Array.isArray(response.data)) {
      throw new Error(response?.message || '优惠券加载失败')
    }
    refreshCouponTime()
    coupons.value = response.data.map((coupon: { endTime?: string | null }) => ({
      ...coupon, expiresAt: coupon.endTime == null ? Infinity : parsePlatformTime(coupon.endTime),
    }))
    couponsReady.value = true
  } catch (error) {
    if (!isCurrent()) return
    coupons.value = []
    // A failed refresh has its own explicit confirmation for checkout without a coupon.
    couponReviewRequired.value = false
    couponError.value = signal.aborted ? '优惠券查询超时' : error instanceof Error ? error.message : '优惠券加载失败'
  } finally {
    if (isCurrent()) couponsLoading.value = false
  }
}

function currentPayload(addr: Address): CheckoutPayload {
  return {
    receiverName: addr.receiverName,
    receiverPhone: addr.receiverPhone,
    receiverAddress: fullAddress(addr),
    items: checkedItems.value.map(({ skuId, quantity }) => ({ skuId, quantity })),
    userCouponId: selectedCoupon.value?.userCouponId ?? null
  }
}

function savePending(key: string, pending: PendingCheckout) {
  if (pending.issueNonce) localStorage.setItem('v2:' + key, JSON.stringify(pending))
  else sessionStorage.setItem(key, JSON.stringify(pending))
}

async function submitOrder() {
  refreshCouponTime()
  const addr = selectedAddr.value
  if (!addr || !canSubmit.value) return
  const previous = pendingCheckout.value
  const currentItems = checkedItems.value
  const payload = currentPayload(addr)
  const pending: PendingCheckout = {
    id: previous?.id ?? Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join(''),
    payload,
    itemNames: currentItems.map(item => item.name),
    couponLabel: couponOptions.value.find(option => option.userCouponId === payload.userCouponId)?.label,
    addressId: addr.id,
    ...retainCartSnapshots(previous, previous ? savedPayload(previous) : undefined, payload, previous && !previous.cartSnapshots?.length && !previous.cartLines ? [] : currentItems.map(item => ({
      skuId: item.skuId, quantity: item.quantity, lineId: item.lineId ?? '', addedCount: item.addedCount ?? 0
    })), totalCents.value - couponDiscountCents.value)
  }
  const key = checkoutStorageKey.value
  try {
    if (!previous && checkoutV2Enabled) {
      if (!key) throw new Error('Missing buyer')
      pending.issueNonce = pending.id
    }
    if (key && localStorage.getItem('v2:' + key)) {
      pendingCheckout.value = readPendingCheckout(key)
      if (!pendingCheckout.value?.issueNonce) throw new Error('Invalid checkout')
      return checkPendingCheckout()
    }
    if (key) savePending(key, pending)
  } catch {
    orderError.value = '无法保存本次结算请求，请刷新页面后重试'
    return
  }
  pendingCheckout.value = pending
  await resolveCheckout(pending, previous ? 'update' : 'submit')
}

function checkPendingCheckout() {
  if (pendingCheckout.value) return resolveCheckout(pendingCheckout.value, 'lookup')
}

function retryPendingCheckout() {
  if (pendingCheckout.value && canRetryPending.value && savedAddressReadyForOrder.value) return resolveCheckout(pendingCheckout.value, 'retry')
}

function isConfirmedCheckout(result: CheckoutResult | null): result is CheckoutResult & { data: NonNullable<CheckoutResult['data']> } {
  return result?.code === 200 && typeof result.data?.orderNo === 'string' && result.data.orderNo.trim().length > 0
    && [0, 1, 2, 3, 4, 5].includes(result.data.status)
}

// A lost response or manual removal can leave nothing to clean. Never delete by SKU here.
async function purchasedItemsAbsent(lines: CartLine[]) {
  if (!await cart.fetchCart() || cart.pendingMutations) return false
  const purchased = new Set(lines.map(line => String(line.skuId)))
  return cart.items.every(item => /^[1-9]\d*$/.test(String(item?.skuId)) && !purchased.has(String(item.skuId)))
}

async function resolveCheckout(pending: PendingCheckout, action: 'submit' | 'lookup' | 'retry' | 'update' | 'close') {
  if (submitting.value) return
  const session = checkoutSession
  const key = checkoutStorageKey.value
  const isSameSession = () => session === checkoutSession && key === checkoutStorageKey.value
  clearTimeout(attemptTimer)
  const isSameCheckout = () => isSameSession() && pendingCheckout.value === pending
  const isCurrent = () => active && isSameCheckout()
  submitting.value = true
  pendingOrderMissing.value = false
  amountReview.value = null
  cartReview.value = null
  if (action !== 'lookup') allowPendingCorrection.value = false
  orderError.value = ''
  try {
    const payload = savedPayload(pending)
    const lookup = () => api.get<CheckoutResult>(`/orders/checkout/${encodeURIComponent(pending.id)}`, undefined, {
      cache: 'no-store',
      signal: AbortSignal.timeout(checkoutRequestTimeout)
    })
    const isSubmission = action === 'submit' || action === 'update'
    let result: CheckoutResult | null = null
    if (pending.issueNonce) {
      if (!key) return
      const current = () => {
        if (!isCurrent()) return false
        const saved = readPendingCheckout(key)
        return saved?.issueNonce === pending.issueNonce && saved?.issuedId === pending.issuedId
      }
      const decision = await resolveAttempt(pending, action,
        (method: string, path: string, body: unknown, headers: HeadersInit) => {
          const options: RequestInit = { headers, cache: 'no-store', signal: AbortSignal.timeout(checkoutRequestTimeout) }
          return method === 'GET' ? api.get(path, undefined, options) : api.post(path, body, options)
        },
        (issuedId: string) => {
          const saved = { ...pending, id: issuedId, issuedId }
          savePending(key, saved)
          pending = saved
          pendingCheckout.value = saved
        }, current)
      if (!current()) return
      if (decision.state === 'ABORT' && !pending.confirmedOrderNo) {
        clearPendingCheckout(key, pending.id)
        orderError.value = '本次请求已终止（' + decision.reasonCode + '），请重新确认后提交新订单'
        return
      }
      if (decision.state === 'REGISTERED' && !pending.confirmedOrderNo) {
        pendingOrderMissing.value = true
        orderError.value = '尚未受理，可重试原请求或关闭'
        return
      }
      if (decision.state === 'OPEN') {
        orderError.value = '订单处理中，正在查询'
        attemptTimer = setTimeout(() => {
          if (current()) void checkPendingCheckout()
        }, 3000)
        return
      }
      result = { code: 200, data: decision.receipt }
    } else if (!isSubmission) result = await lookup()
    let matchedSubmission = false
    if (!isCurrent()) return
    let replay = action === 'retry' && result?.code === orderNotFound
    if (replay) {
      await loadAddresses()
      if (!isCurrent()) return
      refreshCouponTime()
      if (savedAddressReadyForOrder.value && !pendingCouponInvalid.value && retryNotice.value) {
        replay = window.confirm(`${retryNotice.value}确认使用上次提交的内容重试吗？\n\n${pendingSummary.value}`)
        refreshCouponTime()
      }
    }
    if (!pending.issueNonce && (isSubmission || (replay && savedAddressReadyForOrder.value && !pendingCouponInvalid.value))) {
      if (!payload) throw new Error('无法读取上次提交内容，请到我的订单核对')
      result = await api.post<CheckoutResult>('/orders', { ...payload, clientRequestId: pending.id }, {
        signal: AbortSignal.timeout(checkoutRequestTimeout)
      }).catch((error: Error & { status?: number; body?: CheckoutResult }): CheckoutResult => {
        if (isUncertainCheckoutCode(error.status)) throw error
        const code = error.body?.code
        if (code === itemUnavailable || code === checkoutConflict || (code !== undefined && couponRejections.has(code))) {
          return { code, message: error.message }
        }
        if (error.status !== 400 || isUncertainCheckoutCode(code)) throw error
        return { code: 400, message: error.message }
      })
      if (!isCurrent()) return
      if (result?.code === checkoutConflict) {
        result = await lookup()
        if (!isCurrent()) return
      } else if (result?.code === 200) {
        matchedSubmission = true
      } else if (result && Number.isInteger(result.code) && result.code >= 400 && !isUncertainCheckoutCode(result.code)) {
        orderError.value = result.message || '下单失败，请重试'
        const rejectedCoupon = couponRejections.has(result.code)
        const refreshCart = result.code === itemUnavailable || couponCartRejections.has(result.code)
        if (action === 'submit') {
          clearPendingCheckout(key, pending.id)
        } else {
          pendingOrderMissing.value = true
          allowPendingCorrection.value = true
          if (rejectedCoupon || refreshCart) {
            pending = { ...pending, reviewRequired: true }
            pendingCheckout.value = pending
            if (key) {
              try {
                sessionStorage.setItem(key, JSON.stringify(pending))
              } catch {
                // The current page still requires confirmation before another submission.
              }
            }
          }
        }
        if (rejectedCoupon || refreshCart) {
          if (rejectedCoupon && String(selectedUserCouponId.value) === String(payload.userCouponId)) selectedUserCouponId.value = null
          if (refreshCart) acceptAvailableItems.value = false
          orderError.value += '，请核对商品和优惠券后重新提交'
          await Promise.all([refreshCart ? cart.fetchCart() : undefined, loadCoupons()])
        }
        return
      }
    }
    if (isConfirmedCheckout(result)) {
      if (pending.confirmedOrderNo && pending.confirmedOrderNo !== result.data.orderNo) {
        orderError.value = confirmedLookupError
        return
      }
      const closed = [4, 5].includes(result.data.status)
      if (matchedSubmission && closed) {
        orderError.value = '上次结算的订单已关闭，请重新提交'
        clearPendingCheckout(key, pending.id)
        return
      }
      const orderNo = encodeURIComponent(result.data.orderNo)
      const detailsPath = `/user/orders/${orderNo}`
      const orderPath = result.data.status === 0 ? `/payment/${orderNo}` : detailsPath
      const { lines, expectedCents } = acceptedCartSnapshot(pending, result.data, matchedSubmission)
      const actual = amountCents(result.data.totalAmount)
      const invalidAmount = result.data.status === 0 && actual === undefined
      if (result.data.status === 0 && actual !== undefined && expectedCents !== undefined && actual !== expectedCents) {
        amountReview.value = { expected: expectedCents, actual }
      }
      const holdPayment = invalidAmount || !!amountReview.value
      confirmedOrderPath.value = holdPayment ? detailsPath : orderPath
      if (!pending.confirmedOrderNo) {
        // Persist before cart cleanup so a reload and a lookup miss cannot reopen submission.
        pending = { ...pending, confirmedOrderNo: result.data.orderNo }
        pendingCheckout.value = pending
        if (key) savePending(key, pending)
      }
      if (invalidAmount) {
        orderError.value = '订单金额异常，请重新查询或查看订单。'
        return
      }
      if (!lines && !closed) {
        cartReview.value = 'legacy'
        orderError.value = '已找到原订单。请核对购物车里的已购商品后继续。'
      } else if (lines?.length && !closed) {
        // The buyer may have removed the purchased items in the review tab.
        const alreadyRemoved = action === 'lookup' && await purchasedItemsAbsent(lines)
        if (!isCurrent()) return
        if (!alreadyRemoved) {
          try {
            const cleanup = await api.post<{ code: number }>(`/orders/no/${orderNo}/cart-cleanup`, { lines }, {
              signal: AbortSignal.timeout(checkoutRequestTimeout)
            })
            if (cleanup.code !== 200) throw new Error('购物车更新失败')
            if (!isCurrent()) return
            void cart.fetchCart()
          } catch {
            if (!isCurrent()) return
            cartReview.value = 'cleanup-failed'
            orderError.value = '订单已生成，购物车更新失败。可重试查询或先查看订单。'
            return
          }
        }
      }
      // Show the price change even on cleanup failure, but only allow payment after recovery.
      if (amountReview.value) amountReview.value.path = orderPath
      if (legacyCartReview.value || amountReview.value) return
      const failure = await router.push(orderPath)
      if (isSameCheckout()) {
        if (failure) orderError.value = '订单已生成，打开失败，请重试查询'
        else clearPendingCheckout(key, pending.id)
      }
    } else if (confirmedOrderPath.value) {
      orderError.value = confirmedLookupError
    } else if (result?.code === orderNotFound) {
      pendingOrderMissing.value = true
      orderError.value = pending.reviewRequired ? '暂未查到上次订单，请核对商品和优惠券后提交修改后的订单' : '暂未查到上次订单'
    } else {
      orderError.value = '暂未确认下单结果，请查询上次订单'
    }
  } catch {
    if (isCurrent()) {
      if (confirmedOrderPath.value) orderError.value = confirmedLookupError
      else orderError.value = action === 'lookup' ? '订单查询失败，请重试' : '暂未确认下单结果，请查询上次订单'
    }
  } finally {
    if (isSameSession() && (!pendingCheckout.value || isSameCheckout())) submitting.value = false
  }
}
</script>
