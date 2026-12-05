<template>
  <div class="merchant-dashboard">
    <div class="greeting">
      <h1>商家中心</h1>
      <p>{{ shopName }} · 管理您的店铺</p>
    </div>

    <div class="stat-grid">
      <div v-for="stat in stats" :key="stat.label" class="stat-card">
        <div class="stat-icon-box" :style="{ background: stat.background, color: stat.color }">
          <el-icon :size="24"><component :is="stat.icon" /></el-icon>
        </div>
        <div class="stat-body">
          <div class="stat-value" :class="{ 'is-placeholder': stat.total == null || stat.failed }">
            {{ stat.failed ? '暂不可用' : stat.total ?? '加载中…' }}
          </div>
          <div class="stat-label">{{ stat.label }}</div>
          <el-button v-if="stat.failed" text type="primary" size="small" :aria-label="`重试${stat.label}统计`"
            @click="loadStat(stat)">重试</el-button>
        </div>
      </div>
    </div>

    <div class="quick-grid">
      <el-card shadow="never" class="quick-card" @click="$router.push('/merchant/products')">
        <el-icon :size="28"><Plus /></el-icon>
        <span>发布商品</span>
      </el-card>
      <el-card shadow="never" class="quick-card" @click="$router.push('/merchant/orders')">
        <el-icon :size="28"><Document /></el-icon>
        <span>查看订单</span>
      </el-card>
      <el-card shadow="never" class="quick-card" @click="$router.push('/merchant/shop')">
        <el-icon :size="28"><Setting /></el-icon>
        <span>店铺设置</span>
      </el-card>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import axios from 'axios'

const shopName = ref('我的店铺')
const products = '/api/v1/admin/merchant/products'
const orders = '/api/v1/admin/merchant/orders'
const stats = reactive([
  { label: '在售商品', icon: 'Goods', background: 'rgba(5,150,105,0.1)', color: '#059669', url: products, status: 1, total: null, failed: false },
  { label: '总订单', icon: 'Document', background: 'rgba(59,130,246,0.1)', color: '#3b82f6', url: orders, total: null, failed: false },
  { label: '待付款', icon: 'Clock', background: 'rgba(217,119,6,0.1)', color: '#d97706', url: orders, status: 0, total: null, failed: false },
])

async function loadStat(stat) {
  stat.failed = false
  try {
    const { data } = await axios.get(stat.url, { params: { page: 1, size: 1, status: stat.status } })
    const total = data?.data?.total
    if (data?.code === 200 && (typeof total === 'number' || typeof total === 'string') && /^\d+$/.test(total)) {
      stat.total = total
      return
    }
  } catch {
    // 单项统计请求失败时允许单独重试。
  }
  stat.failed = true
}

onMounted(() => {
  stats.forEach(loadStat)
})
</script>

<style scoped>
.merchant-dashboard { max-width: 800px; }
.greeting { margin-bottom: 32px; }
.greeting h1 { font-size: 28px; font-weight: 800; color: var(--text-primary); }
.greeting p { font-size: 14px; color: var(--text-muted); margin-top: 4px; }
.stat-grid { display: grid; grid-template-columns: repeat(3,1fr); gap: 16px; margin-bottom: 28px; }
.stat-card { background: var(--bg-card); border: 1px solid var(--border-subtle); border-radius: var(--radius-xl); padding: 24px; display: flex; align-items: center; gap: 16px; }
.stat-icon-box { width: 48px; height: 48px; border-radius: var(--radius-lg); display: flex; align-items: center; justify-content: center; }
.stat-value { font-size: 28px; font-weight: 800; color: var(--text-primary); }
.stat-value.is-placeholder { font-size: 14px; font-weight: 600; color: var(--text-secondary); }
.stat-label { font-size: 13px; color: var(--text-muted); margin-top: 2px; }
.quick-grid { display: grid; grid-template-columns: repeat(3,1fr); gap: 16px; }
.quick-card { display: flex; flex-direction: column; align-items: center; gap: 10px; padding: 32px; cursor: pointer; transition: all var(--transition-fast); border-radius: var(--radius-xl); color: var(--text-secondary); }
.quick-card:hover { border-color: var(--accent); color: var(--accent); transform: translateY(-2px); box-shadow: var(--shadow); }
.quick-card span { font-weight: 600; font-size: 14px; }
</style>
