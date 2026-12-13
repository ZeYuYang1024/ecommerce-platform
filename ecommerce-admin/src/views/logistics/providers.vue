<template>
  <div class="providers-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>物流公司管理</span>
          <el-button type="primary" @click="showAddDialog">新增物流公司</el-button>
        </div>
      </template>
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" stripe>
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column prop="providerCode" label="编码" width="100" />
        <el-table-column prop="providerName" label="名称" width="150" />
        <el-table-column prop="priority" label="优先级" width="80" />
        <el-table-column prop="statusText" label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="250">
          <template #default="{ row }">
            <el-button size="small" @click="showEditDialog(row)">编辑</el-button>
            <el-button size="small" :type="row.status === 1 ? 'warning' : 'success'"
              @click="toggleStatus(row)">{{ row.status === 1 ? '停用' : '启用' }}</el-button>
            <el-button size="small" type="danger" @click="deleteProvider(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>

    <el-dialog v-model="dialogVisible" :title="isEdit ? '编辑物流公司' : '新增物流公司'" width="500px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" label-width="100px" :disabled="saving">
        <el-form-item label="编码" required>
          <el-input v-model="form.providerCode" :disabled="isEdit" placeholder="如 SF, ZTO" />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.providerName" placeholder="如 顺丰速运" />
        </el-form-item>
        <el-form-item label="LOGO URL">
          <el-input v-model="form.providerLogo" placeholder="LOGO图片地址" />
        </el-form-item>
        <el-form-item label="月结账号">
          <el-input v-model="form.customerAccount" placeholder="月结账号/客户号" />
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="form.apiKey" :placeholder="isEdit ? '留空保留现有配置' : '快递鸟API Key'" />
        </el-form-item>
        <el-form-item label="API Secret">
          <el-input v-model="form.apiSecret" type="password" show-password :placeholder="isEdit ? '留空保留现有配置' : '快递鸟API Secret'" />
        </el-form-item>
        <el-form-item label="聚合编码">
          <el-input v-model="form.aggregationCode" :placeholder="isEdit ? '留空保留现有配置' : '聚合平台快递公司编码'" />
        </el-form-item>
        <el-form-item label="电子面单">
          <el-switch v-model="form.supportWaybill" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="form.priority" :min="0" :max="999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">确认</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'

const loading = ref(false)
const loadError = ref('')
const tableData = ref([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
let latestListRequest = 0
const dialogVisible = ref(false)
const isEdit = ref(false)
const saving = ref(false)
const form = ref(providerForm())

function providerForm(row = {}) {
  return {
    id: row.id, providerCode: row.providerCode ?? '', providerName: row.providerName ?? '',
    providerLogo: row.providerLogo ?? '', customerAccount: row.customerAccount ?? '',
    supportWaybill: row.supportWaybill ?? 0, priority: row.priority ?? 99,
    apiKey: '', apiSecret: '', aggregationCode: ''
  }
}

function changePage(page) {
  currentPage.value = page
  return fetchData()
}

const fetchData = async () => {
  const requestId = ++latestListRequest
  const requestedPage = currentPage.value
  loading.value = true
  loadError.value = ''
  tableData.value = []
  try {
    const { data } = await axios.get('/api/v1/admin/logistics/providers', {
      params: { page: requestedPage, size: pageSize.value }
    })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200 || !Array.isArray(data.data?.records)) throw new Error(data?.message || '物流公司加载失败')
    total.value = Number(data.data.total) || 0
    const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (requestedPage > lastPage) {
      if (total.value > 0) return changePage(lastPage)
      currentPage.value = lastPage
      return
    }
    tableData.value = data.data.records
  } catch (error) {
    if (requestId !== latestListRequest) return
    total.value = 0
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '物流公司加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

const showAddDialog = () => {
  isEdit.value = false
  form.value = providerForm()
  dialogVisible.value = true
}

const showEditDialog = (row) => {
  isEdit.value = true
  form.value = providerForm(row)
  dialogVisible.value = true
}

const submitForm = async () => {
  if (saving.value) return
  saving.value = true
  try {
    const { id, providerCode, ...payload } = form.value
    if (isEdit.value) {
      for (const field of ['apiKey', 'apiSecret', 'aggregationCode']) {
        if (!payload[field]?.trim()) delete payload[field]
      }
    }
    const { data } = isEdit.value
      ? await axios.put(`/api/v1/admin/logistics/providers/${id}`, payload)
      : await axios.post('/api/v1/admin/logistics/providers', { providerCode, ...payload })
    if (data.code !== 200) throw new Error(data.message)
    ElMessage.success(isEdit.value ? '编辑成功' : '新增成功')
    dialogVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '保存物流公司失败')
  } finally {
    saving.value = false
  }
}

const toggleStatus = async (row) => {
  const newStatus = row.status === 1 ? 0 : 1
  try {
    const { data } = await axios.put(`/api/v1/admin/logistics/providers/${row.id}/status`, null, {
      params: { status: newStatus }
    })
    if (data?.code !== 200) throw new Error(data?.message || '物流公司状态更新失败')
    ElMessage.success(newStatus === 1 ? '已启用' : '已停用')
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '物流公司状态更新失败')
  }
}

const deleteProvider = async (row) => {
  try {
    await ElMessageBox.confirm(`确定删除 ${row.providerName}？`, '确认删除', { type: 'warning' })
  } catch {
    return
  }

  try {
    const { data } = await axios.delete(`/api/v1/admin/logistics/providers/${row.id}`)
    if (data?.code !== 200) throw new Error(data?.message || '物流公司删除失败')
    ElMessage.success('已删除')
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '物流公司删除失败')
  }
}

onMounted(fetchData)
</script>

<style scoped>
.card-header { display: flex; justify-content: space-between; align-items: center; }
</style>
