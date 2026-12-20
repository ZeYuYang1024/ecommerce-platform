<template>
  <div class="max-w-4xl mx-auto px-4 py-8">
    <h1 class="text-2xl font-bold text-gray-900">购物车</h1>
    <p v-if="cart.mutationError" role="alert" class="mt-4 text-sm text-red-600">{{ cart.mutationError }}</p>

    <div v-if="!auth.isLoggedIn" class="mt-8 text-center py-16">
      <p class="text-gray-400 text-lg">请先登录后查看购物车</p>
      <NuxtLink :to="{ path: '/login', query: { returnTo: route.fullPath } }" class="mt-4 inline-block px-8 py-3 bg-amber-500 text-white font-medium rounded-xl hover:bg-amber-600 transition-colors">去登录</NuxtLink>
    </div>

    <div v-else-if="!cart.ready" class="mt-8 text-center text-gray-500" role="status">
      {{ cart.loadError || '正在加载购物车…' }}
      <button v-if="cart.loadError" @click="cart.fetchCart" class="ml-2 text-amber-700">重试</button>
    </div>

    <div v-else-if="cart.items.length === 0" class="mt-8 text-center py-16">
      <p class="text-gray-400 text-lg">购物车是空的</p>
      <NuxtLink to="/" class="mt-4 inline-block text-amber-600 hover:text-amber-700 font-medium">去逛逛 →</NuxtLink>
    </div>

    <div v-else class="mt-8 space-y-4">
      <div v-for="{ item, displayName } in displayItems" :key="item.skuId" role="group" :aria-label="displayName"
        class="bg-white rounded-2xl border border-gray-100 p-4 grid grid-cols-[auto_auto_1fr_auto] items-center gap-3 sm:flex sm:gap-4">
        <input type="checkbox" :checked="item.checked && item.available !== false"
          :disabled="item.available === false || cart.pendingChecks.has(String(item.skuId))"
          @click.prevent="cart.setChecked(item.skuId, !item.checked)" class="w-5 h-5 accent-amber-500" />
        <div class="w-20 h-20 bg-gray-50 rounded-xl overflow-hidden flex-shrink-0">
          <ResolvedImage :source="item.image" :alt="displayName" class="w-full h-full object-cover" />
        </div>
        <div class="col-span-2 flex-1 min-w-0">
          <div class="font-medium text-gray-900 break-words">{{ displayName }}</div>
          <div v-if="item.available === false" class="text-sm text-red-600 mt-1">当前不可购买</div>
          <div v-else class="text-sm text-gray-400 mt-1">¥{{ item.price }}</div>
        </div>
        <div class="col-span-2 flex items-center gap-2">
          <button @click="cart.changeQuantity(item.skuId, -1)" :disabled="item.quantity <= 1" class="w-8 h-8 rounded-lg border border-gray-200 hover:bg-gray-50 disabled:opacity-50">−</button>
          <span class="w-10 text-center font-medium">{{ item.quantity }}</span>
          <button @click="cart.changeQuantity(item.skuId, 1)" :disabled="item.available === false" class="w-8 h-8 rounded-lg border border-gray-200 hover:bg-gray-50">+</button>
        </div>
        <div class="text-lg font-bold text-amber-600 sm:w-24 text-right">¥{{ (item.price * item.quantity).toFixed(2) }}</div>
        <button aria-label="删除" @click="cart.removeItem(item.skuId)" class="text-gray-300 hover:text-red-400 transition-colors">
          <svg class="w-5 h-5" fill="none" viewBox="0 0 24 24" stroke="currentColor"><path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16"/></svg>
        </button>
      </div>

      <div class="bg-white rounded-2xl border border-gray-100 p-6 flex justify-between items-center">
        <div>
          <span class="text-gray-500 text-sm">已选商品合计</span>
          <div class="text-2xl font-bold text-amber-600">¥{{ totalPrice }}</div>
        </div>
        <button @click="checkout" :disabled="!canCheckout" class="px-10 py-3 bg-amber-500 hover:bg-amber-600 text-white font-medium rounded-xl transition-colors">去结算</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { orderItemsForDisplay } from '~/utils/orderItemDisplay'

const auth = useAuthStore()
const cart = useCartStore()
const route = useRoute()
const displayItems = computed(() => orderItemsForDisplay(cart.items))

onMounted(() => { if (auth.isLoggedIn) void cart.fetchCart() })
const canCheckout = computed(() => cart.ready && !cart.pendingMutations
  && cart.items.some(item => item.checked && item.available !== false))

const totalPrice = computed(() => {
  return cart.items
    .filter((i: any) => i.checked && i.available !== false)
    .reduce((s: number, i: any) => s + i.price * i.quantity, 0)
    .toFixed(2)
})

function checkout() {
  if (!canCheckout.value) return
  navigateTo('/checkout')
}
</script>
