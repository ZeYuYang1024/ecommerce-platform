<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">订单管理</span>
        <p class="page-desc">{{ readOnly ? '查看平台所有订单' : '查看和管理平台所有订单' }}</p>
      </div>
      <div class="toolbar-right">
        <AfterSalesDialog v-if="!readOnly" @reviewed="fetchData" />
        <el-select v-model="statusFilter" placeholder="订单状态" style="width:140px" clearable @change="handleFilterChange">
          <el-option v-for="status in [0, 1, 2, 3, 4, 5]" :key="status" :label="formatOrderStatus(status)" :value="status" />
        </el-select>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading">
        <el-table-column label="订单号" width="200">
          <template #default="{ row }">
            <span class="font-mono" style="font-size:12px;color:var(--text-secondary)">{{ row.orderNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="用户 ID" width="180">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.userId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="金额" width="120" align="right">
          <template #default="{ row }">
            <span class="amount-text">¥{{ row.totalAmount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag v-if="isPendingOutbound(row)" type="warning" size="small">待出库</el-tag>
            <el-tag v-else-if="row.compensationRefundPending" type="warning" size="small">退款中</el-tag>
            <el-tag v-else :type="statusType(row.status)" size="small">{{ formatOrderStatus(row.status, row.statusText) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="收货人" width="140">
          <template #default="{ row }">
            <div>
              <div style="font-size:13px;color:var(--text-primary)">{{ row.receiverName }}</div>
              <div style="font-size:11px;color:var(--text-muted)">{{ row.receiverPhone }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ row.createdAt }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="!readOnly" label="操作" width="190" align="center" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 1">
              <el-button size="small" type="warning" :disabled="!canShip(row)" @click="openShipDialog(row)">发货</el-button>
              <el-button size="small" link @click="releaseExpiredShipping(row)">释放过期占用</el-button>
            </template>
            <el-button v-else-if="row.compensationRefundPending" size="small" link type="warning"
              @click="retryCompensationRefund(row)">重试补偿退款</el-button>
            <span v-else style="font-size:12px;color:var(--text-muted)">--</span>
          </template>
        </el-table-column>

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

    <!-- 发货弹窗 -->
    <el-dialog v-if="!readOnly" v-model="shipDialogVisible" title="订单发货" width="500px"
      :show-close="!shipSubmitting" :close-on-click-modal="!shipSubmitting" :close-on-press-escape="!shipSubmitting">
      <el-alert v-if="unconfirmed" :title="unconfirmed.message" type="warning" :closable="false" />
      <el-form :model="shipForm" :disabled="shipSubmitting || !!unconfirmed" label-width="100px">
        <el-form-item label="订单号"><span>{{ shipForm.orderNo }}</span></el-form-item>
        <el-form-item label="发货方式" required>
          <el-select v-model="shipForm.route" placeholder="选择托管仓或自行发货">
            <el-option label="自行发货" value="self" />
            <el-option v-for="warehouse in warehouses.managed" :key="warehouse.id"
              :label="warehouse.warehouseName + '（托管仓）'" :value="String(warehouse.id)" />
          </el-select>
        </el-form-item>
        <WarehouseOptionsStatus :source="warehouses" :managed="true" />
        <el-form-item label="物流公司" required>
          <el-select v-model="shipForm.providerId" placeholder="选择物流公司">
            <el-option v-for="p in providers" :key="p.id" :label="p.providerName" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="运单号" required>
          <el-input v-model.trim="shipForm.trackingNo" placeholder="输入运单号" />
        </el-form-item>
        <el-form-item label="包裹重量(克)">
          <el-input-number v-model="shipForm.packageWeight" :min="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="shipSubmitting" @click="shipDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="shipSubmitting" @click="submitShip">{{ unconfirmed ? '重试原发货请求' : '确认发货' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import axios from 'axios'
import { newShippingRequestId, postShipping, shipmentOutcome, useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import AfterSalesDialog from '@/components/AfterSalesDialog.vue'
import { formatOrderStatus } from '../../../../frontend-shared/orderStatus.mjs'

const readOnly = useRoute().meta.userType === 'ops'
const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const statusFilter = ref(null)
const page = ref(1)
const size = ref(10)
const total = ref(0)
let latestOrderRequest = 0
const pendingOutboundOrders = reactive(new Set())
const dispatchedOrders = reactive(new Set())

// 发货弹窗状态
const shipDialogVisible = ref(false)
const shipSubmitting = ref(false)
const providers = ref([])
const warehouses = useWarehouseOptions({ lazy: true })
const unconfirmedOrders = reactive(new Map())
const unconfirmed = computed(() => unconfirmedOrders.get(shipForm.orderId))
let latestShipDialogRequest = 0
const shipForm = reactive({
  orderId: null,
  orderNo: '',
  route: null,
  providerId: null,
  trackingNo: '',
  packageWeight: 0,
  clientRequestId: '',
  items: []
})

function handleSizeChange() {
  page.value = 1
  fetchData()
}

function handleFilterChange() {
  page.value = 1
  fetchData()
}

function statusType(status) {
  const map = { 0: 'warning', 1: 'success', 2: '', 3: 'info', 4: 'danger' }
  return map[status] || 'info'
}

function isPendingOutbound(row) {
  return String(row.status).trim() === '1' && (row.fulfillmentStatus === 'PENDING_OUTBOUND' || pendingOutboundOrders.has(row.id))
}

function canShip(row) {
  return row.status === 1 && row.inventoryReserved && !isPendingOutbound(row) && !dispatchedOrders.has(row.id)
}

async function retryCompensationRefund(row) {
  try {
    const { data } = await axios.post(`/api/v1/admin/orders/${encodeURIComponent(row.id)}/compensation-refund/retry`)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已重新提交补偿退款')
    await fetchData()
  } catch (error) {
    ElMessage.error(error.message || '重新提交失败')
  }
}

async function releaseExpiredShipping(row) {
  try {
    await ElMessageBox.confirm(`检查并释放订单 ${row.orderNo} 没有实际发货记录的占用？`, '释放发货占用')
  } catch { return }

  try {
    const { data } = await axios.post(`/api/v1/admin/orders/${encodeURIComponent(row.id)}/shipping-claims/release-expired`)
    if (data.code !== 200) throw new Error(data.message)
    if (data.data > 0) ElMessage.success(`已释放 ${data.data} 条占用`)
    else ElMessage.info('当前没有可释放的发货占用')
  } catch (error) {
    ElMessage.error(error.message || '暂时无法核对发货记录，请稍后再试')
  }
}

async function fetchData() {
  const requestId = ++latestOrderRequest
  latestShipDialogRequest++
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/orders', {
      params: { page: page.value, size: size.value, status: statusFilter.value ?? undefined }
    })
    if (requestId !== latestOrderRequest) return
    if (data?.code !== 200) throw new Error(data?.message || '订单加载失败')
    const records = data.data.records || []
    // 列表可能暂未同步已提交的发货结果，期间阻止重复发货。
    for (const row of records) {
      if (row.status !== 1) {
        dispatchedOrders.delete(row.id)
        unconfirmedOrders.delete(row.id)
      }
      if (row.status !== 1 || (row.fulfillmentStatus && row.fulfillmentStatus !== 'WAITING_SHIP')) {
        pendingOutboundOrders.delete(row.id)
      }
    }
    tableData.value = records
    total.value = Number(data.data.total) || tableData.value.length
  } catch (error) {
    if (requestId !== latestOrderRequest) return
    tableData.value = []
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '订单加载失败'
  } finally {
    if (requestId === latestOrderRequest) loading.value = false
  }
}

const openShipDialog = async (row) => {
  if (shipSubmitting.value || !canShip(row)) return
  const requestId = ++latestShipDialogRequest
  shipDialogVisible.value = false
  try {
    if (providers.value.length === 0) {
      const { data } = await axios.get('/api/v1/admin/logistics/providers/all')
      if (requestId !== latestShipDialogRequest) return
      if (data.code !== 200) throw new Error(data.message)
      providers.value = data.data || []
    }
  } catch (error) {
    if (requestId === latestShipDialogRequest) ElMessage.error(error.message || '无法加载物流公司')
    return
  }
  await warehouses.reload()
  if (requestId !== latestShipDialogRequest || !canShip(row)) return
  const previous = unconfirmedOrders.get(row.id)?.payload
  shipForm.orderId = row.id
  shipForm.orderNo = row.orderNo
  shipForm.route = previous ? (previous.warehouseId ?? 'self') : null
  shipForm.providerId = previous?.providerId ?? null
  shipForm.trackingNo = previous?.trackingNo ?? ''
  shipForm.packageWeight = previous?.packageWeight ?? 0
  shipForm.clientRequestId = previous?.clientRequestId ?? newShippingRequestId()
  shipForm.items = previous?.items ?? (row.items || []).map(item => ({
    orderItemId: item.id, skuId: item.skuId, quantity: item.quantity
  }))
  shipDialogVisible.value = true
}

const submitShip = async () => {
  if (!shipDialogVisible.value || shipSubmitting.value) return
  if (!shipForm.route || !shipForm.providerId || !shipForm.trackingNo) {
    ElMessage.warning('请选择发货方式和物流公司，并填写运单号')
    return
  }
  const packageWeight = shipForm.packageWeight ?? 0
  if (!Number.isInteger(packageWeight) || packageWeight < 0 || packageWeight > 2147483647) {
    ElMessage.warning('包裹重量必须为 0 到 2147483647 克之间的整数')
    return
  }
  if (!shipForm.items.length) {
    ElMessage.warning('订单缺少发货明细，请刷新订单后重试')
    return
  }
  const payload = unconfirmed.value?.payload ?? {
    clientRequestId: shipForm.clientRequestId,
    orderId: shipForm.orderId,
    warehouseId: shipForm.route === 'self' ? null : shipForm.route,
    providerId: shipForm.providerId,
    trackingNo: shipForm.trackingNo,
    packageWeight,
    items: shipForm.items.map(item => ({ ...item }))
  }
  shipSubmitting.value = true
  try {
    const { result, rejection, confirmedRejected } = await postShipping(payload)
    if (rejection) {
      if (confirmedRejected && unconfirmedOrders.delete(payload.orderId)) {
        shipForm.clientRequestId = newShippingRequestId()
      }
      ElMessage.error(rejection)
      return
    }
    const { status, message } = shipmentOutcome(payload, result)
    if (status === 'unknown') {
      unconfirmedOrders.set(payload.orderId, { payload, message })
      return
    }
    unconfirmedOrders.delete(payload.orderId)
    if (status === 'cancelled') {
      shipForm.clientRequestId = newShippingRequestId()
      ElMessage.warning(message)
      return
    }
    const pendingOutbound = status === 'pending'
    if (pendingOutbound) pendingOutboundOrders.add(payload.orderId)
    else dispatchedOrders.add(payload.orderId)
    ElMessage.success(pendingOutbound ? '已提交，等待仓库出库' : '已发货')
    shipDialogVisible.value = false
    fetchData()
  } finally { shipSubmitting.value = false }
}

onMounted(fetchData)
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}
.toolbar-right { display: flex; gap: 12px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
.id-text { font-size: 12px; color: var(--text-muted); }
.amount-text { font-weight: 700; color: var(--text-primary); font-family: var(--font-mono); }
.time-text { font-size: 12px; color: var(--text-secondary); }
</style>
