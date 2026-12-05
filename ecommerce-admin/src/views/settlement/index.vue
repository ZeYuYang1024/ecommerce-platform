<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">日终结算</span>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <div v-if="!isMerchantView" class="toolbar-right">
        <el-date-picker v-model="settlementDate" type="date" value-format="YYYY-MM-DD"
          :disabled-date="date => date >= today" placeholder="默认结算昨日" />
        <el-button type="primary" @click="generateSettlement" :loading="generating">核算已结束日期</el-button>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" :loading="loading" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" size="small">
        <el-table-column label="结算日期" width="140">
          <template #default="{ row }">
            <span class="font-mono time-text" style="font-weight: 600">{{ formatDateTime(row.settlementDate) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="支付笔数" width="100" align="center">
          <template #default="{ row }">
            <span class="stat-num">{{ row.totalPaymentCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="支付总额" width="140" align="right">
          <template #default="{ row }">
            <span class="amount-text">¥{{ row.totalPaymentAmount || '0.00' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="退款笔数" width="100" align="center">
          <template #default="{ row }">
            <span class="stat-num">{{ row.totalRefundCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="退款总额" width="140" align="right">
          <template #default="{ row }">
            <span class="amount-text" style="color: var(--red)">¥{{ row.totalRefundAmount || '0.00' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="净收入" width="140" align="right">
          <template #default="{ row }">
            <span class="net-amount" :class="netClass(row.netAmount)">¥{{ row.netAmount || '0.00' }}</span>
            <div v-if="row.adjustmentCount">封账 ¥{{ row.baseNetAmount }}，已调整 {{ row.adjustmentCount }} 次</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'warning'" size="small">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :description="emptyDescription" />
        </template>
      </el-table>

      <div v-show="!loadError" class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          :page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @update:page-size="handleSizeChange"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElDatePicker, ElMessage } from 'element-plus'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'

const route = useRoute()
const loading = ref(false)
const loadError = ref('')
const generating = ref(false)
const settlementDate = ref(null)
const today = new Date()
today.setHours(0, 0, 0, 0)
const tableData = ref([])
const page = ref(1)
const size = ref(10)
const total = ref(0)

const isMerchantView = computed(() => route.path.startsWith('/merchant/settlement'))
const listUrl = computed(() => (isMerchantView.value ? '/api/v1/admin/merchant/settlement' : '/api/v1/admin/settlements'))
const pageDesc = computed(() => (isMerchantView.value ? '查看本店支付与退款汇总' : '按日汇总支付与退款数据'))
const emptyDescription = computed(() => (isMerchantView.value ? '暂无本店结算记录' : '暂无结算记录'))

let listRequestVersion = 0

function handleSizeChange(pageSize) {
  size.value = pageSize
  page.value = 1
}

function netClass(val) {
  if (!val || val === '0.00') return ''
  return `${val}`.startsWith('-') ? 'negative' : 'positive'
}

async function fetchData() {
  const version = ++listRequestVersion
  loading.value = true
  try {
    const { data } = await axios.get(listUrl.value, {
      params: { page: page.value, size: size.value }
    })
    if (version !== listRequestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '结算记录加载失败')
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total) || tableData.value.length
    loadError.value = ''
  } catch (error) {
    if (version !== listRequestVersion) return
    tableData.value = []
    loadError.value = error.response?.status === 403
      ? '当前账号没有查看结算记录的权限'
      : error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '结算记录加载失败'
  } finally {
    if (version === listRequestVersion) loading.value = false
  }
}

async function generateSettlement() {
  generating.value = true
  try {
    const { data } = await axios.post('/api/v1/admin/settlements', null, {
      params: { date: settlementDate.value || undefined }
    })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('结算已核算')
    fetchData()
  } catch (error) {
    ElMessage.error(error.message || '结算失败')
  } finally {
    generating.value = false
  }
}

watch([listUrl, page, size], fetchData, { immediate: true })
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}

.page-desc {
  font-size: 13.5px;
  color: var(--text-muted);
  margin-top: 4px;
}

.table-card {
  border-radius: var(--radius-lg);
}

.stat-num {
  font-weight: 700;
  font-size: 15px;
  font-family: var(--font-mono);
}

.amount-text {
  font-weight: 700;
  font-family: var(--font-mono);
  font-size: 14px;
  color: var(--text-primary);
}

.net-amount {
  font-weight: 800;
  font-size: 16px;
  font-family: var(--font-mono);
}

.net-amount.positive {
  color: var(--green);
}

.net-amount.negative {
  color: var(--red);
}

.time-text {
  white-space: nowrap;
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
