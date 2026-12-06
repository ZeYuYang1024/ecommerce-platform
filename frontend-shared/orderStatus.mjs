const orderStatusLabels = new Map([
  ['0', '待支付'],
  ['1', '已支付'],
  ['2', '已发货'],
  ['3', '已完成'],
  ['4', '已取消'],
  ['5', '已退款'],
])

/**
 * @param {unknown} status
 * @param {unknown} [statusText]
 * @returns {string}
 */
export function formatOrderStatus(status, statusText) {
  const statusCode = typeof status === 'number' || typeof status === 'string' ? String(status).trim() : ''
  const label = orderStatusLabels.get(statusCode)
  if (label) return label

  const fallback = typeof statusText === 'string' ? statusText.trim() : ''
  return fallback && fallback.toUpperCase() !== 'UNKNOWN' ? fallback : '未知状态'
}
