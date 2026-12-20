<template>
  <div class="outbound-page">
    <el-card>
      <template #header><span>出库单管理</span></template>
      <el-form :inline="true" :model="query" @submit.prevent="search">
        <el-form-item label="仓库">
          <el-select v-model="query.warehouseId" placeholder="全部" clearable>
            <el-option v-for="w in warehouses.options" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="query.status" placeholder="全部" clearable>
            <el-option label="待拣货" :value="0" />
            <el-option label="拣货中" :value="1" />
            <el-option label="已出库" :value="2" />
            <el-option label="已送达" :value="3" />
            <el-option label="已取消" :value="4" />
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
        <el-table-column type="expand">
          <template #default="{ row }">
            <el-table :data="row.items || []" size="small">
              <el-table-column prop="skuId" label="SKU" width="180" />
              <el-table-column prop="quantity" label="出库数量" width="100" />
              <el-table-column label="库位分配">
                <template #default="{ row: item }">
                  <span v-if="item.allocations?.length">
                    {{ item.allocations.map(a => `${a.binId ?? '未分库位'} × ${a.quantity}`).join('、') }}
                  </span>
                  <span v-else>—</span>
                </template>
              </el-table-column>
            </el-table>
          </template>
        </el-table-column>
        <el-table-column prop="outboundNo" label="出库单号" width="180" />
        <el-table-column label="仓库" width="150">
          <template #default="{ row }">
            {{ warehouses.options.find(warehouse => String(warehouse.id) === String(row.warehouseId))?.warehouseName || row.warehouseId }}
          </template>
        </el-table-column>
        <el-table-column prop="outboundTypeText" label="出库类型" width="100" />
        <el-table-column prop="shippingId" label="发货单ID" width="100" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="outboundStatusTag(row.status)">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" width="160" />
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 0" size="small" type="warning"
              :loading="actions.isPending(row.id)" :disabled="actions.isPending(row.id)" @click="startPick(row)">开始拣货</el-button>
            <el-button v-if="row.status === 1" size="small" type="success"
              :loading="actions.isPending(row.id)" :disabled="actions.isPending(row.id)" @click="confirmShip(row)">确认发货</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="!loadError && total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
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
const query = reactive({ warehouseId: null, status: null })
const filters = ref({ ...query })
let requestVersion = 0

const outboundStatusTag = (status) => {
  return status === 0 ? 'warning' : status === 1 ? 'primary' : status === 2 ? 'success' : 'info'
}

async function fetchData({ background = false } = {}) {
  const version = ++requestVersion
  const requestedPage = currentPage.value
  if (!background) loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/warehouse/outbounds', {
      params: { page: requestedPage, size: pageSize.value, ...filters.value }
    })
    if (version !== requestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '出库单查询失败')
    total.value = Number(data.data.total) || 0
    const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (requestedPage > lastPage) {
      tableData.value = []
      return changePage(lastPage)
    }
    tableData.value = data.data.records || []
  } catch (error) {
    if (version !== requestVersion) return
    tableData.value = []
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '出库单查询失败'
  } finally {
    if (version === requestVersion) {
      loading.value = false
      actions.finishRefresh()
    }
  }
}

function search() {
  filters.value = { ...query }
  currentPage.value = 1
  return fetchData()
}

function changePage(page) {
  if (page === currentPage.value) return
  currentPage.value = page
  return fetchData()
}

const updateOutbound = (row, action, title) => actions.run(row.id, async () => {
  try {
    await ElMessageBox.confirm(`确认出库单 ${row.outboundNo} 执行「${title}」？`, title, { type: 'warning' })
  } catch { return }
  try {
    const { data } = await axios.put(`/api/v1/admin/warehouse/outbounds/${row.id}/${action}`)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('操作成功')
    return true
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '出库操作失败')
  }
})

const startPick = row => updateOutbound(row, 'pick', '开始拣货')
const confirmShip = row => updateOutbound(row, 'ship', '确认发货')

onMounted(fetchData)
</script>
