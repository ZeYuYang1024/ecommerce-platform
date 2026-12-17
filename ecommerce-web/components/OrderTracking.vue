<template>
  <section class="mt-6 rounded-2xl border border-gray-100 bg-white p-6">
    <button type="button" :disabled="loading" class="font-medium text-amber-700" @click="loadTracking">
      {{ loading ? '查询物流中…' : tracking ? '刷新物流' : '查看物流' }}
    </button>
    <p v-if="error" role="alert" class="mt-3 text-sm text-red-600">
      {{ error }}<span v-if="tracking">，以下为上次查询结果</span>
    </p>
    <template v-if="tracking">
      <p class="mt-3 text-sm">{{ [tracking.providerName, tracking.trackingNo, tracking.shippingStatusText].filter(Boolean).join(' · ') }}</p>
      <ol v-if="tracking.tracks?.length" class="mt-3 space-y-2 text-sm">
        <li v-for="(track, index) in tracking.tracks" :key="index">
          <span class="text-gray-500">{{ track.time?.replace('T', ' ') }}</span>
          {{ track.desc }}
        </li>
      </ol>
      <p v-else class="mt-3 text-sm text-gray-500">暂无物流轨迹</p>
    </template>
  </section>
</template>

<script setup lang="ts">
type Tracking = {
  providerName?: string
  trackingNo?: string
  shippingStatusText?: string
  tracks?: { time?: string; desc?: string }[]
}

const props = defineProps<{ orderNo: string }>()
const api = useApi()
const tracking = ref<Tracking | null>(null)
const loading = ref(false)
const error = ref('')

async function loadTracking() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  const signal = AbortSignal.timeout(5000)
  try {
    const result = await api.get<{ code: number; message?: string; data?: Tracking }>(
      `/orders/no/${encodeURIComponent(props.orderNo)}/logistics`, undefined, { cache: 'no-store', signal })
    if (result?.code === 404) {
      tracking.value = null
      error.value = result.message || '暂无物流信息'
      return
    }
    if (result?.code !== 200 || !result.data) throw new Error(result?.message || '物流查询失败，请重试')
    tracking.value = result.data
  } catch (cause) {
    const failure = cause as { status?: number; body?: { code?: number } }
    if ((failure.body?.code ?? failure.status) === 404) tracking.value = null
    error.value = signal.aborted ? '物流查询超时，请重试'
      : cause instanceof Error ? cause.message : '物流查询失败，请重试'
  } finally {
    loading.value = false
  }
}
</script>
