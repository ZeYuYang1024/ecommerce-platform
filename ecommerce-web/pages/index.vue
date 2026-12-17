<template>
  <div>
    <!-- Hero -->
    <section class="bg-gradient-to-br from-amber-50 to-white">
      <div class="max-w-7xl mx-auto px-4 py-20 text-center">
        <h1 class="text-4xl md:text-5xl font-bold text-gray-900 tracking-tight">品质好物 一站购齐</h1>
        <p class="mt-4 text-lg text-gray-500 max-w-xl mx-auto">精选优质商家，正品保障，极速物流</p>
        <div class="mt-8 max-w-lg mx-auto flex gap-2">
          <input v-model="keyword" @keyup.enter="search" placeholder="搜索商品..." class="flex-1 h-12 px-5 rounded-xl border border-gray-200 focus:outline-none focus:ring-2 focus:ring-amber-300 focus:border-amber-400 text-sm" />
          <button @click="search" class="h-12 px-6 bg-amber-500 hover:bg-amber-600 text-white font-medium rounded-xl transition-colors">搜索</button>
        </div>
        <nav aria-label="商城活动" class="mt-5 flex flex-wrap justify-center gap-3">
          <NuxtLink to="/coupon" class="rounded-lg border border-amber-200 bg-white px-4 py-2 text-sm font-medium text-amber-800 hover:bg-amber-100">优惠券中心</NuxtLink>
          <NuxtLink to="/seckill" class="rounded-lg border border-amber-200 bg-white px-4 py-2 text-sm font-medium text-amber-800 hover:bg-amber-100">限时秒杀</NuxtLink>
        </nav>
      </div>
    </section>

    <!-- Product Grid -->
    <section class="max-w-7xl mx-auto px-4 py-16">
      <div class="flex items-center justify-between mb-8">
        <h2 class="text-2xl font-bold text-gray-900">最新上架</h2>
        <NuxtLink to="/products" class="text-sm text-amber-600 hover:text-amber-700 font-medium">查看全部 →</NuxtLink>
      </div>
      <div v-if="loading" role="status" aria-label="正在加载商品" class="grid grid-cols-2 md:grid-cols-4 gap-6">
        <div v-for="i in 4" :key="i" class="bg-white rounded-2xl border border-gray-100 aspect-square animate-pulse" />
      </div>
      <div v-else-if="homepageError" class="rounded-2xl border border-amber-200 bg-amber-50 p-6 text-center">
        <p role="alert" class="text-sm text-amber-900">{{ homepageError }}</p>
        <button type="button" class="mt-3 rounded-lg bg-amber-500 px-4 py-2 text-sm font-medium text-white hover:bg-amber-600" @click="loadProducts">重试加载商品</button>
      </div>
      <div v-else-if="products.length" class="grid grid-cols-2 md:grid-cols-4 gap-6">
        <ProductCard v-for="p in products" :key="p.id" :product="p" />
      </div>
      <p v-else class="py-10 text-center text-sm text-gray-500">暂无上架商品</p>
    </section>

    <section v-if="feed?.items.length" ref="recommendationSection" class="max-w-7xl mx-auto px-4 pb-16">
      <h2 class="mb-8 text-2xl font-bold text-gray-900">猜你喜欢</h2>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-6">
        <ProductCard
          v-for="p in feed.items"
          :key="p.id"
          :product="p"
          :data-recommendation-id="p.id"
          @click="recordClick(p.id)"
        />
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import type { RecommendationFeed } from '~/composables/useRecommendation'

const keyword = ref('')
const products = ref<any[]>([])
const loading = ref(true)
let productRequest: AbortController | undefined
const homepageError = ref('')
const api = useApi()
const router = useRouter()
const auth = useAuthStore()
const recommendation = useRecommendation()
const feed = ref<RecommendationFeed>()
const recommendationSection = ref<HTMLElement>()
let request: AbortController | undefined
let observer: IntersectionObserver | undefined

function isProductList(items: unknown) {
  return Array.isArray(items) && items.every(item => item?.id != null)
}

async function refreshRecommendations() {
  request?.abort()
  observer?.disconnect()
  feed.value = undefined
  const currentRequest = new AbortController()
  request = currentRequest
  const timeout = window.setTimeout(() => currentRequest.abort(), 2800)
  try {
    const result = await recommendation.load(currentRequest.signal)
    if (currentRequest.signal.aborted || request !== currentRequest || !result || !isProductList(result.items)) return
    feed.value = result
    await nextTick()
    if (!result.requestId || request !== currentRequest || !recommendationSection.value) return
    const requestId = result.requestId
    observer = new IntersectionObserver((entries, activeObserver) => {
      if (request !== currentRequest) return
      const visible = entries.filter(entry => entry.isIntersecting && entry.intersectionRatio >= 0.5)
      recommendation.record(visible.flatMap(entry => {
        activeObserver.unobserve(entry.target)
        const spuId = (entry.target as HTMLElement).dataset.recommendationId
        return spuId ? [{ type: 'IMPRESSION', spuId, requestId }] : []
      }))
    }, { threshold: 0.5 })
    recommendationSection.value.querySelectorAll('[data-recommendation-id]').forEach(card => observer?.observe(card))
  } catch {
    // The regular product list remains available when recommendations time out.
  } finally {
    window.clearTimeout(timeout)
  }
}

function recordClick(spuId: string) {
  const requestId = feed.value?.requestId
  if (requestId) recommendation.record([{ type: 'IMPRESSION', requestId, spuId }, { type: 'CLICK', requestId, spuId }])
}

onMounted(() => {
  watch(() => auth.token, refreshRecommendations, { immediate: true })
  void loadProducts()
})

async function loadProducts() {
  if (productRequest) return
  const controller = new AbortController()
  productRequest = controller
  const timeout = window.setTimeout(() => controller.abort(), 5000)
  loading.value = true
  homepageError.value = ''
  const failureMessage = '商品加载失败，请重试'
  try {
    const res: any = await api.get('/products?page=1&size=12', undefined, { signal: controller.signal })
    if (productRequest !== controller) return
    if (res?.code !== 200) homepageError.value = res?.message || failureMessage
    else if (!isProductList(res.data?.records)) homepageError.value = failureMessage
    else products.value = res.data.records
  } catch {
    if (productRequest === controller) {
      homepageError.value = controller.signal.aborted ? '商品加载超时，请重试' : failureMessage
    }
  } finally {
    window.clearTimeout(timeout)
    if (productRequest === controller) {
      productRequest = undefined
      loading.value = false
    }
  }
}

onBeforeUnmount(() => {
  productRequest?.abort()
  productRequest = undefined
  request?.abort()
  observer?.disconnect()
})

function search() {
  if (keyword.value.trim()) {
    router.push(`/search?keyword=${encodeURIComponent(keyword.value.trim())}`)
  }
}
</script>
