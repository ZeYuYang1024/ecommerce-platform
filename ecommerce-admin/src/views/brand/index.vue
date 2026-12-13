<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">{{ pageTitle }}</span>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <el-button type="primary" @click="openCreate">
        <el-icon style="margin-right: 6px"><Plus /></el-icon>{{ createButtonText }}
      </el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadFailed" class="list-error">
        <span role="alert">品牌列表加载失败</span>
        <el-button type="primary" link @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" size="small">
        <el-table-column label="品牌" min-width="280">
          <template #default="{ row }">
            <div class="brand-cell">
              <img v-if="row.logo" :src="row.logo" class="brand-logo" />
              <span v-else class="brand-logo-placeholder">{{ row.name?.charAt(0) }}</span>
              <div class="brand-meta">
                <span class="brand-name">{{ row.name }}</span>
                <span v-if="isMerchantView" class="brand-subtitle">{{ merchantStatusLabel(row.auditStatus) }}</span>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="描述" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="text-muted">{{ row.description || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="isMerchantView" label="更新时间" width="168">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ formatDateTime(row.updatedAt || row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="审核状态" width="110" align="center">
          <template #default="{ row }">
            <el-tag :type="merchantStatusType(row.auditStatus)" size="small">
              {{ merchantStatusLabel(row.auditStatus) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="240" align="center">
          <template #default="{ row }">
            <template v-if="!isMerchantView && row.sourceType === 'merchant' && row.auditStatus === 'pending'">
              <el-button size="small" type="success" :disabled="auditing" @click="auditBrand(row, 'approved')">通过</el-button>
              <el-button size="small" type="warning" :disabled="auditing" @click="auditBrand(row, 'rejected')">驳回</el-button>
            </template>
            <el-button size="small" @click="openEdit(row)">编辑</el-button>
            <el-popconfirm title="确认删除？" @confirm="doDelete(row.id)">
              <template #reference>
                <el-button size="small" type="danger">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :description="emptyDescription" />
        </template>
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

    <el-dialog v-model="visible" :title="dialogTitle" width="480px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-width="80px">
        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="品牌名称" />
        </el-form-item>
        <el-form-item label="Logo URL">
          <el-input v-model="form.logo" placeholder="品牌 Logo 地址" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="品牌简介" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ saveButtonText }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'

const route = useRoute()
const isMerchantView = computed(() => route.path.startsWith('/merchant/brands'))
const baseUrl = computed(() => (isMerchantView.value ? '/api/v1/admin/merchant/brands' : '/api/v1/admin/brands'))
const pageTitle = computed(() => (isMerchantView.value ? '品牌申请' : '品牌管理'))
const pageDesc = computed(() => (isMerchantView.value ? '管理自有品牌申请与品牌资料' : '管理平台与商家可用的商品品牌'))
const createButtonText = computed(() => (isMerchantView.value ? '申请品牌' : '新增品牌'))
const dialogTitle = computed(() => {
  if (isMerchantView.value) {
    return isEdit.value ? '编辑品牌申请' : '申请品牌'
  }
  return isEdit.value ? '编辑品牌' : '新增品牌'
})
const saveButtonText = computed(() => (isMerchantView.value && !isEdit.value ? '提交申请' : '保存'))
const emptyDescription = computed(() => (isMerchantView.value ? '暂无自有品牌，可先申请品牌' : '暂无品牌记录'))

const loading = ref(false)
const loadFailed = ref(false)
const tableData = ref([])
const page = ref(1)
const size = ref(10)
const total = ref(0)
const visible = ref(false)
const saving = ref(false)
const isEdit = ref(false)
const form = ref({ name: '', logo: '', description: '' })
let editId = null
let latestRequestId = 0
let saveVersion = 0

function merchantStatusLabel(status) {
  const map = {
    pending: '待审核',
    approved: '已通过',
    rejected: '已驳回'
  }
  return map[status] || '待审核'
}

function merchantStatusType(status) {
  const map = {
    pending: 'warning',
    approved: 'success',
    rejected: 'danger'
  }
  return map[status] || 'info'
}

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

async function fetchData() {
  const requestId = ++latestRequestId
  const requestedRoute = route.name
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await axios.get(baseUrl.value, {
      params: { page: page.value, size: size.value }
    })
    if (requestId !== latestRequestId || route.name !== requestedRoute) return
    if (data?.code !== 200) {
      loadFailed.value = true
      return
    }
    tableData.value = data.data?.records || []
    total.value = Number(data.data?.total ?? tableData.value.length)
  } catch {
    if (requestId === latestRequestId && route.name === requestedRoute) loadFailed.value = true
  } finally {
    if (requestId === latestRequestId && route.name === requestedRoute) loading.value = false
  }
}

const auditing = ref(false)

async function auditBrand(row, status) {
  if (auditing.value) return
  auditing.value = true
  try {
    const { data } = await axios.put(`${baseUrl.value}/${row.id}/audit`, null, { params: { status } })
    if (data.code !== 200) throw new Error(data.message || '品牌审核失败')
    ElMessage.success('品牌审核成功')
    void fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '品牌审核失败')
  } finally {
    auditing.value = false
  }
}

function openCreate() {
  if (saving.value) return
  isEdit.value = false
  editId = null
  form.value = { name: '', logo: '', description: '' }
  visible.value = true
}

function openEdit(row) {
  if (saving.value) return
  isEdit.value = true
  editId = row.id
  form.value = { name: row.name, logo: row.logo || '', description: row.description || '' }
  visible.value = true
}

async function save() {
  if (saving.value || !visible.value) return
  saving.value = true
  const version = ++saveVersion
  const successMessage = isMerchantView.value && !isEdit.value ? '品牌申请已提交' : '保存成功'
  try {
    const { data } = isEdit.value
      ? await axios.put(`${baseUrl.value}/${editId}`, form.value)
      : await axios.post(baseUrl.value, form.value)
    if (version !== saveVersion) return
    if (data?.code !== undefined && data.code !== 200) throw new Error(data.message || '操作失败')
    visible.value = false
    ElMessage.success(successMessage)
    void fetchData()
  } catch (error) {
    if (version !== saveVersion) return
    ElMessage.error(error.response?.data?.message || error.message || '操作失败')
  } finally {
    if (version === saveVersion) saving.value = false
  }
}

async function doDelete(id) {
  try {
    const { data } = await axios.delete(`${baseUrl.value}/${id}`)
    if (data?.code !== undefined && data.code !== 200) throw new Error(data.message || '删除失败')
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '删除失败')
    return
  }
  ElMessage.success('删除成功')
  void fetchData()
}

watch(() => route.name, name => {
  saveVersion++
  visible.value = false
  saving.value = false
  if (name !== 'Brands' && name !== 'MerchantBrands') return
  page.value = 1
  tableData.value = []
  total.value = 0
  void fetchData()
}, { immediate: true })

onUnmounted(() => { saveVersion++ })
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

.list-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px;
}

.brand-cell {
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.brand-logo {
  width: 36px;
  height: 36px;
  border-radius: var(--radius);
  object-fit: cover;
}

.brand-logo-placeholder {
  width: 36px;
  height: 36px;
  border-radius: var(--radius);
  background: var(--bg-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 700;
  color: var(--text-muted);
}

.brand-name {
  font-weight: 600;
  font-size: 14px;
  color: var(--text-primary);
}

.brand-subtitle,
.text-muted {
  font-size: 13px;
  color: var(--text-muted);
}

.time-text {
  font-size: 12px;
  color: var(--text-secondary);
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
