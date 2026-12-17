function cleanText(value) {
  return typeof value === 'string' ? value.trim() : ''
}

function skuAttributes(spec) {
  let attributes = spec
  if (typeof spec === 'string') {
    try {
      attributes = JSON.parse(spec)
    } catch {
      return ''
    }
  }
  if (!attributes || typeof attributes !== 'object' || Array.isArray(attributes)) return ''

  const labels = []
  for (const [name, value] of Object.entries(attributes)) {
    const key = name.trim()
    const text = typeof value === 'number' || typeof value === 'boolean' ? String(value) : cleanText(value)
    if (key && text) labels.push(`${key}：${text}`)
  }
  return labels.join(' · ')
}

function fallbackLabel(sku) {
  return `规格 ${sku.id}`
}

function withProductName(product, label) {
  const name = cleanText(product?.name)
  return !name || label === name || label.startsWith(`${name} · `) ? label : `${name} · ${label}`
}

function numberedLabel(label, id) {
  return `${label}（${id}）`
}

export function skuOptions(skus, product) {
  const counts = new Map()
  const options = skus.map(sku => {
    const label = [cleanText(sku.name), skuAttributes(sku.spec)].filter(Boolean).join(' · ') || fallbackLabel(sku)
    // A blank SKU name and one equal to the product name can produce the same cart line.
    const displayName = withProductName(product, label)
    counts.set(displayName, (counts.get(displayName) ?? 0) + 1)
    return { id: sku.id, label, displayName }
  })
  return options.map(option => counts.get(option.displayName) > 1
    ? { id: option.id, label: numberedLabel(option.label, option.id), displayName: numberedLabel(option.displayName, option.id) }
    : option)
}

export function skuDisplayName(product, sku, skus = [sku]) {
  return skuOptions(skus, product).find(option => String(option.id) === String(sku.id))?.displayName
    ?? withProductName(product, fallbackLabel(sku))
}

// Orders and older carts only have saved names, not the product's full SKU list.
export function itemDisplayName(item, items) {
  const name = cleanText(item.name)
  const id = String(item.skuId ?? '').trim()
  if (!id) return name || '商品规格'
  if (!name) return `SKU ${id}`
  const duplicate = items.some(other => cleanText(other.name) === name && String(other.skuId) !== id)
  return duplicate ? numberedLabel(name, id) : name
}
