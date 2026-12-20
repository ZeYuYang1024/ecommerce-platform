import { ref, computed, watch } from 'vue'
import { request } from '@/utils/api'
import { token, userInfo } from '@/utils/session'

const items = ref([])
const totalCount = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
const checkedItems = computed(() => items.value.filter(item => item.checked && isPurchasable(item)))
const checkedAmount = computed(() => checkedItems.value.reduce((sum, item) => sum + item.price * item.quantity, 0))
const addingSkus = new Set()
// Cart service keeps add receipts for 24 hours.
const addReceiptLifetime = 24 * 60 * 60 * 1000
let buyerStorageKey = token.value ? additionStorageKey(userInfo.value) : ''
const pendingAdditions = ref(restorePendingAdditions(buyerStorageKey))
let sessionVersion = 0
let latestFetch

function resetCartSession() {
  sessionVersion++
  latestFetch = null
  items.value = []
  addingSkus.clear()
}

watch(token, () => {
  // The token changes before its buyer profile is assigned.
  buyerStorageKey = ''
  pendingAdditions.value = {}
  resetCartSession()
}, { flush: 'sync' })

watch(userInfo, buyer => {
  const key = token.value ? additionStorageKey(buyer) : ''
  if (key === buyerStorageKey) return
  if (buyerStorageKey) resetCartSession()
  buyerStorageKey = key
  pendingAdditions.value = restorePendingAdditions(key)
}, { flush: 'sync' })

export function isPurchasable(item) {
  return item.available !== false && item.skuId != null && item.spuId != null && Boolean(item.name)
    && item.price != null && Number.isFinite(Number(item.price))
}

async function fetchCart() {
  if (!token.value) return { code: 401, message: '请先登录' }
  const session = sessionVersion
  const pending = request({ url: '/api/v1/cart' }).then(res => {
    if (session !== sessionVersion) return { code: 401, message: '请先登录' }
    // Only the latest refresh can publish cart data.
    if (pending !== latestFetch) return latestFetch
    if (res.code === 200) {
      const list = Array.isArray(res.data) ? res.data : res.data?.items
      if (!Array.isArray(list)) return { code: -1, message: '购物车数据异常，请刷新' }
      items.value = list.map(item => ({ ...item, checked: item.checked !== false }))
    }
    return res
  })
  latestFetch = pending
  const result = await pending
  return session === sessionVersion ? result : { code: 401, message: '请先登录' }
}

function changedSession() {
  return token.value ? { code: 409, message: '登录状态已变化，请重试' } : { code: 401 }
}

function additionStorageKey(buyer) {
  return buyer?.userId == null || buyer.userId === '' ? '' : `pending-cart-additions:${buyer.userId}`
}

function readPendingAdditions(key) {
  return uni.getStorageSync(key) || {}
}

function restorePendingAdditions(key) {
  try {
    return key ? readPendingAdditions(key) : {}
  } catch {
    return {}
  }
}

function clearPendingAddition(key, skuId, requestId) {
  const stored = readPendingAdditions(key)
  if (stored[skuId]?.data.clientRequestId !== requestId) return
  const remaining = { ...stored }
  delete remaining[skuId]
  if (Object.keys(remaining).length) uni.setStorageSync(key, remaining)
  else uni.removeStorageSync(key)
  if (buyerStorageKey === key) pendingAdditions.value = remaining
}

function hasPendingAddition(skuId) {
  return Boolean(pendingAdditions.value[String(skuId)])
}

function replayError(key, skuId, pending, receipt) {
  // A previous session can finish its POST while the receipt lookup is in flight.
  const { clientRequestId } = pending.data
  try {
    if (readPendingAdditions(key)[skuId]?.data.clientRequestId !== clientRequestId) {
      return '加购记录已变化，请查看购物车'
    }
    if (Date.now() - pending.sentAt >= addReceiptLifetime) {
      clearPendingAddition(key, skuId, clientRequestId)
      return '加购核对已超时，请先确认购物车数量'
    }
  } catch {
    return '无法核对加购记录，请查看购物车'
  }
  // Older cart services can accept the same request ID twice.
  if (receipt?.code !== 200 || receipt.data !== false) return '加购结果待确认，请查看购物车'
}

async function addToCart(item) {
  if (!token.value) return { code: 401 }
  const key = buyerStorageKey
  if (!key) return { code: 409, message: '登录身份尚未确认，请重新登录后重试' }
  const skuId = String(item.skuId)
  if (addingSkus.has(skuId)) return { code: 409, message: '正在处理该商品的加购请求' }
  const session = sessionVersion
  addingSkus.add(skuId)
  try {
    let pending
    let retry
    try {
      const stored = readPendingAdditions(key)
      pending = stored[skuId]
      retry = Boolean(pending)
      if (!retry) {
        const now = Date.now()
        const clientRequestId = [now, Math.random(), Math.random()]
          .map(value => value.toString(36).replace('.', '')).join('-')
        pending = { data: { ...item, clientRequestId }, sentAt: now }
        const updated = { ...stored, [skuId]: pending }
        uni.setStorageSync(key, updated)
        pendingAdditions.value = updated
      }
    } catch {
      return { code: 409, message: '无法保存本次加购请求，请重试' }
    }
    let confirmed = false
    if (retry) {
      const { clientRequestId, quantity } = pending.data
      const receipt = await request({
        url: `/api/v1/cart/add-requests/${encodeURIComponent(clientRequestId)}`
          + `?skuId=${encodeURIComponent(skuId)}&quantity=${encodeURIComponent(quantity)}`,
        timeout: 5000
      })
      if (session !== sessionVersion) return changedSession()
      if (receipt?.code === 401) return receipt
      confirmed = receipt?.code === 200 && receipt.data === true
      if (!confirmed) {
        const message = replayError(key, skuId, pending, receipt)
        if (message) return { code: 409, message }
      }
    }
    const res = confirmed ? { code: 200 }
      : await cartMutation({ url: '/api/v1/cart/items', method: 'POST', data: pending.data })
    const uncertain = isUncertain(res)
    if (res.code === 200 || (session === sessionVersion && res.code !== 401 && !uncertain)) {
      try {
        clearPendingAddition(key, skuId, pending.data.clientRequestId)
      } catch {
        // A failed cleanup still leaves the original request available for replay.
      }
    }
    if (session !== sessionVersion) return changedSession()
    if (uncertain) {
      return { ...res, message: '加购结果待确认，请重试上次加购' }
    }
    if (res.code === 200) await fetchCart()
    return session === sessionVersion ? res : changedSession()
  } finally {
    if (session === sessionVersion) addingSkus.delete(skuId)
  }
}

async function cartMutation(options) {
  const result = await request({ ...options, requireBusinessCode: true })
  const code = result?.code
  // A malformed receipt cannot prove that the service rejected the write.
  if (code === 200 || (Number.isSafeInteger(code) && code >= 400)) return result
  return { ...result, code: -1 }
}

function isUncertain(result) {
  return result.code === -1 || result.code === 408 || result.code === 499 || (result.code >= 500 && result.code < 600)
}

async function adjustQuantity(skuId, delta) {
  const session = sessionVersion
  const res = await cartMutation({
    url: `/api/v1/cart/items/${encodeURIComponent(skuId)}/quantity-adjustment`,
    method: 'POST',
    data: { delta }
  })
  if (session !== sessionVersion) return { code: 401 }
  const uncertain = isUncertain(res)
  if (res.code !== 200 && !uncertain) return res
  const refreshed = await fetchCart()
  if (session !== sessionVersion) return { code: 401 }
  if (refreshed.code !== 200) return { ...refreshed, needsRefresh: true, message: '购物车数量暂未核实，请先刷新' }
  if (uncertain) return { ...res, message: '调整结果待确认，购物车数量已重新查询' }
  return res
}

async function removeItem(skuId) {
  const session = sessionVersion
  const res = await cartMutation({ url: `/api/v1/cart/items/${encodeURIComponent(skuId)}`, method: 'DELETE' })
  if (session !== sessionVersion) return { code: 401 }
  if (res.code === 200) items.value = items.value.filter(item => item.skuId !== skuId)
  else if (!isUncertain(res)) return res
  const refreshed = await fetchCart()
  if (session !== sessionVersion) return { code: 401 }
  if (res.code === 200) return res
  if (refreshed.code !== 200) return { ...refreshed, needsRefresh: true, message: '购物车状态暂未核实，请先刷新' }
  if (items.value.some(item => item.skuId === skuId)) {
    return { ...res, message: '移除结果待确认，购物车已重新查询' }
  }
  return { code: 200 }
}

async function updateChecks(candidates, checked) {
  const session = sessionVersion
  const results = await Promise.all(candidates.map(async item => ({
    id: item.skuId,
    result: await request({ url: `/api/v1/cart/items/${item.skuId}/check`, method: 'PUT', data: { checked } })
  })))
  if (session !== sessionVersion) return { code: 401 }
  const updated = new Set(results.filter(({ result }) => result.code === 200).map(({ id }) => id))
  items.value = items.value.map(item => updated.has(item.skuId) ? { ...item, checked } : item)
  const refreshed = await fetchCart()
  if (session !== sessionVersion) return { code: 401 }
  if (refreshed.code !== 200) return { ...refreshed, needsRefresh: true, message: '购物车状态暂未核实，请先刷新' }
  return results.find(({ result }) => result.code !== 200)?.result || { code: 200 }
}

function toggleCheck(skuId) {
  const item = items.value.find(item => item.skuId === skuId)
  return item ? updateChecks([item], !item.checked) : { code: 404, message: '购物车商品不存在' }
}

async function toggleAll() {
  const candidates = items.value.filter(isPurchasable)
  const nextChecked = !candidates.every(item => item.checked)
  return updateChecks(candidates.filter(item => item.checked !== nextChecked), nextChecked)
}

export function useCartStore() {
  return {
    get items() { return items.value },
    get totalCount() { return totalCount.value },
    get checkedItems() { return checkedItems.value },
    get checkedAmount() { return checkedAmount.value },
    fetchCart,
    addToCart,
    hasPendingAddition,
    adjustQuantity,
    removeItem,
    toggleCheck,
    toggleAll
  }
}
