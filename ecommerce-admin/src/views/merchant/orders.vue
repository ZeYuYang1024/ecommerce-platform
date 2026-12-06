<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">订单管理</span>
        <p class="page-desc">查看您店铺商品的订单</p>
      </div>
      <div class="toolbar-right">
        <AfterSalesDialog merchant @reviewed="fetchData" />
        <el-select v-model="statusFilter" placeholder="状态" style="width:140px" clearable @change="handleFilterChange">
          <el-option v-for="status in [0, 1, 2, 3, 4, 5]" :key="status" :label="formatOrderStatus(status)" :value="status" />
        </el-select>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" :empty-text="loading ? '加载中…' : '暂无数据'" size="small">
        <el-table-column label="订单号" width="200">
          <template #default="{ row }"><span class="font-mono" style="font-size:12px">{{ row.orderNo }}</span></template>
        </el-table-column>
        <el-table-column label="金额" width="120" align="right">
          <template #default="{ row }"><span class="amount-text" v-if="row.merchantManaged">¥{{ row.totalAmount }}</span>
            <span v-else>本店商品 ¥{{ row.originalAmount }} · 平台结算</span></template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag v-if="String(row.status).trim() === '1' && row.fulfillmentStatus === 'PENDING_OUTBOUND'" type="warning" size="small">待出库</el-tag>
            <el-tag v-else-if="row.compensationRefundPending" type="warning" size="small">退款中</el-tag>
            <el-tag v-else :type="statusType(row.status)" size="small">{{ formatOrderStatus(row.status, row.statusText) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="收货人" width="140">
          <template #default="{ row }"><span style="font-size:13px">{{ row.receiverName }}</span></template>
        </el-table-column>
        <el-table-column label="时间" width="180">
          <template #default="{ row }"><span class="time-text">{{ formatDateTime(row.createdAt) }}</span></template>
        </el-table-column>

      </el-table>

      <div v-show="!loading && !loadError" class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          :disabled="loading || !!loadError"
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleSizeChange"
          @current-change="fetchData"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import axios from 'axios'
import AfterSalesDialog from '@/components/AfterSalesDialog.vue'
import { formatDateTime } from '@/utils/dateTime'
import { formatOrderStatus } from '../../../../frontend-shared/orderStatus.mjs'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const statusFilter = ref(null)
const page = ref(1)
const size = ref(10)
const total = ref(0)
let latestListRequest = 0

function handleSizeChange() {
  page.value = 1
  fetchData()
}

function handleFilterChange() {
  page.value = 1
  fetchData()
}

function statusType(s) { const m = {0:'warning',1:'success',2:'',3:'info',4:'danger'}; return m[s]||'info' }

async function fetchData() {
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  tableData.value = []
  try {
    const params = { page: page.value, size: size.value }
    if (statusFilter.value !== null && statusFilter.value !== '') params.status = statusFilter.value
    const { data } = await axios.get('/api/v1/admin/merchant/orders', { params })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total) || tableData.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '订单加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

onMounted(fetchData)
onUnmounted(() => { latestListRequest++ })
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.toolbar-right { display: flex; gap: 12px; align-items: center; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
.amount-text { font-weight: 700; color: var(--text-primary); }
.time-text { font-size: 12px; color: var(--text-secondary); white-space: nowrap; display: inline-block; }
.table-card :deep(.el-table .cell) { line-height: 1.5; }
</style>
