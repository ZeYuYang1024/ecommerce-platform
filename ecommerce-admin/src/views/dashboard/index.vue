<template>
  <div class="dashboard">
    <div class="greeting">
      <h1>{{ greeting }}，{{ username }}</h1>
      <p>{{ isOps ? '平台运营概览' : '平台管理后台 · 商家入驻审核' }}</p>
    </div>

    <div class="stat-grid" :class="{ interactive: !isOps }">
      <div class="stat-card" @click="!isOps && $router.push('/merchants?status=1')">
        <div class="stat-icon-box" style="background: rgba(200, 150, 62, 0.12); color: var(--accent);">
          <el-icon :size="24"><Shop /></el-icon>
        </div>
        <div class="stat-body">
          <div class="stat-value font-mono">{{ merchantCount }}</div>
          <div class="stat-label">入驻商家</div>
        </div>
        <div class="stat-spark"></div>
      </div>
      <div class="stat-card warn" @click="!isOps && $router.push('/merchants?status=0')">
        <div class="stat-icon-box" style="background: rgba(217, 119, 6, 0.10); color: var(--orange);">
          <el-icon :size="24"><Clock /></el-icon>
        </div>
        <div class="stat-body">
          <div class="stat-value font-mono" style="color: var(--orange);">{{ pendingAuditCount }}</div>
          <div class="stat-label">待审核</div>
        </div>
        <div class="stat-spark orange"></div>
      </div>
      <div class="stat-card" @click="!isOps && $router.push('/products')">
        <div class="stat-icon-box" style="background: rgba(5, 150, 105, 0.10); color: var(--green);">
          <el-icon :size="24"><Goods /></el-icon>
        </div>
        <div class="stat-body">
          <div class="stat-value font-mono">{{ productCount }}</div>
          <div class="stat-label">平台商品</div>
        </div>
        <div class="stat-spark green"></div>
      </div>
      <div class="stat-card" @click="!isOps && $router.push('/users')">
        <div class="stat-icon-box" style="background: rgba(59, 130, 246, 0.10); color: var(--blue);">
          <el-icon :size="24"><User /></el-icon>
        </div>
        <div class="stat-body">
          <div class="stat-value font-mono">{{ userCount }}</div>
          <div class="stat-label">注册用户</div>
        </div>
        <div class="stat-spark blue"></div>
      </div>
    </div>

    <!-- Bento-style second row -->
    <div class="bento-grid">
      <div v-if="quickLinks.length" class="quick-card">
        <div class="quick-info">
          <h2>快速操作</h2>
          <p v-if="!isOps">审核商家入驻 · 管理平台类目</p>
        </div>
        <div class="quick-links">
          <el-button v-for="(link, index) in quickLinks" :key="link.title" :type="index === 0 ? 'primary' : 'default'"
            size="large" @click="$router.push(link.to)">
            <el-icon style="margin-right:6px"><component :is="link.icon" /></el-icon> {{ link.title }}
          </el-button>
        </div>
      </div>

      <div class="info-card">
        <div class="info-icon">
          <el-icon :size="20"><InfoFilled /></el-icon>
        </div>
        <div class="info-body">
          <span class="info-title">统计数据</span>
          <span class="info-desc" role="status">{{ statsStatus }}</span>
          <el-button v-if="statsUnavailable" text type="primary" :loading="statsLoading" @click="loadStats">重试统计</el-button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import axios from 'axios'

const { userType, opsMenu } = useRoute().meta
const isOps = userType === 'ops'
const quickLinks = isOps
  ? opsMenu.filter(entry => entry.name !== 'Dashboard').slice(0, 3).map(entry => ({ ...entry, to: { name: entry.name } }))
  : [
      { title: '商家审核', icon: 'Shop', to: '/merchants?status=0' },
      { title: '类目管理', icon: 'Grid', to: '/categories' },
      { title: '用户管理', icon: 'User', to: '/users' },
    ]

const username = ref(localStorage.getItem('username') || '管理员')
const merchantCount = ref('--')
const pendingAuditCount = ref('--')
const productCount = ref('--')
const userCount = ref('--')
const statsLoading = ref(true)
const statsUnavailable = computed(() => [merchantCount, pendingAuditCount, productCount, userCount].some(value => value.value === '暂不可用'))
const statsStatus = computed(() => statsLoading.value ? '正在加载统计' : statsUnavailable.value ? '部分或全部统计暂不可用' : '统计已加载')

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 12) return '早上好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

async function loadStats() {
  statsLoading.value = true
  let stats
  try {
    const { data } = await axios.get('/api/v1/admin/dashboard/stats')
    if (data?.code === 200) stats = data.data
  } catch {}
  merchantCount.value = stats?.merchantCount ?? '暂不可用'
  pendingAuditCount.value = stats?.pendingAuditCount ?? '暂不可用'
  productCount.value = stats?.productCount ?? '暂不可用'
  userCount.value = stats?.userCount ?? '暂不可用'
  statsLoading.value = false
}
onMounted(loadStats)
</script>

<style scoped>
.dashboard {
  max-width: 960px;
}

.greeting {
  margin-bottom: 32px;
}
.greeting h1 {
  font-size: 30px;
  font-weight: 800;
  color: var(--text-primary);
  letter-spacing: -0.03em;
  margin-bottom: 6px;
}
.greeting p {
  font-size: 14px;
  color: var(--text-muted);
  font-weight: 500;
}

/* Stat cards — 4-col grid */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
  margin-bottom: 20px;
}
.stat-card {
  background: var(--bg-card);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xl);
  padding: 24px 20px;
  display: flex;
  align-items: center;
  gap: 18px;
  transition: all var(--transition-fast);
  box-shadow: var(--shadow-xs);
  position: relative;
  overflow: hidden;
  cursor: default;
}
.interactive .stat-card {
  cursor: pointer;
}
.interactive .stat-card:hover {
  border-color: var(--border-default);
  box-shadow: var(--shadow-md);
  transform: translateY(-2px);
}
.stat-icon-box {
  width: 52px;
  height: 52px;
  border-radius: var(--radius-lg);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.stat-spark {
  position: absolute;
  right: -8px;
  bottom: -8px;
  width: 64px;
  height: 64px;
  border-radius: 50%;
  background: radial-gradient(circle, var(--accent-glow) 0%, transparent 70%);
  opacity: 0.4;
}
.stat-spark.green { background: radial-gradient(circle, rgba(5, 150, 105, 0.12) 0%, transparent 70%); }
.stat-spark.blue { background: radial-gradient(circle, rgba(59, 130, 246, 0.12) 0%, transparent 70%); }
.stat-spark.orange { background: radial-gradient(circle, rgba(217, 119, 6, 0.12) 0%, transparent 70%); }
.stat-value {
  font-size: 28px;
  font-weight: 800;
  color: var(--text-primary);
  line-height: 1.1;
}
.stat-label {
  font-size: 12.5px;
  color: var(--text-muted);
  margin-top: 3px;
  font-weight: 500;
}

/* Bento grid — 2 cards side by side */
.bento-grid {
  display: grid;
  grid-template-columns: 1fr 280px;
  gap: 16px;
}

.quick-card {
  background: var(--bg-card);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xl);
  padding: 32px 36px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  box-shadow: var(--shadow-xs);
  transition: all var(--transition-fast);
}
.quick-card:hover {
  box-shadow: var(--shadow);
}
.quick-info h2 {
  font-size: 18px;
  font-weight: 700;
  color: var(--text-primary);
  margin-bottom: 6px;
}
.quick-info p {
  font-size: 13px;
  color: var(--text-muted);
}
.quick-links {
  display: flex;
  gap: 10px;
  flex-shrink: 0;
}

/* System status card */
.info-card {
  background: var(--bg-card);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xl);
  padding: 24px 28px;
  display: flex;
  align-items: center;
  gap: 16px;
  box-shadow: var(--shadow-xs);
  transition: all var(--transition-fast);
}
.info-card:hover {
  box-shadow: var(--shadow);
}
.info-icon {
  width: 44px;
  height: 44px;
  border-radius: var(--radius-lg);
  background: var(--bg-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-secondary);
  flex-shrink: 0;
}
.info-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.info-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
}
.info-desc {
  font-size: 12px;
  color: var(--text-muted);
}
</style>
