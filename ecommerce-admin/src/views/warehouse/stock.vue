<template>
  <div class="stock-page">
    <el-card>
      <template #header><span>库存查询</span></template>
      <el-form :inline="true" :model="query" @submit.prevent="fetchData">
        <el-form-item label="仓库" required>
          <el-select v-model="query.warehouseId" placeholder="请选择仓库" clearable>
            <el-option v-for="w in warehouses.options" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU ID" required>
          <el-input v-model="query.skuId" placeholder="SKU ID" clearable />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit" :loading="loading">查询</el-button>
        </el-form-item>
      </el-form>
      <WarehouseOptionsStatus :source="warehouses" />

      <el-table :data="tableData" :empty-text="emptyText" v-loading="loading" stripe :row-class-name="tableRowClassName">
        <el-table-column prop="warehouseId" label="仓库ID" min-width="180" />
        <el-table-column prop="skuId" label="SKU ID" min-width="180" />
        <el-table-column prop="binId" label="库位ID" min-width="180" />
        <el-table-column prop="quantity" label="库存数量" width="100" />
        <el-table-column prop="lockedQty" label="锁定数量" width="100" />
        <el-table-column prop="availableQty" label="可用数量" width="100" />
        <el-table-column prop="safetyStock" label="安全库存" width="100" />
        <el-table-column label="库存状态" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.availableQty <= row.safetyStock" type="danger">库存不足</el-tag>
            <el-tag v-else type="success">库存正常</el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive } from 'vue'
import axios from 'axios'
import { useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import { ElMessage } from 'element-plus'
import { isPositiveLongId } from '@/utils/ids'

const loading = ref(false)
const tableData = ref([])
const emptyText = ref('请选择仓库并输入 SKU ID')
const warehouses = useWarehouseOptions()
const query = reactive({ warehouseId: null, skuId: '' })

const fetchData = async () => {
  if (loading.value) return
  const { warehouseId } = query
  const skuId = query.skuId.trim()
  if (!warehouseId || !isPositiveLongId(skuId)) {
    ElMessage.warning('请选择仓库并输入有效的 SKU ID')
    return
  }
  loading.value = true
  tableData.value = []
  try {
    const { data } = await axios.get('/api/v1/admin/warehouse/stock', {
      params: { warehouseId, skuId }
    })
    if (data.code !== 200 || !Array.isArray(data.data)) throw new Error(data.message || '库存查询失败')
    tableData.value = data.data
    emptyText.value = '未查询到实物库存'
  } catch (error) {
    emptyText.value = '库存查询失败'
    ElMessage.error(error.response?.data?.message || error.message || emptyText.value)
  } finally { loading.value = false }
}

const tableRowClassName = ({ row }) => {
  if (row.availableQty != null && row.safetyStock != null && row.availableQty <= row.safetyStock) {
    return 'low-stock-row'
  }
  return ''
}
</script>

<style scoped>
:deep(.low-stock-row) {
  background-color: #fef0f0 !important;
}
</style>
