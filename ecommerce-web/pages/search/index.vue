<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <div class="flex flex-wrap items-center gap-3 mb-8">
      <input v-model="keyword" @keyup.enter="search" placeholder="搜索商品..." class="flex-1 min-w-[200px] h-11 px-4 rounded-xl border border-gray-200 text-sm focus:outline-none focus:ring-2 focus:ring-amber-300" />
      <select v-model="categoryId" aria-label="商品分类" @change="search" class="h-11 px-4 rounded-xl border border-gray-200 text-sm bg-white">
        <option value="">全部分类</option>
        <option v-for="c in categoryOptions" :key="c.id" :value="c.id">{{ c.label }}</option>
      </select>
      <select v-model="sort" aria-label="商品排序" @change="search" class="h-11 px-4 rounded-xl border border-gray-200 text-sm bg-white">
        <option value="">综合排序</option>
        <option value="price_asc">价格从低到高</option>
        <option value="price_desc">价格从高到低</option>
        <option value="rating">评分最高</option>
        <option value="sales" disabled>销量最高（暂不可用）</option>
      </select>
    </div>
    <div v-if="categoryError" class="mb-4 text-sm text-red-600">
      <span role="alert">{{ categoryError }}</span>
      <button type="button" :disabled="categoriesLoading" class="ml-2 text-amber-700" @click="retryCategories">重试加载分类</button>
    </div>

    <div v-if="loading" class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <div v-for="i in 8" :key="i" class="bg-white rounded-2xl border border-gray-100 aspect-square animate-pulse" />
    </div>

    <div v-else-if="searchError" class="text-center py-16 text-red-600">
      <p role="alert">{{ searchError }}</p>
      <button type="button" class="mt-2 text-amber-700" @click="fetchData">重试</button>
    </div>

    <template v-else-if="!submittedCategory || !categoryError">
      <div v-if="products.length > 0">
        <p class="text-sm text-gray-400 mb-4">找到 {{ total }} 件商品</p>
        <div class="grid grid-cols-2 md:grid-cols-4 gap-6">
          <ProductCard v-for="p in products" :key="p.id" :product="p" />
        </div>

        <Pagination v-model:page="page" v-model:size="size" :total="total" @change="changePage" />
      </div>

      <div v-else-if="lastPage > 0 && page > lastPage" class="text-center py-16 text-gray-500">
        当前页已超出搜索结果范围
        <NuxtLink :to="{ query: { ...route.query, page: lastPage === 1 ? undefined : String(lastPage) } }" class="text-amber-700 block mt-2">返回第 {{ lastPage }} 页</NuxtLink>
      </div>

      <div v-else class="text-center py-16 text-gray-400">
        未找到相关商品
        <NuxtLink to="/products" class="text-amber-600 block mt-2">浏览全部商品 →</NuxtLink>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { normalizeCategoryId } from '~/utils/catalogQuery'

type Category = { id: string | number; name: string; children?: Category[] }
type CategoryOption = { id: string; label: string; scope: string[] }
const maxSearchResults = 10_000

const route = useRoute()
const router = useRouter()
const api = useApi()
const submittedKeyword = computed(() => queryText(route.query.keyword))
const submittedCategory = computed(() => normalizeCategoryId(route.query.categoryId))
const submittedSort = computed(() => queryText(route.query.sort))
const keyword = ref(submittedKeyword.value)
const categoryId = ref(submittedCategory.value)
const sort = ref(submittedSort.value)
const categoryOptions = ref<CategoryOption[]>([])
const categoriesLoading = ref(false)
const categoryError = ref('')
const products = ref<any[]>([])
const loading = ref(true)
const page = ref(1)
const size = ref(12)
const total = ref(0)
const lastPage = computed(() => Math.ceil(total.value / size.value))
const searchError = ref('')
const requestTimeout = 5000
const categoryController = new AbortController()
let productRequest: AbortController | undefined
let categoriesRequest: Promise<boolean> | undefined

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
  return typeof value === 'string' ? value.trim() : ''
}

onMounted(() => {
  watch([
    submittedKeyword,
    submittedCategory,
    submittedSort,
    () => route.query.page,
    () => route.query.size,
  ], ([queryKeyword, queryCategory, querySort, queryPage, querySize], [previousKeyword, previousCategory, previousSort]) => {
    if (querySort === 'sales') {
      productRequest?.abort()
      loading.value = true
      void router.replace({ query: { ...route.query, sort: undefined }, hash: route.hash })
      return
    }
    if (queryKeyword !== previousKeyword || queryCategory !== previousCategory || querySort !== previousSort) {
      keyword.value = queryKeyword
      categoryId.value = queryCategory
      sort.value = querySort
    }
    const requestedPage = Number(queryText(queryPage))
    const requestedSize = Number(queryText(querySize))
    size.value = [10, 12, 20, 50, 100].includes(requestedSize) ? requestedSize : 12
    const maxPage = Math.ceil(maxSearchResults / size.value)
    const validPage = Number.isInteger(requestedPage) && requestedPage > 0 ? requestedPage : 1
    page.value = Math.min(validPage, maxPage)
    if (validPage > maxPage) {
      productRequest?.abort()
      loading.value = true
      void router.replace({ query: { ...route.query, page: String(maxPage) }, hash: route.hash })
      return
    }
    void fetchData()
  }, { immediate: true })
  if (!submittedCategory.value) void loadCategories()
})

function collectCategories(categories: Category[], depth = 0): CategoryOption[] {
  return categories.flatMap(category => {
    const id = String(category.id)
    const descendants = collectCategories(category.children || [], depth + 1)
    return [
      { id, label: `${'　'.repeat(depth)}${category.name}`, scope: [id, ...descendants.map(child => child.id)] },
      ...descendants
    ]
  })
}

function loadCategories() {
  return categoriesRequest ??= fetchCategories()
}

async function fetchCategories() {
  categoriesLoading.value = true
  const signal = AbortSignal.any([categoryController.signal, AbortSignal.timeout(requestTimeout)])
  try {
    const response = await api.get<{ code: number; message?: string; data?: Category[] }>(
      '/categories', undefined, { signal },
    )
    signal.throwIfAborted()
    if (response?.code !== 200 || !Array.isArray(response.data)) {
      throw new Error(response?.message || '分类加载失败')
    }
    categoryOptions.value = collectCategories(response.data)
    categoryError.value = ''
    return true
  } catch (error) {
    if (!categoryController.signal.aborted) {
      categoryError.value = signal.aborted ? '分类加载超时，请重试'
        : error instanceof Error && !(error instanceof TypeError) ? error.message : '分类加载失败'
    }
    categoriesRequest = undefined
    return false
  } finally {
    categoriesLoading.value = false
  }
}

function retryCategories() {
  if (submittedCategory.value) return fetchData()
  return loadCategories()
}

async function fetchData() {
  productRequest?.abort()
  const controller = new AbortController()
  productRequest = controller
  const failureMessage = '搜索失败，请重试'
  loading.value = true
  searchError.value = ''
  try {
    const params = new URLSearchParams({ page: String(page.value), size: String(size.value) })
    if (submittedKeyword.value) params.set('keyword', submittedKeyword.value)
    const selectedCategoryId = submittedCategory.value
    if (selectedCategoryId) {
      const categoriesReady = await loadCategories()
      if (!categoriesReady || controller.signal.aborted) return
      const selected = categoryOptions.value.find(category => category.id === selectedCategoryId)
      if (selected && selected.scope.length > 1) params.set('categoryIds', selected.scope.join(','))
      else params.set('categoryId', selectedCategoryId)
    }
    if (submittedSort.value) params.set('sort', submittedSort.value)
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(requestTimeout)])
    const res = await api.get<{ code: number; message?: string; data?: { records?: unknown; total?: number | string } }>(
      `/search?${params}`, undefined, { signal },
    )
    signal.throwIfAborted()
    if (res?.code !== 200) throw new Error(res?.message || failureMessage)
    const records = res.data?.records
    if (!Array.isArray(records) || !records.every(hasProductId)) throw new Error(failureMessage)
    products.value = records
    total.value = Math.min(Number(res.data?.total) || 0, maxSearchResults)
  } catch (error) {
    if (controller.signal.aborted) return
    searchError.value = error instanceof Error && error.name === 'TimeoutError' ? '搜索超时，请重试'
      : error instanceof Error && !(error instanceof TypeError) ? error.message : failureMessage
  } finally {
    if (!controller.signal.aborted) {
      productRequest = undefined
      loading.value = false
    }
  }
}

function search() {
  page.value = 1
  keyword.value = keyword.value.trim()
  return updateSearchUrl(keyword.value, categoryId.value, sort.value)
}

function changePage() {
  return updateSearchUrl(submittedKeyword.value, submittedCategory.value, submittedSort.value)
}

function updateSearchUrl(queryKeyword: string, queryCategory: string, querySort: string) {
  const query = {
    keyword: queryKeyword || undefined,
    categoryId: queryCategory || undefined,
    sort: querySort || undefined,
    page: page.value === 1 ? undefined : String(page.value),
    size: size.value === 12 ? undefined : String(size.value)
  }
  if (Object.entries(query).every(([key, value]) => {
    const current = key === 'categoryId' ? submittedCategory.value : queryText(route.query[key])
    return (current || undefined) === value
  })) {
    return fetchData()
  }
  return router.push({ query: { ...route.query, ...query } })
}
</script>
