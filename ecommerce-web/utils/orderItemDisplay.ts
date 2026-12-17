type OrderItem = { name?: string | null; skuId?: string | number | null }

export function orderItemName(item: OrderItem, showSku = false) {
  const name = item.name?.trim()
  const skuId = item.skuId?.toString().trim()
  if (name) return showSku && skuId ? `${name} - SKU ${skuId}` : name
  return skuId ? `SKU ${skuId}` : '商品规格'
}

export function orderItemsForDisplay<T extends OrderItem>(items?: T[] | null) {
  if (!items?.length) return []
  const skusByName = new Map<string, Set<string>>()
  for (const item of items) {
    const name = item.name?.trim()
    if (!name) continue
    const ids = skusByName.get(name) ?? new Set<string>()
    ids.add(item.skuId?.toString().trim() ?? '')
    skusByName.set(name, ids)
  }
  return items.map(item => ({
    item,
    displayName: orderItemName(item, (skusByName.get(item.name?.trim() ?? '')?.size ?? 0) > 1),
  }))
}
