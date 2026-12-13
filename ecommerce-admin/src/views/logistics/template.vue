<template>
  <div class="template-page">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>运费模板管理</span>
          <el-button type="primary" @click="showAddDialog">新增模板</el-button>
        </div>
      </template>
      <el-alert title="运费模板和包邮条件尚未用于商城结算" type="info" :closable="false" class="template-notice" />
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading" stripe>
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column prop="templateName" label="模板名称" width="150" />
        <el-table-column prop="calcTypeText" label="计费方式" width="100" />
        <el-table-column prop="firstUnit" label="首数" width="80" />
        <el-table-column prop="firstFee" label="首费(元)" width="100" />
        <el-table-column prop="continueUnit" label="续数" width="80" />
        <el-table-column prop="continueFee" label="续费(元)" width="100" />
        <el-table-column label="包邮条件" min-width="200">
          <template #default="{ row }">
            <span>{{ row.freeCondition || '未配置' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="showEditDialog(row)">编辑</el-button>
            <el-button size="small" type="danger" @click="deleteTemplate(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="total > pageSize" :current-page="currentPage" :page-size="pageSize"
        :total="total" layout="total, prev, pager, next" @update:current-page="changePage" />
    </el-card>

    <el-dialog v-model="dialogVisible" :title="isEdit ? '编辑模板' : '新增模板'" width="600px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-width="100px">
        <el-form-item label="模板名称" required>
          <el-input v-model="form.templateName" placeholder="如 全国统一运费" />
        </el-form-item>
        <el-form-item label="计费方式" required>
          <el-select v-model="form.calcType" style="width: 100%">
            <el-option label="按件" :value="0" />
            <el-option label="按重量" :value="1" />
            <el-option label="按体积" :value="2" />
          </el-select>
        </el-form-item>
        <el-form-item label="首数">
          <el-input-number v-model="form.firstUnit" :min="0" style="width: 200px" />
          <span class="tip">{{ calcTypeTip }}</span>
        </el-form-item>
        <el-form-item label="首费(元)">
          <el-input-number v-model="form.firstFee" :min="0" :precision="2" style="width: 200px" />
        </el-form-item>
        <el-form-item label="续数">
          <el-input-number v-model="form.continueUnit" :min="0" style="width: 200px" />
          <span class="tip">{{ calcTypeTip }}</span>
        </el-form-item>
        <el-form-item label="续费(元)">
          <el-input-number v-model="form.continueFee" :min="0" :precision="2" style="width: 200px" />
        </el-form-item>
        <el-form-item label="包邮条件">
          <el-input v-model="form.freeCondition" placeholder='如 {"type":"amount","threshold":99}（尚未用于商城结算）' type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item label="地区规则">
          <el-input v-model="form.regionRules" placeholder='如 {"110000":{"firstFee":10,"continueFee":5}}' type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item label="所属商家" v-if="!isEdit">
          <el-input v-model.trim="form.merchantId" inputmode="numeric" style="width: 200px" placeholder="留空为平台模板" />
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
import { ref, reactive, computed, onMounted } from 'vue'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isPositiveLongId } from '@/utils/ids'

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
const form = reactive({
  id: null, templateName: '', calcType: 0, firstUnit: 1, firstFee: 0,
  continueUnit: 1, continueFee: 0, freeCondition: '', regionRules: '', merchantId: ''
})

const calcTypeTip = computed(() => {
  const map = { 0: '(件)', 1: '(克)', 2: '(cm³)' }
  return map[form.calcType] || '(件)'
})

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
    const { data } = await axios.get('/api/v1/admin/logistics/templates', {
      params: { page: requestedPage, size: pageSize.value }
    })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200 || !Array.isArray(data.data?.records)) throw new Error(data?.message || '运费模板加载失败')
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
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '运费模板加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

const showAddDialog = () => {
  isEdit.value = false
  Object.assign(form, {
    id: null, templateName: '', calcType: 0, firstUnit: 1, firstFee: 0,
    continueUnit: 1, continueFee: 0, freeCondition: '', regionRules: '', merchantId: ''
  })
  dialogVisible.value = true
}

const showEditDialog = (row) => {
  isEdit.value = true
  const parsedFree = ruleText(row.freeCondition)
  const parsedRegion = ruleText(row.regionRules)
  Object.assign(form, {
    ...row,
    freeCondition: parsedFree,
    regionRules: parsedRegion
  })
  dialogVisible.value = true
}

function ruleText(value) {
  if (value == null || value === 'null') return ''
  return typeof value === 'object' ? JSON.stringify(value) : value
}

function jsonRule(value, label) {
  if (!value.trim()) return ''
  try {
    const parsed = JSON.parse(value)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return JSON.stringify(parsed)
  } catch { /* 输入无效时在下方统一提示 */ }
  throw new Error(`${label}请输入有效的 JSON 对象，或留空`)
}

const submitForm = async () => {
  if (saving.value) return
  const { id, merchantId, ...fields } = form
  if (!isEdit.value && merchantId && !isPositiveLongId(merchantId)) {
    ElMessage.error('请输入有效的商家 ID')
    return
  }
  saving.value = true
  try {
    fields.freeCondition = jsonRule(fields.freeCondition, '包邮条件')
    fields.regionRules = jsonRule(fields.regionRules, '地区规则')
    const { data } = isEdit.value
      ? await axios.put(`/api/v1/admin/logistics/templates/${id}`, fields)
      : await axios.post('/api/v1/admin/logistics/templates', {
        ...fields, freeCondition: fields.freeCondition || null, regionRules: fields.regionRules || null, merchantId: merchantId || null
      })
    if (data?.code !== 200) {
      ElMessage.error(data?.message || '运费模板保存失败')
      return
    }
    ElMessage.success(isEdit.value ? '编辑成功' : '新增成功')
    dialogVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '运费模板保存失败')
  } finally {
    saving.value = false
  }
}

const deleteTemplate = async (row) => {
  try {
    await ElMessageBox.confirm(`确定删除模板 "${row.templateName}"？`, '确认删除', { type: 'warning' })
  } catch { return }
  try {
    const { data } = await axios.delete(`/api/v1/admin/logistics/templates/${row.id}`)
    if (data?.code !== 200) {
      ElMessage.error(data?.message || '运费模板删除失败')
      return
    }
    ElMessage.success('已删除')
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || '运费模板删除失败')
  }
}

onMounted(fetchData)
</script>

<style scoped>
.card-header { display: flex; justify-content: space-between; align-items: center; }
.template-notice { margin-bottom: 16px; }
.tip { margin-left: 8px; font-size: 12px; color: #9CA3AF; }
</style>
