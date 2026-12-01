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
          <img :src="mainImage" :alt="product.spu.name" class="w-full h-full object-cover" />
        </div>
        <!-- Sub images -->
        <div v-if="subImages.length > 0" class="flex gap-2 mt-3">
          <img v-for="(img, i) in subImages" :key="i" :src="img" class="w-16 h-16 object-cover rounded-lg border border-gray-100" />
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
              @click="selectedSku = sku"
              :class="[
                'text-left p-4 rounded-xl border-2 transition-all',
                selectedSku?.id === sku.id ? 'border-amber-400 bg-amber-50' : 'border-gray-100 hover:border-gray-200'
              ]"
            >
              <div class="font-medium text-gray-900 text-sm">{{ sku.name }}</div>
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
            <span v-for="[k, v] in selectedSku.specEntries" :key="k" class="text-sm">
              <span class="text-gray-400">{{ k }}:</span>
              <span class="text-gray-900 font-medium ml-1">{{ v }}</span>
            </span>
            <span v-if="!selectedSku.specEntries.length" class="text-gray-400 text-sm">默认规格</span>
          </div>
        </div>

        <p v-if="cartError" class="mt-4 text-sm text-red-600" role="alert">{{ cartError }}</p>
        <!-- Add to Cart -->
        <div class="mt-8 flex gap-4">
          <button @click="addToCart" :disabled="addingToCart || !selectedSku || product.spu.status !== 1" class="flex-1 h-14 bg-amber-500 hover:bg-amber-600 disabled:bg-gray-200 disabled:text-gray-400 text-white font-medium rounded-xl transition-colors">
            {{ product.spu.status !== 1 ? '商品已下架' : addingToCart ? '加入中…' : selectedSku ? '加入购物车' : '请选择规格' }}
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
  </div>
</template>

<script setup lang="ts">
const route = useRoute()
const api = useApi()
const loading = ref(true)
const loadError = ref('')
const unavailable = ref(false)
const product = ref<any>(null)
const selectedSku = ref<any>(null)
const cart = useCartStore()
const auth = useAuthStore()
const cartError = ref('')
const addingToCart = ref(false)
const recommendation = useRecommendation()
const { useResolvedImage, primeImageUrls, resolveImageUrl } = useImageUrl()
const mainImage = useResolvedImage(() => product.value?.spu?.mainImage)
const subImages = ref<string[]>([])
let loadVersion = 0

function parseSpec(spec: unknown): [string, string][] {
  try {
    const parsed = typeof spec === 'string' ? JSON.parse(spec) : spec
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return []
    return Object.entries(parsed).map(([key, value]) => [key, String(value)])
  } catch {
    return []
  }
}

async function loadProduct() {
  const version = ++loadVersion
  const id = String(route.params.id)
  loading.value = true
  product.value = null
  selectedSku.value = null
  subImages.value = []
  cartError.value = ''
  loadError.value = ''
  unavailable.value = false
  try {
    const res: any = await api.get(`/products/${encodeURIComponent(id)}`)
    if (version !== loadVersion) return
    if (res.code === 20010001) {
      unavailable.value = true
      loadError.value = '商品已下架或不存在'
      return
    }
    if (res.code !== 200 || !res.data?.spu) throw new Error(res.message || '商品详情加载失败')

    const skus = (res.data.skus || []).map((sku: any) => ({ ...sku, specEntries: parseSpec(sku.spec) }))
    let rawSubImages: string[] = []
    try {
      const images: unknown = JSON.parse(res.data.spu.images || '[]')
      if (Array.isArray(images)) rawSubImages = images.filter((image): image is string => typeof image === 'string')
    } catch {}
    await primeImageUrls([res.data.spu.mainImage, ...rawSubImages, ...skus.map((sku: any) => sku.image)])
    const images = await Promise.all(rawSubImages.map(resolveImageUrl))
    if (version === loadVersion) {
      subImages.value = images
      product.value = { ...res.data, skus }
      selectedSku.value = skus.find((sku: any) => String(sku.id) === route.query.sku) || null
      recommendation.record([{ type: 'VIEW', spuId: id }])
    }
  } catch (error) {
    if (version === loadVersion) {
      unavailable.value = (error as { status?: number })?.status === 404
      loadError.value = unavailable.value ? '商品已下架或不存在' : error instanceof Error ? error.message : '商品详情加载失败'
    }
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

onMounted(() => {
  watch(() => route.params.id, () => {
    if (route.params.id) void loadProduct()
  }, { immediate: true })
})
onUnmounted(() => { loadVersion++ })

async function addToCart() {
  if (addingToCart.value || !selectedSku.value || product.value.spu.status !== 1) return
  if (!auth.isLoggedIn) {
    await navigateTo({ path: '/login', query: { product: String(product.value.spu.id), sku: String(selectedSku.value.id) } })
    return
  }
  cartError.value = ''
  addingToCart.value = true
  try {
    await cart.addItem({
      skuId: selectedSku.value.id,
      spuId: product.value.spu.id,
      name: `${product.value.spu.name} - ${selectedSku.value.name}`,
      image: selectedSku.value.image || product.value.spu.mainImage,
      price: selectedSku.value.price,
      quantity: 1,
    })
  } catch (error) {
    cartError.value = error instanceof Error ? error.message : '加入购物车失败'
  } finally {
    addingToCart.value = false
  }
}
</script>
