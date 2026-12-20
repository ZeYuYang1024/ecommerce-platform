<template>
  <div class="check-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>盘点管理</span>
          <el-button type="primary" @click="showCreateDialog">新增盘点单</el-button>
        </div>
      </template>
      <el-form :inline="true" :model="query" @submit.prevent="search">
        <el-form-item label="仓库">
          <el-select v-model="query.warehouseId" placeholder="全部" clearable>
            <el-option v-for="w in warehouses.options" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="query.status" placeholder="全部" clearable>
            <el-option label="盘点中" :value="0" />
            <el-option label="已完成" :value="1" />
            <el-option label="待处理差异" :value="2" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit">查询</el-button>
        </el-form-item>
      </el-form>
      <WarehouseOptionsStatus :source="warehouses" />

      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" stripe>
        <el-table-column prop="checkNo" label="盘点单号" width="180" />
        <el-table-column label="仓库" min-width="200">
          <template #default="{ row }">{{ warehouseNames.get(String(row.warehouseId)) || row.warehouseId }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="checkStatusTag(row.status)">{{ checkStatusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" width="160" />
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="showDetail(row)">查看明细</el-button>
            <el-button v-if="row.status === 0" size="small" type="success"
              :loading="actions.isPending(row.id)" :disabled="actions.isPending(row.id)" @click="completeCheck(row)">提交盘点</el-button>
            <el-button v-if="row.status === 2" size="small" type="warning"
              :loading="actions.isPending(row.id)" :disabled="actions.isPending(row.id)" @click="approveDifference(row)">确认差异</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="!loadError && total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>

    <!-- 创建盘点单弹窗 -->
    <el-dialog v-model="dialogVisible" title="新增盘点单" width="500px"
      :show-close="!creating" :close-on-click-modal="!creating" :close-on-press-escape="!creating">
      <el-form :model="form" label-width="100px" :disabled="creating">
        <el-form-item label="仓库" required>
          <el-select v-model="form.warehouseId" placeholder="请选择仓库" style="width: 100%">
            <el-option v-for="w in warehouses.checkable" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
          <WarehouseOptionsStatus :source="warehouses" :checkable="true" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="creating" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">确认创建</el-button>
      </template>
    </el-dialog>

    <!-- 盘点明细弹窗 -->
    <el-dialog v-model="detailVisible" :title="`盘点明细 - ${currentCheckNo}`" width="800px">
      <div v-if="detailError">
        <span role="alert">盘点明细加载失败，{{ detailError }}</span>
        <el-button link type="primary" @click="loadDetail(currentCheckId)">重试加载明细</el-button>
      </div>
      <el-table :data="detailItems" v-loading="detailLoading" stripe>
        <el-table-column prop="skuId" label="SKU ID" width="200" />
        <el-table-column label="库位" min-width="120">
          <template #default="{ row }">{{ binLabel(row) }}</template>
        </el-table-column>
        <el-table-column prop="systemQty" label="系统数量" width="100" />
        <el-table-column prop="actualQty" label="实盘数量" width="100">
          <template #default="{ row }">
            <span v-if="row.actualQty != null">{{ row.actualQty }}</span>
            <el-tag v-else type="info" size="small">未盘点</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="差异" width="80">
          <template #default="{ row }">
            <span v-if="row.actualQty != null"
              :style="{ color: row.actualQty - row.systemQty !== 0 ? '#f56c6c' : '#67c23a', fontWeight: 'bold' }">
              {{ row.actualQty - row.systemQty > 0 ? '+' : '' }}{{ row.actualQty - row.systemQty }}
            </span>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button v-if="currentCheckStatus === 0" size="small" :disabled="!canRecord" @click="showRecordDialog(row)">录入实盘</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- 录入实盘数量弹窗 -->
    <el-dialog v-model="recordVisible" title="录入实盘数量" width="400px"
      :show-close="!recording" :close-on-click-modal="!recording" :close-on-press-escape="!recording">
      <el-form :model="recordForm" label-width="100px" :disabled="recording">
        <el-form-item label="SKU">
          <span>{{ recordForm.skuId }}</span>
        </el-form-item>
        <el-form-item label="库位"><span>{{ recordForm.bin }}</span></el-form-item>
        <el-form-item label="系统数量">
          <span>{{ recordForm.systemQty }}</span>
        </el-form-item>
        <el-form-item label="实盘数量" :error="recordError" required>
          <el-input v-model="recordForm.actualQty" inputmode="numeric" @input="recordError = ''" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="recording" @click="recordVisible = false">取消</el-button>
        <el-button type="primary" :loading="recording" @click="submitRecord">确认</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted } from 'vue'
import axios from 'axios'
import { useWarehouseActions, useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import { ElMessage, ElMessageBox } from 'element-plus'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
const warehouses = useWarehouseOptions()
const actions = useWarehouseActions(fetchData)
const warehouseNames = computed(() => new Map(warehouses.options.map(w => [String(w.id), w.warehouseName])))
const query = reactive({ warehouseId: null, status: null })
let submittedFilters = { ...query }

const dialogVisible = ref(false)
const creating = ref(false)
const form = reactive({ warehouseId: null })

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailItems = ref([])
const currentCheckNo = ref('')
const currentCheckId = ref(null)
const currentCheckStatus = ref(null)
let detailRequestVersion = 0

const recordVisible = ref(false)
const recording = ref(false)
const canRecord = computed(() => currentCheckStatus.value === 0 && !detailLoading.value && !detailError.value && !recording.value)
const recordError = ref('')
const maxActualQty = 2_147_483_647
const recordForm = reactive({ checkId: null, itemId: null, skuId: '', bin: '', systemQty: 0, actualQty: 0 })

function binLabel(row) {
  return row.binCode || (row.binId != null ? `库位 ID ${row.binId}` : '未分配库位')
}

const checkStatusText = (status) => {
  return ['盘点中', '已完成', '待处理差异'][status] || '未知'
}

const checkStatusTag = (status) => {
  return status === 0 ? 'warning' : status === 1 ? 'success' : 'info'
}

let listRequestVersion = 0

function search() {
  submittedFilters = { ...query }
  return changePage(1)
}

function changePage(page) {
  currentPage.value = page
  return fetchData()
}

async function fetchData({ background = false } = {}) {
  const version = ++listRequestVersion
  const requestedPage = currentPage.value
  if (!background) loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/warehouse/checks', {
      params: { page: requestedPage, size: pageSize.value, ...submittedFilters }
    })
    if (version !== listRequestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '盘点单加载失败')
    total.value = Number(data.data.total) || 0
    const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (requestedPage > lastPage) {
      tableData.value = []
      return changePage(lastPage)
    }
    tableData.value = data.data.records || []
  } catch (error) {
    if (version !== listRequestVersion) return
    tableData.value = []
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '盘点单加载失败'
  } finally {
    if (version === listRequestVersion) {
      loading.value = false
      actions.finishRefresh()
    }
  }
}

const showCreateDialog = () => {
  form.warehouseId = null
  dialogVisible.value = true
}

const submitCreate = async () => {
  if (creating.value) return
  if (!form.warehouseId || !warehouses.checkable.some(w => w.id === form.warehouseId)) {
    ElMessage.warning('请选择仓库')
    return
  }
  creating.value = true
  try {
    const { data } = await axios.post('/api/v1/admin/warehouse/checks', form)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('盘点单创建成功，已自动生成盘点明细')
    dialogVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '盘点单创建失败')
  } finally {
    creating.value = false
  }
}

const showDetail = (row) => {
  currentCheckNo.value = row.checkNo
  currentCheckId.value = row.id
  currentCheckStatus.value = row.status
  detailItems.value = []
  detailVisible.value = true
  return loadDetail(row.id)
}

async function loadDetail(checkId) {
  const version = ++detailRequestVersion
  detailLoading.value = true
  detailError.value = ''
  try {
    const { data } = await axios.get(`/api/v1/admin/warehouse/checks/${checkId}`)
    if (version !== detailRequestVersion || !detailVisible.value) return
    if (data?.code !== 200) throw new Error(data?.message)
    const items = data.data?.items ?? data.data
    if (!Array.isArray(items)) throw new Error('明细数据不完整')
    detailItems.value = items
    currentCheckStatus.value = data.data.status ?? currentCheckStatus.value
  } catch (error) {
    if (version === detailRequestVersion && detailVisible.value) {
      detailError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '请稍后重试'
    }
  } finally {
    if (version === detailRequestVersion) detailLoading.value = false
  }
}

const showRecordDialog = (row) => {
  if (!canRecord.value) return
  recordError.value = ''
  Object.assign(recordForm, {
    checkId: currentCheckId.value,
    itemId: row.id,
    skuId: row.skuId,
    bin: binLabel(row),
    systemQty: row.systemQty,
    actualQty: row.actualQty != null ? row.actualQty : row.systemQty
  })
  recordVisible.value = true
}

const submitRecord = async () => {
  if (recording.value) return
  const { checkId, itemId } = recordForm
  const quantityInput = String(recordForm.actualQty ?? '').trim()
  const actualQty = Number(quantityInput)
  if (!/^\d+$/.test(quantityInput) || actualQty > maxActualQty) {
    recordError.value = `请输入 0 至 ${maxActualQty} 的整数`
    return
  }
  recording.value = true
  try {
    const response = await axios.put(`/api/v1/admin/warehouse/checks/${checkId}/items/${itemId}`, null, {
      params: { actualQty }
    })
    if (response.data.code !== 200) throw new Error(response.data.message)
    ElMessage.success('盘点录入成功')
    recordVisible.value = false
    if (detailVisible.value && currentCheckId.value === checkId) {
      const item = detailItems.value.find(row => row.id === itemId)
      if (item) item.actualQty = actualQty
      loadDetail(checkId)
    }
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '录入实盘失败')
  } finally {
    recording.value = false
  }
}

const completeCheck = (row) => submitCheckAction(row, 'complete', '提交盘点', '确认提交已录入的实盘数量？')
const approveDifference = (row) => submitCheckAction(row, 'approve-difference', '确认差异', '确认按这张盘点单调整库存？')

function submitCheckAction(row, action, label, message) {
  return actions.run(row.id, async () => {
    try { await ElMessageBox.confirm(message, label, { type: 'warning' }) } catch { return }
    try {
      const { data } = await axios.put(`/api/v1/admin/warehouse/checks/${row.id}/${action}`)
      if (data.code !== 200) throw new Error(data.message)
      ElMessage.success(`${label}成功`)
      return true
    } catch (error) { ElMessage.error(error.response?.data?.message || error.message || '操作失败') }
  })
}

onMounted(fetchData)
</script>

<style scoped>
.card-header { display: flex; justify-content: space-between; align-items: center; }
</style>
