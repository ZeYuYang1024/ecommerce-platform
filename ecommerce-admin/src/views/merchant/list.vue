<template>
  <div>
    <div class="toolbar">
      <div class="toolbar-left">
        <el-select :model-value="statusFilter" aria-label="审核状态" placeholder="审核状态"
          style="width:160px" clearable @change="updateQuery($event, 1, size)">
          <el-option label="待审核" :value="0" />
          <el-option label="已通过" :value="1" />
          <el-option label="已驳回" :value="2" />
          <el-option label="已关停" :value="3" />
        </el-select>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="loadFailed" class="list-error">
        <span role="alert">商家列表加载失败</span>
        <el-button type="primary" link @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="tableData" v-loading="loading">
        <el-table-column prop="id" label="商家 ID" width="180">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column label="店铺信息" min-width="240">
          <template #default="{ row }">
            <div class="merchant-cell">
              <div class="merchant-avatar">
                <img v-if="row.logo" :src="row.logo" class="logo-img" />
                <span v-else class="logo-placeholder">{{ row.name?.charAt(0) }}</span>
              </div>
              <div>
                <div class="merchant-name">{{ row.name }}</div>
                <div class="merchant-contact">{{ row.contactName }} · {{ row.contactPhone }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="120" align="center">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" size="small">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="申请时间" width="180">
          <template #default="{ row }">
            <span class="font-mono" style="font-size:12px;color:var(--text-secondary)">{{ row.createdAt }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" align="center" fixed="right">
          <template #default="{ row }">
            <div class="actions">
              <el-button size="small" @click="$router.push(`/merchants/${row.id}`)">查看</el-button>
              <el-button v-if="row.status === 0" size="small" type="primary" @click="openAudit(row)">审核</el-button>
              <el-button v-if="row.status === 1" size="small" type="danger" @click="banMerchant(row)">关停</el-button>
            </div>
          </template>
        </el-table-column>

      </el-table>

      <div v-if="!loading && !loadFailed" class="pagination-row">
        <el-pagination
          :current-page="page"
          :page-size="size"
          :page-sizes="pageSizes"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @update:page-size="changePageSize"
          @update:current-page="changePage"
        />
      </div>
    </el-card>

    <!-- 审核弹窗 -->
    <el-dialog v-model="auditVisible" title="商家审核" width="520px"
      :show-close="!auditing" :close-on-click-modal="!auditing" :close-on-press-escape="!auditing">
      <div class="audit-info">
        <div class="audit-row"><span class="audit-label">店铺名称</span><span>{{ auditForm.name }}</span></div>
        <div class="audit-row"><span class="audit-label">联系人</span><span>{{ auditForm.contactName }}</span></div>
        <div class="audit-row"><span class="audit-label">联系电话</span><span>{{ auditForm.contactPhone }}</span></div>
        <div class="audit-row" v-if="auditForm.businessLicense">
          <span class="audit-label">营业执照</span>
          <a :href="auditForm.businessLicense" target="_blank" class="license-link">查看执照</a>
        </div>
      </div>
      <div style="margin-top:20px">
        <label class="audit-label" style="margin-bottom:8px;display:block">审核意见</label>
        <el-input v-model="auditComment" :disabled="auditing" type="textarea" :rows="3" placeholder="驳回时请填写原因" />
      </div>
      <template #footer>
        <el-button :disabled="auditing" @click="auditVisible = false">取消</el-button>
        <el-button type="danger" :disabled="auditing" @click="doAudit(2)">驳回</el-button>
        <el-button type="primary" :disabled="auditing" @click="doAudit(1)">通过</el-button>
      </template>
    </el-dialog>

    <!-- 关停确认 -->
    <el-dialog v-model="banVisible" title="关停商家" width="440px"
      :show-close="!closing" :close-on-click-modal="!closing" :close-on-press-escape="!closing">
      <p style="color:var(--text-secondary);margin-bottom:16px">确认关停「{{ banTarget?.name }}」？关停后将停止新销售并下架商品，已有订单仍可履约和售后。</p>
      <el-input v-model="banReason" :disabled="closing" type="textarea" :rows="2" placeholder="关停原因（选填）" />
      <template #footer>
        <el-button :disabled="closing" @click="banVisible = false">取消</el-button>
        <el-button type="danger" :loading="closing" @click="doBan">确认关停</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { auditMerchant } from './audit'

const loading = ref(false)
const loadFailed = ref(false)
const tableData = ref([])
const total = ref(0)

const route = useRoute()
const router = useRouter()
const pageSizes = [10, 20, 50, 100]
const statusFilter = computed(() => {
  const status = route.query.status
  return ['0', '1', '2', '3'].includes(status) ? Number(status) : undefined
})
const page = computed(() => {
  const value = positiveQueryInt(route.query.page)
  return value ?? 1
})
const size = computed(() => {
  const value = positiveQueryInt(route.query.size)
  return pageSizes.includes(value) ? value : pageSizes[0]
})

let latestRequest = 0
let updatingPageSize = false

const auditVisible = ref(false)
const auditing = ref(false)
const auditForm = ref({})
const auditComment = ref('')
let listToken
let auditToken

const banVisible = ref(false)
const banTarget = ref(null)
const banReason = ref('')
const closing = ref(false)
onBeforeUnmount(() => {
  auditForm.value = {}
  banTarget.value = null
})

function positiveQueryInt(value) {
  if (typeof value !== 'string' || !/^\d+$/.test(value)) return
  const number = Number(value)
  if (number > 0 && number <= 2_147_483_647) return number
}

function updateQuery(status, nextPage, nextSize) {
  return router.replace({
    query: {
      ...route.query,
      status: Number.isInteger(status) ? status : undefined,
      page: nextPage === 1 ? undefined : nextPage,
      size: nextSize === pageSizes[0] ? undefined : nextSize
    }
  })
}

async function changePageSize(nextSize) {
  updatingPageSize = true
  try {
    await updateQuery(statusFilter.value, 1, nextSize)
  } finally {
    updatingPageSize = false
  }
}

function changePage(nextPage) {
  // Element Plus can also emit a page change when the size changes.
  if (!updatingPageSize) return updateQuery(statusFilter.value, nextPage, size.value)
}

function statusType(status) {
  const map = { 0: 'warning', 1: 'success', 2: 'danger', 3: 'info' }
  return map[status] || 'info'
}

async function fetchData() {
  const request = ++latestRequest
  const token = localStorage.getItem('token')
  loading.value = true
  loadFailed.value = false
  tableData.value = []
  total.value = 0
  try {
    const { data } = await axios.get('/api/v1/admin/merchants', {
      params: { status: statusFilter.value, page: page.value, size: size.value }
    })
    if (request !== latestRequest || route.name !== 'Merchants') return
    if (data?.code !== 200) {
      loadFailed.value = true
      return
    }
    const records = data.data?.records || []
    const recordTotal = Number(data.data?.total) || records.length
    const lastPage = Math.max(1, Math.ceil(recordTotal / size.value))
    if (page.value > lastPage) {
      await updateQuery(statusFilter.value, lastPage, size.value)
      return
    }
    listToken = token
    tableData.value = records
    total.value = recordTotal
  } catch {
    if (request === latestRequest) loadFailed.value = true
  } finally {
    if (request === latestRequest) loading.value = false
  }
}

function openAudit(row) {
  if (auditing.value) return
  auditToken = listToken
  auditForm.value = { ...row }
  auditComment.value = ''
  auditVisible.value = true
}

async function doAudit(action) {
  if (auditing.value) return
  const comment = auditComment.value.trim()
  if (action === 2 && !comment) {
    ElMessage.warning('请填写驳回原因')
    return
  }
  auditing.value = true
  const target = auditForm.value
  const token = auditToken
  const isCurrent = () => target === auditForm.value && route.name === 'Merchants'
  const identityWarning = '登录身份已变更，请刷新页面后核对审核结果'
  try {
    const { warning } = await auditMerchant(target.id, action, comment, token)
    if (!isCurrent()) return
    auditVisible.value = false
    if (token !== localStorage.getItem('token')) {
      ElMessage.warning(warning ? `${identityWarning}。${warning}` : identityWarning)
      return
    }
    if (warning) ElMessage.warning(warning)
    void fetchData()
  } catch (error) {
    if (!isCurrent()) return
    if (!axios.isCancel(error) && token !== localStorage.getItem('token')) {
      ElMessage.warning(identityWarning)
      return
    }
    ElMessage.error(error.response?.data?.message || error.message || '审核提交失败')
  } finally {
    if (target === auditForm.value) auditing.value = false
  }
}

function banMerchant(row) {
  if (closing.value) return
  banTarget.value = { id: row.id, name: row.name, token: listToken }
  banReason.value = ''
  banVisible.value = true
}

async function doBan() {
  const target = banTarget.value
  if (closing.value || !banVisible.value || !target) return
  closing.value = true
  try {
    await auditMerchant(target.id, 3, banReason.value, target.token)
    if (target !== banTarget.value) return
    banVisible.value = false
    if (target.token !== localStorage.getItem('token')) {
      ElMessage.warning('登录身份已变更，请刷新页面后核对关停结果')
      return
    }
    ElMessage.success('商家已关停，商品正在下架')
    void fetchData()
  } catch (error) {
    if (target !== banTarget.value) return
    ElMessage.error(error.response?.data?.message || error.message || '关停失败')
  } finally {
    if (target === banTarget.value) closing.value = false
  }
}

watch([statusFilter, page, size], () => {
  if (route.name === 'Merchants') void fetchData()
}, { immediate: true })
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}
.toolbar-left { display: flex; gap: 12px; }

.table-card { border-radius: var(--radius-lg); }
.list-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px;
}

.merchant-cell {
  display: flex;
  align-items: center;
  gap: 14px;
}
.merchant-avatar {
  width: 44px; height: 44px;
  border-radius: var(--radius);
  overflow: hidden;
  flex-shrink: 0;
  background: var(--bg-surface);
  display: flex;
  align-items: center;
  justify-content: center;
}
.logo-img {
  width: 100%; height: 100%;
  object-fit: cover;
}
.logo-placeholder {
  font-size: 18px;
  font-weight: 700;
  color: var(--text-muted);
}
.merchant-name {
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: 2px;
}
.merchant-contact {
  font-size: 12px;
  color: var(--text-muted);
}

.id-text {
  font-size: 12px;
  color: var(--text-muted);
}
.actions {
  display: flex;
  gap: 4px;
}

.audit-info {
  background: var(--bg-surface);
  border-radius: var(--radius);
  padding: 16px 20px;
}
.audit-row {
  display: flex;
  padding: 6px 0;
}
.audit-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-secondary);
  width: 80px;
  flex-shrink: 0;
}
.license-link {
  color: var(--accent);
  font-weight: 500;
  text-decoration: none;
}
.license-link:hover { text-decoration: underline; }
.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}
</style>
