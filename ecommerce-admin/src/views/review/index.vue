<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">评论管理</span>
        <p class="page-desc">查看和管理商品评论</p>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="fetchData()">重试</el-button>
      </el-alert>
      <el-table v-else :data="tableData" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="180">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column label="内容" min-width="240">
          <template #default="{ row }">
            <div>
              <div style="font-size:13px;color:var(--text-primary);margin-bottom:2px">{{ row.content || '(无内容)' }}</div>
              <div style="font-size:11px;color:var(--text-muted)">
                SPU: {{ row.spuId }} · 用户: {{ row.username || row.userId }} · {{ row.rating }}星
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="评分" width="80" align="center">
          <template #default="{ row }">
            <span style="color:var(--accent);font-weight:600">{{ row.rating }} / 5</span>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="180">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="center">
          <template #default="{ row }">
            <el-popconfirm title="确认删除？" @confirm="doDelete(row.id)">
              <template #reference><el-button size="small" type="danger">删除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>

      </el-table>

      <div class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="page = 1"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, watch, onUnmounted } from 'vue'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'
import { ElMessage } from 'element-plus'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const page = ref(1)
const size = ref(10)
const total = ref(0)
const isMerchantView = localStorage.getItem('type') === 'merchant'
const reviewsUrl = isMerchantView ? '/api/v1/admin/merchant/reviews' : '/api/v1/admin/reviews'
let latestListRequest = 0

async function fetchData(failureMessage = '加载评论列表失败') {
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  tableData.value = []
  try {
    const { data } = await axios.get(reviewsUrl, {
      params: { page: page.value, size: size.value }
    })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total) || tableData.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    const reason = error.response?.data?.message || error.message
    loadError.value = reason ? `${failureMessage}：${reason}` : failureMessage
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

async function doDelete(id) {
  try {
    const { data } = await axios.delete(`${reviewsUrl}/${id}`)
    if (data?.code !== 200) throw new Error(data?.message)
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '删除评论失败')
    return
  }
  ElMessage.success('删除成功')
  await fetchData('删除成功，但刷新评论列表失败')
}

watch([page, size], () => fetchData(), { immediate: true })
onUnmounted(() => { latestListRequest++ })
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }
.id-text { font-size: 12px; color: var(--text-muted); }
.time-text { font-size: 12px; color: var(--text-secondary); white-space: nowrap; display: inline-block; }
.table-card :deep(.el-table .cell) { line-height: 1.5; }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
</style>
