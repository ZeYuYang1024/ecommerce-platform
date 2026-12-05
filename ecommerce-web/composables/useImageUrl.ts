import { toValue, type MaybeRefOrGetter } from 'vue'

const placeholder = '/placeholder.svg'
type ImageLink = { url: string }
const placeholderLink: ImageLink = { url: placeholder }
// Images displaying the same failed link share a refresh even if their errors arrive at different times.
const refreshedLinks = new WeakMap<ImageLink, Promise<ImageLink>>()

function isObjectName(src: string) {
  return !!src && !/^https?:\/\//i.test(src) && !src.startsWith('/')
}

export const useImageUrl = () => {
  const api = useApi()
  const resolvedMap = useState<Record<string, ImageLink>>('image-url-map', () => ({}))
  const pendingMap = useState<Record<string, Promise<ImageLink>>>('image-url-pending', () => ({}))

  async function resolveImage(src: string): Promise<ImageLink> {
    if (!src) return placeholderLink
    if (!isObjectName(src)) return { url: src }

    if (Object.hasOwn(resolvedMap.value, src)) {
      return resolvedMap.value[src]
    }

    if (!Object.hasOwn(pendingMap.value, src)) {
      // 商品接口返回的是文件对象名，这里统一换成文件服务给出的可访问地址。
      const controller = new AbortController()
      const timeout = setTimeout(() => controller.abort(), 5000)
      pendingMap.value[src] = api
        .get<{ code: number; data?: string }>(`/files/${encodeURIComponent(src)}/url`, undefined, {
          cache: 'no-store', signal: controller.signal
        })
        .then((res) => {
          if (res?.code !== 200 || typeof res.data !== 'string' || !res.data) return placeholderLink
          resolvedMap.value = { ...resolvedMap.value, [src]: { url: res.data } }
          return resolvedMap.value[src]
        })
        .catch(() => placeholderLink)
        .finally(() => {
          clearTimeout(timeout)
          const next = { ...pendingMap.value }
          delete next[src]
          pendingMap.value = next
        })
    }

    return pendingMap.value[src]
  }

  async function resolveImageUrl(src?: string | null): Promise<string> {
    return (await resolveImage(src || '')).url
  }

  function invalidateImage(src: string, link: ImageLink) {
    if (resolvedMap.value[src] === link) delete resolvedMap.value[src]
  }

  function refreshImage(src: string, failedLink: ImageLink) {
    let refresh = refreshedLinks.get(failedLink)
    if (!refresh) {
      invalidateImage(src, failedLink)
      refresh = resolveImage(src)
      refreshedLinks.set(failedLink, refresh)
    }
    return refresh
  }

  function useResolvedImage(src: MaybeRefOrGetter<string | null | undefined>) {
    const image = ref(placeholder)
    let handleError: ((event: Event) => Promise<void>) | undefined

    watch(() => toValue(src) || '', async (next, _previous, onCleanup) => {
      let current = true
      onCleanup(() => { current = false })
      image.value = placeholder
      let link = await resolveImage(next)
      if (!current) return

      let retried = false
      handleError = async (event) => {
        if (!current || image.value === placeholder
          || (event.currentTarget as HTMLImageElement).getAttribute('src') !== image.value) return
        image.value = placeholder
        if (!isObjectName(next)) return
        if (retried) {
          invalidateImage(next, link)
          return
        }
        retried = true
        link = await refreshImage(next, link)
        if (current) image.value = link.url
      }
      image.value = link.url
    }, { immediate: true })

    return { image, onImageError: (event: Event) => handleError?.(event) }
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
