<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">积分流水</span>
        <p class="page-desc">查看全平台积分变动记录</p>
      </div>
      <div class="toolbar-right">
        <el-button type="primary" @click="openGrant">手动发放积分</el-button>
      </div>
    </div>

    <div class="filter-row">
      <el-input v-model="filterUserId" placeholder="用户ID" clearable style="width:200px" @change="handleFilterChange" />
      <el-select v-model="filterSource" placeholder="来源类型" clearable style="width:140px" @change="handleFilterChange">
        <el-option label="订单" value="ORDER" />
        <el-option label="退款" value="REFUND" />
        <el-option label="签到" value="CHECKIN" />
        <el-option label="评价" value="REVIEW" />
        <el-option label="营销活动" value="CAMPAIGN" />
        <el-option label="过期" value="EXPIRE" />
      </el-select>
    </div>

    <el-card shadow="never" style="margin-top:16px">
      <div v-if="loadError" class="list-error">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="transactions" v-loading="loading" :empty-text="loading ? '加载中…' : '暂无数据'">
        <el-table-column label="流水ID" width="200">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column label="方向" width="80">
          <template #default="{ row }">
            <el-tag :type="row.direction === 'EARN' ? 'success' : row.direction === 'SPEND' ? 'warning' : 'info'" size="small" effect="light">
              {{ dirLabel(row.direction) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="数量" width="100">
          <template #default="{ row }">
            <span class="font-mono" :style="{ color: row.direction === 'EARN' ? 'var(--green)' : 'var(--red)', fontWeight: 600 }">
              {{ row.direction === 'EARN' ? '+' : '-' }}{{ row.amount }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="变动后余额" width="120">
          <template #default="{ row }">
            <span class="font-mono value-text">{{ row.balanceAfter }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="sourceType" label="来源" width="100" />
        <el-table-column prop="sourceId" label="来源ID" width="140">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.sourceId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="180" />
        <el-table-column label="过期时间" width="180">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ row.expireAt || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="180">
          <template #default="{ row }">
            <span class="font-mono time-text">{{ row.createdAt }}</span>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!loading && !loadError" class="pagination-row">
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

    <el-dialog v-model="grantVisible" title="手动发放积分" width="440px" destroy-on-close
      :show-close="!granting" :close-on-click-modal="!granting" :close-on-press-escape="!granting">
      <p class="page-desc">同一用户使用相同来源标识只发放一次。实际到账积分受会员积分倍率影响。</p>
      <el-form :model="grantForm" :disabled="granting" label-width="100px">
        <el-form-item label="用户ID" required>
          <el-input v-model="grantForm.userId" placeholder="请输入用户ID" />
        </el-form-item>
        <el-form-item label="积分数量" required>
          <el-input-number v-model="grantForm.amount" style="width:100%" />
        </el-form-item>
        <el-form-item label="来源标识" required>
          <el-input v-model="grantForm.sourceId" placeholder="如活动ID" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="grantForm.remark" placeholder="发放原因" />
        </el-form-item>
      </el-form>
      <el-alert v-if="grantError" :title="grantError" type="error" :closable="false" show-icon />
      <template #footer>
        <el-button :disabled="granting" @click="grantVisible = false">取消</el-button>
        <el-button type="primary" @click="doGrant" :loading="granting">确认发放</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onUnmounted } from 'vue'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { isPositiveLongId } from '@/utils/ids'

const transactions = ref([])
const loading = ref(false)
const loadError = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const filterUserId = ref('')
const filterSource = ref('')
let latestListRequest = 0

const grantVisible = ref(false)
const granting = ref(false)
const grantError = ref('')
const grantForm = ref({ userId: '', amount: 10, sourceId: '', remark: '' })
const maxGrantAmount = 2147483647

function dirLabel(d) {
  const map = { EARN: '获取', SPEND: '消耗', EXPIRE: '过期' }
  return map[d] || d
}

function handleSizeChange() {
  page.value = 1
  fetchData()
}

function handleFilterChange() {
  page.value = 1
  fetchData()
}

async function fetchData() {
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  transactions.value = []
  total.value = 0
  try {
    const params = { page: page.value, size: size.value }
    if (filterUserId.value) params.userId = filterUserId.value
    if (filterSource.value) params.sourceType = filterSource.value
    const { data } = await axios.get('/api/v1/admin/member/points/transactions', { params })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    transactions.value = data.data?.records || []
    total.value = Number(data.data?.total) || transactions.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '积分流水加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

function openGrant() {
  grantForm.value = { userId: '', amount: 10, sourceId: '', remark: '' }
  grantError.value = ''
  grantVisible.value = true
}

async function doGrant() {
  if (granting.value) return
  const { amount, sourceId, remark } = grantForm.value
  const userId = grantForm.value.userId.trim()
  if (!userId || amount == null || !sourceId.trim()) {
    grantError.value = '请填写用户ID、积分数量和来源标识'
    return
  }
  if (!isPositiveLongId(userId)) {
    grantError.value = '请输入有效的用户ID'
    return
  }
  if (!Number.isInteger(amount) || amount < 1 || amount > maxGrantAmount) {
    grantError.value = `积分数量须为 1 到 ${maxGrantAmount} 的整数`
    return
  }
  if (sourceId.length > 64) {
    grantError.value = '来源标识不能超过 64 个字符'
    return
  }
  grantError.value = ''
  granting.value = true
  try {
    const { data } = await axios.post('/api/v1/admin/member/points/grant', {
      userId, amount, sourceId, remark,
    })
    if (data?.code !== 200) throw new Error(data?.message || '发放失败')
    ElMessage.success('发放请求已处理，请在积分流水中核对实际到账积分')
    grantVisible.value = false
    fetchData()
  } catch (error) {
    grantError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '发放失败'
  } finally { granting.value = false }
}

fetchData()
onUnmounted(() => { latestListRequest++ })
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.toolbar-right { display: flex; gap: 12px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.filter-row { display: flex; gap: 12px; margin-bottom: 0; }
.font-mono { font-family: var(--font-mono); font-size: 13px; }
.value-text { font-size: 14px; color: var(--text-primary); }
.id-text { font-size: 12px; color: var(--text-muted); }
.time-text { font-size: 12px; color: var(--text-secondary); }
.list-error { display: flex; justify-content: center; align-items: center; gap: 12px; padding: 24px; }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
</style>
