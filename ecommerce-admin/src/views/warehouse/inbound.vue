<template>
  <div class="inbound-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>入库单管理</span>
          <el-button type="primary" @click="showCreateDialog">创建入库单</el-button>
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
            <el-option label="待收货" :value="0" />
            <el-option label="已收货" :value="1" />
            <el-option label="已上架" :value="2" />
            <el-option label="已完成" :value="3" />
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
        <el-table-column prop="inboundNo" label="入库单号" width="180" />
        <el-table-column label="仓库" width="150">
          <template #default="{ row }">{{ row.warehouseName || warehouseNames.get(String(row.warehouseId)) || row.warehouseId }}</template>
        </el-table-column>
        <el-table-column prop="inboundTypeText" label="入库类型" width="100" />
        <el-table-column prop="sourceOrderNo" label="来源单号" width="180" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="inboundStatusTag(row.status)">{{ inboundStatusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" width="160" />
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 0" size="small" type="primary" :loading="receivingIds.has(String(row.id))"
              :disabled="receivingIds.has(String(row.id))" @click="confirmReceive(row)">确认收货</el-button>
            <el-button v-if="row.status === 1" size="small" type="success" @click="confirmShelve(row)">确认上架</el-button>
            <el-button v-if="row.status === 2" size="small" type="success" :loading="completingInboundId === row.id"
              :disabled="completingInboundId !== null" @click="completeInbound(row)">完成入库</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="!loadError && total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>

    <el-dialog v-model="shelvingVisible" :title="`选择库位 · ${shelvingNo}`" width="640px"
      :show-close="!shelving" :close-on-click-modal="!shelving" :close-on-press-escape="!shelving">
      <el-table :data="placements">
        <el-table-column prop="skuId" label="SKU" />
        <el-table-column label="实收数量">
          <template #default="{ row }">{{ row.receivedQty ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="库位">
          <template #default="{ row }">
            <el-select v-model="row.binId" placeholder="选择库位" :disabled="shelving" filterable>
              <el-option v-for="bin in bins" :key="bin.id" :label="bin.binCode" :value="bin.id" />
            </el-select>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button :disabled="shelving" @click="shelvingVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!placements.length || placements.some(item => item.binId == null)"
          :loading="shelving" @click="submitShelving">确认上架</el-button>
      </template>
    </el-dialog>

    <!-- 创建入库单弹窗 -->
    <el-dialog v-model="dialogVisible" title="创建入库单" width="700px"
      :show-close="!creating" :close-on-click-modal="!creating" :close-on-press-escape="!creating">
      <el-form :model="form" :disabled="creating" label-width="100px">
        <el-form-item label="仓库" required>
          <el-select v-model="form.warehouseId" placeholder="请选择仓库" style="width: 100%">
            <el-option v-for="w in warehouses.managed" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
          <WarehouseOptionsStatus :source="warehouses" :managed="true" />
        </el-form-item>
        <el-form-item label="入库类型" required>
          <el-select v-model="form.inboundType" placeholder="请选择">
            <el-option label="采购入库" :value="0" />
            <el-option label="退货入库" :value="1" />
            <el-option label="调拨入库" :value="2" />
            <el-option label="盘点调整" :value="3" />
          </el-select>
        </el-form-item>
        <el-form-item label="来源单号">
          <el-input v-model="form.sourceOrderNo" placeholder="采购单号/退货单号等" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" placeholder="备注信息" />
        </el-form-item>
        <el-divider>入库明细</el-divider>
        <div v-for="(item, index) in form.items" :key="index" style="display: flex; gap: 10px; margin-bottom: 10px; align-items: center;">
          <el-input v-model.trim="item.skuId" inputmode="numeric" placeholder="SKU ID" style="flex: 1" />
          <el-input v-model="item.quantity" inputmode="numeric" placeholder="数量" style="width: 150px" />
          <el-button type="danger" circle @click="removeItem(index)" :disabled="form.items.length <= 1">
            <span>&times;</span>
          </el-button>
        </div>
        <el-button type="primary" size="small" @click="addItem">+ 添加明细</el-button>
      </el-form>
      <template #footer>
        <el-button :disabled="creating" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitForm">确认创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted } from 'vue'
import axios from 'axios'
import { useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isPositiveLongId } from '@/utils/ids'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
const dialogVisible = ref(false)
const creating = ref(false)
const shelvingVisible = ref(false)
const shelving = ref(false)
const shelvingId = ref(null)
const shelvingNo = ref('')
const receivingIds = reactive(new Set())
const completingInboundId = ref(null)
const placements = ref([])
const bins = ref([])
const warehouses = useWarehouseOptions()
const warehouseNames = computed(() => new Map(warehouses.options.map(warehouse => [String(warehouse.id), warehouse.warehouseName])))
const query = reactive({ warehouseId: null, status: null })
let submittedFilters = { ...query }
const form = reactive({
  warehouseId: null, inboundType: 0, sourceOrderNo: '', remark: '',
  items: [{ skuId: '', quantity: 1 }]
})

const inboundStatusText = (status) => {
  return ['待收货', '已收货', '已上架', '已完成'][status] || '未知'
}

const inboundStatusTag = (status) => {
  return status === 0 ? 'warning' : status === 1 ? 'primary' : status === 2 ? 'success' : 'info'
}

let listRequestVersion = 0
let shelvingRequestVersion = 0

function search() {
  submittedFilters = { ...query }
  return changePage(1)
}

function changePage(page) {
  currentPage.value = page
  return fetchData()
}

const fetchData = async () => {
  const version = ++listRequestVersion
  ++shelvingRequestVersion
  const requestedPage = currentPage.value
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/warehouse/inbounds', {
      params: { page: requestedPage, size: pageSize.value, ...submittedFilters }
    })
    if (version !== listRequestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '入库单加载失败')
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
    total.value = 0
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '入库单加载失败'
  } finally {
    if (version === listRequestVersion) loading.value = false
  }
}

const showCreateDialog = () => {
  if (creating.value) return
  Object.assign(form, { warehouseId: null, inboundType: 0, sourceOrderNo: '', remark: '', items: [{ skuId: '', quantity: 1 }] })
  dialogVisible.value = true
}

const addItem = () => {
  form.items.push({ skuId: '', quantity: 1 })
}

const removeItem = (index) => {
  form.items.splice(index, 1)
}

const submitForm = async () => {
  if (creating.value) return
  if (form.warehouseId == null) {
    ElMessage.warning('请选择已启用的托管仓')
    return
  }
  const invalidSku = form.items.findIndex(item => !isPositiveLongId(item.skuId))
  if (invalidSku !== -1) {
    ElMessage.warning(`请输入第 ${invalidSku + 1} 行有效的 SKU ID`)
    return
  }
  const items = []
  for (const [index, item] of form.items.entries()) {
    const input = String(item.quantity ?? '').trim()
    const quantity = Number(input)
    if (!/^\d+$/.test(input) || quantity < 1 || quantity > 2_147_483_647) {
      ElMessage.warning(`第 ${index + 1} 行数量必须为 1 到 2147483647 的整数`)
      return
    }
    items.push({ skuId: item.skuId, quantity })
  }
  creating.value = true
  try {
    const { data } = await axios.post('/api/v1/admin/warehouse/inbounds', { ...form, items })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('创建成功')
    dialogVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '创建入库单失败')
  } finally {
    creating.value = false
  }
}

const confirmReceive = async (row) => {
  const id = String(row.id)
  if (receivingIds.has(id)) return
  receivingIds.add(id)
  try {
    try { await ElMessageBox.confirm(`确认收到 ${row.inboundNo} 的货物？`, '确认收货') } catch { return }
    const { data } = await axios.put(`/api/v1/admin/warehouse/inbounds/${id}/receive`)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已确认收货')
    await fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '收货失败')
  } finally {
    receivingIds.delete(id)
  }
}

const confirmShelve = async (row) => {
  if (loading.value || shelving.value) return
  const version = ++shelvingRequestVersion
  shelvingVisible.value = false
  try {
    const [inbound, warehouseBins] = await Promise.all([
      axios.get(`/api/v1/admin/warehouse/inbounds/${row.id}`),
      axios.get(`/api/v1/admin/warehouses/${row.warehouseId}/bins`)
    ])
    if (version !== shelvingRequestVersion) return
    if (inbound.data.code !== 200) throw new Error(inbound.data.message)
    if (warehouseBins.data.code !== 200) throw new Error(warehouseBins.data.message)
    shelvingId.value = row.id
    shelvingNo.value = row.inboundNo
    placements.value = (inbound.data.data.items ?? []).map(item => ({ ...item, itemId: item.id, binId: item.binId ?? null }))
    bins.value = warehouseBins.data.data ?? []
    shelvingVisible.value = true
  } catch (error) {
    if (version === shelvingRequestVersion) ElMessage.error(error.response?.data?.message || error.message || '无法读取上架明细')
  }
}

const submitShelving = async () => {
  if (!shelvingVisible.value || shelving.value || !placements.value.length || placements.value.some(item => item.binId == null)) return
  shelving.value = true
  try {
    const { data } = await axios.put(`/api/v1/admin/warehouse/inbounds/${shelvingId.value}/shelve`, {
      placements: placements.value.map(({ itemId, binId }) => ({ itemId, binId }))
    })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已上架并完成入库')
    shelvingVisible.value = false
    await fetchData()
  } catch (error) { ElMessage.error(error.response?.data?.message || error.message || '上架失败') }
  finally { shelving.value = false }
}

async function completeInbound(row) {
  if (completingInboundId.value !== null) return
  completingInboundId.value = row.id
  try {
    const { data } = await axios.put(`/api/v1/admin/warehouse/inbounds/${row.id}/complete`)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已完成入库')
    await fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '完成入库失败')
  } finally {
    completingInboundId.value = null
  }
}

onMounted(fetchData)
</script>

<style scoped>
.card-header { display: flex; justify-content: space-between; align-items: center; }
</style>
