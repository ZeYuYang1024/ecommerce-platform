<template>
  <el-alert v-if="sessionChanged" type="warning" title="登录信息已变更，请刷新页面" :closable="false" />
  <div v-else>
    <div class="toolbar">
      <div>
        <span class="section-label">支付管理</span>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <div class="toolbar-right">
        <el-select v-model="statusFilter" placeholder="支付状态" style="width: 140px" clearable @change="statusFilterChange">
          <el-option label="已支付" :value="1" />
          <el-option label="已退款" :value="3" />
          <el-option label="退款中" :value="2" />
          <el-option label="已关闭" :value="4" />
        </el-select>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <el-table :data="tableData" v-loading="loading" size="small">
        <el-table-column label="支付单号" width="200">
          <template #default="{ row }">
            <span class="font-mono" style="font-size: 12px; color: var(--text-secondary)">{{ row.paymentNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="订单号" width="200">
          <template #default="{ row }">
            <span class="font-mono" style="font-size: 12px; color: var(--text-secondary)">{{ row.orderNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="用户 ID" width="180">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.userId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="金额" width="120" align="right">
          <template #default="{ row }">
            <span class="amount-text">¥{{ row.amount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="支付方式" width="100" align="center">
          <template #default="{ row }">
            <span style="font-size: 13px">{{ row.payMethod || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" size="small">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="支付时间" width="180">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ formatDateTime(row.paidAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" align="center" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 1 || savedRefund(row.orderNo)" size="small" type="danger" @click="openRefund(row)">
              {{ savedRefund(row.orderNo) ? '查看退款' : '退款' }}
            </el-button>
            <span v-else style="font-size: 12px; color: var(--text-muted)">--</span>
          </template>
        </el-table-column>
        <template #empty>
          <div v-if="loadError">
            <span role="alert">{{ loadError }}</span>
            <el-button text type="primary" @click="fetchData">重试</el-button>
          </div>
          <el-empty v-else-if="!loading" :description="emptyDescription" />
        </template>
      </el-table>

      <div v-if="!loadError" class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleSizeChange"
          @current-change="fetchData"
        />
      </div>
    </el-card>

    <el-dialog v-model="refundVisible" title="退款确认" width="440px">
      <div class="refund-info">
        <div class="refund-row">
          <span class="refund-label">支付单号</span>
          <span class="font-mono">{{ refundForm.paymentNo }}</span>
        </div>
        <div class="refund-row">
          <span class="refund-label">支付金额</span>
          <span class="amount-text">¥{{ refundForm.amount }}</span>
        </div>
        <div class="refund-row">
          <span class="refund-label">退款方式</span>
          <el-select v-model="refundMode" :disabled="refundLocked" aria-label="退款方式">
            <el-option label="发货前退款" value="refund" />
            <el-option v-if="!isMerchantView" label="发货后人工退款" value="refund-after-shipment" />
          </el-select>
        </div>
      </div>
      <div style="margin-top: 16px">
        <label for="refund-amount">退款金额</label>
        <el-input id="refund-amount" v-model.trim="refundAmount" :disabled="refundLocked" placeholder="留空退剩余金额，最多两位小数" />
      </div>
      <div style="margin-top: 16px">
        <label style="font-size: 13px; font-weight: 600; color: var(--text-secondary); margin-bottom: 8px; display: block">退款原因</label>
        <el-input v-model="refundReason" :disabled="refundLocked" type="textarea" :rows="2" maxlength="256" placeholder="必填" />
      </div>
      <p v-if="refundMessage" role="status">{{ refundMessage }}</p>
      <template #footer>
        <el-button :disabled="refunding" @click="refundVisible = false">关闭</el-button>
        <el-button v-if="refundAttempt" :disabled="refunding" @click="checkRefund">查询退款结果</el-button>
        <el-button v-if="canSubmitRefund" type="danger" :loading="refunding" @click="doRefund">
          {{ refundAttempt ? '重试原退款' : '确认退款' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import { getMerchantIdFromToken } from '@/utils/auth'
import { formatDateTime } from '@/utils/dateTime'

const route = useRoute()
const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const page = ref(1)
const size = ref(10)
const total = ref(0)
const statusFilter = ref(null)
let latestListRequest = 0
const refundVisible = ref(false)
const refundForm = ref({})
const refundReason = ref('')
const refundAmount = ref('')
const refundMode = ref('refund')
const refunding = ref(false)
const refundAttempt = ref(null)
const refundSucceeded = ref(false)
const refundLocked = computed(() => refunding.value || refundSucceeded.value || Boolean(refundAttempt.value))
const canSubmitRefund = computed(() => !refundSucceeded.value && (Boolean(refundAttempt.value) || refundForm.value.status === 1))
const refundMessage = ref('')
const refundStorageVersion = ref(0)

// 布局按路由名创建独立实例。请求与本地退款记录始终属于首次加载时的租户。
const isMerchantView = route.name === 'MerchantPayments'
const paymentUrl = isMerchantView ? '/api/v1/admin/merchant/payment' : '/api/v1/admin/payment'
const pageDesc = isMerchantView ? '查看本店订单关联的支付记录，并处理退款' : '查看平台支付记录，并处理退款'
const emptyDescription = isMerchantView ? '暂无本店支付记录' : '暂无支付记录'
const token = localStorage.getItem('token')
const tokenMerchantId = getMerchantIdFromToken(token)
const merchantId = currentMerchantId()
const sessionChanged = ref(false)
let disposed = false

function currentMerchantId() {
  return isMerchantView ? tokenMerchantId || localStorage.getItem('merchantId') || '' : ''
}

function ensureCurrentView() {
  if (disposed || sessionChanged.value) return false
  if (token === localStorage.getItem('token') && merchantId === currentMerchantId()) return true
  sessionChanged.value = true
  return false
}

function handleSizeChange() {
  page.value = 1
  fetchData()
}

function statusType(status) {
  const map = { 0: 'warning', 1: 'success', 2: '', 3: 'info', 4: 'danger' }
  return map[status] || 'info'
}

async function fetchData() {
  if (!ensureCurrentView()) return
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  tableData.value = []
  try {
    const { data } = await axios.get(paymentUrl, {
      params: { status: statusFilter.value ?? undefined, page: page.value, size: size.value }
    })
    if (requestId !== latestListRequest || !ensureCurrentView()) return
    if (data?.code !== 200) throw new Error(data?.message)
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total) || tableData.value.length
  } catch (error) {
    if (requestId !== latestListRequest || !ensureCurrentView()) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '支付记录加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

function statusFilterChange() {
  page.value = 1
  fetchData()
}

function refundStorageKey(orderNo) {
  return `pending-refund:${paymentUrl}:${merchantId}:${orderNo}`
}

function savedRefund(orderNo) {
  // Refresh the row action when a refund is saved or resolved in this view.
  void refundStorageVersion.value
  try {
    const value = JSON.parse(localStorage.getItem(refundStorageKey(orderNo)) || 'null')
    return value?.id ? value : null
  } catch {
    return null
  }
}

function matchesSavedRefund(orderNo, attempt) {
  const saved = savedRefund(orderNo)
  return saved?.id === attempt.id && saved.mode === attempt.mode
    && saved.amount === attempt.amount && saved.reason === attempt.reason
}

function forgetRefund(orderNo, attempt) {
  if (matchesSavedRefund(orderNo, attempt)) localStorage.removeItem(refundStorageKey(orderNo))
  refundStorageVersion.value++
  refundAttempt.value = null
}

function openRefund(row) {
  if (!ensureCurrentView() || refunding.value) return
  refundForm.value = { ...row }
  refundSucceeded.value = false
  const saved = savedRefund(row.orderNo)
  refundReason.value = saved?.reason || ''
  refundAmount.value = saved?.amount || ''
  refundMode.value = saved?.mode || 'refund'
  refundMessage.value = ''
  refundAttempt.value = saved
  refundVisible.value = true
  if (saved) void checkRefund()
}

async function checkRefund() {
  if (!ensureCurrentView() || refunding.value || !refundAttempt.value) return
  refunding.value = true
  try {
    await loadRefundResult(refundForm.value.orderNo, refundAttempt.value)
  } catch {
    if (ensureCurrentView()) refundMessage.value = '退款结果暂无法确认，请继续查询'
  } finally {
    refunding.value = false
  }
}

async function loadRefundResult(orderNo, attempt) {
  const url = `${paymentUrl}/${encodeURIComponent(orderNo)}/refund-requests/${encodeURIComponent(attempt.id)}`
  const { data } = await axios.get(url, { params: { t: Date.now() } })
  if (!ensureCurrentView()) return
  if (data?.code !== 200 || !data.data) throw new Error(data?.message || '退款查询失败')
  if (!['SUCCESS', 'FAILED', 'REJECTED'].includes(data.data.status)) {
    refundMessage.value = data.data.status === 'PENDING'
      ? '退款已受理，可继续查询结果' : '退款结果暂未确认，可继续查询或重试原退款'
    return false
  }
  forgetRefund(orderNo, attempt)
  refundSucceeded.value = data.data.status === 'SUCCESS'
  refundMessage.value = refundSucceeded.value
    ? `退款成功${data.data.refundNo ? '，退款单号 ' + data.data.refundNo : ''}`
    : data.data.failureReason || '退款失败'
  void fetchData()
  return true
}

async function doRefund() {
  if (!ensureCurrentView() || refunding.value || !canSubmitRefund.value) return
  const orderNo = refundForm.value.orderNo
  // A retry belongs to the request shown in this dialog, even if another tab changed storage.
  const saved = refundAttempt.value
  if (!saved && savedRefund(orderNo)) {
    refundStorageVersion.value++
    refundMessage.value = '已有待确认的退款，请关闭弹窗后查看退款'
    return
  }
  const reason = refundReason.value.trim()
  const amount = refundAmount.value || null
  if (!saved && (!reason || (amount && (!/^\d{1,8}(\.\d{1,2})?$/.test(amount) || Number(amount) <= 0)))) {
    ElMessage.warning('请填写退款原因，指定金额时保留最多两位小数')
    return
  }
  if (!saved && amount && Number(amount) > Number(refundForm.value.amount)) {
    ElMessage.warning('退款金额不能超过支付金额')
    return
  }
  const attempt = saved || {
    reason, amount, mode: refundMode.value,
    id: Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
  }
  refunding.value = true
  try {
    if (!saved) {
      localStorage.setItem(refundStorageKey(orderNo), JSON.stringify(attempt))
      refundStorageVersion.value++
    }
    refundAttempt.value = attempt
    if (saved && await loadRefundResult(orderNo, attempt)) return
    if (!ensureCurrentView()) return
    if (!matchesSavedRefund(orderNo, attempt)) {
      refundMessage.value = '退款记录已变更，请继续查询原退款结果'
      return
    }
    const { data } = await axios.post(`${paymentUrl}/${encodeURIComponent(orderNo)}/${attempt.mode}`, {
      reason: attempt.reason, amount: attempt.amount, clientRequestId: attempt.id
    })
    if (!ensureCurrentView()) return
    if (data.code !== 200) {
      if (data.code === 50010005 || (!saved && [400, 40010023, 40010024, 50010001, 50010003].includes(data.code))) {
        forgetRefund(orderNo, attempt)
      } else if (data.code === 40010023 && await loadRefundResult(orderNo, attempt)) {
        return
      }
      refundMessage.value = data.message || '退款申请未获确认，请查询结果'
      return
    }
    await loadRefundResult(orderNo, attempt)
  } catch (error) {
    if (!ensureCurrentView()) return
    if (!saved && error.config?.method === 'post' && error.response?.status === 400) forgetRefund(orderNo, attempt)
    refundMessage.value = refundAttempt.value ? '退款结果暂无法确认，请查询或重试原退款'
      : error.response?.data?.message || error.message || '提交退款失败'
  } finally {
    refunding.value = false
  }
}

onMounted(fetchData)
onBeforeUnmount(() => { disposed = true })
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}

.toolbar-right {
  display: flex;
  gap: 12px;
}

.page-desc {
  font-size: 13.5px;
  color: var(--text-muted);
  margin-top: 4px;
}

.table-card {
  border-radius: var(--radius-lg);
}

.id-text {
  font-size: 12px;
  color: var(--text-muted);
}

.amount-text {
  font-weight: 700;
  color: var(--text-primary);
  font-family: var(--font-mono);
}

.time-text {
  font-size: 12px;
  color: var(--text-secondary);
  white-space: nowrap;
  display: inline-block;
}

.refund-info {
  background: var(--bg-surface);
  border-radius: var(--radius);
  padding: 16px 20px;
}

.refund-row {
  display: flex;
  padding: 6px 0;
  justify-content: space-between;
  align-items: center;
}

.refund-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-secondary);
}

.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}

.table-card :deep(.el-table .cell) {
  line-height: 1.5;
}
</style>
