<template>
  <div class="page-container">
    <div class="page-header">
      <div>
        <h2 class="section-label">优惠券管理</h2>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <el-button type="primary" @click="openCreate">新建优惠券</el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadError">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="templates" border stripe v-loading="loading">
        <el-table-column prop="id" label="ID" width="180" />
        <el-table-column prop="name" label="券名称" min-width="180" />
        <el-table-column label="类型 / 适用范围" width="190">
          <template #default="{ row }">
            {{ typeLabel(row.type) }} · {{ row.merchantId == null ? '平台券' : '店铺券' }}
            <div v-if="row.merchantId != null">商家 ID {{ row.merchantId }}</div>
          </template>
        </el-table-column>
        <el-table-column label="优惠 / 最低消费" width="180">
          <template #default="{ row }">
            <div v-if="row.type === 'DISCOUNT'">{{ Number((Number(row.discountRate || 0) * 10).toFixed(2)) }}折</div>
            <div v-else>{{ row.type === 'FLAT' ? '立减' : '减' }} {{ row.discountAmount }} 元</div>
            <span v-if="Number(row.minAmount) > 0">{{ row.merchantId == null ? '订单' : '本店商品' }}满 {{ row.minAmount }} 元可用</span>
            <span v-else>无门槛</span>
          </template>
        </el-table-column>
        <el-table-column label="剩余/总量" width="120">
          <template #default="{ row }">{{ row.remainingCount }}/{{ row.totalCount }}</template>
        </el-table-column>
        <el-table-column label="有效期" width="280">
          <template #default="{ row }">
            {{ formatDateTime(row.startTime) }} ~ {{ formatDateTime(row.endTime) }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">{{ row.status === 1 ? '启用' : '禁用' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" @click="edit(row)">编辑</el-button>
            <el-button text type="danger" :loading="updatingStatuses.has(row.id)" @click="toggleStatus(row)">
              {{ row.status === 1 ? '禁用' : '启用' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!loadError" class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleSizeChange"
          @current-change="fetchData"
        />
      </div>
    </el-card>

    <el-dialog v-model="showDialog" :title="originalCoupon ? '编辑优惠券' : '新建优惠券'" width="560px">
      <el-form :model="form" label-width="100px" :disabled="savingForm === form">
        <el-form-item label="券名称">
          <el-input v-model="form.name" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="form.type" style="width: 100%">
            <el-option label="满减" value="FULL_REDUCTION" />
            <el-option label="折扣" value="DISCOUNT" />
            <el-option label="立减" value="FLAT" />
          </el-select>
        </el-form-item>
        <el-form-item label="最低消费">
          <el-input-number v-model="form.minAmount" :min="0" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item v-if="form.type !== 'DISCOUNT'" label="减免金额">
          <el-input-number v-model="form.discountAmount" :min="0" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item v-if="form.type === 'DISCOUNT'" label="折扣率">
          <el-input-number v-model="form.discountRate" :min="0" :step="0.05" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="总量">
          <el-input-number v-model="form.totalCount" style="width: 100%" />
        </el-form-item>
        <el-form-item label="每人限领">
          <el-input-number v-model="form.perUserLimit" style="width: 100%" />
        </el-form-item>
        <el-form-item label="开始时间">
          <el-date-picker v-model="form.startTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
        </el-form-item>
        <el-form-item label="结束时间">
          <el-date-picker v-model="form.endTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingForm === form" :disabled="!!savingForm" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElDatePicker, ElMessage } from 'element-plus'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'

const route = useRoute()
const isMerchantView = computed(() => route.path.startsWith('/merchant/coupons'))
const pageDesc = computed(() => (isMerchantView.value
  ? '管理当前商家的优惠券活动'
  : '管理平台券和店铺券'))
const couponUrl = computed(() => (isMerchantView.value ? '/api/v1/admin/merchant/coupons' : '/api/v1/admin/coupons'))

const templates = ref([])
const loading = ref(false)
const loadError = ref('')
const page = ref(1)
const size = ref(10)
const total = ref(0)
const showDialog = ref(false)
const originalCoupon = ref(null)
const form = ref({})
const updatingStatuses = reactive(new Set())
let listRequestVersion = 0

function defaultForm() {
  return {
    name: '',
    type: 'FULL_REDUCTION',
    minAmount: 0,
    discountAmount: 0,
    discountRate: 1,
    totalCount: 100,
    perUserLimit: 1,
    startTime: '',
    endTime: ''
  }
}

function resetForm() {
  form.value = defaultForm()
  originalCoupon.value = null
}

function openCreate() {
  resetForm()
  showDialog.value = true
}

function handleSizeChange() {
  page.value = 1
  fetchData()
}

async function fetchData() {
  const version = ++listRequestVersion
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await axios.get(couponUrl.value, {
      params: { page: page.value, size: size.value }
    })
    if (version !== listRequestVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '优惠券列表加载失败')
    templates.value = data.data?.records || []
    total.value = Number(data.data?.total) || templates.value.length
  } catch (error) {
    if (version !== listRequestVersion) return
    templates.value = []
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '优惠券列表加载失败'
  } finally {
    if (version === listRequestVersion) loading.value = false
  }
}

function typeLabel(type) {
  return {
    FULL_REDUCTION: '满减',
    DISCOUNT: '折扣',
    FLAT: '立减'
  }[type] || type
}

function edit(row) {
  const fields = defaultForm()
  for (const key of Object.keys(fields)) {
    if (Object.hasOwn(row, key)) fields[key] = row[key]
  }
  form.value = { id: row.id, merchantId: row.merchantId, ...fields }
  originalCoupon.value = row
  showDialog.value = true
}

const savingForm = ref(null)
const maxCount = 2147483647

async function save() {
  if (savingForm.value) return
  const submittedForm = form.value
  const { type, discountAmount, discountRate, totalCount, perUserLimit, startTime, endTime } = submittedForm
  if (type === 'DISCOUNT') {
    if (!(discountRate > 0 && discountRate <= 1)) {
      ElMessage.warning('折扣率必须大于 0 且不超过 1')
      return
    }
  } else if (!Number.isFinite(Number(discountAmount)) || Number(discountAmount) <= 0) {
    ElMessage.warning('减免金额必须大于 0')
    return
  }
  if (!Number.isInteger(totalCount) || totalCount < 0 || totalCount > maxCount) {
    ElMessage.warning(`总量必须为 0 到 ${maxCount} 的整数`)
    return
  }
  if (!Number.isInteger(perUserLimit) || perUserLimit < 1 || perUserLimit > maxCount) {
    ElMessage.warning(`每人限领必须为 1 到 ${maxCount} 的整数`)
    return
  }
  if (originalCoupon.value?.startTime && !startTime) {
    ElMessage.warning('已设置的开始时间不能清空，请重新选择')
    return
  }
  if (originalCoupon.value?.endTime && !endTime) {
    ElMessage.warning('已设置的结束时间不能清空，请重新选择')
    return
  }
  if (startTime && endTime && formatDateTime(endTime) <= formatDateTime(startTime)) {
    ElMessage.warning('结束时间必须晚于开始时间')
    return
  }
  savingForm.value = submittedForm
  try {
    const { data } = originalCoupon.value
      ? await axios.put(`${couponUrl.value}/${submittedForm.id}`, submittedForm)
      : await axios.post(couponUrl.value, { ...submittedForm, status: 1 })
    if (data.code !== 200) throw new Error(data.message || '优惠券保存失败')
    ElMessage.success('优惠券已保存')
    if (form.value === submittedForm) {
      showDialog.value = false
      resetForm()
    }
    fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '优惠券保存失败')
  } finally {
    savingForm.value = null
  }
}

async function toggleStatus(row) {
  if (updatingStatuses.has(row.id)) return
  updatingStatuses.add(row.id)
  try {
    const { data } = await axios.put(`${couponUrl.value}/${row.id}/status`, null, {
      params: { status: row.status === 1 ? 0 : 1 }
    })
    if (data?.code !== 200) throw new Error(data?.message || '优惠券状态更新失败')
    ElMessage.success('状态已更新')
    await fetchData()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '优惠券状态更新失败')
  } finally {
    updatingStatuses.delete(row.id)
  }
}

onMounted(() => {
  resetForm()
  fetchData()
})
</script>

<style scoped>
.page-container { padding: 24px; }
.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}
.page-desc {
  margin-top: 4px;
  font-size: 13.5px;
  color: var(--text-muted);
}
.table-card { border-radius: var(--radius-lg); }
.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}
</style>
