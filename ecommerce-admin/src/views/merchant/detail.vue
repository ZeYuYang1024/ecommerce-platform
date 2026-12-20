<template>
  <div class="merchant-detail" v-loading="loading">
    <div class="detail-header">
      <el-button text @click="$router.back()"><el-icon><ArrowLeft /></el-icon> 返回</el-button>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon>
      <el-button text type="primary" @click="loadDetail">重新加载</el-button>
    </el-alert>
    <el-card v-else-if="merchant" class="detail-card">
      <div class="merchant-hero">
        <div class="hero-logo">
          <img v-if="merchant.logo" :src="merchant.logo" />
          <span v-else class="logo-fallback">{{ merchant.name?.charAt(0) }}</span>
        </div>
        <div>
          <h2>{{ merchant.name }}</h2>
          <el-tag :type="statusType(merchant.status)" size="small" style="margin-top:4px">{{ merchant.statusText }}</el-tag>
        </div>
      </div>

      <el-descriptions :column="2" border class="info-table">
        <el-descriptions-item label="商家 ID">{{ merchant.id }}</el-descriptions-item>
        <el-descriptions-item label="联系人">{{ merchant.contactName }}</el-descriptions-item>
        <el-descriptions-item label="联系电话">{{ merchant.contactPhone }}</el-descriptions-item>
        <el-descriptions-item label="入驻时间">{{ merchant.createdAt }}</el-descriptions-item>
        <el-descriptions-item v-if="merchant.businessLicense" label="营业执照" :span="2">
          <a :href="merchant.businessLicense" target="_blank" class="license-link">查看营业执照</a>
        </el-descriptions-item>
        <el-descriptions-item v-if="merchant.reason" label="审核/关停原因" :span="2">
          <span style="color:var(--text-secondary)">{{ merchant.reason }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <div class="detail-actions" v-if="merchant.status === 0">
        <el-input v-model="auditComment" :disabled="auditing" type="textarea" :rows="2" placeholder="审核意见（驳回时必填）" style="margin-bottom:12px" />
        <el-button type="danger" :disabled="auditing" @click="doAudit(2)">驳回</el-button>
        <el-button type="primary" :disabled="auditing" @click="doAudit(1)">通过审核</el-button>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, watch, onUnmounted } from 'vue'
import { useRoute } from 'vue-router'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { auditMerchant } from './audit'

const route = useRoute()
const loading = ref(false)
const loadError = ref('')
const merchant = ref(null)
const auditComment = ref('')
const auditing = ref(false)
let loadVersion = 0
let auditToken

function statusType(status) {
  const map = { 0: 'warning', 1: 'success', 2: 'danger', 3: 'info' }
  return map[status] || 'info'
}

async function loadDetail() {
  const version = ++loadVersion
  const id = route.params.id
  if (!id) return
  auditToken = localStorage.getItem('token')
  loading.value = true
  loadError.value = ''
  merchant.value = null
  auditComment.value = ''
  auditing.value = false
  try {
    const { data } = await axios.get(`/api/v1/admin/merchants/${encodeURIComponent(id)}`)
    if (version !== loadVersion) return
    if (data?.code !== 200 || !data.data) throw new Error(data?.message || '商家详情加载失败')
    if (String(data.data.id) !== id) throw new Error('商家详情与当前商家不匹配')
    merchant.value = data.data
  } catch (error) {
    if (version !== loadVersion) return
    loadError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '商家详情加载失败'
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

async function doAudit(action) {
  if (auditing.value) return
  const comment = auditComment.value.trim()
  if (action === 2 && !comment) {
    ElMessage.warning('请填写驳回原因')
    return
  }
  auditing.value = true
  const version = loadVersion
  const id = route.params.id
  const token = auditToken
  function canApplyResult() {
    if (version !== loadVersion || route.name !== 'MerchantDetail') return false
    if (route.params.id !== id || String(merchant.value?.id) !== id) return false
    if (token === localStorage.getItem('token')) return true
    ElMessage.warning('登录身份已变更，请刷新页面后核对审核结果')
    return false
  }
  try {
    const { merchant: audited, warning } = await auditMerchant(id, action, comment, token)
    if (!canApplyResult()) return
    if (audited && String(audited.id) !== id) {
      ElMessage.warning('审核返回的商家信息不匹配，请核对审核结果')
      return
    }
    if (warning) ElMessage.warning(warning)
    if (!audited && action === 1) return loadDetail()
    merchant.value = audited ?? { ...merchant.value, status: action, reason: comment }
    auditComment.value = ''
  } catch (error) {
    if (canApplyResult()) ElMessage.error(error.response?.data?.message || error.message || '审核提交失败')
  } finally {
    if (version === loadVersion) auditing.value = false
  }
}

watch(() => route.params.id, loadDetail, { immediate: true })
onUnmounted(() => { loadVersion++ })
</script>

<style scoped>
.merchant-detail { max-width: 700px; }
.detail-header { margin-bottom: 16px; }
.detail-card { padding: 0; }

.merchant-hero {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 28px;
  border-bottom: 1px solid var(--border-subtle);
}
.hero-logo {
  width: 72px; height: 72px;
  border-radius: var(--radius-lg);
  overflow: hidden;
  background: var(--bg-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.hero-logo img {
  width: 100%; height: 100%;
  object-fit: cover;
}
.logo-fallback {
  font-size: 28px;
  font-weight: 700;
  color: var(--text-muted);
}
.merchant-hero h2 {
  font-size: 22px;
  font-weight: 700;
  color: var(--text-primary);
  margin-bottom: 4px;
}

.info-table {
  margin: 24px 28px;
}

.license-link {
  color: var(--accent);
  font-weight: 500;
  text-decoration: none;
}
.license-link:hover { text-decoration: underline; }

.detail-actions {
  padding: 20px 28px;
  border-top: 1px solid var(--border-subtle);
  text-align: right;
}
.detail-actions .el-button { margin-left: 10px; }
</style>
