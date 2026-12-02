import { toValue, type MaybeRefOrGetter } from 'vue'

const placeholder = '/placeholder.svg'

export const useImageUrl = () => {
  const api = useApi()
  const resolvedMap = useState<Record<string, string>>('image-url-map', () => ({}))
  const pendingMap = useState<Record<string, Promise<string>>>('image-url-pending', () => ({}))

  async function resolveImageUrl(src?: string | null): Promise<string> {
    if (!src) return placeholder
    if (/^https?:\/\//i.test(src) || src.startsWith('/')) return src

    if (Object.hasOwn(resolvedMap.value, src)) {
      return resolvedMap.value[src]
    }

    if (!Object.hasOwn(pendingMap.value, src)) {
      // 商品接口返回的是文件对象名，这里统一换成文件服务给出的可访问地址。
      const controller = new AbortController()
      const timeout = setTimeout(() => controller.abort(), 5000)
      pendingMap.value[src] = api
        .get<{ code: number; data?: string }>(`/files/${encodeURIComponent(src)}/url`, undefined, { signal: controller.signal })
        .then((res) => {
          if (res?.code !== 200 || typeof res.data !== 'string' || !res.data) return placeholder
          resolvedMap.value = { ...resolvedMap.value, [src]: res.data }
          return res.data
        })
        .catch(() => placeholder)
        .finally(() => {
          clearTimeout(timeout)
          const next = { ...pendingMap.value }
          delete next[src]
          pendingMap.value = next
        })
    }

    return pendingMap.value[src]
  }

  function useResolvedImage(src: MaybeRefOrGetter<string | null | undefined>) {
    const value = computed(() => toValue(src) || '')
    const resolved = ref(placeholder)

    // 绑定到响应式数据源，图片对象名变化后自动重新解析。
    watch(value, async (next, _previous, onCleanup) => {
      let current = true
      onCleanup(() => { current = false })
      resolved.value = placeholder
      const url = await resolveImageUrl(next)
      if (current) resolved.value = url
    }, { immediate: true })

    return resolved
  }

  async function primeImageUrls(values: Array<string | null | undefined>) {
    // 列表页先批量预热，避免首屏出现一排裸对象名请求 404。
    const unique = [...new Set(values.filter((value): value is string => !!value))]
    await Promise.all(unique.map((value) => resolveImageUrl(value)))
  }

  return {
    resolveImageUrl,
    useResolvedImage,
    primeImageUrls,
  }
}
