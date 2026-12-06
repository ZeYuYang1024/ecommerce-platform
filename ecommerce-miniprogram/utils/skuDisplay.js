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

export function skuOptions(skus) {
  const labelCounts = new Map()
  const options = skus.map(sku => {
    const label = [cleanText(sku.name), skuAttributes(sku.spec)].filter(Boolean).join(' · ') || fallbackLabel(sku)
    labelCounts.set(label, (labelCounts.get(label) ?? 0) + 1)
    return { id: sku.id, label }
  })
  return options.map(option => labelCounts.get(option.label) > 1
    ? { ...option, label: `${option.label}（${option.id}）` }
    : option)
}

export function skuDisplayName(product, sku) {
  const parts = [cleanText(product.name), cleanText(sku.name), skuAttributes(sku.spec)].filter(Boolean)
  return [...new Set(parts)].join(' · ') || fallbackLabel(sku)
}
