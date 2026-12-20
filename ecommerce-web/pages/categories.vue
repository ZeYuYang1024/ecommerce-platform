<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">商品分类</h1>

    <div v-if="loading" class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <div v-for="i in 8" :key="i" class="h-24 bg-gray-100 rounded-2xl animate-pulse" />
    </div>
    <div v-else-if="errorMsg" class="py-8 text-center text-red-600">
      <p role="alert">{{ errorMsg }}</p>
      <button type="button" class="mt-3 rounded-lg bg-amber-500 px-4 py-2 text-white" @click="fetchCategories">重试</button>
    </div>
    <p v-else-if="!categories.length" role="status" class="py-8 text-center text-gray-500">暂无商品分类</p>
    <div v-else class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <div v-for="cat in categories" :key="cat.id" class="rounded-2xl border border-gray-100 bg-white p-6">
        <NuxtLink :to="{ path: '/products', query: { categoryId: cat.id } }" class="font-semibold text-gray-900 hover:text-amber-600">
          {{ cat.name }}
        </NuxtLink>
        <div v-if="cat.children?.length" class="mt-3 flex flex-wrap gap-1.5">
          <NuxtLink v-for="child in flattenCategories(cat.children)" :key="child.id"
            :to="{ path: '/products', query: { categoryId: child.id } }"
            class="rounded-md bg-gray-50 px-2 py-1 text-xs text-gray-600 hover:bg-amber-50 hover:text-amber-700">
            {{ child.label }}
          </NuxtLink>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { flattenCategories } from '~/utils/flattenCategories'

type Categories = Parameters<typeof flattenCategories>[0]
const api = useApi()
const categories = ref<Categories>([])
const loading = ref(true)
const errorMsg = ref('')
const categoryController = new AbortController()

onBeforeUnmount(() => categoryController.abort())

async function fetchCategories() {
  loading.value = true
  errorMsg.value = ''
  const signal = AbortSignal.any([categoryController.signal, AbortSignal.timeout(5000)])
  try {
    const res = await api.get<{ code: number; message?: string; data?: Categories }>('/categories', undefined, { signal })
    signal.throwIfAborted()
    if (res?.code !== 200) throw new Error(res?.message || '分类加载失败')
    if (!Array.isArray(res.data)) throw new Error('分类加载失败')
    categories.value = res.data
  } catch (error) {
    if (!categoryController.signal.aborted) {
      errorMsg.value = signal.aborted ? '分类加载超时，请重试'
        : error instanceof Error && !(error instanceof TypeError) ? error.message : '分类加载失败'
    }
  } finally {
    if (!categoryController.signal.aborted) loading.value = false
  }
}

onMounted(fetchCategories)
</script>
