<template>
  <div class="max-w-7xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900 mb-8">商品分类</h1>

    <div v-if="loading" class="grid grid-cols-2 md:grid-cols-4 gap-6">
      <div v-for="i in 8" :key="i" class="h-24 bg-gray-100 rounded-2xl animate-pulse" />
    </div>
    <div v-else-if="errorMsg" role="alert" class="py-8 text-center text-red-600">
      <p>{{ errorMsg }}</p>
      <button type="button" class="mt-3 rounded-lg bg-amber-500 px-4 py-2 text-white" @click="fetchCategories">重试</button>
    </div>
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

const categories = ref<any[]>([])
const loading = ref(false)
const errorMsg = ref('')

async function fetchCategories() {
  loading.value = true
  errorMsg.value = ''
  try {
    const api = useApi()
    const res: any = await api.get('/categories')
    if (res.code === 200) categories.value = res.data || []
    else throw new Error(res.message || '分类加载失败，请重试')
  } catch (error: any) {
    errorMsg.value = error?.message || '网络错误，请重试'
  } finally {
    loading.value = false
  }
}

onMounted(fetchCategories)
</script>
