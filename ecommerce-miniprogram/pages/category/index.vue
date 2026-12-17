<template>
  <view class="page">
    <scroll-view scroll-y class="left">
      <view v-for="c in categories" :key="c.id" :class="['cat-item', activeId === c.id ? 'active' : '']"
        :style="{ paddingLeft: (20 + 14 * Math.min(c.depth, 3)) + 'rpx' }" @click="selectCat(c.id)">
        {{ c.name }}
      </view>
    </scroll-view>
    <scroll-view scroll-y class="right" @scrolltolower="loadMore">
      <view v-if="total > 0" class="total-info">共 {{ total }} 件商品</view>
      <view class="product-grid">
        <view v-for="p in products" :key="p.id" class="product-card" @click="goDetail(p.id)">
          <ProductImage :source="p.mainImage" height="240rpx" />
          <text class="product-name">{{ p.name }}</text>
          <text class="text-price">¥{{ p.minPrice ?? p.price ?? "—" }}</text>
        </view>
      </view>
      <view v-if="loadingCategories || loading" class="empty">加载中…</view>
      <view v-else-if="categoryError || loadError" class="empty">
        <text>{{ categoryError || loadError }}</text>
        <button class="retry" @click="loadCategories">重试</button>
      </view>
      <view v-else-if="!products.length" class="empty">暂无商品</view>
      <view v-if="loadingMore" class="load-tip">加载中...</view>
      <view v-else-if="loadMoreError" class="load-tip">
        <text>{{ loadMoreError }}</text>
        <button class="retry" @click="retryMore">重试</button>
      </view>
      <view v-else-if="noMore && products.length > 0" class="load-tip">没有更多了</view>
    </scroll-view>
  </view>
</template>

<script setup>
import { ref, computed } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import ProductImage from '@/components/ProductImage.vue'

const categories = ref([])
const products = ref([])
const activeId = ref(null)
const page = ref(0)
const size = 20
const total = ref(0)
const loadingCategories = ref(false)
const loading = ref(false)
const loadingMore = ref(false)
const categoryError = ref('')
const loadError = ref('')
const loadMoreError = ref('')
const noMore = computed(() => products.value.length >= total.value)
let requestVersion = 0
let recheckFromStart = false

onShow(loadCategories)

function flattenCategories(nodes, depth = 0) {
  return nodes.flatMap(({ id, name, children }) => [
    { id: String(id), name, depth }, ...flattenCategories(children || [], depth + 1)
  ])
}

async function loadCategories() {
  if (loadingCategories.value) return
  if (!categories.value.length || categoryError.value || uni.getStorageSync('browseCategoryId')) {
    const version = requestVersion
    loadingCategories.value = true
    categoryError.value = ''
    try {
      const res = await request({ url: '/api/v1/categories' })
      if (version !== requestVersion) return
      if (res.code !== 200) throw new Error(res.message || '分类加载失败')
      categories.value = flattenCategories(res.data || [])
    } catch (error) {
      if (version !== requestVersion) return
      categoryError.value = error.message || '分类加载失败'
      return
    } finally {
      if (version === requestVersion) loadingCategories.value = false
    }
  }
  const selectedId = uni.getStorageSync('browseCategoryId')
  if (selectedId) uni.removeStorageSync('browseCategoryId')
  const selected = categories.value.find(item => item.id === String(selectedId))
  const active = categories.value.find(item => item.id === activeId.value)
  const id = selected?.id ?? active?.id ?? categories.value[0]?.id ?? null
  if (id !== activeId.value || loadError.value) await loadCategoryProducts(id)
}

function selectCat(id) {
  // A tap supersedes any pending home navigation, including a failed tree refresh.
  uni.removeStorageSync('browseCategoryId')
  loadingCategories.value = false
  categoryError.value = ''
  return loadCategoryProducts(id)
}

async function loadCategoryProducts(id) {
  const version = ++requestVersion
  activeId.value = id
  recheckFromStart = false
  page.value = 0
  products.value = []
  total.value = 0
  loadError.value = ''
  loadMoreError.value = ''
  loading.value = id != null
  loadingMore.value = false
  if (id == null) return
  await loadPage(1, version)
  if (version === requestVersion) loading.value = false
}

async function loadPage(nextPage, version) {
  // Rebuild a shifted range once, keeping the visible list intact until all pages agree.
  let index = recheckFromStart ? 1 : nextPage
  const rows = index === 1 ? [] : [...products.value]
  const ids = new Set(rows.map(product => String(product.id)))
  let count = total.value
  try {
    while (index <= nextPage) {
      const res = await request({ url: `/api/v1/products?categoryId=${encodeURIComponent(activeId.value)}&page=${index}&size=${size}` })
      if (version !== requestVersion) return
      if (res.code !== 200 || !Array.isArray(res.data?.records)) throw new Error(res.message || '商品加载失败')
      const records = res.data.records
      const currentTotal = Number(res.data.total ?? (rows.length + records.length))
      if (index === 1) count = currentTotal
      const duplicate = records.some(product => {
        if (product.id == null) return false
        const id = String(product.id)
        if (ids.has(id)) return true
        ids.add(id)
        return false
      })
      if (duplicate || currentTotal !== count || rows.length + records.length > count ||
          (!records.length && rows.length < count)) {
        if (recheckFromStart) throw new Error('商品列表已变化，请重试')
        recheckFromStart = true
        rows.length = 0
        ids.clear()
        index = 1
        continue
      }
      rows.push(...records)
      if (rows.length === count || index === nextPage) break
      index++
    }
    products.value = rows
    total.value = count
    page.value = index
    recheckFromStart = false
  } catch (cause) {
    if (version !== requestVersion) return
    const error = nextPage === 1 ? loadError : loadMoreError
    error.value = cause?.message || '商品加载失败'
  }
}

async function loadMore() {
  if (loading.value || loadingMore.value || noMore.value || loadError.value || loadMoreError.value) return
  const version = requestVersion
  loadingMore.value = true
  await loadPage(page.value + 1, version)
  if (version === requestVersion) loadingMore.value = false
}

function retryMore() {
  if (!loadMoreError.value) return
  loadMoreError.value = ''
  return loadMore()
}

const goDetail = id => uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(id)}` })
</script>

<style scoped>
.page { display: flex; height: calc(100vh - var(--window-top, 0px) - var(--window-bottom, 0px)); }
.left { width: 180rpx; background: #fff; }
.cat-item { padding: 32rpx 24rpx; font-size: 26rpx; color: #6B7280; text-align: center; border-left: 4rpx solid transparent; }
.cat-item.active { color: #F59E0B; font-weight: 600; background: #FEF3C7; border-left-color: #F59E0B; }
.right { flex: 1; min-width: 0; box-sizing: border-box; padding: 24rpx; }
.product-grid { display: flex; flex-wrap: wrap; gap: 16rpx; }
.product-card { width: calc(50% - 8rpx); background: #fff; border-radius: 20rpx; overflow: hidden; padding-bottom: 12rpx; }
.product-name { font-size: 26rpx; padding: 8rpx 12rpx; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }
.product-card .text-price { padding: 0 12rpx; }
.empty { text-align: center; padding: 100rpx 0; color: #9CA3AF; }
.total-info { font-size: 24rpx; color: #9CA3AF; padding: 8rpx 0 16rpx; }
.retry { margin-top: 16rpx; font-size: 26rpx; color: #78350F; background: #FDEBC7; }
.load-tip { text-align: center; padding: 24rpx 0; color: #9CA3AF; font-size: 24rpx; }
</style>
