const localOrigin = 'https://storefront.invalid'

function safeReturnTo(value: unknown) {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//') || /[\\\u0000-\u001f\u007f]/.test(value)) return
  try {
    const target = new URL(value, localOrigin)
    if (target.origin !== localOrigin || target.pathname.startsWith('//') || /^\/(?:login|register)(?:\/|$)/i.test(target.pathname)) return
    return target.pathname + target.search + target.hash
  } catch {
    return undefined
  }
}

export function authDestinationQuery(query: Record<string, unknown>) {
  const returnTo = safeReturnTo(query.returnTo)
  const product = typeof query.product === 'string' && /^\d+$/.test(query.product) ? query.product : undefined
  const sku = product && typeof query.sku === 'string' && /^\d+$/.test(query.sku) ? query.sku : undefined
  return { returnTo, product, sku }
}

export function authDestination(query: Record<string, unknown>) {
  const { returnTo, product, sku } = authDestinationQuery(query)
  if (returnTo) return returnTo
  if (product) return { path: '/products/' + product, query: { sku } }
  return '/'
}
