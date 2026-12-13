export function orderItemName(item: { name?: string | null; skuId?: string | number | null }) {
  const name = item.name?.trim()
  if (name) return name
  const skuId = item.skuId?.toString().trim()
  return skuId ? `SKU ${skuId}` : '商品规格'
}
