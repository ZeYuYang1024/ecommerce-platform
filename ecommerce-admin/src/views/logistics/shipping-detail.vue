<template>
  <div class="shipping-detail">
    <el-button text @click="router.push({ name: 'LogisticsShipping' })">返回发货单列表</el-button>
    <el-card v-loading="loading">
      <template #header>发货单详情</template>
      <div v-if="error">
        <el-alert :title="error" type="error" :closable="false" />
        <el-button text @click="loadShipping">重试</el-button>
      </div>
      <template v-else-if="shipping">
        <el-descriptions border :column="2">
          <el-descriptions-item label="发货单号">{{ shipping.shippingNo }}</el-descriptions-item>
          <el-descriptions-item label="订单号">{{ shipping.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="物流公司">{{ shipping.providerName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="运单号">{{ shipping.trackingNo || '—' }}</el-descriptions-item>
          <el-descriptions-item label="发货状态">{{ shipping.shippingStatusText }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ shipping.createdAt || '—' }}</el-descriptions-item>
          <el-descriptions-item label="最新轨迹">{{ shipping.lastTraceDesc || '—' }}</el-descriptions-item>
          <el-descriptions-item v-if="shipping.outboundError" label="仓配异常">{{ shipping.outboundError }}</el-descriptions-item>
        </el-descriptions>
        <el-table :data="shipping.items || []" class="shipping-items" empty-text="暂无发货明细">
          <el-table-column prop="orderItemId" label="订单明细 ID" />
          <el-table-column prop="skuId" label="SKU ID" />
          <el-table-column prop="quantity" label="发货数量" />
        </el-table>
      </template>
      <div v-else>加载中…</div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import axios from 'axios'

const route = useRoute()
const router = useRouter()
const shipping = ref(null)
const loading = ref(false)
const error = ref('')
let requestVersion = 0

async function loadShipping() {
  const version = ++requestVersion
  shipping.value = null
  error.value = ''
  loading.value = true
  try {
    const { data } = await axios.get(`/api/v1/admin/logistics/shipping/${encodeURIComponent(route.params.id)}`)
    if (data?.code !== 200 || !data.data) throw new Error(data?.message || '发货单不存在')
    if (version === requestVersion) shipping.value = data.data
  } catch (cause) {
    if (version === requestVersion) error.value = cause.response?.data?.message || cause.message || '发货单加载失败'
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

watch(() => route.params.id, id => {
  if (id) void loadShipping()
}, { immediate: true })
</script>

<style scoped>
.shipping-detail { display: grid; gap: 12px; }
.shipping-detail > .el-button { justify-self: start; }
.shipping-items { margin-top: 20px; }
</style>
