<template>
  <view class="page">
    <view v-if="!token" class="empty">
      <text>登录后查看收货地址</text>
      <button size="mini" @click="goLogin">立即登录</button>
    </view>
    <view v-else-if="loading" class="empty">加载中...</view>
    <view v-else-if="loadError" class="empty" role="alert">
      <text>{{ loadError }}</text>
      <button size="mini" @click="fetchAddresses">重试加载地址</button>
    </view>

    <view v-else-if="addresses.length" class="address-list">
      <view v-for="item in addresses" :key="item.id" class="address-card">
        <view class="address-head">
          <text class="name">{{ item.receiverName }}</text>
          <text class="phone">{{ item.receiverPhone }}</text>
          <text v-if="item.isDefault === 1" class="tag">默认</text>
        </view>
        <text class="detail">{{ fullAddress(item) }}</text>
        <view class="actions">
          <button v-if="item.isDefault !== 1" class="action default-action" :disabled="addressMutation !== null || formLocked" @click="setDefault(item)">设为默认</button>
          <button class="action default-action" :disabled="formLocked || (addressMutation !== null && addressMutation.type !== 'default')" @click="editAddress(item)">编辑</button>
          <button class="action default-action danger" :disabled="addressMutation !== null || formLocked" @click="removeAddress(item)">删除</button>
        </view>
      </view>
    </view>

    <view v-else class="empty">
      <text>暂无收货地址</text>
      <text class="empty-tip">添加地址后，下单时可快速选择</text>
    </view>

    <view v-if="token" class="form-card">
      <text class="form-title">{{ editingId ? '编辑收货地址' : '新增收货地址' }}</text>
      <input v-model="form.receiverName" class="input" :maxlength="-1" placeholder="收货人姓名" :disabled="formLocked" />
      <input v-model="form.receiverPhone" class="input" :maxlength="-1" placeholder="手机号" :disabled="formLocked" />
      <view class="grid">
        <input v-model="form.province" class="input" :maxlength="-1" placeholder="省份" :disabled="formLocked" />
        <input v-model="form.city" class="input" :maxlength="-1" placeholder="城市" :disabled="formLocked" />
        <input v-model="form.district" class="input" :maxlength="-1" placeholder="区县" :disabled="formLocked" />
      </view>
      <input v-model="form.detail" class="input" :maxlength="-1" placeholder="详细地址" :disabled="formLocked" />
      <label class="default-row">
        <checkbox :checked="form.isDefault === 1" :disabled="formLocked" @click="toggleDefault" />
        <text>设为默认地址</text>
      </label>
      <button v-if="editingId" :disabled="formLocked" @click="resetForm">取消编辑</button>
      <text v-if="savedAddress" class="save-status" role="alert">地址已保存，但结算页尚未选中此地址。请重试。</text>
      <text v-else-if="pendingSave" class="save-status" role="alert">
        {{ canResumeEditing && pendingSave.id == null ? '暂未查到新增地址，原请求仍可能生效。再次保存前请核对地址列表。' : '地址保存结果待确认' }}
      </text>
      <button v-if="canResumeEditing" @click="resumeEditing">
        {{ pendingSave.id == null ? '放弃核对并保留草稿' : '列表与提交内容不一致，返回编辑' }}
      </button>
      <button class="btn-primary" :disabled="addressMutation !== null || (pendingSave !== null && loading)" @click="saveAddress">
        {{ savedAddress ? '重试并返回结算' : pendingSave ? '核对保存结果' : submitting ? '保存中...' : '保存地址' }}
      </button>
    </view>
  </view>
</template>

<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { onHide, onShow, onUnload, onLoad } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { checkoutAddressSelectionKey, token } from '@/utils/session'

const loading = ref(false)
const loadError = ref('')
const addressMutation = shallowRef(null)
const pendingSave = shallowRef(null)
const savedAddress = shallowRef(null)
const submitting = computed(() => addressMutation.value?.type === 'save')
const formLocked = computed(() => submitting.value || pendingSave.value !== null || savedAddress.value !== null)
const canResumeEditing = computed(() => pendingSave.value?.noMatch === true && !loading.value && !loadError.value)
const addresses = ref([])
const form = ref({
  receiverName: '',
  receiverPhone: '',
  province: '',
  city: '',
  district: '',
  detail: '',
  isDefault: 0
})
let fromCheckout = false
const editingId = ref(null)
let defaultCheckboxChanged = false
let addressRequest = 0
let visible = false
onHide(() => {
  visible = false
  addressRequest++
  loading.value = false
})
onUnload(() => {
  visible = false
  addressRequest++
  addressMutation.value = null
  pendingSave.value = null
  savedAddress.value = null
})
onShow(() => {
  visible = true
  if (!finishSave()) return fetchAddresses()
})
onLoad(options => { fromCheckout = options?.fromCheckout === '1' })

watch(token, () => {
  addressRequest++
  addresses.value = []
  loadError.value = ''
  loading.value = false
  addressMutation.value = null
  pendingSave.value = null
  savedAddress.value = null
  resetForm()
  if (visible && token.value) void fetchAddresses()
}, { flush: 'sync' })

function validAddressId(id) {
  return typeof id === 'string' ? id.trim() !== '' : Number.isSafeInteger(id) && id > 0
}

async function fetchAddresses() {
  const session = token.value
  if (!session) return
  const currentRequest = ++addressRequest
  loading.value = true
  loadError.value = ''
  try {
    const res = await request({ url: '/api/v1/users/addresses' }).catch(() => ({ code: -1 }))
    if (currentRequest !== addressRequest || session !== token.value) return
    if (res.code === 200 && Array.isArray(res.data) && res.data.every(item => validAddressId(item?.id))) {
      addresses.value = res.data
      if (!formLocked.value) syncEditingDefault()
      reconcileAddressChange()
      confirmPendingSave()
      return addresses.value
    } else {
      loadError.value = res.message || '获取地址失败'
    }
  } finally {
    if (currentRequest === addressRequest) loading.value = false
  }
}

function goLogin() { uni.navigateTo({ url: '/pages/login/index' }) }

function fullAddress(item) {
  return [item.province, item.city, item.district, item.detail].filter(Boolean).join('')
}

function toggleDefault() {
  if (formLocked.value) return
  defaultCheckboxChanged = true
  form.value.isDefault = form.value.isDefault === 1 ? 0 : 1
}

const addressFields = {
  receiverName: ['收货人姓名', 64],
  receiverPhone: ['手机号', 20],
  province: ['省份', 64],
  city: ['城市', 64],
  district: ['区县', 64],
  detail: ['详细地址', 256]
}

function validateForm() {
  if (!form.value.receiverName?.trim() || !form.value.receiverPhone?.trim() || !form.value.detail?.trim()) {
    uni.showToast({ title: '请填写收货人、手机号和详细地址', icon: 'none' })
    return false
  }
  for (const [field, [label, limit]] of Object.entries(addressFields)) {
    if (Array.from(form.value[field] ?? '').length > limit) {
      uni.showToast({ title: `${label}不能超过${limit}个字符`, icon: 'none' })
      return false
    }
  }
  return true
}

function resetForm() {
  editingId.value = null
  defaultCheckboxChanged = false
  form.value = { receiverName: '', receiverPhone: '', province: '', city: '', district: '', detail: '', isDefault: 0 }
}

function editAddress(item) {
  if (formLocked.value || (addressMutation.value && addressMutation.value.type !== 'default')) return
  editingId.value = item.id
  defaultCheckboxChanged = false
  const { receiverName, receiverPhone, province, city, district, detail, isDefault } = item
  form.value = { receiverName, receiverPhone, province, city, district, detail, isDefault: Number(isDefault) }
  uni.pageScrollTo({ selector: '.form-card', duration: 200 })
}

function syncEditingDefault({ keepMissingDraft = false } = {}) {
  if (editingId.value == null) return
  const address = addresses.value.find(item => String(item.id) === String(editingId.value))
  if (!address) {
    if (!keepMissingDraft) resetForm()
    return
  }
  if (!defaultCheckboxChanged) form.value.isDefault = Number(address.isDefault)
}

async function saveAddress() {
  if (!visible || !token.value || addressMutation.value) return
  if (savedAddress.value) return finishSave()
  if (pendingSave.value) {
    if (!loading.value) return fetchAddresses()
    return
  }
  if (!validateForm()) return
  const id = editingId.value
  const data = { ...form.value }
  if (id && !defaultCheckboxChanged) delete data.isDefault
  const mutation = { type: 'save' }
  addressMutation.value = mutation
  try {
    let existingIds
    if (!id) {
      const existing = await fetchAddresses()
      if (!visible || addressMutation.value !== mutation || !existing) return
      existingIds = new Set(existing.map(address => String(address.id)))
    }
    const path = id ? `/api/v1/users/addresses/${encodeURIComponent(id)}` : '/api/v1/users/addresses'
    const res = await request({ url: path, method: id ? 'PUT' : 'POST', data, requireBusinessCode: true })
      .catch(() => ({ code: -1 }))
    if (addressMutation.value !== mutation) return
    const newId = id ? null : res.data?.id
    const missingNewId = !id && res.code === 200 &&
      (!validAddressId(newId) || existingIds.has(String(newId)))
    if (missingNewId || isUncertain(res.code)) {
      pendingSave.value = { id, existingIds, data }
      // The pending save guards all writes while reads can be superseded on return.
      addressMutation.value = null
      if (visible) return fetchAddresses()
      return
    }
    if (res.code !== 200) {
      if (visible) uni.showToast({ title: res.message || '保存失败', icon: 'none' })
      return
    }
    savedAddress.value = { newId }
    if (visible && !finishSave()) void fetchAddresses()
  } finally {
    if (addressMutation.value === mutation) addressMutation.value = null
  }
}

function confirmPendingSave() {
  if (!pendingSave.value) return
  const { id, existingIds, data } = pendingSave.value
  const matches = addresses.value.filter(item => {
    if (id != null) {
      if (String(item.id) !== String(id)) return false
      if (data.isDefault != null && (item.isDefault == null || Number(item.isDefault) !== data.isDefault)) return false
    } else if (existingIds.has(String(item.id))) return false
    return Object.keys(addressFields).every(field =>
      data[field] === undefined || (item[field] ?? '') === (data[field] ?? ''))
  })
  if (matches.length !== 1) {
    pendingSave.value = { ...pendingSave.value, noMatch: matches.length === 0 }
    return
  }
  pendingSave.value = null
  savedAddress.value = { newId: id == null ? matches[0].id : null }
  if (visible) finishSave()
}

function resumeEditing() {
  if (!visible || !canResumeEditing.value) return
  pendingSave.value = null
  syncEditingDefault({ keepMissingDraft: true })
}

function finishSave() {
  if (!savedAddress.value) return false
  const { newId } = savedAddress.value
  if (fromCheckout && newId != null) {
    try {
      uni.setStorageSync(checkoutAddressSelectionKey(), String(newId))
    } catch {
      // The server already created the address. Retry only the checkout selection.
      uni.showToast({ title: '地址已保存，选址失败，请重试', icon: 'none' })
      return true
    }
  }
  savedAddress.value = null
  resetForm()
  uni.showToast({ title: '保存成功', icon: 'success' })
  if (!fromCheckout) return false
  uni.navigateBack()
  return true
}

function isUncertain(code) {
  if (code === 200) return false
  return !Number.isSafeInteger(code) || code < 400 || code === 408 || code === 499 || (code >= 500 && code < 600)
}

function reconcileAddressChange() {
  const mutation = addressMutation.value
  if (!mutation?.awaitingRead) return
  const target = addresses.value.find(address => String(address.id) === mutation.id)
  const confirmed = mutation.type === 'default' ? target?.isDefault === 1 : !target
  addressMutation.value = null
  if (!visible) return
  uni.showToast(confirmed
    ? { title: mutation.successTitle, icon: 'success' }
    : { title: mutation.message || '未确认更改，请核对地址', icon: 'none' })
}

function setDefault(item) {
  if (item.isDefault !== 1) return changeAddress(item, 'default')
}

function removeAddress(item) {
  return changeAddress(item, 'delete')
}

async function changeAddress(item, type) {
  if (!visible || !token.value || addressMutation.value || formLocked.value) return
  const deleting = type === 'delete'
  const mutation = { type, id: String(item.id), successTitle: deleting ? '删除成功' : '设置成功' }
  addressMutation.value = mutation
  try {
    if (deleting) {
      const { confirm } = await uni.showModal({ title: '删除地址', content: '确定删除该收货地址吗？' })
      if (!visible || !confirm || addressMutation.value !== mutation) return
    }
    const path = `/api/v1/users/addresses/${encodeURIComponent(item.id)}`
    const res = await request({
      url: deleting ? path : `${path}/default`,
      method: deleting ? 'DELETE' : 'PUT',
      requireBusinessCode: true
    }).catch(() => ({ code: -1 }))
    if (addressMutation.value !== mutation) return
    if (isUncertain(res.code)) {
      // Only a read started after the write can release this lock, including on retry or return.
      addressRequest++
      addressMutation.value = { ...mutation, awaitingRead: true, message: res.message }
      if (visible) await fetchAddresses()
      return
    }
    if (res.code !== 200) {
      if (visible) uni.showToast({ title: res.message || (deleting ? '删除失败' : '设置失败'), icon: 'none' })
      return
    }
    addresses.value = deleting
      ? addresses.value.filter(address => String(address.id) !== mutation.id)
      : addresses.value.map(address => ({ ...address, isDefault: Number(String(address.id) === mutation.id) }))
    syncEditingDefault()
    if (visible) {
      uni.showToast({ title: mutation.successTitle, icon: 'success' })
      void fetchAddresses()
    }
  } finally {
    if (addressMutation.value === mutation) addressMutation.value = null
  }
}
</script>

<style scoped>
.page { min-height: 100vh; padding: 24rpx; padding-bottom: 48rpx; background: #F8F8F8; box-sizing: border-box; }
.address-list { margin-bottom: 24rpx; }
.address-card { background: #fff; border-radius: 20rpx; padding: 24rpx; margin-bottom: 16rpx; box-shadow: 0 8rpx 24rpx rgba(15, 23, 42, 0.04); }
.address-head { display: flex; align-items: center; gap: 16rpx; margin-bottom: 12rpx; }
.name { font-size: 30rpx; font-weight: 600; color: #1F2937; }
.phone { font-size: 26rpx; color: #6B7280; }
.tag { padding: 4rpx 12rpx; border-radius: 999rpx; background: #FEF3C7; color: #D97706; font-size: 22rpx; }
.detail { display: block; font-size: 26rpx; line-height: 40rpx; color: #374151; }
.actions { display: flex; align-items: center; justify-content: flex-end; gap: 28rpx; margin-top: 20rpx; padding-top: 18rpx; border-top: 1px solid #F3F4F6; }
.action { font-size: 24rpx; color: #F59E0B; }
.default-action { margin: 0; padding: 0; line-height: inherit; background: transparent; }
.default-action::after { border: 0; }
.danger { color: #EF4444; }
.empty { display: flex; flex-direction: column; align-items: center; justify-content: center; min-height: 220rpx; color: #9CA3AF; font-size: 28rpx; }
.empty-tip { margin-top: 12rpx; font-size: 24rpx; }
.form-card { background: #fff; border-radius: 24rpx; padding: 24rpx; box-shadow: 0 8rpx 24rpx rgba(15, 23, 42, 0.04); }
.form-title { display: block; margin-bottom: 20rpx; font-size: 30rpx; font-weight: 600; color: #1F2937; }
.input { width: 100%; height: 84rpx; margin-bottom: 16rpx; padding: 0 22rpx; border: 1px solid #E5E7EB; border-radius: 16rpx; background: #fff; box-sizing: border-box; font-size: 26rpx; }
.grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12rpx; }
.default-row { display: flex; align-items: center; gap: 12rpx; margin: 8rpx 0 24rpx; color: #6B7280; font-size: 26rpx; }
.save-status { display: block; margin-bottom: 16rpx; color: #B45309; font-size: 26rpx; }
.btn-primary { width: 100%; height: 84rpx; line-height: 84rpx; border-radius: 42rpx; background: linear-gradient(135deg, #F59E0B, #F97316); color: #fff; font-size: 28rpx; border: none; }
</style>
