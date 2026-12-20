<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <div v-if="loading" class="animate-pulse space-y-4">
      <div class="h-8 bg-gray-200 rounded w-1/3" />
      <div class="h-96 bg-gray-200 rounded-2xl" />
    </div>

    <div v-else-if="product" class="grid md:grid-cols-2 gap-12">
      <!-- Image Gallery -->
      <div>
        <div class="aspect-square bg-gray-50 rounded-2xl overflow-hidden border border-gray-100">
          <ResolvedImage :source="product.spu.mainImage" :alt="product.spu.name" class="w-full h-full object-cover" />
        </div>
        <!-- Sub images -->
        <div v-if="subImages.length > 0" class="flex gap-2 mt-3">
          <ResolvedImage v-for="(source, index) in subImages" :key="index" :source="source" alt="商品图片"
            class="w-16 h-16 object-cover rounded-lg border border-gray-100" />
        </div>
      </div>

      <!-- Info -->
      <div>
        <h1 class="text-3xl font-bold text-gray-900">{{ product.spu.name }}</h1>
        <p class="mt-2 text-gray-500">{{ product.spu.description }}</p>
        <div class="mt-4 flex items-center gap-3">
          <span class="text-xs bg-amber-100 text-amber-700 px-2 py-1 rounded-full font-medium">{{ product.spu.status === 1 ? '在售' : '下架' }}</span>
          <span class="text-sm text-gray-400">{{ product.spu.reviewCount || 0 }} 条评价</span>
          <span v-if="product.spu.avgRating" class="text-sm text-amber-500 font-medium">★ {{ product.spu.avgRating }}</span>
        </div>

        <!-- SKU Selector -->
        <div class="mt-8 space-y-4">
          <h3 class="font-medium text-gray-900">选择规格</h3>
          <div class="grid grid-cols-2 gap-3">
            <button
              v-for="sku in product.skus"
              :key="sku.id"
              :aria-pressed="selectedSku?.id === sku.id"
              @click="selectSku(sku.id)"
              :class="[
                'text-left p-4 rounded-xl border-2 transition-all',
                selectedSku?.id === sku.id ? 'border-amber-400 bg-amber-50' : 'border-gray-100 hover:border-gray-200'
              ]"
            >
              <div v-if="sku.displayName" class="break-words font-medium text-gray-900 text-sm">{{ sku.displayName }}</div>
              <!-- Spec tags: parsed JSON → readable -->
              <div v-if="sku.specEntries.length" class="flex flex-wrap gap-1.5 mt-2">
                <span v-for="[k, v] in sku.specEntries" :key="k" class="text-xs bg-gray-100 text-gray-500 px-2 py-0.5 rounded-md">
                  <span class="text-gray-400">{{ k }}</span>
                  <span class="ml-1 text-gray-700 font-medium">{{ v }}</span>
                </span>
              </div>
              <div class="mt-2 text-xl font-bold text-amber-600">¥{{ sku.price }}</div>
              <div v-if="sku.originalPrice" class="text-xs text-gray-400 line-through">¥{{ sku.originalPrice }}</div>
            </button>
          </div>
        </div>

        <!-- Selected SKU Detail -->
        <div v-if="selectedSku" class="mt-6 p-4 bg-amber-50 rounded-xl border border-amber-200">
          <div class="text-sm font-medium text-gray-700 mb-2">已选规格</div>
          <div class="flex flex-wrap gap-2">
            <span v-if="selectedSku.displayName" class="break-words text-sm font-medium">{{ selectedSku.displayName }}</span>
            <span v-for="[k, v] in selectedSku.specEntries" :key="k" class="text-sm">
              <span class="text-gray-400">{{ k }}:</span>
              <span class="text-gray-900 font-medium ml-1">{{ v }}</span>
            </span>
          </div>
        </div>

        <p v-if="addition?.phase === 'failed'" class="mt-4 text-sm text-red-600" role="alert">{{ addition.message }}</p>
        <p v-else-if="addition?.phase === 'added'" class="mt-4 text-sm text-gray-600" role="status">已加入购物车</p>
        <p v-else-if="addition?.phase === 'checking'" class="mt-4 text-sm text-gray-600" role="status">正在查询加购结果…</p>
        <div v-else-if="addition?.phase === 'unconfirmed'" class="mt-4 text-sm text-gray-600">
          <p role="status">加购结果待确认</p>
          <button type="button" class="mt-2 text-amber-700" @click="cart.checkAddition(selectedSku.id)">重新查询加购结果</button>
          <button type="button" class="ml-4 text-amber-700" @click="cart.retryAddition(selectedSku.id)">重试上次加购</button>
          <NuxtLink to="/cart" class="ml-4 text-amber-700">查看购物车</NuxtLink>
        </div>
        <!-- Add to Cart -->
        <div class="mt-8 flex gap-4">
          <button @click="addToCart" :disabled="addBlocked || !selectedSku || product.spu.status !== 1" class="flex-1 h-14 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 disabled:text-gray-400 text-white font-medium rounded-xl transition-colors">
            {{ product.spu.status !== 1 ? '商品已下架' : addition?.phase === 'adding' ? '加入中…' : selectedSku ? '加入购物车' : '请选择规格' }}
          </button>
        </div>
      </div>
    </div>
    <div v-else class="py-16 text-center">
      <p role="alert" class="text-gray-600">{{ loadError }}</p>
      <div class="mt-4 flex justify-center gap-4 text-sm text-amber-700">
        <button v-if="!unavailable" type="button" class="hover:underline" @click="loadProduct">重新加载</button>
        <NuxtLink to="/products" class="hover:underline">返回商品列表</NuxtLink>
      </div>
    </div>

    <section v-if="product && detailHtml" class="mt-10 border-t border-gray-100 pt-6">
      <h2 class="text-xl font-semibold text-gray-900">商品详情</h2>
      <div class="product-description mt-4 overflow-x-auto text-gray-700" v-html="detailHtml" />
    </section>
    <section v-if="product" class="mt-10 border-t border-gray-100 pt-6">
      <h2 class="text-xl font-semibold text-gray-900">商品评价</h2>
      <p v-if="reviewsLoading" class="mt-4 text-sm text-gray-500" role="status">评价加载中…</p>
      <div v-else-if="reviewsError" class="mt-4 text-sm">
        <p role="alert" class="text-gray-600">{{ reviewsError }}</p>
        <button type="button" class="mt-2 text-amber-700" @click="loadReviews">重试评价加载</button>
      </div>
      <p v-else-if="!reviews.length" class="mt-4 text-sm text-gray-500">暂无评价</p>
      <ul v-else class="mt-2 divide-y divide-gray-100">
        <li v-for="review in reviews" :key="review.id" class="py-4">
          <div class="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm">
            <span class="font-medium text-gray-900">{{ review.username || '商城买家' }}</span>
            <span class="text-amber-700">{{ review.rating }} / 5</span>
            <span v-if="review.createdAt" class="text-gray-500">{{ review.createdAt.slice(0, 10) }}</span>
          </div>
          <p v-if="review.content" class="mt-2 whitespace-pre-wrap break-words text-gray-700">{{ review.content }}</p>
          <div v-if="review.imageSources.length" class="mt-3 flex flex-wrap gap-2">
            <ResolvedImage v-for="source in review.imageSources" :key="source" :source="source" alt="评价图片"
              class="h-16 w-16 rounded-md border border-gray-100 object-cover" loading="lazy" />
          </div>
        </li>
      </ul>
    </section>
  </div>
</template>

<script setup lang="ts">
import DOMPurify from 'dompurify'

type Review = {
  id: string | number
  username?: string
  rating: number
  content?: string
  createdAt?: string
  images?: unknown
}

const route = useRoute()
const router = useRouter()
const api = useApi()
const loading = ref(true)
const loadError = ref('')
const unavailable = ref(false)
const product = ref<any>(null)
const selectedSku = computed(() => product.value?.skus.find(
  (sku: { id: string | number }) => String(sku.id) === route.query.sku,
))
const cart = useCartStore()
const auth = useAuthStore()
const addition = computed(() => selectedSku.value ? cart.additions[String(selectedSku.value.id)] : undefined)
const addBlocked = computed(() => {
  const phase = addition.value?.phase
  return phase === 'adding' || phase === 'checking' || phase === 'unconfirmed'
})
const recommendation = useRecommendation()
const detailHtml = computed(() => import.meta.client ? DOMPurify.sanitize(product.value?.spu?.detail || '') : '')
const subImages = computed(() => imageSources(product.value?.spu?.images))
const reviews = ref<Array<Review & { imageSources: string[] }>>([])
const reviewsLoading = ref(false)
const reviewsError = ref('')
let reviewRequest: AbortController | undefined
let productRequest: AbortController | undefined
const requestTimeout = 5000

function imageSources(value: unknown): string[] {
  try {
    const images = typeof value === 'string' ? JSON.parse(value) : value
    return Array.isArray(images) ? [...new Set(images.filter((image): image is string => typeof image === 'string' && !!image.trim()))] : []
  } catch {
    return []
  }
}

type Sku = { id: string | number; name?: string | null; specEntries: [string, string][] }

function parseSpec(spec: unknown): Sku['specEntries'] {
  try {
    const parsed = typeof spec === 'string' ? JSON.parse(spec) : spec
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return []
    return Object.entries(parsed)
      .filter(([, value]) => value != null && typeof value !== 'object' && String(value).trim())
      .map(([key, value]) => [key.trim(), String(value).trim()])
  } catch {
    return []
  }
}

function skuLabel(sku: Sku) {
  const specs = sku.specEntries.map(([key, value]) => key ? `${key}: ${value}` : value)
  return [sku.name?.trim(), ...specs].filter(Boolean).join(' · ')
}

function prepareSkus(skus: (Omit<Sku, 'specEntries'> & { spec?: unknown })[]) {
  const counts = new Map<string, number>()
  const parsed = skus.map(sku => {
    const item = { ...sku, specEntries: parseSpec(sku.spec) }
    const label = skuLabel(item)
    counts.set(label, (counts.get(label) ?? 0) + 1)
    return { ...item, label }
  })
  return parsed.map(sku => {
    const identifier = !sku.label || counts.get(sku.label)! > 1 ? `SKU ${sku.id}` : ''
    return {
      ...sku,
      displayName: [sku.name?.trim(), identifier].filter(Boolean).join(' - '),
      cartLabel: [sku.label, identifier].filter(Boolean).join(' - '),
    }
  })
}

function selectSku(id: string | number) {
  return router.push({ path: route.path, query: { ...route.query, sku: String(id) }, hash: route.hash })
}

async function loadProduct() {
  productRequest?.abort()
  const controller = new AbortController()
  productRequest = controller
  const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(requestTimeout)])
  const id = String(route.params.id)
  loading.value = true
  product.value = null
  reviewRequest?.abort()
  reviews.value = []
  loadError.value = ''
  unavailable.value = false
  try {
    const res: any = await api.get(`/products/${encodeURIComponent(id)}`, undefined, { signal })
    signal.throwIfAborted()
    if (res.code === 20010001) {
      unavailable.value = true
      loadError.value = '商品已下架或不存在'
      return
    }
    if (res.code !== 200 || !res.data?.spu) throw new Error(res.message || '商品详情加载失败')

    const skus = prepareSkus(res.data.skus || [])
    product.value = { ...res.data, skus }
    void loadReviews()
    recommendation.record([{ type: 'VIEW', spuId: id }])
  } catch (error) {
    if (controller.signal.aborted) return
    unavailable.value = (error as { status?: number })?.status === 404
    loadError.value = signal.aborted ? '商品详情加载超时，请重试'
      : unavailable.value ? '商品已下架或不存在' : error instanceof Error ? error.message : '商品详情加载失败'
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

async function loadReviews() {
  reviewRequest?.abort()
  const controller = new AbortController()
  reviewRequest = controller
  const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(requestTimeout)])
  reviewsLoading.value = true
  reviewsError.value = ''
  try {
    const res = await api.get<{ code: number; data?: Review[] }>(`/products/${encodeURIComponent(String(route.params.id))}/reviews`,
      undefined, { signal })
    signal.throwIfAborted()
    if (res?.code !== 200 || !Array.isArray(res.data)) throw new Error('评价加载失败，请重试')
    reviews.value = res.data.map(review => ({ ...review, imageSources: imageSources(review.images) }))
  } catch {
    if (controller.signal.aborted) return
    reviewsError.value = signal.aborted ? '评价加载超时，请重试' : '评价加载失败，请重试'
  } finally {
    if (!controller.signal.aborted) reviewsLoading.value = false
  }
}

onMounted(() => {
  watch(() => route.params.id, () => {
    if (route.params.id) void loadProduct()
  }, { immediate: true })
})
onBeforeUnmount(() => {
  productRequest?.abort()
  reviewRequest?.abort()
})

async function addToCart() {
  if (addBlocked.value || !selectedSku.value || product.value?.spu.status !== 1) return
  if (!auth.isLoggedIn) {
    await navigateTo({ path: '/login', query: { returnTo: route.fullPath } })
    return
  }
  await cart.addItem({
    skuId: selectedSku.value.id,
    spuId: product.value.spu.id,
    name: [product.value.spu.name, selectedSku.value.cartLabel].filter(Boolean).join(' - '),
    image: selectedSku.value.image || product.value.spu.mainImage,
    price: selectedSku.value.price,
    quantity: 1,
  })
}
</script>

<style scoped>
.product-description :deep(img) { max-width: 100%; height: auto; }
.product-description :deep(ul) { list-style: disc; padding-inline-start: 1.5rem; }
.product-description :deep(ol) { list-style: decimal; padding-inline-start: 1.5rem; }
.product-description :deep(p + p) { margin-top: 0.75rem; }
</style>
