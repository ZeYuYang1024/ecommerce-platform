<template>
  <div class="shipping-page">
    <el-card>
      <template #header><span>发货单管理</span></template>
      <el-form :inline="true" :model="query" @submit.prevent="search">
        <el-form-item label="订单号">
          <el-input v-model="query.orderNo" placeholder="订单号" clearable />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="query.shippingStatus" placeholder="全部" clearable>
            <el-option label="待出库" :value="0" />
            <el-option label="已交运" :value="1" />
            <el-option label="运输中" :value="2" />
            <el-option label="派送中" :value="3" />
            <el-option label="已签收" :value="4" />
            <el-option label="异常" :value="5" />
            <el-option label="已退回" :value="6" />
            <el-option label="已取消" :value="7" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit">查询</el-button>
        </el-form-item>
      </el-form>

      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" stripe>
        <el-table-column prop="shippingNo" label="发货单号" width="180" />
        <el-table-column prop="orderNo" label="订单号" width="180" />
        <el-table-column prop="providerName" label="物流公司" width="120" />
        <el-table-column prop="trackingNo" label="运单号" width="180" />
        <el-table-column prop="shippingStatusText" label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.shippingStatus)">{{ row.shippingStatusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="lastTraceDesc" label="最新轨迹" min-width="200" show-overflow-tooltip />
        <el-table-column prop="outboundError" label="仓配异常" min-width="165" show-overflow-tooltip />
        <el-table-column prop="createdAt" label="创建时间" width="160" />
        <el-table-column label="操作" width="180">
          <template #default="{ row }">
            <el-button size="small" @click="$router.push({ name: 'LogisticsShippingDetail', params: { id: row.id } })">详情</el-button>
            <el-button v-if="row.shippingStatus === 0 && row.warehouseId && row.outboundState !== 'CANCELLING'"
              size="small" type="danger" @click="cancelOutbound(row)">取消出库</el-button>
            <span v-if="row.outboundState === 'CANCELLING' || row.outboundState === 'RELEASING_CLAIM'">处理中</span>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
const query = reactive({ orderNo: '', shippingStatus: null })
let submittedFilters = { ...query }

let listRequestVersion = 0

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
  const requestedPage = currentPage.value
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/logistics/shipping', {
      params: { page: requestedPage, size: pageSize.value, ...submittedFilters }
    })
    if (version !== listRequestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '发货单加载失败')
    total.value = Number(data.data.total) || 0
    const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (requestedPage > lastPage) {
      tableData.value = []
      if (total.value > 0) return changePage(lastPage)
      currentPage.value = lastPage
    } else {
      tableData.value = data.data.records || []
    }
  } catch (error) {
    if (version !== listRequestVersion) return
    tableData.value = []
    total.value = 0
    loadError.value = error.response?.status === 403
      ? '当前账号没有查看发货单的权限'
      : error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '发货单加载失败'
  } finally {
    if (version === listRequestVersion) loading.value = false
  }
}

const cancelOutbound = async row => {
  try {
    await ElMessageBox.confirm('取消尚未出库的发货单并释放库存占用？', '取消出库')
  } catch { return }
  try {
    const { data } = await axios.post(`/api/v1/admin/logistics/shipping/${row.id}/cancel-outbound`)
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('已提交取消请求')
    await fetchData()
  } catch (error) {
    ElMessage.error(error.message || '取消出库失败')
  }
}

const statusTagType = (status) => {
  return [0, 1].includes(status) ? 'warning' : [2, 3].includes(status) ? 'primary' : status === 4 ? 'success' : 'danger'
}

onMounted(fetchData)
</script>
