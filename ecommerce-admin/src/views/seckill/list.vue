<template>
  <div class="page-container">
    <div class="page-header">
      <div>
        <h2 class="section-label">秒杀管理</h2>
        <p class="page-desc">{{ pageDesc }}</p>
      </div>
      <div class="header-actions">
        <el-button @click="showSessionDialog = true">新建场次</el-button>
        <el-button type="primary" @click="openItemDialog">添加商品</el-button>
      </div>
    </div>

    <el-tabs v-model="activeTab">
      <el-tab-pane label="秒杀场次" name="session">
        <el-card shadow="never" class="table-card">
          <div v-if="sessionList.error">
            <span role="alert">{{ sessionList.error }}</span>
            <el-button link type="primary" :loading="sessionList.loading" @click="!sessionList.loading && fetchSessions()">重试</el-button>
          </div>
          <el-table v-else :data="sessionList.records" border stripe v-loading="sessionList.loading">
            <el-table-column prop="id" label="ID" width="180" />
            <el-table-column prop="name" label="场次名称" min-width="180" />
            <el-table-column label="时间" width="320">
              <template #default="{ row }">
                {{ formatDateTime(row.startTime) }} ~ {{ formatDateTime(row.endTime) }}
              </template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="sessionStatusType(sessionStatus(row))">{{ sessionStatusLabel(sessionStatus(row)) }}</el-tag>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="!sessionList.error" class="pagination-row">
            <el-pagination
              v-model:current-page="sessionList.page"
              v-model:page-size="sessionList.size"
              :page-sizes="[10, 20, 50, 100]"
              :total="sessionList.total"
              layout="total, sizes, prev, pager, next, jumper"
              @size-change="sessionList.page = 1"
              @change="fetchSessions"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="秒杀商品" name="item">
        <el-card shadow="never" class="table-card">
          <div v-if="itemList.error">
            <span role="alert">{{ itemList.error }}</span>
            <el-button link type="primary" :loading="itemList.loading" @click="!itemList.loading && fetchItems()">重试</el-button>
          </div>
          <el-table v-else :data="itemList.records" border stripe v-loading="itemList.loading">
            <el-table-column prop="id" label="ID" width="180" />
            <el-table-column prop="name" label="商品名称" min-width="180" />
            <el-table-column label="原价/秒杀价" width="180">
              <template #default="{ row }">
                <del class="text-muted">{{ row.originalPrice }}</del>
                <span class="price-text">{{ row.seckillPrice }}</span>
              </template>
            </el-table-column>
            <el-table-column label="库存" width="120">
              <template #default="{ row }">{{ row.remainingCount }}/{{ row.stockCount }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">{{ row.status === 1 ? '启用' : '禁用' }}</template>
            </el-table-column>
          </el-table>

          <div v-if="!itemList.error" class="pagination-row">
            <el-pagination
              v-model:current-page="itemList.page"
              v-model:page-size="itemList.size"
              :page-sizes="[10, 20, 50, 100]"
              :total="itemList.total"
              layout="total, sizes, prev, pager, next, jumper"
              @size-change="itemList.page = 1"
              @change="fetchItems"
            />
          </div>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="showSessionDialog" title="新建秒杀场次" width="520px"
      :show-close="!savingSession" :close-on-click-modal="!savingSession" :close-on-press-escape="!savingSession">
      <el-form :model="sessionForm" label-width="90px" :disabled="savingSession">
        <el-form-item label="场次名称" required>
          <el-input v-model="sessionForm.name" />
        </el-form-item>
        <el-form-item label="开始时间" required>
          <el-date-picker v-model="sessionForm.startTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
        </el-form-item>
        <el-form-item label="结束时间" required>
          <el-date-picker v-model="sessionForm.endTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" style="width: 100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="savingSession" @click="showSessionDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingSession" @click="saveSession">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showItemDialog" title="添加秒杀商品" width="520px"
      :show-close="!savingItem" :close-on-click-modal="!savingItem" :close-on-press-escape="!savingItem">
      <el-form :model="itemForm" label-width="90px" :disabled="savingItem">
        <el-form-item label="场次">
          <el-select
            v-model="itemForm.sessionId"
            :loading="sessionOptions.loading"
            :disabled="savingItem || !!sessionOptions.error"
            placeholder="请选择场次"
            style="width: 100%"
          >
            <el-option v-for="session in sessionOptions.records" :key="session.id" :label="session.name" :value="session.id" />
          </el-select>
          <div v-if="sessionOptions.error">
            <span role="alert">{{ sessionOptions.error }}</span>
            <el-button link type="primary" :loading="sessionOptions.loading" @click="!sessionOptions.loading && fetchSessionOptions()">重试</el-button>
          </div>
          <el-pagination
            v-else
            v-model:current-page="sessionOptions.page"
            :disabled="savingItem"
            :page-size="sessionOptions.size"
            :total="sessionOptions.total"
            layout="prev, pager, next"
            hide-on-single-page
            @current-change="fetchSessionOptions"
          />
        </el-form-item>
        <el-form-item label="商品名称">
          <el-input v-model="itemForm.name" />
        </el-form-item>
        <el-form-item label="SPU ID">
          <el-input v-model.trim="itemForm.spuId" inputmode="numeric" />
        </el-form-item>
        <el-form-item label="SKU ID">
          <el-input v-model.trim="itemForm.skuId" inputmode="numeric" />
        </el-form-item>
        <el-form-item label="原价">
          <el-input-number v-model="itemForm.originalPrice" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="秒杀价">
          <el-input-number v-model="itemForm.seckillPrice" :precision="2" style="width: 100%" />
        </el-form-item>
        <el-form-item label="库存">
          <el-input-number v-model="itemForm.stockCount" style="width: 100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="savingItem" @click="showItemDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingItem" :disabled="itemForm.sessionId == null" @click="saveItem">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElDatePicker, ElMessage } from 'element-plus'
import axios from 'axios'
import { formatDateTime } from '@/utils/dateTime'
import { isPositiveLongId } from '@/utils/ids'

const route = useRoute()
const isMerchantView = computed(() => route.path.startsWith('/merchant/seckill'))
const pageDesc = computed(() => (isMerchantView.value
  ? '管理当前商家的秒杀场次和商品'
  : '管理平台统一秒杀活动'))
const sessionUrl = computed(() => (isMerchantView.value ? '/api/v1/admin/merchant/seckill/sessions' : '/api/v1/admin/seckill/sessions'))
const itemUrl = computed(() => (isMerchantView.value ? '/api/v1/admin/merchant/seckill/items' : '/api/v1/admin/seckill/items'))

function createPageState() {
  return reactive({ page: 1, size: 10, total: 0, records: [], loading: false, error: '', requestId: 0 })
}

const sessionList = createPageState()
const itemList = createPageState()
const sessionOptions = createPageState()
const activeTab = ref('session')
const showSessionDialog = ref(false)
const showItemDialog = ref(false)
const savingItem = ref(false)
const savingSession = ref(false)
const now = ref(Date.now())
let clock
const sessionForm = ref(defaultSessionForm())
const itemForm = ref(defaultItemForm())
const maxStockCount = 2147483647

function defaultSessionForm() {
  return { name: '', startTime: '', endTime: '' }
}

function defaultItemForm() {
  return {
    sessionId: null,
    name: '',
    spuId: '',
    skuId: '',
    originalPrice: 0,
    seckillPrice: 0,
    stockCount: 100,
    status: 1
  }
}

function sessionStatusLabel(status) {
  return {
    0: '未开始',
    1: '进行中',
    2: '已结束'
  }[status] || '未知'
}

function sessionStatus(session) {
  if (Number(session.status) === 2) return 2
  const parse = value => {
    if (typeof value !== 'string') return NaN
    const time = value.replace(' ', 'T')
    return Date.parse(/(Z|[+-]\d{2}:?\d{2})$/i.test(time) ? time : `${time}+08:00`)
  }
  const start = parse(session.startTime)
  const end = parse(session.endTime)
  if (!Number.isFinite(start) || !Number.isFinite(end) || start > end) return null
  if (now.value > end) return 2
  return now.value >= start ? 1 : 0
}

function sessionStatusType(status) {
  return {
    0: 'warning',
    1: 'success',
    2: 'info'
  }[status] || 'info'
}

async function fetchPage(state, url, errorMessage) {
  const requestId = ++state.requestId
  state.loading = true
  try {
    const { data } = await axios.get(url, {
      params: { page: state.page, size: state.size }
    })
    if (requestId !== state.requestId) return
    if (data?.code !== 200) throw new Error(data?.message || errorMessage)
    state.error = ''
    state.records = data.data?.records || []
    state.total = Number(data.data?.total) || state.records.length
  } catch (error) {
    if (requestId === state.requestId) {
      state.records = []
      state.total = 0
      state.error = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || errorMessage
    }
  } finally {
    if (requestId === state.requestId) state.loading = false
  }
}

function fetchSessions() {
  return fetchPage(sessionList, sessionUrl.value, '秒杀场次加载失败')
}

function fetchItems() {
  return fetchPage(itemList, itemUrl.value, '秒杀商品加载失败')
}

function fetchSessionOptions() {
  return fetchPage(sessionOptions, sessionUrl.value, '可选秒杀场次加载失败')
}

function openItemDialog() {
  sessionOptions.page = 1
  sessionOptions.total = 0
  sessionOptions.records = []
  sessionOptions.error = ''
  showItemDialog.value = true
  fetchSessionOptions()
}

async function saveSession() {
  if (savingSession.value) return
  const name = sessionForm.value.name.trim()
  const { startTime, endTime } = sessionForm.value
  if (!name) {
    ElMessage.error('请输入场次名称')
    return
  }
  if (!startTime || !endTime) {
    ElMessage.error(!startTime ? '请选择开始时间' : '请选择结束时间')
    return
  }
  if (endTime <= startTime) {
    ElMessage.error('结束时间必须晚于开始时间')
    return
  }
  savingSession.value = true
  try {
    const { data } = await axios.post(sessionUrl.value, { name, startTime, endTime, status: 0 })
    if (data.code !== 200) throw new Error(data.message || '场次保存失败')
    ElMessage.success('场次已保存')
    showSessionDialog.value = false
    sessionForm.value = defaultSessionForm()
    fetchSessions()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '场次保存失败')
  } finally {
    savingSession.value = false
  }
}

async function saveItem() {
  if (savingItem.value) return
  const { spuId, skuId, originalPrice, seckillPrice, stockCount } = itemForm.value
  const name = itemForm.value.name.trim()
  if (!name) {
    ElMessage.error('请输入商品名称')
    return
  }
  if (!isPositiveLongId(spuId) || !isPositiveLongId(skuId)) {
    ElMessage.error('请输入有效的 SPU ID 和 SKU ID')
    return
  }
  if (!Number.isFinite(originalPrice) || originalPrice < 0) {
    ElMessage.error('请输入有效的原价')
    return
  }
  if (!Number.isFinite(seckillPrice) || seckillPrice < 0) {
    ElMessage.error('请输入有效的秒杀价')
    return
  }
  if (!Number.isInteger(stockCount) || stockCount < 1 || stockCount > maxStockCount) {
    ElMessage.error(`库存必须为 1 到 ${maxStockCount} 的整数`)
    return
  }
  savingItem.value = true
  try {
    const { data } = await axios.post(itemUrl.value, {
      ...itemForm.value,
      name,
      remainingCount: stockCount
    })
    if (data?.code !== 200) {
      ElMessage.error(data?.message || '秒杀商品保存失败')
      return
    }
    ElMessage.success('秒杀商品已保存')
    showItemDialog.value = false
    itemForm.value = defaultItemForm()
    fetchItems()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || '秒杀商品保存失败')
  } finally {
    savingItem.value = false
  }
}

onMounted(() => {
  clock = setInterval(() => { now.value = Date.now() }, 1000)
  fetchSessions()
  fetchItems()
})
onUnmounted(() => {
  clearInterval(clock)
  sessionList.requestId++
  itemList.requestId++
  sessionOptions.requestId++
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
.header-actions {
  display: flex;
  gap: 12px;
}
.table-card { border-radius: var(--radius-lg); }
.pagination-row {
  padding: 18px 24px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
  background: var(--bg-card);
}
.text-muted { color: var(--text-muted); }
.price-text {
  margin-left: 8px;
  font-weight: 700;
  color: var(--red);
}
</style>
