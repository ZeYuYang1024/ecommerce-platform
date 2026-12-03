import { ref, computed, watch } from 'vue'
import { request } from '@/utils/api'
import { token } from '@/utils/session'

const items = ref([])
const totalCount = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
const checkedItems = computed(() => items.value.filter(item => item.checked && isPurchasable(item)))
const checkedAmount = computed(() => checkedItems.value.reduce((sum, item) => sum + item.price * item.quantity, 0))
let fetchSequence = 0
let sessionVersion = 0

watch(token, () => {
  sessionVersion++
  fetchSequence++
  items.value = []
}, { flush: 'sync' })

export function isPurchasable(item) {
  return item.available !== false && item.skuId != null && item.spuId != null && Boolean(item.name)
    && item.price != null && Number.isFinite(Number(item.price))
}

async function fetchCart() {
  const sequence = ++fetchSequence
  if (!token.value) return { code: 401, message: '请先登录' }
  const res = await request({ url: '/api/v1/cart' })
  if (res.code === 200 && sequence === fetchSequence) {
    const list = Array.isArray(res.data) ? res.data : (res.data?.items || [])
    items.value = list.map(item => ({ ...item, checked: item.checked !== false }))
  }
  return res
}

async function addToCart(item) {
  const requestToken = token.value
  const res = await request({ url: '/api/v1/cart/items', method: 'POST', data: item })
  if (res.code === 200 && requestToken === token.value) await fetchCart()
  return res
}

async function adjustQuantity(skuId, delta) {
  const session = sessionVersion
  const res = await request({
    url: `/api/v1/cart/items/${encodeURIComponent(skuId)}/quantity-adjustment`,
    method: 'POST',
    data: { delta }
  })
  if (session !== sessionVersion) return { code: 401 }
  const uncertain = res.code === -1 || (res.code >= 500 && res.code < 600)
  if (res.code !== 200 && !uncertain) return res
  const refreshed = await fetchCart()
  if (session !== sessionVersion) return { code: 401 }
  if (refreshed.code !== 200) return { ...refreshed, needsRefresh: true, message: '购物车数量暂未核实，请先刷新' }
  if (uncertain) return { ...res, message: '调整结果待确认，购物车数量已重新查询' }
  return res
}

async function removeItem(skuId) {
  const session = sessionVersion
  const res = await request({ url: `/api/v1/cart/items/${skuId}`, method: 'DELETE' })
  if (res.code === 200 && session === sessionVersion) {
    fetchSequence++
    items.value = items.value.filter(item => item.skuId !== skuId)
  }
  return res
}

async function updateChecks(candidates, checked) {
  const session = sessionVersion
  const results = await Promise.all(candidates.map(async item => ({
    id: item.skuId,
    result: await request({ url: `/api/v1/cart/items/${item.skuId}/check`, method: 'PUT', data: { checked } })
  })))
  if (session !== sessionVersion) return { code: 401 }
  const updated = new Set(results.filter(({ result }) => result.code === 200).map(({ id }) => id))
  fetchSequence++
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
    adjustQuantity,
    removeItem,
    toggleCheck,
    toggleAll
  }
}
