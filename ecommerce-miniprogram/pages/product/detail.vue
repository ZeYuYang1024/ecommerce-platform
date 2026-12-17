<template>
  <view class="page">
    <view v-if="loading" class="state">加载中…</view>
    <view v-else-if="error" class="state">
      <text>{{ error }}</text>
      <button class="retry" @click="loadProduct">重试</button>
    </view>
    <template v-else-if="product">
      <swiper class="swiper" :indicator-dots="images.length > 1">
        <swiper-item v-for="(source, index) in images" :key="source || index">
          <ProductImage :source="source" />
        </swiper-item>
      </swiper>

      <view class="detail-card">
        <text class="price">¥{{ displayPrice }}</text>
        <text class="name">{{ product.name }}</text>
        <text v-if="product.description" class="desc">{{ product.description }}</text>
        <text class="meta">{{ product.avgRating ? '评分 ' + product.avgRating + ' · ' : '' }}{{ product.reviewCount || 0 }} 条评价</text>
      </view>

      <view v-if="skus.length" class="detail-card specs">
        <text class="spec-title">商品规格</text>
        <view class="spec-options">
          <button
            v-for="option in options" :key="option.id"
            :class="['sku-option', selectedSkuId === option.id ? 'selected' : '']"
            @click="selectedSkuId = option.id"
          >{{ option.label }}</button>
        </view>
      </view>

      <view v-if="product.detail" class="detail-card specs">
        <text class="spec-title">商品详情</text>
        <rich-text class="detail-body" :nodes="product.detail" />
      </view>

      <view class="detail-card specs">
        <text class="spec-title">商品评价</text>
        <text v-if="reviewsLoading" class="meta">评价加载中…</text>
        <view v-else-if="reviewsError" class="reviews-error">
          <text>{{ reviewsError }}</text>
          <button size="mini" @click="loadReviews">重试评价加载</button>
        </view>
        <text v-else-if="!reviews.length" class="meta">暂无评价</text>
        <view v-for="review in reviews" v-else :key="review.id" class="review">
          <view class="review-heading">
            <text>{{ review.username || '商城买家' }}</text>
            <text class="review-rating">{{ review.rating }} / 5</text>
            <text v-if="review.createdAt" class="review-date">{{ review.createdAt.slice(0, 10) }}</text>
          </view>
          <text v-if="review.content" class="review-content">{{ review.content }}</text>
          <view v-if="review.imageSources.length" class="review-images">
            <ProductImage v-for="source in review.imageSources" :key="source" :source="source" width="116rpx" height="116rpx" radius="8rpx" />
          </view>
        </view>
      </view>

      <view class="bottom-bar">
        <button class="cart-link" @click="goCart">购物车</button>
        <button class="add-button" :disabled="!canPurchase || adding" @click="addCart">{{ pendingAddition ? '重试上次加购' : '加入购物车' }}</button>
        <button class="buy-button" :disabled="!canPurchase || adding" @click="buyNow">立即购买</button>
      </view>
    </template>
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onShow, onUnload } from '@dcloudio/uni-app'
import { request } from '@/utils/api'
import { productImages } from '@/utils/image'
import { recordRecommendationEvents } from '@/utils/recommendation'
import { skuOptions } from '@/utils/skuDisplay'
import { useAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import ProductImage from '@/components/ProductImage.vue'

const auth = useAuthStore()
const cartStore = useCartStore()
const product = ref(null)
const skus = ref([])
const options = computed(() => skuOptions(skus.value, product.value))
const selectedSkuId = ref(null)
const selectedSku = computed(() => skus.value.find(sku => sku.id === selectedSkuId.value))
const pendingAddition = computed(() => selectedSku.value && cartStore.hasPendingAddition(selectedSku.value.id))
const images = computed(() => {
  const gallery = product.value ? productImages(product.value) : []
  return gallery.length ? gallery : ['']
})
const displayPrice = computed(() => {
  const price = selectedSku.value?.price ?? product.value?.minPrice
  return price == null ? '—' : Number(price).toFixed(2)
})
const canPurchase = computed(() => Number(product.value?.status) === 1 && skus.value.length > 0)
const loading = ref(false)
const adding = ref(false)
const error = ref('')
const reviews = ref([])
const reviewsLoading = ref(false)
const reviewsError = ref('')
let productId
let pageVisit = null
let unloaded = false
let sessionVersion = 0

onLoad(query => { productId = query?.id })
onShow(() => {
  if (!pageVisit) pageVisit = {}
  if (!product.value && !error.value) void loadProduct()
})
onHide(() => { pageVisit = null })
onUnload(() => {
  pageVisit = null
  unloaded = true
})
watch([() => auth.token, () => auth.userInfo], () => {
  // A visible 401 can open login after the request clears the expired session.
  if (!auth.isLogin) return
  sessionVersion++
  adding.value = false
}, { flush: 'sync' })

async function loadProduct() {
  if (!pageVisit || loading.value || product.value) return
  if (!productId) {
    error.value = '商品不存在'
    return
  }
  const visit = pageVisit
  const session = sessionVersion
  loading.value = true
  error.value = ''
  const res = await request({ url: `/api/v1/products/${encodeURIComponent(productId)}` })
    .catch(() => ({ code: -1 }))
  if (unloaded) return
  if (res.code === 200 && res.data?.spu) {
    product.value = res.data.spu
    skus.value = (res.data.skus || []).filter(sku => sku.id != null && sku.price != null)
    selectedSkuId.value = skus.value.length === 1 ? skus.value[0].id : null
    if (visit === pageVisit && session === sessionVersion && auth.isLogin) {
      recordRecommendationEvents([{ type: 'VIEW', spuId: product.value.id }])
    }
    void loadReviews()
  } else {
    error.value = res.message || '商品加载失败'
  }
  loading.value = false
}

async function loadReviews() {
  if (reviewsLoading.value) return
  reviewsLoading.value = true
  reviewsError.value = ''
  try {
    const res = await request({ url: `/api/v1/products/${encodeURIComponent(productId)}/reviews`, auth: false, timeout: 6000 })
    if (res.code !== 200 || !Array.isArray(res.data)) throw new Error('评价加载失败，请重试')
    reviews.value = res.data.map(review => ({ ...review, imageSources: productImages({ images: review.images }) }))
  } catch {
    reviewsError.value = '评价加载失败，请重试'
  } finally {
    reviewsLoading.value = false
  }
}

function requireSelection() {
  if (!auth.isLogin) {
    uni.navigateTo({ url: '/pages/login/index' })
    return false
  }
  if (!selectedSku.value) {
    uni.showToast({ title: '请先选择规格', icon: 'none' })
    return false
  }
  return true
}

async function addCart() {
  if (!pageVisit || adding.value || !canPurchase.value || !requireSelection()) return
  const visit = pageVisit
  const session = sessionVersion
  const sku = selectedSku.value
  const spu = product.value
  const option = options.value.find(item => item.id === sku.id)
  adding.value = true
  try {
    const res = await cartStore.addToCart({
      skuId: sku.id, spuId: spu.id, name: option.displayName, image: sku.image || spu.mainImage,
      price: sku.price, quantity: 1
    })
    if (visit !== pageVisit || session !== sessionVersion) return
    if (res.code === 401) uni.navigateTo({ url: '/pages/login/index' })
    else if (auth.isLogin) {
      uni.showToast({ title: res.code === 200 ? '已加入购物车' : res.message || '加购失败', icon: res.code === 200 ? 'success' : 'none' })
    }
  } finally {
    if (session === sessionVersion) adding.value = false
  }
}

function buyNow() {
  if (!canPurchase.value || !requireSelection()) return
  uni.navigateTo({
    url: `/pages/checkout/index?spuId=${encodeURIComponent(product.value.id)}&skuId=${encodeURIComponent(selectedSkuId.value)}`
  })
}

function goCart() { uni.switchTab({ url: '/pages/cart/index' }) }
</script>

<style scoped>
.detail-body { display: block; overflow: hidden; color: #374151; font-size: 28rpx; }
.reviews-error { display: flex; align-items: center; gap: 12rpx; font-size: 26rpx; color: #6b7280; }
.reviews-error button { margin: 0; }
.review { padding: 20rpx 0; border-bottom: 1px solid #f3f4f6; }
.review-heading, .review-images { display: flex; flex-wrap: wrap; gap: 12rpx; align-items: center; }
.review-heading, .review-content { font-size: 26rpx; color: #374151; }
.review-rating { color: #b45309; }
.review-date { color: #6b7280; }
.review-content { display: block; margin-top: 12rpx; white-space: pre-wrap; word-break: break-word; }
.review-images { margin-top: 12rpx; }
.page { padding-bottom: 132rpx; }
.swiper { height: 600rpx; }
.detail-card { padding: 28rpx; background: #fff; }
.specs { margin-top: 16rpx; }
.price { font-size: 48rpx; color: #B91C1C; font-weight: bold; }
.name { display: block; font-size: 34rpx; font-weight: 600; margin: 16rpx 0 8rpx; }
.desc, .meta { display: block; font-size: 26rpx; color: #5F6B7A; line-height: 1.55; }
.meta { margin-top: 8rpx; }
.spec-title { display: block; font-weight: 600; margin-bottom: 16rpx; }
.spec-options { display: flex; flex-wrap: wrap; gap: 12rpx; }
.sku-option { margin: 0; padding: 10rpx 20rpx; line-height: 1.6; min-height: 76rpx; display: flex; align-items: center; font-size: 25rpx; border: 2rpx solid #E2E8F0; border-radius: 14rpx; background: #fff; color: #1F2937; }
.sku-option.selected { border-color: #B45309; background: #FFF4DF; color: #92400E; }
.sku-option::after, .bottom-bar button::after { border: 0; }
.bottom-bar { position: fixed; bottom: 0; left: 0; right: 0; display: flex; align-items: center; padding: 16rpx 24rpx; padding-bottom: calc(16rpx + env(safe-area-inset-bottom)); background: #fff; border-top: 1px solid #E5E7EB; gap: 12rpx; z-index: 2; }
.bottom-bar button { margin: 0; height: 88rpx; line-height: 88rpx; padding: 0 12rpx; font-size: 26rpx; border-radius: 20rpx; }
.cart-link { background: #F1F3F5; color: #374151; }
.add-button { flex: 1; background: #FDEBC7; color: #78350F; }
.buy-button { flex: 1; background: #B45309; color: #fff; }
.bottom-bar button[disabled] { color: #5F6B7A; background: #E5E7EB; }
.state { text-align: center; padding: 96rpx 32rpx; color: #5F6B7A; }
.retry { margin-top: 24rpx; }
</style>
