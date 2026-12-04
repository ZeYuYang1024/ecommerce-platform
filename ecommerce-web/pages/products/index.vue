<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <div class="flex items-center gap-4 mb-8">
      <input v-model="keyword" @keyup.enter="search" placeholder="搜索商品..." class="flex-1 max-w-md h-11 px-4 rounded-xl border border-gray-200 text-sm focus:outline-none focus:ring-2 focus:ring-amber-300" />
      <select v-model="categoryId" aria-label="商品分类" @change="search" class="h-11 px-4 rounded-xl border border-gray-200 text-sm bg-white">
        <option value="">全部分类</option>
        <option v-for="c in categoryOptions" :key="c.id" :value="c.id">{{ c.label }}</option>
      </select>
    </div>
    <div v-if="categoryError" class="mb-4 text-sm text-red-600">
      <span role="alert">{{ categoryError }}</span>
      <button type="button" :disabled="categoriesLoading" class="ml-2 text-amber-700" @click="loadCategories">重试加载分类</button>
    </div>

    <div v-if="loading" class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <div v-for="i in 8" :key="i" class="bg-white rounded-2xl border border-gray-100 aspect-square animate-pulse" />
    </div>

    <div v-else-if="loadError" class="text-center py-16 text-red-600">
      <p role="alert">{{ loadError }}</p>
      <button type="button" class="mt-2 text-amber-700" @click="fetchData">重试</button>
    </div>

    <div v-else-if="products.length === 0" class="text-center py-16 text-gray-400">
      未找到相关商品
    </div>

    <div v-else class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <ProductCard v-for="p in products" :key="p.id" :product="p" />
    </div>

    <Pagination v-model:page="page" v-model:size="size" :total="total" @change="fetchData" />
  </div>
</template>

<script setup lang="ts">
import { flattenCategories } from '~/utils/flattenCategories'

const route = useRoute()
const router = useRouter()
const api = useApi()
const keyword = ref('')
const categoryId = ref('')
const categoryOptions = ref<ReturnType<typeof flattenCategories>>([])
const categoriesLoading = ref(false)
const categoryError = ref('')
const products = ref<any[]>([])
const loading = ref(true)
const page = ref(1)
const size = ref(12)
const total = ref(0)
const loadError = ref('')
let requestVersion = 0

onMounted(() => {
  watch([() => route.query.keyword, () => route.query.categoryId], ([queryKeyword, queryCategory]) => {
    keyword.value = typeof queryKeyword === 'string' ? queryKeyword : ''
    categoryId.value = typeof queryCategory === 'string' ? queryCategory : ''
    page.value = 1
    void fetchData()
  }, { immediate: true })
  void loadCategories()
})

async function loadCategories() {
  if (categoriesLoading.value) return
  categoriesLoading.value = true
  try {
    const response = await api.get<{ code: number; message?: string; data?: Parameters<typeof flattenCategories>[0] }>('/categories')
    if (response?.code !== 200 || !Array.isArray(response.data)) {
      throw new Error(response?.message || '分类加载失败')
    }
    categoryOptions.value = flattenCategories(response.data)
    categoryError.value = ''
  } catch (error) {
    categoryError.value = error instanceof Error && !(error instanceof TypeError) ? error.message : '分类加载失败'
  } finally {
    categoriesLoading.value = false
  }
}

async function fetchData() {
  const version = ++requestVersion
  loading.value = true
  loadError.value = ''
  try {
    const params = new URLSearchParams({ page: String(page.value), size: String(size.value) })
    if (typeof route.query.keyword === 'string' && route.query.keyword) params.set('keyword', route.query.keyword)
    if (typeof route.query.categoryId === 'string' && route.query.categoryId) params.set('categoryId', route.query.categoryId)
    const res: any = await api.get(`/products?${params}`)
    if (version !== requestVersion) return
    if (res?.code !== 200) throw new Error(res?.message || '商品加载失败')
    products.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (error) {
    if (version === requestVersion) loadError.value = error instanceof Error ? error.message : '商品加载失败'
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

function search() {
  const query = { keyword: keyword.value.trim() || undefined, categoryId: categoryId.value || undefined }
  if ((route.query.keyword || undefined) === query.keyword && (route.query.categoryId || undefined) === query.categoryId) {
    page.value = 1
    void fetchData()
  } else {
    void router.push({ path: '/products', query })
  }
}
</script>
