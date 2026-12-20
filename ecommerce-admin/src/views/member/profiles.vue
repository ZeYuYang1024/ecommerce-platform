<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">用户会员列表</span>
        <p class="page-desc">查看用户等级、成长值与积分余额</p>
      </div>
      <div class="toolbar-right">
        <template v-if="levelsError">
          <span role="alert">{{ levelsError }}</span>
          <el-button link type="primary" @click="fetchLevels">重试加载等级</el-button>
        </template>
        <el-select v-else v-model="filterLevel" placeholder="筛选等级" clearable style="width: 140px"
          :loading="levelsLoading" @change="handleFilterChange">
          <el-option v-for="level in levels" :key="level.levelCode" :label="level.name" :value="level.levelCode" />
        </el-select>
      </div>
    </div>

    <el-card shadow="never">
      <div v-if="loadError" class="list-error">
        <span role="alert">{{ loadError }}</span>
        <el-button link type="primary" @click="fetchData">重试</el-button>
      </div>
      <el-table v-else :data="profiles" v-loading="loading" :empty-text="loading ? '加载中…' : '暂无数据'">
        <el-table-column label="用户ID" width="200">
          <template #default="{ row }">
            <span class="font-mono id-text">{{ row.userId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="当前等级" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.level" :type="tagType(row.level.sortOrder)" effect="light">{{ row.level.name }}</el-tag>
            <span v-else class="empty-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="成长值" width="140">
          <template #default="{ row }">
            <div>
              <span class="font-mono value-text">{{ row.growthValue }}</span>
              <span v-if="row.growthPercent !== null" class="progress-hint">&nbsp;/ {{ row.nextLevelGrowth }}</span>
            </div>
            <el-progress
              v-if="row.growthPercent !== null"
              :percentage="row.growthPercent"
              :stroke-width="4"
              :show-text="false"
              style="margin-top: 4px"
            />
          </template>
        </el-table-column>
        <el-table-column label="累计成长值" width="120">
          <template #default="{ row }">
            <span class="font-mono value-text">{{ row.totalGrowthValue }}</span>
          </template>
        </el-table-column>
        <el-table-column label="可用积分" width="120">
          <template #default="{ row }">
            <span class="font-mono value-text accent-text">{{ row.availablePoints }}</span>
          </template>
        </el-table-column>
        <el-table-column label="累计获取" width="110">
          <template #default="{ row }">
            <span class="font-mono value-text">{{ row.totalEarnedPoints }}</span>
          </template>
        </el-table-column>
        <el-table-column label="累计消耗" width="110">
          <template #default="{ row }">
            <span class="font-mono value-text">{{ row.totalSpentPoints }}</span>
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
  </div>
</template>

<script setup>
import { ref, onUnmounted } from 'vue'
import axios from 'axios'

const profiles = ref([])
const loading = ref(false)
const loadError = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const levels = ref([])
const levelsLoading = ref(false)
const levelsError = ref('')
const filterLevel = ref('')
let latestListRequest = 0

function tagType(order) {
  const map = { 2: 'success', 3: 'warning', 4: 'danger' }
  return map[order] || 'primary'
}

function growthPercent({ growthValue, nextLevelGrowth }) {
  const threshold = Number(nextLevelGrowth)
  const growth = Number(growthValue)
  if (!Number.isFinite(threshold) || threshold <= 0 || !Number.isFinite(growth)) return null
  return Math.max(0, Math.min(100, Math.round((growth / threshold) * 100)))
}

function handleSizeChange() {
  page.value = 1
  fetchData()
}

function handleFilterChange() {
  page.value = 1
  fetchData()
}

async function fetchLevels() {
  levelsLoading.value = true
  levelsError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/member/levels')
    if (data?.code !== 200 || !Array.isArray(data.data)) throw new Error(data?.message)
    levels.value = data.data
  } catch (error) {
    levelsError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '会员等级加载失败'
  } finally {
    levelsLoading.value = false
  }
}

async function fetchData() {
  const requestId = ++latestListRequest
  loading.value = true
  loadError.value = ''
  profiles.value = []
  total.value = 0
  try {
    const params = { page: page.value, size: size.value }
    if (filterLevel.value) {
      params.levelCode = filterLevel.value
    }
    const { data } = await axios.get('/api/v1/admin/member/profiles', { params })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message)
    profiles.value = (data.data?.records || []).map(row => ({ ...row, growthPercent: growthPercent(row) }))
    total.value = Number(data.data?.total) || profiles.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '会员列表加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

fetchLevels()
fetchData()
onUnmounted(() => { latestListRequest++ })
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.font-mono { font-family: var(--font-mono); font-size: 13px; }
.value-text { font-size: 14px; color: var(--text-primary); }
.id-text { font-size: 12px; color: var(--text-muted); }
.progress-hint { font-size: 12px; color: var(--text-muted); }
.accent-text { color: var(--accent); font-weight: 600; }
.empty-text { color: var(--text-muted); }
.list-error { display: flex; justify-content: center; align-items: center; gap: 12px; padding: 24px; }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
</style>
