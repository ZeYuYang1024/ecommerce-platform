type CouponTerms = {
  type?: string | null
  merchantId?: string | number | null
  minAmount?: string | number | null
  discountAmount?: string | number | null
  discountRate?: string | number | null
}

export function couponTerms(coupon: CouponTerms) {
  const scope = coupon.merchantId == null ? '平台券' : `店铺券（店铺 ID ${coupon.merchantId}）`
  const minimum = Number(coupon.minAmount ?? 0)
  const threshold = minimum > 0 ? `满 ¥${minimum}` : '无门槛'
  const unavailable = '优惠信息暂不可用'
  if (!Number.isFinite(minimum) || minimum < 0) return unavailable

  if (coupon.type === 'DISCOUNT') {
    const rate = Number(coupon.discountRate)
    if (!(rate > 0 && rate <= 1)) return unavailable
    return `${scope} · ${threshold} 享 ${Number((rate * 10).toFixed(2))} 折`
  }
  if (coupon.type === 'FLAT' || coupon.type === 'FULL_REDUCTION') {
    const amount = Number(coupon.discountAmount)
    if (!Number.isFinite(amount) || amount <= 0) return unavailable
    const action = coupon.type === 'FULL_REDUCTION' && minimum > 0 ? '减' : '立减'
    return `${scope} · ${threshold} ${action} ¥${amount}`
  }
  return unavailable
}
