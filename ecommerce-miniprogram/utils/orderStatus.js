const statuses = ['待支付', '已支付', '已发货', '已完成', '已取消', '已退款']

export function orderStatusLabel(status, fallback = '') {
  const label = statuses[status]
  return typeof label === 'string' ? label : fallback
}
