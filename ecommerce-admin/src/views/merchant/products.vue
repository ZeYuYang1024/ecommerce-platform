<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">商品管理</span>
        <p class="page-desc">管理您店铺的商品</p>
      </div>
      <el-button type="primary" @click="$router.push('/merchant/products/create')">
        <el-icon style="margin-right:6px"><Plus /></el-icon> 新增商品
      </el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="listFailure" class="list-error">
        <span role="alert">{{ listFailure.message }}</span>
        <el-button type="primary" link @click="fetchData(listFailure.params)">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading">
        <el-table-column prop="id" label="ID" width="180">
          <template #default="{ row }"><span class="font-mono id-text">{{ row.id }}</span></template>
        </el-table-column>
        <el-table-column prop="name" label="商品名称" min-width="200" />
        <el-table-column label="价格" width="140">
          <template #default="{ row }">
            <span class="price-text">¥{{ row.minPrice != null && row.minPrice !== '' ? row.minPrice : '--' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-switch :model-value="row.status === 1" :loading="updating.has(row.id)" @change="toggleStatus(row)" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" align="center">
          <template #default="{ row }">
            <el-button size="small" @click="$router.push(`/merchant/products/${row.id}/edit`)">编辑</el-button>
          </template>
        </el-table-column>

      </el-table>

      <div class="pagination-row">
        <el-pagination
          :current-page="page"
          :page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @update:page-size="handleSizeChange"
          @update:current-page="changePage"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import axios from 'axios'

const loading = ref(false)
const tableData = ref([])
const listFailure = ref(null)
const page = ref(1)
const size = ref(10)
const total = ref(0)
const updating = reactive(new Set())
let latestListRequest = 0

function handleSizeChange(nextSize) {
  if (size.value === nextSize) return
  size.value = nextSize
  page.value = 1
  fetchData()
}

function changePage(nextPage) {
  if (page.value === nextPage) return
  page.value = nextPage
  fetchData()
}

async function fetchData(params = { page: page.value, size: size.value }) {
  const requestId = ++latestListRequest
  loading.value = true
  listFailure.value = null
  tableData.value = []
  try {
    const { data } = await axios.get('/api/v1/admin/merchant/products', { params })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total) || tableData.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    const message = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '商品加载失败'
    listFailure.value = { params, message }
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

async function toggleStatus(row) {
  if (updating.has(row.id)) return
  const newStatus = row.status === 1 ? 0 : 1
  updating.add(row.id)
  try {
    const { data } = await axios.put(`/api/v1/admin/merchant/products/${row.id}/status`, { status: newStatus })
    if (data?.code !== 200) throw new Error(data?.message || '商品状态更新失败')
    // 翻页请求可能读取了写入前的状态，重新请求当前页并淘汰旧响应。
    if (loading.value) {
      await fetchData()
      return
    }
    const current = tableData.value.find(item => item.id === row.id)
    if (current) current.status = newStatus
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '商品状态更新失败')
  } finally {
    updating.delete(row.id)
  }
}

onMounted(fetchData)
onUnmounted(() => {
  latestListRequest++
  loading.value = false
})
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }
.list-error { display: flex; align-items: center; gap: 12px; color: var(--el-color-danger); }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
.id-text { font-size: 12px; color: var(--text-muted); }
.price-text { font-weight: 700; color: var(--text-primary); }
</style>
