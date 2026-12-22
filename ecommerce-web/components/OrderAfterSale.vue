<template>
  <section v-if="data?.application || data?.canApply || actionError || loadError" class="rounded-2xl border border-gray-100 bg-white p-6">
    <h2 class="mb-4 font-medium text-gray-900">售后</h2>
    <div v-if="data?.application" class="space-y-2 text-sm text-gray-600">
      <p class="font-medium text-gray-900">{{ statuses[data.application.status] }}</p>
      <p>退款金额 ¥{{ shownAmount }}</p>
      <p>申请原因 {{ data.application.reason }}</p>
      <p v-if="data.application.reviewNote">审核说明 {{ data.application.reviewNote }}</p>
      <p v-if="data.application.failureReason">{{ data.application.failureReason }}</p>
      <p v-if="data.application.refundNo">退款单号 {{ data.application.refundNo }}</p>
      <button v-if="['PENDING', 'REFUNDING', 'FAILED'].includes(data.application.status)"
        type="button" class="text-amber-700" @click="load">刷新进度</button>
    </div>
    <form v-else-if="data?.canApply && applying" class="space-y-3" @submit.prevent="submit">
      <p class="text-sm text-gray-600">{{ refundLabel }} ¥{{ shownAmount }}</p>
      <label for="refund-reason" class="block text-sm text-gray-600">退款原因</label>
      <textarea id="refund-reason" v-model.trim="reason" :readonly="submitting || awaitingResult" maxlength="256" required rows="3"
        class="w-full rounded-xl border border-gray-200 p-3" />
      <div class="flex gap-4">
        <button type="submit" :disabled="submitting || awaitingResult" class="rounded-xl bg-amber-500 px-4 py-2 text-white disabled:bg-gray-300">提交退款申请</button>
        <button type="button" :disabled="submitting || awaitingResult" class="text-gray-600" @click="applying = false">返回</button>
      </div>
    </form>
    <button v-else-if="data?.canApply" type="button" class="text-amber-700" @click="applying = true">{{ refundLabel }}</button>
    <p v-if="actionError" class="mt-3 text-sm text-red-600" role="alert">{{ actionError }}</p>
    <p v-if="awaitingResult" class="mt-3 text-sm text-gray-600" role="status">
      {{ querying ? '正在确认退款申请…' : '退款申请结果待确认' }}
    </p>
    <div v-if="loadError" class="text-sm text-gray-600">
      <p>{{ loadError }}</p>
      <button type="button" :disabled="submitting" class="mt-2 text-amber-700" @click="load">重试售后查询</button>
    </div>
  </section>
</template>

<script setup lang="ts">
type Application = {
  orderNo: string
  status: 'PENDING' | 'REJECTED' | 'REFUNDING' | 'REFUNDED' | 'FAILED'
  reason: string
  amount?: number | string
  reviewNote?: string
  refundNo?: string
  failureReason?: string
}
type BuyerStatus = { canApply: boolean, application?: Application, refundableAmount?: number | string }
type ApiResult<T> = { code: number, message?: string, data: T }

const props = defineProps<{ orderNo: string, orderStatus: number, amount: number | string }>()
const emit = defineEmits<{ refunded: [] }>()
const api = useApi()
const auth = useAuthStore()
const data = ref<BuyerStatus>()
const applying = ref(false)
const submitting = ref(false)
const awaitingResult = ref(false)
const querying = ref(false)
const reason = ref('')
const actionError = ref('')
const loadError = ref('')
const statuses: Record<Application['status'], string> = {
  PENDING: '待审核', REJECTED: '已拒绝', REFUNDING: '退款处理中', REFUNDED: '已退款', FAILED: '退款失败'
}

const shownAmount = computed(() => data.value?.application?.amount ?? data.value?.refundableAmount ?? props.amount)
const refundLabel = computed(() => Number(shownAmount.value) < Number(props.amount) ? '申请退回剩余金额' : '申请全额退款')

const endpoint = computed(() => `/orders/no/${encodeURIComponent(props.orderNo)}/after-sale`)
let operationId = 0
let unverifiedSuccess = false
onMounted(() => {
  watch([() => props.orderNo, () => auth.token], () => {
    operationId++
    unverifiedSuccess = false
    data.value = undefined
    applying.value = false
    submitting.value = false
    awaitingResult.value = false
    querying.value = false
    reason.value = ''
    actionError.value = ''
    loadError.value = ''
    void load()
  }, { immediate: true, flush: 'sync' })
  watch(() => props.orderStatus, () => {
    // A cancellation conflict can reveal a paid order after the initial lookup.
    if (submitting.value || awaitingResult.value || data.value?.application) return
    data.value = undefined
    void load()
  })
})
onBeforeUnmount(() => { operationId++ })

function load() {
  if (!auth.token || submitting.value) return
  return queryStatus(++operationId)
}

function validApplication(application: Application | undefined): application is Application {
  return application?.orderNo === props.orderNo && typeof application.status === 'string'
    && Object.hasOwn(statuses, application.status)
}

function showStatus(status: BuyerStatus) {
  data.value = status
  awaitingResult.value = false
  if (status.application) {
    applying.value = false
    reason.value = ''
    actionError.value = ''
    if (status.application.status === 'REFUNDED') emit('refunded')
  }
}

async function queryStatus(operation: number) {
  querying.value = true
  loadError.value = ''
  try {
    const result = await api.get<ApiResult<BuyerStatus>>(endpoint.value, undefined, {
      cache: 'no-store', signal: AbortSignal.timeout(5000),
    })
    if (operation !== operationId) return
    if (result?.code !== 200 || typeof result.data?.canApply !== 'boolean') throw new Error(result?.message)
    const { application } = result.data
    if (application != null && !validApplication(application)) throw new Error('无法核对售后申请')
    // A stale empty lookup cannot overturn an existing application or a successful write.
    if (application == null && (data.value?.application || unverifiedSuccess)) throw new Error('尚未查到原申请')
    showStatus(result.data)
  } catch {
    if (operation === operationId) loadError.value = '暂时无法查询售后进度'
  } finally {
    if (operation === operationId) querying.value = false
  }
}

async function submit() {
  if (!auth.token || submitting.value || awaitingResult.value || !data.value?.canApply || !reason.value) return
  const operation = ++operationId
  submitting.value = true
  querying.value = false
  actionError.value = ''
  loadError.value = ''
  try {
    const result = await api.post<ApiResult<Application>>(endpoint.value, { reason: reason.value }, {
      signal: AbortSignal.timeout(5000),
    })
    if (operation !== operationId) return
    if (result?.code !== 200) throw new Error(result?.message)
    if (!validApplication(result.data)) {
      unverifiedSuccess = true
      throw new Error('暂未确认本订单的退款申请')
    }
    showStatus({ canApply: false, application: result.data })
  } catch (error) {
    if (operation !== operationId) return
    actionError.value = error instanceof Error && error.name === 'Error' && error.message
      ? error.message : '暂未收到退款申请结果'
    awaitingResult.value = true
    await queryStatus(operation)
  } finally {
    if (operation === operationId) submitting.value = false
  }
}
</script>
