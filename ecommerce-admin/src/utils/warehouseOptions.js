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
