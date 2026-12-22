<template>
  <div class="warehouse-page">
    <el-tabs v-model="activeTab" type="border-card">
      <!-- 仓库管理 Tab -->
      <el-tab-pane label="仓库管理" name="warehouse">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>仓库列表</span>
              <el-button type="primary" @click="showAddDialog">新增仓库</el-button>
            </div>
          </template>
          <div v-if="loadError">
            <span role="alert">{{ loadError }}</span>
            <el-button link type="primary" @click="fetchData">重试</el-button>
          </div>
          <el-table v-else :data="tableData" v-loading="loading" :empty-text="loading ? '加载中…' : '暂无数据'" stripe>
            <el-table-column prop="id" label="ID" width="80" />
            <el-table-column prop="warehouseName" label="仓库名称" width="150" />
            <el-table-column prop="warehouseCode" label="仓库编码" width="120" />
            <el-table-column prop="warehouseTypeText" label="仓库类型" width="100">
              <template #default="{ row }">
                <el-tag :type="row.warehouseType === 0 ? 'primary' : 'warning'">{{ row.warehouseTypeText }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="stockModeText" label="库存模式" width="100">
              <template #default="{ row }">
                <el-tag :type="row.stockMode === 1 ? 'success' : 'info'">{{ row.stockModeText }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="merchantId" label="商家ID" width="100" />
            <el-table-column prop="contactName" label="联系人" width="100" />
            <el-table-column prop="contactPhone" label="联系电话" width="130" />
            <el-table-column label="状态" width="80">
              <template #default="{ row }">
                <el-tag :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="260" fixed="right">
              <template #default="{ row }">
                <el-button size="small" @click="showEditDialog(row)">编辑</el-button>
                <el-button size="small" :type="row.status === 1 ? 'warning' : 'success'"
                  @click="toggleStatus(row)">{{ row.status === 1 ? '停用' : '启用' }}</el-button>
                <el-button size="small" type="danger" @click="deleteWarehouse(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-pagination v-if="!loadError && total > pageSize" :current-page="currentPage" :page-size="pageSize"
            :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
        </el-card>

        <!-- 仓库新增/编辑弹窗 -->
        <el-dialog v-model="dialogVisible" :title="isEdit ? '编辑仓库' : '新增仓库'" width="600px"
          :show-close="!savingWarehouse" :close-on-click-modal="!savingWarehouse" :close-on-press-escape="!savingWarehouse">
          <el-form :model="form" :disabled="savingWarehouse" label-width="100px">
            <el-form-item label="仓库名称" required>
              <el-input v-model="form.warehouseName" placeholder="如 上海中心仓" />
            </el-form-item>
            <el-form-item label="仓库编码" required>
              <el-input v-model="form.warehouseCode" :disabled="isEdit" placeholder="如 WH-SH-001" />
            </el-form-item>
            <el-form-item label="仓库类型" required>
              <el-select v-model="form.warehouseType" placeholder="请选择">
                <el-option label="平台仓" :value="0" />
                <el-option label="商家仓" :value="1" />
              </el-select>
            </el-form-item>
            <el-form-item label="库存模式" required>
              <el-select v-model="form.stockMode" placeholder="请选择">
                <el-option label="轻仓" :value="0" />
                <el-option label="托管" :value="1" />
              </el-select>
            </el-form-item>
            <el-form-item label="所属商家">
              <el-input v-model="form.merchantId" placeholder="商家ID" />
            </el-form-item>
            <el-form-item label="联系人">
              <el-input v-model="form.contactName" placeholder="联系人姓名" />
            </el-form-item>
            <el-form-item label="联系电话">
              <el-input v-model="form.contactPhone" placeholder="联系电话" />
            </el-form-item>
            <el-form-item label="地址">
              <el-input v-model="form.address" placeholder="仓库详细地址" />
            </el-form-item>
          </el-form>
          <template #footer>
            <el-button :disabled="savingWarehouse" @click="dialogVisible = false">取消</el-button>
            <el-button type="primary" :loading="savingWarehouse" @click="submitForm">确认</el-button>
          </template>
        </el-dialog>
      </el-tab-pane>

      <!-- 库区管理 Tab -->
      <el-tab-pane label="库区管理" name="zone">
        <el-card>
          <template #header>
            <div class="card-header">
              <div>
                <el-select v-model="zoneWarehouseId" placeholder="选择仓库" @change="fetchZones" style="width: 200px">
                  <el-option v-for="w in warehouses.options" :key="w.id" :label="w.warehouseName" :value="w.id" />
                </el-select>
                <WarehouseOptionsStatus :source="warehouses" />
              </div>
              <el-button type="primary" @click="showZoneAddDialog" :disabled="!zoneWarehouseId">新增库区</el-button>
            </div>
          </template>
          <div v-if="zoneError">
            <span role="alert">{{ zoneError }}</span>
            <el-button link type="primary" @click="fetchZones(zoneWarehouseId)">重试加载库区</el-button>
          </div>
          <el-table v-else :data="zoneTableData" v-loading="zoneLoading" stripe>
            <el-table-column prop="id" label="ID" width="80" />
            <el-table-column prop="zoneName" label="库区名称" width="150" />
            <el-table-column prop="zoneCode" label="库区编码" width="120" />
            <el-table-column prop="zoneTypeText" label="库区类型" width="100" />
            <el-table-column prop="capacity" label="容量" width="100" />
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button size="small" @click="showZoneEditDialog(row)">编辑</el-button>
                <el-button size="small" type="danger" @click="deleteZone(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>

        <!-- 库区新增/编辑弹窗 -->
        <el-dialog v-model="zoneDialogVisible" :title="zoneIsEdit ? '编辑库区' : '新增库区'" width="500px"
          :show-close="!savingZone" :close-on-click-modal="!savingZone" :close-on-press-escape="!savingZone">
          <el-form :model="zoneForm" label-width="100px" :disabled="savingZone">
            <el-form-item label="库区名称" required>
              <el-input v-model="zoneForm.zoneName" placeholder="如 A区" />
            </el-form-item>
            <el-form-item label="库区编码" required>
              <el-input v-model="zoneForm.zoneCode" :disabled="zoneIsEdit" placeholder="如 Z-A-001" />
            </el-form-item>
            <el-form-item label="库区类型">
              <el-select v-model="zoneForm.zoneType" placeholder="请选择">
                <el-option v-for="type in zoneTypes" :key="type.value" :label="type.label" :value="type.value" />
              </el-select>
            </el-form-item>
            <el-form-item label="容量">
              <el-input-number v-model="zoneForm.capacity" :min="0" :max="999999" />
            </el-form-item>
          </el-form>
          <template #footer>
            <el-button :disabled="savingZone" @click="zoneDialogVisible = false">取消</el-button>
            <el-button type="primary" :loading="savingZone" @click="submitZoneForm">确认</el-button>
          </template>
        </el-dialog>
      </el-tab-pane>

      <!-- 库位管理 Tab -->
      <el-tab-pane label="库位管理" name="bin">
        <el-card>
          <template #header>
            <div class="card-header">
              <div>
                <el-select v-model="binWarehouseId" placeholder="选择仓库" @change="refreshBins" style="width: 200px">
                  <el-option v-for="w in warehouses.options" :key="w.id" :label="w.warehouseName" :value="w.id" />
                </el-select>
                <WarehouseOptionsStatus :source="warehouses" />
              </div>
              <el-button type="primary" @click="showBinAddDialog" :disabled="!zoneOptions.length || binLoading">新增库位</el-button>
            </div>
          </template>
          <div v-if="zoneOptionsError">
            <span role="alert">{{ zoneOptionsError }}</span>
            <el-button link type="primary" @click="fetchZones(binWarehouseId)">重试加载库区</el-button>
          </div>
          <div v-if="binError">
            <span role="alert">{{ binError }}</span>
            <el-button link type="primary" @click="fetchBins">重试加载库位</el-button>
          </div>
          <el-table v-else :data="binTableData" v-loading="binLoading" stripe>
            <el-table-column prop="id" label="ID" width="80" />
            <el-table-column prop="binName" label="库位名称" width="150" />
            <el-table-column prop="binCode" label="库位编码" width="120" />
            <el-table-column label="所属库区" width="120">
              <template #default="{ row }">{{ binZoneLabel(row.zoneId) }}</template>
            </el-table-column>
            <el-table-column prop="capacity" label="容量" width="100" />
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button size="small" @click="showBinEditDialog(row)">编辑</el-button>
                <el-button size="small" type="danger" @click="deleteBin(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>

        <!-- 库位新增/编辑弹窗 -->
        <el-dialog v-model="binDialogVisible" :title="binIsEdit ? '编辑库位' : '新增库位'" width="500px"
          :show-close="!savingBin" :close-on-click-modal="!savingBin" :close-on-press-escape="!savingBin">
          <el-form :model="binForm" label-width="100px" :disabled="savingBin">
            <el-form-item label="库位名称" required>
              <el-input v-model="binForm.binName" placeholder="如 A-01-01" />
            </el-form-item>
            <el-form-item label="库位编码" required>
              <el-input v-model="binForm.binCode" :disabled="binIsEdit" placeholder="如 BIN-A-0101" />
            </el-form-item>
            <el-form-item label="所属库区" required>
              <span v-if="binIsEdit">{{ binZoneLabel(binForm.zoneId) }}</span>
              <el-select v-else v-model="binForm.zoneId" placeholder="请选择库区">
                <el-option v-for="z in zoneOptions" :key="z.id" :label="z.zoneName" :value="z.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="容量">
              <el-input-number v-model="binForm.capacity" :min="0" :max="999999" />
            </el-form-item>
          </el-form>
          <template #footer>
            <el-button :disabled="savingBin" @click="binDialogVisible = false">取消</el-button>
            <el-button type="primary" :loading="savingBin" @click="submitBinForm">确认</el-button>
          </template>
        </el-dialog>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import axios from 'axios'
import { useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import { ElMessage, ElMessageBox } from 'element-plus'

// ========== 仓库管理 ==========
const activeTab = ref('warehouse')
const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
const dialogVisible = ref(false)
const isEdit = ref(false)
const savingWarehouse = ref(false)
const warehouses = useWarehouseOptions()
let latestListRequest = 0
const form = ref(warehouseForm())

function warehouseForm(row = {}) {
  return {
    id: row.id, warehouseName: row.warehouseName ?? '', warehouseCode: row.warehouseCode ?? '',
    warehouseType: row.warehouseType ?? null, stockMode: row.stockMode ?? null, merchantId: row.merchantId ?? '',
    contactName: row.contactName ?? '', contactPhone: row.contactPhone ?? '', address: row.address ?? ''
  }
}

function changePage(page) {
  currentPage.value = page
  return fetchData()
}

const fetchData = async () => {
  const requestId = ++latestListRequest
  const requestedPage = currentPage.value
  loading.value = true
  loadError.value = ''
  tableData.value = []
  try {
    const { data } = await axios.get('/api/v1/admin/warehouses', {
      params: { page: requestedPage, size: pageSize.value }
    })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    if (!Array.isArray(data.data?.records)) throw new Error('仓库列表数据格式有误')
    total.value = Number(data.data.total) || 0
    const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (requestedPage > lastPage) {
      await changePage(lastPage)
      return
    }
    tableData.value = data.data.records
  } catch (error) {
    if (requestId !== latestListRequest) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '仓库列表加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

const showAddDialog = () => {
  isEdit.value = false
  form.value = warehouseForm()
  dialogVisible.value = true
}

const showEditDialog = (row) => {
  isEdit.value = true
  form.value = warehouseForm(row)
  dialogVisible.value = true
}

const submitForm = async () => {
  if (savingWarehouse.value) return
  savingWarehouse.value = true
  try {
    const { id, warehouseCode, ...payload } = form.value
    const { data } = isEdit.value
      ? await axios.put(`/api/v1/admin/warehouses/${id}`, payload)
      : await axios.post('/api/v1/admin/warehouses', { warehouseCode, ...payload })
    if (data?.code !== 200) {
      ElMessage.error(data?.message || '仓库保存失败')
      return
    }
    ElMessage.success(isEdit.value ? '编辑成功' : '新增成功')
    dialogVisible.value = false
    fetchData()
    warehouses.reload()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || '仓库保存失败')
  } finally {
    savingWarehouse.value = false
  }
}

const toggleStatus = async (row) => {
  const newStatus = row.status === 1 ? 0 : 1
  try {
    const { data } = await axios.put(`/api/v1/admin/warehouses/${row.id}/status`, null, { params: { status: newStatus } })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success(newStatus === 1 ? '已启用' : '已停用')
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '仓库状态更新失败')
  }
}

const deleteEntry = async (url, name, refresh) => {
  try {
    await ElMessageBox.confirm(`确定删除 ${name}？`, '确认删除', { type: 'warning' })
  } catch { return }

  try {
    const { data } = await axios.delete(url)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已删除')
    refresh()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '删除失败')
  }
}

const deleteWarehouse = (row) => deleteEntry(`/api/v1/admin/warehouses/${row.id}`, row.warehouseName, () => {
  if (String(zoneWarehouseId.value) === String(row.id)) {
    zoneWarehouseId.value = null
    zoneDialogVisible.value = false
    resetZoneTable()
  }
  if (String(binWarehouseId.value) === String(row.id)) {
    binWarehouseId.value = null
    binDialogVisible.value = false
    resetZoneOptions()
    resetBinTable()
  }
  fetchData()
  warehouses.reload()
})

// ========== 库区管理 ==========
const zoneWarehouseId = ref(null)
const zoneLoading = ref(false)
const zoneError = ref('')
const zoneTableData = ref([])
const zoneDialogVisible = ref(false)
const zoneIsEdit = ref(false)
const savingZone = ref(false)
const zoneTypes = [
  { value: 0, label: '存储区' },
  { value: 1, label: '拣货区' },
  { value: 2, label: '退货区' }
]
const zoneForm = ref(newZoneForm())
const zoneOptions = ref([])
const zoneOptionsError = ref('')
let zoneTableRequest = 0
let zoneOptionsRequest = 0

function newZoneForm() {
  return { zoneName: '', zoneCode: '', zoneType: 0, capacity: 0 }
}

function resetZoneTable() {
  zoneError.value = ''
  zoneTableData.value = []
  zoneLoading.value = Boolean(zoneWarehouseId.value)
  return ++zoneTableRequest
}

function resetZoneOptions() {
  zoneOptionsError.value = ''
  zoneOptions.value = []
  return ++zoneOptionsRequest
}

const fetchZones = async (warehouseId) => {
  // 两个页签可选择不同仓库，同仓共享响应，切换时各自淘汰旧请求。
  const tableId = zoneWarehouseId.value === warehouseId ? resetZoneTable() : null
  const optionsId = binWarehouseId.value === warehouseId ? resetZoneOptions() : null
  if (!warehouseId || (tableId === null && optionsId === null)) return
  try {
    const { data } = await axios.get(`/api/v1/admin/warehouses/${warehouseId}/zones`)
    if (data?.code !== 200) throw new Error(data?.message)
    if (!Array.isArray(data.data)) throw new Error('库区列表数据格式有误')
    if (tableId === zoneTableRequest) zoneTableData.value = data.data
    if (optionsId === zoneOptionsRequest) zoneOptions.value = data.data
  } catch (error) {
    const message = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '库区加载失败'
    if (tableId === zoneTableRequest) zoneError.value = message
    if (optionsId === zoneOptionsRequest) zoneOptionsError.value = message
  } finally {
    if (tableId === zoneTableRequest) zoneLoading.value = false
  }
}

const showZoneAddDialog = () => {
  zoneIsEdit.value = false
  zoneForm.value = newZoneForm()
  zoneDialogVisible.value = true
}

const showZoneEditDialog = ({ id, zoneName, zoneCode, zoneType, capacity }) => {
  zoneIsEdit.value = true
  zoneForm.value = { id, zoneName, zoneCode, zoneType, capacity }
  zoneDialogVisible.value = true
}

const submitZoneForm = async () => {
  if (savingZone.value) return
  const { id, zoneType, capacity } = zoneForm.value
  const zoneName = zoneForm.value.zoneName?.trim()
  if (!zoneName) return ElMessage.warning('请输入库区名称')
  const zoneCode = zoneIsEdit.value ? undefined : zoneForm.value.zoneCode.trim()
  if (!zoneIsEdit.value && !zoneCode) return ElMessage.warning('请输入库区编码')
  savingZone.value = true
  try {
    const warehouseId = zoneWarehouseId.value
    const url = `/api/v1/admin/warehouses/${warehouseId}/zones`
    const payload = { zoneName, capacity }
    // 历史记录可能含未定义的编码，省略该字段让服务端保留原值。
    if (zoneTypes.some(type => type.value === zoneType)) payload.zoneType = zoneType
    const { data } = zoneIsEdit.value
      ? await axios.put(`${url}/${id}`, payload)
      : await axios.post(url, { zoneCode, ...payload })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success(zoneIsEdit.value ? '编辑成功' : '新增成功')
    zoneDialogVisible.value = false
    fetchZones(warehouseId)
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '库区保存失败')
  } finally {
    savingZone.value = false
  }
}

const deleteZone = (row) => {
  const warehouseId = zoneWarehouseId.value
  return deleteEntry(`/api/v1/admin/warehouses/${warehouseId}/zones/${row.id}`, row.zoneName, () => fetchZones(warehouseId))
}

// ========== 库位管理 ==========
const binWarehouseId = ref(null)
const binLoading = ref(false)
const binError = ref('')
const binTableData = ref([])
const binDialogVisible = ref(false)
const binIsEdit = ref(false)
const savingBin = ref(false)
let binRequest = 0
const binForm = reactive({
  id: null, binName: '', binCode: '', zoneId: null, capacity: 0
})

function binZoneLabel(zoneId) {
  if (zoneId == null) return '—'
  return zoneOptions.value.find(zone => String(zone.id) === String(zoneId))?.zoneName || String(zoneId)
}

function resetBinTable() {
  binError.value = ''
  binTableData.value = []
  binLoading.value = Boolean(binWarehouseId.value)
  return ++binRequest
}

function refreshBins() {
  fetchZones(binWarehouseId.value)
  fetchBins()
}

const fetchBins = async () => {
  const warehouseId = binWarehouseId.value
  const requestId = resetBinTable()
  if (!warehouseId) return
  try {
    const { data } = await axios.get(`/api/v1/admin/warehouses/${warehouseId}/bins`)
    if (requestId !== binRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    if (!Array.isArray(data.data)) throw new Error('库位列表数据格式有误')
    binTableData.value = data.data
  } catch (error) {
    if (requestId === binRequest) {
      binError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '库位加载失败'
    }
  } finally {
    if (requestId === binRequest) binLoading.value = false
  }
}

const showBinAddDialog = () => {
  binIsEdit.value = false
  Object.assign(binForm, { id: null, binName: '', binCode: '', zoneId: null, capacity: 0 })
  binDialogVisible.value = true
}

const showBinEditDialog = (row) => {
  binIsEdit.value = true
  Object.assign(binForm, { ...row })
  binDialogVisible.value = true
}

const submitBinForm = async () => {
  if (savingBin.value) return
  const { id, capacity, zoneId } = binForm
  const binName = binForm.binName?.trim()
  if (!binName) return ElMessage.warning('请输入库位名称')
  const binCode = binIsEdit.value ? undefined : binForm.binCode.trim()
  if (!binIsEdit.value && !binCode) return ElMessage.warning('请输入库位编码')
  if (!binIsEdit.value && (!zoneId || !zoneOptions.value.some(zone => zone.id === zoneId))) {
    return ElMessage.warning('请选择库区')
  }
  savingBin.value = true
  try {
    const url = `/api/v1/admin/warehouses/${binWarehouseId.value}/bins`
    const { data } = binIsEdit.value
      ? await axios.put(`${url}/${id}`, { binName, capacity })
      : await axios.post(url, { binName, capacity, binCode, zoneId })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success(binIsEdit.value ? '编辑成功' : '新增成功')
    binDialogVisible.value = false
    refreshBins()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '库位保存失败')
  } finally {
    savingBin.value = false
  }
}

const deleteBin = (row) => deleteEntry(`/api/v1/admin/warehouses/${binWarehouseId.value}/bins/${row.id}`, row.binName, refreshBins)

onMounted(fetchData)
</script>

<style scoped>
.card-header { display: flex; justify-content: space-between; align-items: center; }
</style>
