import { computed, h, onMounted, onUnmounted, reactive } from 'vue'
import { ElButton } from 'element-plus'
import axios from 'axios'

export function useWarehouseOptions({ lazy = false } = {}) {
  let version = 0
  const warehouses = reactive({
    options: [],
    checkable: computed(() => warehouses.options.filter(w => w.status == null || w.status === 1)),
    managed: computed(() => warehouses.options.filter(w => w.stockMode === 1 && w.status === 1)),
    loading: false,
    loaded: false,
    error: '',
    reload,
    ensureLoaded() {
      if (!warehouses.loading && !warehouses.loaded) return reload()
    }
  })

  async function reload() {
    const request = ++version
    warehouses.loading = true
    warehouses.loaded = false
    warehouses.error = ''
    warehouses.options = []
    try {
      // 以未过滤的仓库总数判断是否翻页，全部成功后才发布选项。
      const options = new Map()
      for (let page = 1; ; page++) {
        const { data } = await axios.get('/api/v1/admin/warehouses', { params: { page, size: 999 } })
        if (request !== version) return
        if (data?.code !== 200) throw new Error(data?.message || '仓库选项加载失败')
        const { records, total } = data.data || {}
        if (!Array.isArray(records)) throw new Error('仓库选项加载失败')
        const previousSize = options.size
        for (const warehouse of records) options.set(String(warehouse.id), warehouse)
        if (total == null || options.size >= Number(total)) break
        if (options.size === previousSize || !Number.isSafeInteger(Number(total))) {
          throw new Error('仓库选项加载不完整')
        }
      }
      warehouses.options = [...options.values()]
      warehouses.loaded = true
    } catch (error) {
      if (request !== version) return
      warehouses.error = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '仓库选项加载失败'
    } finally {
      if (request === version) warehouses.loading = false
    }
  }

  if (!lazy) onMounted(reload)
  onUnmounted(() => { version++ })
  return warehouses
}

export function WarehouseOptionsStatus({ source, managed, checkable }) {
  if (source.loading) return h('span', { role: 'status' }, '仓库选项加载中…')
  const options = managed ? source.managed : checkable ? source.checkable : source.options
  const emptyMessage = managed ? '暂无已启用的托管仓' : checkable ? '暂无可盘点的仓库' : '暂无仓库'
  if (!source.error && (!source.loaded || options.length)) return null
  return h('div', [
    h('span', { role: source.error ? 'alert' : 'status' }, source.error || emptyMessage),
    h(ElButton, { link: true, type: 'primary', onClick: source.reload }, () => source.error ? '重试加载仓库' : '刷新仓库')
  ])
}

export function useWarehouseActions(refreshList) {
  const submitting = reactive(new Set())
  const refreshing = reactive(new Set())
  const isPending = id => submitting.has(String(id)) || refreshing.has(String(id))

  async function run(id, action) {
    const key = String(id)
    if (isPending(key)) return
    submitting.add(key)
    try {
      if (!await action()) return
      refreshing.add(key)
    } finally {
      submitting.delete(key)
    }
    return refreshList({ background: true })
  }

  // 最新列表请求结束时，统一解锁已提交成功的单据，不影响还在提交的单据。
  return { isPending, run, finishRefresh: () => refreshing.clear() }
}

export function newShippingRequestId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
}

export function shipmentOutcome(request, shipment) {
  if (!shipment) return { status: 'unknown', message: '发货结果未知，请重试原发货请求或核对发货单' }
  // 自行发货的 warehouseId 可能被序列化为 null 或省略。
  const matches = !!shipment.id && String(shipment.orderId) === String(request.orderId)
    && shipment.trackingNo === request.trackingNo
    && String(shipment.providerId) === String(request.providerId)
    && String(shipment.warehouseId ?? null) === String(request.warehouseId ?? null)
  if (matches) {
    if (shipment.shippingStatus === 0) return { status: 'pending' }
    if ([1, 2, 3, 4, 5, 6].includes(shipment.shippingStatus)) return { status: 'dispatched' }
    // 仓库取消后先标记 7，订单服务释放发货占用后才可换键重新发货。
    if (shipment.shippingStatus === 7) {
      if (shipment.outboundState === 'CANCELLED') return { status: 'cancelled', message: '运单已取消，可重新发货' }
      if (shipment.outboundState === 'RELEASING_CLAIM') {
        return { status: 'unknown', message: '运单已取消，正在释放发货占用，请稍后原样重试' }
      }
    }
  }
  return { status: 'unknown', message: '返回的运单与提交信息不一致，请核对发货单' }
}

function isClientRejection(status) {
  return status >= 400 && status < 500 && status !== 408 && status !== 499
}

// createShipping 查不到原幂等键后才会返回这些业务错误。权限拒绝或通用 HTTP 错误无法确认原请求结果。
const creationRejections = new Set([
  50020001, 50020004, 50020005, 50020006, 50020011, 50020013, 50020014, 50020020, 50020021
])

// 只有明确的参数或业务拒绝才允许编辑。连接中断、超时和不完整的响应都可能已经生成运单。
export async function postShipping(payload, batch = false) {
  try {
    const url = '/api/v1/admin/logistics/shipping' + (batch ? '/batch' : '')
    // 发货服务的事务超时为 120 秒。
    const { data } = await axios.post(url, payload, { timeout: 130000 })
    if (data?.code === 200) return { result: data.data }
    const code = data?.code
    // LogisticsErrorCode 的业务错误码为 5002xxxx。
    if (Number.isInteger(code) && (isClientRejection(code) || (code >= 50020001 && code < 50030000))) {
      return { rejection: data.message || '发货请求被拒绝', confirmedRejected: creationRejections.has(code) }
    }
  } catch (error) {
    const status = error.response?.status
    if (isClientRejection(status)) {
      const data = error.response.data
      return {
        rejection: data?.message || '发货请求被拒绝',
        confirmedRejected: status !== 401 && status !== 403 && creationRejections.has(data?.code)
      }
    }
  }
  return {}
}
