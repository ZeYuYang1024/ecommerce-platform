import { computed, h, onMounted, onUnmounted, reactive } from 'vue'
import { ElButton } from 'element-plus'
import axios from 'axios'

export function useWarehouseOptions({ lazy = false } = {}) {
  let version = 0
  const warehouses = reactive({
    options: [],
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

export function WarehouseOptionsStatus({ source, managed }) {
  if (source.loading) return h('span', { role: 'status' }, '仓库选项加载中…')
  const options = managed ? source.managed : source.options
  if (!source.error && (!source.loaded || options.length)) return null
  return h('div', [
    h('span', { role: source.error ? 'alert' : 'status' }, source.error || (managed ? '暂无已启用的托管仓' : '暂无仓库')),
    h(ElButton, { link: true, type: 'primary', onClick: source.reload }, () => source.error ? '重试加载仓库' : '刷新仓库')
  ])
}

// 单笔和批量发货共用同一套回执校验。自行发货的 warehouseId 可能被序列化为 null 或省略。
export function matchesShipment(request, shipment) {
  return !!shipment?.id && String(shipment.orderId) === String(request.orderId)
    && shipment.trackingNo === request.trackingNo
    && String(shipment.providerId) === String(request.providerId)
    && String(shipment.warehouseId ?? null) === String(request.warehouseId ?? null)
    && [0, 1, 2, 3, 4, 5, 6].includes(shipment.shippingStatus)
}

function isClientRejection(status) {
  return status >= 400 && status < 500 && status !== 408 && status !== 499
}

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
      return { rejection: data.message || '发货请求被拒绝' }
    }
  } catch (error) {
    const status = error.response?.status
    if (isClientRejection(status)) {
      return { rejection: error.response.data?.message || '发货请求被拒绝' }
    }
  }
  return {}
}
