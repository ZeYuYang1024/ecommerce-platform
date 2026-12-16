<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">会员等级管理</span>
        <p class="page-desc">配置四个会员等级的成长值门槛、积分倍率与权益</p>
      </div>
    </div>

    <el-card shadow="never">
      <div v-if="listError" class="list-error">
        <span role="alert">{{ listError }}</span>
        <el-button type="primary" link @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="levels" v-loading="loading" empty-text="暂无会员等级">
        <el-table-column label="等级" width="100">
          <template #default="{ row }">
            <el-tag :type="tagType(row.sortOrder)" effect="light" size="large">{{ row.name }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="levelCode" label="编码" width="100" />
        <el-table-column prop="growthThreshold" label="成长值门槛" width="120" />
        <el-table-column prop="pointsMultiplier" label="积分倍率" width="100" />
        <el-table-column prop="birthdayGiftPoints" label="生日赠积分" width="120" />
        <el-table-column prop="discountRate" label="专属折扣" width="100">
          <template #default="{ row }">
            <span class="font-mono">{{ row.discountRate }}</span>
          </template>
        </el-table-column>
        <el-table-column label="包邮" width="80">
          <template #default="{ row }">
            <el-icon v-if="row.freeShipping" :size="18" color="var(--accent)"><Select /></el-icon>
            <span v-else class="empty-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="优先客服" width="100">
          <template #default="{ row }">
            <el-icon v-if="row.prioritySupport" :size="18" color="var(--accent)"><Select /></el-icon>
            <span v-else class="empty-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="新品优先" width="100">
          <template #default="{ row }">
            <el-icon v-if="row.earlyAccess" :size="18" color="var(--accent)"><Select /></el-icon>
            <span v-else class="empty-text">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="描述" min-width="160" />
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="编辑等级" width="520px" destroy-on-close
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form v-if="form.id" :model="form" :disabled="saving" label-width="110px">
        <el-form-item label="等级名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="成长值门槛" :error="growthThresholdError">
          <el-input v-model="form.growthThreshold" inputmode="numeric" @input="growthThresholdError = ''" />
        </el-form-item>
        <el-form-item label="积分倍率">
          <el-input-number v-model="form.pointsMultiplier" :min="0" :precision="2" :step="0.1" />
        </el-form-item>
        <el-form-item label="生日赠积分">
          <el-input-number v-model="form.birthdayGiftPoints" :min="0" :step="10" />
        </el-form-item>
        <el-form-item label="专属折扣">
          <el-input-number v-model="form.discountRate" :min="0" :max="1" :precision="2" :step="0.01" />
        </el-form-item>
        <el-form-item label="包邮">
          <el-switch v-model="form.freeShipping" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="优先客服">
          <el-switch v-model="form.prioritySupport" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="新品优先">
          <el-switch v-model="form.earlyAccess" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="等级图标 URL">
          <el-input v-model="form.iconUrl" placeholder="可选" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveLevel">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { isPositiveLongId } from '@/utils/ids'

const levels = ref([])
const loading = ref(false)
const listError = ref('')
const saving = ref(false)
const dialogVisible = ref(false)
const form = ref({})
const growthThresholdError = ref('')

function tagType(order) {
  const map = { 2: 'success', 3: 'warning', 4: 'danger' }
  return map[order] || 'primary'
}

async function fetchData() {
  loading.value = true
  listError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/member/levels')
    if (data?.code !== 200) throw new Error(data?.message)
    levels.value = data.data || []
  } catch (error) {
    levels.value = []
    listError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '会员等级加载失败'
  } finally {
    loading.value = false
  }
}

function openEdit(row) {
  if (saving.value) return
  form.value = { ...row, growthThreshold: String(row.growthThreshold ?? '') }
  growthThresholdError.value = ''
  dialogVisible.value = true
}

async function saveLevel() {
  if (saving.value || !dialogVisible.value) return
  const growthThreshold = form.value.growthThreshold.trim().replace(/^0+(?=\d)/, '')
  if (growthThreshold !== '0' && !isPositiveLongId(growthThreshold)) {
    growthThresholdError.value = '成长值门槛须为 0 到 9223372036854775807 的整数'
    return
  }
  saving.value = true
  try {
    const { data } = await axios.put(`/api/v1/admin/member/levels/${form.value.id}`, {
      name: form.value.name,
      growthThreshold,
      pointsMultiplier: form.value.pointsMultiplier,
      birthdayGiftPoints: form.value.birthdayGiftPoints,
      discountRate: form.value.discountRate,
      freeShipping: form.value.freeShipping,
      prioritySupport: form.value.prioritySupport,
      earlyAccess: form.value.earlyAccess,
      iconUrl: form.value.iconUrl,
      description: form.value.description
    })
    if (data?.code !== 200) throw new Error(data?.message)
    ElMessage.success('保存成功')
    dialogVisible.value = false
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '保存失败')
  } finally {
    saving.value = false
  }
}

fetchData()
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.font-mono { font-family: var(--font-mono); font-size: 13px; color: var(--text-secondary); }
.empty-text { color: var(--text-muted); }
.list-error { display: flex; align-items: center; gap: 12px; color: var(--el-color-danger); }
</style>
