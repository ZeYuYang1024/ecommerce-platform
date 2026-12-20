const maxCategoryId = '9223372036854775807'

export function normalizeCategoryId(value: unknown): string {
  if (typeof value !== 'string') return ''
  const text = value.trim()
  if (!/^\d+$/.test(text)) return ''

  const id = text.replace(/^0+/, '')
  if (id.length > maxCategoryId.length || (id.length === maxCategoryId.length && id > maxCategoryId)) return ''
  return id
}
