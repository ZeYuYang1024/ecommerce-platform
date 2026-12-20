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

    <div v-else-if="lastPage > 0 && page > lastPage" class="text-center py-16 text-gray-500">
      当前页已超出商品目录范围
      <NuxtLink :to="{ query: { ...route.query, page: lastPage === 1 ? undefined : String(lastPage) } }" class="text-amber-700 block mt-2">返回第 {{ lastPage }} 页</NuxtLink>
    </div>

    <div v-else-if="products.length === 0" class="text-center py-16 text-gray-400">
      未找到相关商品
    </div>

    <template v-else>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-6">
        <ProductCard v-for="p in products" :key="p.id" :product="p" />
      </div>
      <Pagination v-model:page="page" v-model:size="size" :total="total" @change="changePage" />
    </template>
  </div>
</template>

<script setup lang="ts">
import { normalizeCategoryId } from '~/utils/catalogQuery'
import { flattenCategories } from '~/utils/flattenCategories'

const route = useRoute()
const router = useRouter()
const api = useApi()
const defaultSize = 12
const submittedCategory = computed(() => normalizeCategoryId(route.query.categoryId))
const keyword = ref('')
const categoryId = ref(submittedCategory.value)
const categoryOptions = ref<ReturnType<typeof flattenCategories>>([])
const categoriesLoading = ref(false)
const categoryError = ref('')
const products = ref<any[]>([])
const loading = ref(true)
const page = ref(1)
const size = ref(defaultSize)
const total = ref(0)
const lastPage = computed(() => Math.ceil(total.value / size.value))
const loadError = ref('')
const requestTimeout = 5000
const categoryController = new AbortController()
let productRequest: AbortController | undefined

onBeforeUnmount(() => {
  categoryController.abort()
  productRequest?.abort()
})

function hasProductId(product: unknown) {
  if (!product || typeof product !== 'object' || !('id' in product)) return false
  const id = product.id
  if (typeof id === 'string') return /^[1-9]\d*$/.test(id)
  return typeof id === 'number' && Number.isSafeInteger(id) && id > 0
}

function queryText(value: unknown) {
  return typeof value === 'string' ? value : ''
}

function queryNumber(value: unknown) {
  const text = queryText(value).trim()
  return /^\d+$/.test(text) ? Number(text) : 0
}

onMounted(() => {
  watch([
    () => route.query.keyword,
    submittedCategory,
    () => route.query.page,
    () => route.query.size,
  ], ([queryKeyword, queryCategory, queryPage, querySize], [previousKeyword, previousCategory]) => {
    if (queryKeyword !== previousKeyword || queryCategory !== previousCategory) {
      keyword.value = queryText(queryKeyword)
      categoryId.value = queryCategory
    }
    const requestedPage = queryNumber(queryPage)
    const requestedSize = queryNumber(querySize)
    page.value = requestedPage > 0 && requestedPage <= 2147483647 ? requestedPage : 1
    size.value = [10, defaultSize, 20, 50, 100].includes(requestedSize) ? requestedSize : defaultSize
    void fetchData()
  }, { immediate: true })
  void loadCategories()
})

async function loadCategories() {
  if (categoriesLoading.value) return
  categoriesLoading.value = true
  const signal = AbortSignal.any([categoryController.signal, AbortSignal.timeout(requestTimeout)])
  try {
    const response = await api.get<{ code: number; message?: string; data?: Parameters<typeof flattenCategories>[0] }>(
      '/categories', undefined, { signal },
    )
    signal.throwIfAborted()
    if (response?.code !== 200 || !Array.isArray(response.data)) {
      throw new Error(response?.message || '分类加载失败')
    }
    categoryOptions.value = flattenCategories(response.data)
    categoryError.value = ''
  } catch (error) {
    if (!categoryController.signal.aborted) {
      categoryError.value = signal.aborted ? '分类加载超时，请重试'
        : error instanceof Error && !(error instanceof TypeError) ? error.message : '分类加载失败'
    }
  } finally {
    categoriesLoading.value = false
  }
}

async function fetchData() {
  productRequest?.abort()
  const controller = new AbortController()
  productRequest = controller
  const failureMessage = '商品加载失败，请重试'
  loading.value = true
  loadError.value = ''
  try {
    const params = new URLSearchParams({ page: String(page.value), size: String(size.value) })
    const submittedKeyword = queryText(route.query.keyword)
    if (submittedKeyword) params.set('keyword', submittedKeyword)
    if (submittedCategory.value) params.set('categoryId', submittedCategory.value)
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(requestTimeout)])
    const res = await api.get<{ code: number; message?: string; data?: { records?: unknown; total?: number | string } }>(
      `/products?${params}`, undefined, { signal },
    )
    signal.throwIfAborted()
    if (res?.code !== 200) throw new Error(res?.message || failureMessage)
    const records = res.data?.records
    if (!Array.isArray(records) || !records.every(hasProductId)) throw new Error(failureMessage)
    products.value = records
    total.value = Number(res.data?.total) || 0
  } catch (error) {
    if (controller.signal.aborted) return
    loadError.value = error instanceof Error && error.name === 'TimeoutError' ? '商品加载超时，请重试'
      : error instanceof Error && !(error instanceof TypeError) ? error.message : failureMessage
  } finally {
    if (!controller.signal.aborted) {
      productRequest = undefined
      loading.value = false
    }
  }
}

function search() {
  return updateCatalogUrl(1, keyword.value.trim(), categoryId.value)
}

function changePage() {
  return updateCatalogUrl(page.value, queryText(route.query.keyword), submittedCategory.value)
}

function updateCatalogUrl(nextPage: number, queryKeyword: string, queryCategory: string) {
  const query = {
    keyword: queryKeyword || undefined,
    categoryId: queryCategory || undefined,
    page: nextPage === 1 ? undefined : String(nextPage),
    size: size.value === defaultSize ? undefined : String(size.value),
  }
  if (Object.entries(query).every(([key, value]) => {
    const current = key === 'categoryId' ? submittedCategory.value || undefined : route.query[key] ?? undefined
    return current === value
  })) return fetchData()
  return router.push({ query: { ...route.query, ...query } })
}
</script>
