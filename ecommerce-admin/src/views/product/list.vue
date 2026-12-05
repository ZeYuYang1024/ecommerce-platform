<template>
  <div>
    <div class="toolbar">
      <div class="toolbar-left">
        <el-input v-model="keyword" placeholder="搜索商品..." style="width:300px" clearable @clear="search" @keyup.enter="search">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="status" placeholder="状态" style="width:140px" clearable @change="search">
          <el-option label="上架" :value="1" />
          <el-option label="下架" :value="0" />
        </el-select>
      </div>
      <el-button type="primary" @click="$router.push('/products/create')">
        <el-icon style="margin-right:6px"><Plus /></el-icon> 新增商品
      </el-button>
    </div>

    <el-card class="table-card" shadow="never">
      <div v-if="loadFailed" class="list-error">
        <span role="alert">商品列表加载失败</span>
        <el-button type="primary" link @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading">
        <el-table-column prop="id" label="ID" width="180">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column label="商品" min-width="280">
          <template #default="{ row }">
            <div class="product-cell">
              <div v-if="imageUrls.has(row.mainImage)" class="thumb" :style="{ backgroundImage: `url(${imageUrls.get(row.mainImage)})` }"></div>
              <div v-else class="thumb thumb-empty">
                <el-icon :size="20"><Picture /></el-icon>
              </div>
              <router-link :to="`/products/${row.id}`" class="product-name">{{ row.name }}</router-link>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110" align="center">
          <template #default="{ row }">
            <el-switch :model-value="row.status === 1" :loading="updating.has(row.id)" @change="toggleStatus(row)" size="small" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="220" align="center" fixed="right">
          <template #default="{ row }">
            <div class="actions">
              <el-button size="small" @click="$router.push(`/products/${row.id}`)">查看</el-button>
              <el-button size="small" @click="$router.push(`/products/${row.id}/edit`)">编辑</el-button>
              <el-popconfirm title="确认删除？" @confirm="handleDelete(row.id)">
                <template #reference>
                  <el-button size="small" class="btn-danger" :loading="deleting.has(row.id)">删除</el-button>
                </template>
              </el-popconfirm>
            </div>
          </template>
        </el-table-column>

      </el-table>

      <div v-if="!loadFailed" class="pagination-row">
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
import { ref, reactive, onMounted } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import { resolveImageUrl } from '@/utils/image'

const loading = ref(false)
const loadFailed = ref(false)
const tableData = ref([])
const keyword = ref('')
const status = ref(null)
const page = ref(1)
const size = ref(10)
const total = ref(0)
const imageUrls = ref(new Map())
const updating = reactive(new Set())
const deleting = reactive(new Set())
let submittedFilters = {}
let latestRequestId = 0

function handleSizeChange(nextSize) {
  size.value = nextSize
  page.value = 1
  fetchData()
}

function changePage(nextPage) {
  if (page.value === nextPage) return
  page.value = nextPage
  fetchData()
}

function search() {
  submittedFilters = { keyword: keyword.value || undefined, status: status.value }
  page.value = 1
  fetchData()
}

function loadThumbnails(records, requestId) {
  const sources = new Set(records.map(row => row.mainImage).filter(src => typeof src === 'string' && src))
  for (const src of sources) {
    resolveImageUrl(src).catch(() => '').then(url => {
      if (url && requestId === latestRequestId) imageUrls.value.set(src, url)
    })
  }
}

async function fetchData() {
  const requestId = ++latestRequestId
  const requestedPage = page.value
  const requestedSize = size.value
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await axios.get('/api/v1/admin/products', {
      params: { page: requestedPage, size: requestedSize, ...submittedFilters }
    })
    if (requestId !== latestRequestId) return
    if (data?.code !== 200) {
      loadFailed.value = true
      return
    }
    const records = data.data.records
    const recordTotal = Number(data.data.total ?? records.length)
    const lastPage = Math.max(1, Math.ceil(recordTotal / requestedSize))
    if (requestedPage > lastPage) {
      page.value = lastPage
      return fetchData()
    }
    tableData.value = records
    total.value = recordTotal
    imageUrls.value = new Map()
    loadThumbnails(records, requestId)
  } catch {
    if (requestId === latestRequestId) loadFailed.value = true
  } finally {
    if (requestId === latestRequestId) loading.value = false
  }
}

async function toggleStatus(row) {
  if (updating.has(row.id)) return
  const newStatus = row.status === 1 ? 0 : 1
  updating.add(row.id)
  try {
    const { data } = await axios.put(`/api/v1/admin/products/${row.id}/status`, { status: newStatus })
    if (data?.code !== 200) throw new Error(data?.message)
    await fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '商品状态更新失败')
  } finally {
    updating.delete(row.id)
  }
}

async function handleDelete(id) {
  if (deleting.has(id)) return
  deleting.add(id)
  try {
    const { data } = await axios.delete(`/api/v1/admin/products/${id}`)
    if (data?.code !== 200) throw new Error(data?.message)
    await fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '商品删除失败')
  } finally {
    deleting.delete(id)
  }
}

onMounted(fetchData)
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}
.toolbar-left { display: flex; gap: 12px; }

.table-card {
  border-radius: var(--radius-lg);
}

.list-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px;
}

.product-cell {
  display: flex;
  align-items: center;
  gap: 14px;
}

.thumb {
  width: 56px;
  height: 56px;
  border-radius: var(--radius);
  background-size: cover;
  background-position: center;
  flex-shrink: 0;
  border: 1px solid var(--border-subtle);
  transition: transform var(--transition-fast);
}
.thumb:hover {
  transform: scale(1.05);
}
.thumb-empty {
  background: var(--bg-surface);
  border: 1px dashed var(--border-default);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-muted);
}

.product-name {
  font-weight: 600;
  color: var(--text-primary);
  text-decoration: none;
  font-size: 14px;
  transition: color var(--transition-fast);
}
.product-name:hover {
  color: var(--accent);
}

.id-text {
  font-size: 12px;
  color: var(--text-muted);
}

.actions {
  display: flex;
  gap: 4px;
}

.btn-danger {
  --el-button-text-color: var(--red);
  --el-button-hover-text-color: #fff;
  --el-button-hover-bg-color: var(--red);
  --el-button-hover-border-color: var(--red);
}

.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}
</style>
