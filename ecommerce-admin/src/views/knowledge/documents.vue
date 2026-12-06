<template>
  <div class="page-container">
    <div class="page-header">
      <div>
        <h2>{{ pageTitle }}</h2>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <el-button type="primary" @click="openCreate">新建文档</el-button>
    </div>

    <div class="filter-row">
      <el-select v-model="filterCategoryId" placeholder="全部分类" clearable @change="reloadFirstPage" style="width: 200px">
        <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
      </el-select>
      <el-select v-model="filterStatus" placeholder="全部状态" clearable @change="reloadFirstPage" style="width: 160px; margin-left: 12px">
        <el-option label="已发布" value="published" />
        <el-option label="草稿" value="draft" />
        <el-option label="已归档" value="archived" />
      </el-select>
    </div>

    <el-table :data="list" border stripe v-loading="loading" size="small" style="width: 100%">
      <el-table-column prop="id" label="ID" width="180" />
      <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
      <el-table-column label="分类" width="120">
        <template #default="{ row }">{{ row.categoryName || '-' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="statusType(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="chunkCount" label="分块数" width="80" align="center" />
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }"><span class="font-mono time-text">{{ formatDateTime(row.updateTime) }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button text type="primary" size="small" @click="openEdit(row)">编辑</el-button>
          <el-button text type="warning" size="small" @click="handleReindex(row)" :loading="row._reindexing">重新索引</el-button>
          <el-popconfirm title="确定删除该文档？" @confirm="handleDelete(row)">
            <template #reference>
              <el-button text type="danger" size="small">删除</el-button>
            </template>
          </el-popconfirm>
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
        v-model:current-page="page"
        v-model:page-size="size"
        :page-sizes="[10, 20, 50]"
        :total="total"
        layout="total, sizes, prev, pager, next, jumper"
        @size-change="reloadFirstPage"
        @current-change="fetchData"
      />
    </div>

    <el-dialog v-model="showDialog" :title="editing ? '编辑文档' : '新建文档'" width="640px" destroy-on-close
      :show-close="!dialogBusy" :close-on-click-modal="!dialogBusy" :close-on-press-escape="!dialogBusy">
      <el-form :model="form" :disabled="dialogBusy" label-width="80px">
        <el-form-item label="标题">
          <el-input v-model="form.title" placeholder="文档标题" />
        </el-form-item>
        <el-form-item label="分类">
          <div class="category-controls">
            <el-select v-model="form.categoryId" placeholder="选择分类">
              <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
            <el-button v-if="isMerchantView && !showCategoryForm" @click="openCategoryForm">新建分类</el-button>
          </div>
        </el-form-item>
        <template v-if="showCategoryForm">
          <el-form-item label="分类名称">
            <el-input v-model="categoryForm.name" placeholder="输入分类名称" maxlength="100" />
          </el-form-item>
          <el-form-item label="分类编码">
            <el-input v-model="categoryForm.code" placeholder="输入分类编码" maxlength="50" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="savingCategory" @click="saveCategory">保存分类</el-button>
            <el-button @click="showCategoryForm = false">取消新建分类</el-button>
          </el-form-item>
        </template>
        <el-form-item label="内容">
          <el-input v-model="form.content" type="textarea" :rows="10" placeholder="文档正文内容..." />
        </el-form-item>
        <el-form-item label="来源">
          <span v-if="editing">{{ sourceLabels[form.sourceType] || form.sourceType || '-' }}</span>
          <el-select v-else v-model="form.sourceType" style="width: 100%">
            <el-option :label="sourceLabels.manual" value="manual" />
            <el-option :label="sourceLabels.import" value="import" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editing" label="状态">
          <el-select v-model="form.status" style="width: 100%">
            <el-option label="已发布" value="published" />
            <el-option label="草稿" value="draft" />
            <el-option label="已归档" value="archived" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="dialogBusy" @click="showDialog = false">取消</el-button>
        <el-button type="primary" @click="save" :loading="saving" :disabled="savingCategory">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'

const route = useRoute()
const isMerchantView = computed(() => route.path.startsWith('/merchant/knowledge'))
const documentApiBase = computed(() => (isMerchantView.value
  ? '/api/v1/admin/merchant/knowledge/documents'
  : '/api/v1/admin/knowledge/documents'))
const categoryApiBase = computed(() => (isMerchantView.value
  ? '/api/v1/admin/merchant/knowledge/categories'
  : '/api/v1/admin/knowledge/categories'))
const pageTitle = computed(() => (isMerchantView.value ? '商家知识库' : '知识库管理'))
const pageDesc = computed(() => (isMerchantView.value
  ? '维护商家知识文档，用于商家问答与运营资料沉淀'
  : '维护平台知识文档与标准资料'))
const emptyDescription = computed(() => (isMerchantView.value
  ? '暂无知识文档，新建后即可用于商家问答'
  : '暂无知识文档'))

const list = ref([])
const categories = ref([])
const loading = ref(false)
const loadError = ref('')
let latestListRequest = 0
const saving = ref(false)
const savingCategory = ref(false)
const dialogBusy = computed(() => saving.value || savingCategory.value)
const showDialog = ref(false)
const showCategoryForm = ref(false)
const categoryForm = ref({ name: '', code: '' })
const editing = ref(false)
const page = ref(1)
const size = ref(20)
const total = ref(0)
const filterCategoryId = ref(null)
const filterStatus = ref('')
const form = ref({})
const sourceLabels = { manual: '手动录入', import: '批量导入', auto_sync: '自动同步' }

function isSuccess(code) {
  return code === 200 || code === 0
}

function statusLabel(status) {
  return {
    published: '已发布',
    draft: '草稿',
    archived: '已归档'
  }[status] || status
}

function statusType(status) {
  return {
    published: 'success',
    draft: 'info',
    archived: 'warning'
  }[status] || 'info'
}

function reloadFirstPage() {
  page.value = 1
  fetchData()
}

async function fetchData() {
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  list.value = []
  try {
    const params = { page: page.value, size: size.value }
    if (filterCategoryId.value) params.categoryId = filterCategoryId.value
    if (filterStatus.value) params.status = filterStatus.value
    const { data } = await axios.get(documentApiBase.value, { params })
    if (requestId !== latestListRequest) return
    if (!isSuccess(data?.code)) throw new Error(data?.message)
    list.value = (data.data?.records || []).map((row) => ({ ...row, _reindexing: false }))
    total.value = Number(data.data?.total) || list.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '文档列表加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

async function fetchCategories() {
  try {
    const { data } = await axios.get(categoryApiBase.value)
    if (isSuccess(data.code)) {
      const fetched = data.data || []
      const fetchedIds = new Set(fetched.map(category => category.id))
      categories.value = [...fetched, ...categories.value.filter(category => !fetchedIds.has(category.id))]
    }
  } catch { /* 已创建的分类仍可用于文档表单 */ }
}

function openCategoryForm() {
  categoryForm.value = { name: '', code: '' }
  showCategoryForm.value = true
}

async function saveCategory() {
  if (dialogBusy.value) return
  const name = categoryForm.value.name.trim()
  const code = categoryForm.value.code.trim()
  if (!name || !code) return ElMessage.warning('请输入分类名称和编码')

  savingCategory.value = true
  try {
    const { data } = await axios.post(categoryApiBase.value, { name, code })
    if (!isSuccess(data.code) || data.data?.id == null) throw new Error(data.message)
    const category = data.data
    if (!categories.value.some(item => item.id === category.id)) categories.value.push(category)
    form.value.categoryId = category.id
    showCategoryForm.value = false
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '分类创建失败')
  } finally {
    savingCategory.value = false
  }
}

function resetForm() {
  form.value = { title: '', categoryId: null, content: '', sourceType: 'manual' }
  editing.value = false
  showCategoryForm.value = false
}

function openCreate() {
  resetForm()
  showDialog.value = true
}

function openEdit(row) {
  showCategoryForm.value = false
  form.value = {
    id: row.id,
    title: row.title,
    categoryId: row.categoryId,
    content: row.content,
    sourceType: row.sourceType,
    status: row.status
  }
  editing.value = true
  showDialog.value = true
}

async function save() {
  if (dialogBusy.value) return
  saving.value = true
  try {
    const { id, title, categoryId, content, sourceType, status } = form.value
    const payload = { title, categoryId, content }
    const { data } = editing.value
      ? await axios.put(`${documentApiBase.value}/${id}`, { ...payload, status })
      : await axios.post(documentApiBase.value, { ...payload, sourceType })
    if (!isSuccess(data.code)) throw new Error(data.message)
    showDialog.value = false
    resetForm()
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '文档保存失败')
  } finally {
    saving.value = false
  }
}

async function handleDelete(row) {
  try {
    const { data } = await axios.delete(`${documentApiBase.value}/${row.id}`)
    if (!isSuccess(data.code)) throw new Error(data.message)
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '文档删除失败')
  }
}

async function handleReindex(row) {
  if (row._reindexing) return
  row._reindexing = true
  try {
    const { data } = await axios.post(`${documentApiBase.value}/${row.id}/reindex`)
    if (!isSuccess(data.code)) throw new Error(data.message)
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '重新索引失败')
  } finally {
    row._reindexing = false
  }
}

onMounted(() => {
  fetchCategories()
  fetchData()
})
onUnmounted(() => { latestListRequest++ })
</script>

<style scoped>
.page-container {
  padding: 24px;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}

.page-header h2 {
  margin: 0;
  font-size: 20px;
}

.page-desc {
  font-size: 13.5px;
  color: var(--text-muted);
  margin: 6px 0 0;
}

.filter-row {
  margin-bottom: 16px;
}

.category-controls {
  display: flex;
  gap: 12px;
  width: 100%;
}

.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}

.time-text {
  font-size: 12px;
  color: var(--text-secondary);
  white-space: nowrap;
}

:deep(.el-table .cell) {
  line-height: 1.5;
}
</style>
