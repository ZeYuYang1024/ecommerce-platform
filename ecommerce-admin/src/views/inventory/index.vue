<template>
  <div>
    <div class="page-header">
      <h1 class="section-label">库存管理</h1>
      <p class="page-desc">{{ pageDesc }}</p>
    </div>

    <div class="toolbar">
      <div class="toolbar-left">
        <div>
          <el-input v-model="skuIdFilter" placeholder="SKU ID" inputmode="numeric" style="width:200px" size="large"
            clearable :aria-invalid="Boolean(skuError)" :aria-describedby="skuError ? 'sku-id-error' : undefined"
            @update:model-value="skuError = ''" @keyup.enter="search" />
          <div v-if="skuError" id="sku-id-error" role="alert" class="sku-error">{{ skuError }}</div>
        </div>
        <el-select v-model="stockStatus" placeholder="库存状态" style="width:160px" size="large" clearable @change="search">
          <el-option label="缺货" :value="0" />
          <el-option label="低库存" :value="1" />
          <el-option label="有货" :value="2" />
        </el-select>
      </div>
      <div class="toolbar-right">
        <el-button size="large" @click="search" :loading="loading">
          <el-icon style="margin-right:6px"><Search /></el-icon> 查询
        </el-button>
      </div>
    </div>

    <el-card v-if="!invalidSkuQuery" shadow="never" class="table-card">
      <el-table :data="tableData" v-loading="loading">
        <el-table-column label="SKU ID" width="200">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.skuId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="SKU 名称" min-width="160">
          <template #default="{ row }">
            <span v-if="row.skuName">{{ row.skuName }}</span>
            <span v-else class="text-muted">--</span>
          </template>
        </el-table-column>
        <el-table-column label="所属商品" min-width="160">
          <template #default="{ row }">
            <span v-if="row.spuName">{{ row.spuName }}</span>
            <span v-else class="text-muted">--</span>
          </template>
        </el-table-column>
        <el-table-column label="价格" width="120" align="center">
          <template #default="{ row }">
            <span v-if="row.price !== null && row.price !== undefined" class="font-mono">¥{{ row.price }}</span>
            <span v-else class="text-muted">--</span>
          </template>
        </el-table-column>
        <el-table-column label="总库存" width="100" align="center">
          <template #default="{ row }">
            <span class="font-mono stock-num">{{ row.totalStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="已锁定" width="100" align="center">
          <template #default="{ row }">
            <span class="font-mono stock-num locked">{{ row.lockedStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="可售" width="100" align="center">
          <template #default="{ row }">
            <span class="font-mono stock-num" :class="{ available: row.availableStock > 0, zero: row.availableStock === 0 }">{{ row.availableStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" align="center" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" :disabled="loading" @click="openUpdate(row)">更新库存</el-button>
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
          :current-page="criteria.page"
          :page-size="criteria.size"
          :page-sizes="pageSizes"
          :total="total"
          :disabled="loading"
          layout="total, sizes, prev, pager, next, jumper"
          @update:page-size="changePageSize"
          @update:current-page="changePage"
        />
      </div>
    </el-card>

    <el-dialog v-model="updateVisible" title="更新库存" width="440px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <div class="update-info">
        <div class="update-row"><span class="update-label">SKU ID</span><span class="font-mono">{{ updateForm.skuId }}</span></div>
        <div class="update-row" v-if="updateForm.skuName"><span class="update-label">SKU 名称</span><span>{{ updateForm.skuName }}</span></div>
        <div class="update-row"><span class="update-label">当前总库存</span><span class="font-mono">{{ updateForm.totalStock }}</span></div>
      </div>
      <div style="margin-top:20px">
        <label for="new-stock" class="update-label" style="margin-bottom:8px;display:block">新总库存</label>
        <el-input id="new-stock" v-model="newStock" inputmode="numeric" size="large" :disabled="saving" style="width:100%" />
      </div>
      <template #footer>
        <el-button :disabled="saving" @click="updateVisible = false">取消</el-button>
        <el-button type="primary" @click="doUpdate" :loading="saving">确认更新</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import { isPositiveLongId } from '@/utils/ids'

const route = useRoute()
const router = useRouter()
const isMerchantView = computed(() => route.path.startsWith('/merchant/inventory'))
const pageDesc = computed(() => (isMerchantView.value
  ? '查询并维护本店商品 SKU 库存'
  : '查询和管理全量商品 SKU 库存'))
const inventoryUrl = computed(() => isMerchantView.value
  ? '/api/v1/admin/merchant/inventory'
  : '/api/v1/admin/inventory')
const emptyDescription = computed(() => (isMerchantView.value
  ? '暂无本店库存记录，可先创建商品或补充 SKU'
  : '暂无库存记录'))

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const total = ref(0)
const pageSizes = [10, 20, 50, 100]
const skuIdFilter = ref('')
const skuError = ref('')
const invalidSkuMessage = '请输入有效的 SKU ID'
const stockStatus = ref(null)
const criteria = computed(() => {
  const skuId = queryValue(route.query.skuId)
  const status = queryValue(route.query.stockStatus)
  const size = positiveQueryInt(route.query.size)
  return {
    skuId: skuId || undefined,
    stockStatus: ['0', '1', '2'].includes(status) ? Number(status) : undefined,
    page: positiveQueryInt(route.query.page) ?? 1,
    size: pageSizes.includes(size) ? size : pageSizes[0]
  }
})
const invalidSkuQuery = computed(() => !!criteria.value.skuId && !isPositiveLongId(criteria.value.skuId))
let latestInventoryRequest = 0

const updateVisible = ref(false)
const updateForm = ref({})
const newStock = ref('')
const saving = ref(false)

function queryValue(value) {
  const first = Array.isArray(value) ? value[0] : value
  return first?.trim() ?? ''
}

function positiveQueryInt(value) {
  const text = queryValue(value)
  if (!/^\d+$/.test(text)) return
  const number = Number(text)
  if (number > 0 && number <= 2_147_483_647) return number
}

function inventoryLocation({ skuId, stockStatus, page, size }) {
  return {
    query: {
      ...route.query,
      skuId,
      stockStatus,
      page: page === 1 ? undefined : page,
      size: size === pageSizes[0] ? undefined : size
    }
  }
}

function changePageSize(size) {
  return router.push(inventoryLocation({ ...criteria.value, page: 1, size }))
}

function changePage(page) {
  if (loading.value || total.value === 0 || page === criteria.value.page) return
  return router.push(inventoryLocation({ ...criteria.value, page }))
}

async function fetchData() {
  const requestId = ++latestInventoryRequest
  const requestedRoute = route.name
  const params = criteria.value
  loadError.value = ''
  if (invalidSkuQuery.value) {
    loading.value = false
    tableData.value = []
    total.value = 0
    return
  }
  loading.value = true
  try {
    const { data } = await axios.get(inventoryUrl.value, { params })
    if (requestId !== latestInventoryRequest || requestedRoute !== route.name) return
    if (data?.code !== 200) throw new Error(data?.message)
    const records = data.data?.records
    if (!Array.isArray(records)) throw new Error('库存加载失败')
    const recordTotal = Number(data.data?.total ?? records.length)
    const lastPage = Math.max(1, Math.ceil(recordTotal / params.size))
    if (params.page > lastPage) {
      await router.replace(inventoryLocation({ ...params, page: lastPage }))
      return
    }
    tableData.value = records
    total.value = recordTotal
  } catch (error) {
    if (requestId !== latestInventoryRequest || requestedRoute !== route.name) return
    tableData.value = []
    total.value = 0
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '库存加载失败'
  } finally {
    if (requestId === latestInventoryRequest) loading.value = false
  }
}

function search() {
  const skuId = skuIdFilter.value.trim()
  if (skuId && !isPositiveLongId(skuId)) {
    skuError.value = invalidSkuMessage
    return
  }
  skuError.value = ''
  const location = inventoryLocation({
    skuId: skuId || undefined,
    stockStatus: [0, 1, 2].includes(stockStatus.value) ? stockStatus.value : undefined,
    page: 1,
    size: criteria.value.size
  })
  if (router.resolve(location).fullPath === route.fullPath) return fetchData()
  return router.push(location)
}

function openUpdate(row) {
  if (loading.value || !tableData.value.includes(row)) return
  updateForm.value = { ...row }
  newStock.value = String(row.totalStock ?? '')
  updateVisible.value = true
}

async function doUpdate() {
  if (saving.value) return
  const input = newStock.value.trim()
  const totalStock = Number(input)
  if (!/^\d+$/.test(input) || totalStock > 2_147_483_647) {
    ElMessage.warning('新总库存必须为 0 到 2147483647 的整数')
    return
  }
  saving.value = true
  try {
    const { data } = await axios.post(`${inventoryUrl.value}/${updateForm.value.skuId}`, { totalStock })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success('库存更新成功')
    updateVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '库存更新失败')
  } finally { saving.value = false }
}

watch([() => route.name, () => route.query], ([name]) => {
  if (name !== 'Inventory' && name !== 'MerchantInventory') return
  skuIdFilter.value = criteria.value.skuId ?? ''
  skuError.value = invalidSkuQuery.value ? invalidSkuMessage : ''
  stockStatus.value = criteria.value.stockStatus ?? null
  void fetchData()
}, { immediate: true })
</script>

<style scoped>
.page-header {
  margin-bottom: 24px;
}
.page-desc {
  font-size: 14px;
  color: var(--text-muted);
  margin-top: 4px;
}

.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}
.toolbar-left { display: flex; align-items: flex-start; gap: 12px; }
.sku-error { font-size: 12px; color: var(--el-color-danger); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }

.id-text { font-size: 12px; color: var(--text-muted); }
.text-muted { color: var(--text-muted); }
.stock-num { font-weight: 700; }
.stock-num.locked { color: var(--accent); }
.stock-num.available { color: var(--green); }
.stock-num.zero { color: var(--text-muted); }

.update-info {
  background: var(--bg-surface);
  border-radius: var(--radius);
  padding: 16px 20px;
}
.update-row {
  display: flex;
  padding: 6px 0;
}
.update-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-secondary);
  width: 90px;
  flex-shrink: 0;
}

.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}
</style>
