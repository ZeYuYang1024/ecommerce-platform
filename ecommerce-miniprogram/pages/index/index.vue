<template>
  <view class="page">
    <!-- Search bar -->
    <view class="search-bar" @click="goSearch">
      <view class="search-input">搜索商品...</view>
    </view>

    <!-- Banner -->
    <swiper class="banner" indicator-dots autoplay circular interval="3000">
      <swiper-item v-for="banner in banners" :key="banner.title">
        <view :class="['banner-panel', banner.theme]">
          <text class="banner-title">{{ banner.title }}</text>
          <text class="banner-subtitle">{{ banner.subtitle }}</text>
        </view>
      </swiper-item>
    </swiper>

    <!-- Category icons -->
    <view v-if="sections.categories.loading" class="home-status">分类加载中…</view>
    <view v-else-if="sections.categories.error" class="home-status">
      分类加载失败 <button size="mini" @click="loadCategories">重试</button>
    </view>
    <view v-else-if="categories.length" class="cats">
      <view v-for="c in categories" :key="c.id" class="cat-item" @click="goCategory(c.id)">
        <view class="cat-icon">{{ c.name ? c.name.charAt(0) : '?' }}</view>
        <text class="cat-text">{{ c.name }}</text>
      </view>
    </view>

    <!-- Seckill -->
    <view class="section">
      <view class="section-header" @click="goSeckill">
        <text class="section-title">限时秒杀</text>
        <text class="section-more">更多 →</text>
      </view>
      <view v-if="sections.seckill.loading" class="home-status">秒杀活动加载中…</view>
      <view v-else-if="sections.seckill.error" class="home-status">
        秒杀活动加载失败 <button size="mini" @click="loadSeckill">重试</button>
      </view>
      <scroll-view v-else-if="seckillItems.length" scroll-x class="h-scroll">
        <view v-for="item in seckillItems" :key="item.id" class="seckill-card" @click="goSeckillItem(item)">
          <text class="seckill-price">¥{{ item.seckillPrice }}</text>
          <text class="seckill-name">{{ item.name }}</text>
        </view>
      </scroll-view>
    </view>

    <view v-if="feed?.items.length" class="section">
      <view class="section-header">
        <text class="section-title">猜你喜欢</text>
      </view>
      <view class="product-grid">
        <view v-for="p in feed.items" :id="'recommendation-' + p.id" :key="p.id"
              class="product-card" @click="openRecommendation(p.id)">
          <ProductImage :source="p.mainImage" height="340rpx" />
          <view class="product-info">
            <text class="product-name">{{ p.name }}</text>
            <view class="product-price-row">
              <text class="text-price">¥{{ p.minPrice ?? "—" }}</text>
              <text class="price-range" v-if="Number(p.maxPrice) > Number(p.minPrice)">– ¥{{ p.maxPrice }}</text>
            </view>
          </view>
        </view>
      </view>
    </view>

    <view class="section">
      <view class="section-header">
        <text class="section-title">最新上架</text>
      </view>
      <view v-if="sections.products.loading" class="home-status">商品加载中…</view>
      <view v-else-if="sections.products.error" class="home-status">
        商品加载失败 <button size="mini" @click="loadProducts">重试</button>
      </view>
      <view v-else-if="!products.length" class="home-status">暂无上架商品</view>
      <view v-else class="product-grid">
        <view v-for="p in products" :key="p.id" class="product-card" @click="goDetail(p.id)">
          <ProductImage :source="p.mainImage" height="340rpx" />
          <view class="product-info">
            <text class="product-name">{{ p.name }}</text>
            <view class="product-price-row">
              <text class="text-price">¥{{ p.minPrice ?? p.price ?? "—" }}</text>
              <text class="price-range" v-if="Number(p.maxPrice) > Number(p.minPrice)">– ¥{{ p.maxPrice }}</text>
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup>
import { getCurrentInstance, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { loadRecommendations, recordRecommendationEvents } from '@/utils/recommendation'
import { token } from '@/utils/session'
import ProductImage from '@/components/ProductImage.vue'

const banners = [
  { title: '品质好物，一站购齐', subtitle: '从日常所需到心仪新品', theme: 'amber' },
  { title: '发现新上架好物', subtitle: '看看最近上架的商品', theme: 'teal' },
  { title: '发现购物优惠', subtitle: '逛逛优惠活动和领券中心', theme: 'plum' }
]
const categories = ref([])
const products = ref([])
const seckillItems = ref([])
const sessionPageSize = 10
const itemPageSize = 10
const featuredItemLimit = 5
const sections = reactive({
  categories: { loading: true, error: false, version: 0 },
  products: { loading: true, error: false, version: 0 },
  seckill: { loading: false, error: false, version: 0 }
})
const feed = ref(null)
const pageContext = getCurrentInstance()?.proxy
const impressions = new Set()
const observers = []
let visible = false
let loadVersion = 0

function stopObserving() {
  observers.splice(0).forEach(observer => observer.disconnect())
}

async function refreshRecommendations() {
  const version = ++loadVersion
  stopObserving()
  feed.value = null
  impressions.clear()
  const result = await loadRecommendations()
  if (!visible || version !== loadVersion || !result?.items?.length) return
  feed.value = result
  await nextTick()
  if (!visible || version !== loadVersion || !result.requestId) return

  for (const product of result.items) {
    const observer = uni.createIntersectionObserver(pageContext, { thresholds: [0.5] })
    observers.push(observer)
    observer.relativeToViewport().observe(`#recommendation-${product.id}`, event => {
      if (!visible || version !== loadVersion || event.intersectionRatio < 0.5 || impressions.has(product.id)) return
      impressions.add(product.id)
      observer.disconnect()
      recordRecommendationEvents([{ type: 'IMPRESSION', spuId: product.id, requestId: result.requestId }])
    })
  }
}

onShow(() => {
  visible = true
  void refreshRecommendations()
  void loadSeckill()
})
function hideHome() {
  visible = false
  ++loadVersion
  sections.seckill.version++
  sections.seckill.loading = false
  stopObserving()
}
onHide(hideHome)
onUnload(hideHome)
watch(token, () => {
  sections.seckill.version++
  sections.seckill.loading = false
  sections.seckill.error = false
  seckillItems.value = []
  if (visible) {
    void refreshRecommendations()
    void loadSeckill()
  }
}, { flush: 'sync' })

function openRecommendation(spuId) {
  const requestId = feed.value?.requestId
  if (requestId) {
    impressions.add(spuId)
    // A click confirms visibility even when the observer request is still in flight.
    recordRecommendationEvents([{ type: 'IMPRESSION', spuId, requestId }, { type: 'CLICK', spuId, requestId }])
  }
  goDetail(spuId)
}

async function sectionData(url, auth = false) {
  const result = await request({ url, auth })
  if (result.code !== 200) throw new Error(result.message)
  return result.data
}

async function loadSection(state, load, apply) {
  const version = ++state.version
  state.loading = true
  state.error = false
  try {
    const data = await load()
    if (version === state.version) apply(data)
  } catch {
    if (version === state.version) state.error = true
  } finally {
    if (version === state.version) state.loading = false
  }
}

function loadCategories() {
  return loadSection(sections.categories, () => sectionData('/api/v1/categories'), data => {
    categories.value = (data || []).slice(0, 8)
  })
}

function loadProducts() {
  return loadSection(sections.products, () => sectionData('/api/v1/products?page=1&size=10'), data => {
    products.value = data?.records || []
  })
}

class InconsistentSeckillPage extends Error {}

function readSeckillPage(data, size, state) {
  const records = Array.isArray(data) ? data : data?.records
  if (!Array.isArray(records)) throw new InconsistentSeckillPage()
  // Older responses can contain a single unpaged list.
  if (data.total == null) {
    if (state.total != null) throw new InconsistentSeckillPage()
    state.total = records.length
  } else {
    const total = Number(data.total)
    if (!Number.isSafeInteger(total) || (state.total != null && total !== state.total)
      || records.length !== Math.min(size, total - state.ids.size)) throw new InconsistentSeckillPage()
    state.total = total
  }
  for (const record of records) {
    const id = String(record?.id ?? '')
    if (!id || state.ids.has(id)) throw new InconsistentSeckillPage()
    state.ids.add(id)
  }
  return records
}

async function findFeaturedItems(version) {
  const sessions = { ids: new Set() }
  let itemLoadError
  for (let sessionPage = 1; ; sessionPage++) {
    const data = await sectionData(`/api/v1/seckill/sessions?page=${sessionPage}&size=${sessionPageSize}&activeOnly=true`, true)
    if (version !== sections.seckill.version) return []
    for (const session of readSeckillPage(data, sessionPageSize, sessions)) {
      const sessionId = String(session.id)
      const itemsUrl = `/api/v1/seckill/items?sessionId=${encodeURIComponent(sessionId)}`
      const items = { ids: new Set() }
      const featured = []
      try {
        for (let itemPage = 1; ; itemPage++) {
          const result = await sectionData(`${itemsUrl}&page=${itemPage}&size=${itemPageSize}`, true)
          if (version !== sections.seckill.version) return []
          for (const item of readSeckillPage(result, itemPageSize, items)) {
            if (Number(item.remainingCount) > 0) featured.push({ ...item, sessionId })
            if (featured.length === featuredItemLimit) return featured
          }
          if (items.ids.size === items.total) break
        }
      } catch (error) {
        if (version !== sections.seckill.version) return []
        if (featured.length || error instanceof InconsistentSeckillPage) throw error
        itemLoadError = error
      }
      if (featured.length) return featured
    }
    if (sessions.ids.size === sessions.total) break
  }
  if (itemLoadError) throw itemLoadError
  return []
}

function loadSeckill() {
  return loadSection(sections.seckill, async () => {
    if (!token.value) return []
    const version = sections.seckill.version
    try {
      return await findFeaturedItems(version)
    } catch (error) {
      if (!(error instanceof InconsistentSeckillPage) || version !== sections.seckill.version) throw error
      // A shifted offset invalidates the earlier pages. Start over once before offering manual retry.
      return findFeaturedItems(version)
    }
  }, items => {
    seckillItems.value = items
  })
}

onMounted(() => {
  void loadCategories()
  void loadProducts()
})

const goSearch = () => uni.navigateTo({ url: '/pages/search/index' })
const goDetail = (id) => uni.navigateTo({ url: `/pages/product/detail?id=${id}` })
function goCategory(id) {
  const selectedId = String(id)
  uni.setStorageSync('browseCategoryId', selectedId)
  uni.switchTab({
    url: '/pages/category/index',
    fail: () => {
      if (uni.getStorageSync('browseCategoryId') === selectedId) uni.removeStorageSync('browseCategoryId')
    }
  })
}
const goSeckill = () => uni.navigateTo({ url: '/pages/seckill/index' })
function goSeckillItem(item) {
  const sessionId = encodeURIComponent(item.sessionId)
  const itemId = encodeURIComponent(item.id)
  uni.navigateTo({ url: `/pages/seckill/index?sessionId=${sessionId}&itemId=${itemId}` })
}
</script>

<style scoped>
.page { padding-bottom: 20rpx; }
.search-bar { padding: 16rpx 24rpx; background: #fff; }
.search-input { height: 68rpx; background: #F8F8F8; border-radius: 34rpx; padding: 0 32rpx; display: flex; align-items: center; color: #9CA3AF; font-size: 28rpx; }
.banner { height: 320rpx; margin: 16rpx 24rpx; border-radius: 20rpx; overflow: hidden; }
.banner-panel { height: 100%; box-sizing: border-box; padding: 48rpx; display: flex; flex-direction: column; justify-content: center; gap: 12rpx; color: #fff; background: radial-gradient(circle at 100% 0%, #B45309, transparent 58%), #7C2D12; }
.banner-panel.teal { background: radial-gradient(circle at 100% 0%, #0F766E, transparent 58%), #134E4A; }
.banner-panel.plum { background: radial-gradient(circle at 100% 0%, #A21CAF, transparent 58%), #581C87; }
.banner-title { font-size: 48rpx; font-weight: 700; }
.banner-subtitle { font-size: 27rpx; }
.cats { display: flex; flex-wrap: wrap; padding: 16rpx 24rpx; background: #fff; margin: 0 24rpx; border-radius: 20rpx; }
.cat-item { width: 25%; display: flex; flex-direction: column; align-items: center; padding: 16rpx 0; }
.cat-icon { width: 80rpx; height: 80rpx; background: linear-gradient(135deg, #FEF3C7, #FDE68A); border-radius: 20rpx; display: flex; align-items: center; justify-content: center; font-size: 32rpx; font-weight: bold; color: #D97706; }
.cat-text { font-size: 24rpx; color: #6B7280; margin-top: 8rpx; }
.section { margin: 24rpx; }
.section-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16rpx; }
.section-title { font-size: 34rpx; font-weight: bold; }
.section-more { font-size: 26rpx; color: #D97706; }
.home-status { padding: 18rpx 24rpx; color: #6B7280; font-size: 26rpx; text-align: center; }
.home-status button { margin-left: 12rpx; }
.h-scroll { white-space: nowrap; }
.seckill-card { display: inline-block; width: 200rpx; background: #fff; border-radius: 16rpx; padding: 16rpx; margin-right: 16rpx; text-align: center; }
.seckill-price { color: #EF4444; font-size: 30rpx; font-weight: bold; display: block; }
.seckill-name { font-size: 24rpx; color: #6B7280; margin-top: 6rpx; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; display: block; }
.product-grid { display: flex; flex-wrap: wrap; gap: 16rpx; }
.product-card { width: calc(50% - 8rpx); background: #fff; border-radius: 20rpx; overflow: hidden; }
.product-info { padding: 16rpx; }
.product-name { font-size: 28rpx; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }
.price-range { color: #5F6B7A; font-size: 24rpx; }
.product-price-row { display: flex; align-items: baseline; gap: 8rpx; margin-top: 8rpx; }
</style>
