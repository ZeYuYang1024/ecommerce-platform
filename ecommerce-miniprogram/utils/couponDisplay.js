function discountText(coupon) {
  if (coupon.type === 'DISCOUNT') {
    const rate = Number(coupon.discountRate)
    return rate > 0 && rate <= 1 ? `${Number((rate * 10).toFixed(2))}折` : ''
  }
  if (coupon.type === 'FLAT' || coupon.type === 'FULL_REDUCTION') {
    const amount = Number(coupon.discountAmount)
    if (Number.isFinite(amount) && amount > 0) return `¥${amount}`
  }
  return ''
}

export function couponDisplay(coupon) {
  const name = coupon.name?.trim() || (coupon.id == null ? '优惠券' : `优惠券 #${coupon.id}`)
  // A missing template also has null amounts, merchant and end time.
  if (!coupon.type) return { name, discount: '', condition: '', scope: '', validity: '有效期未知' }

  const minimum = Number(coupon.minAmount ?? 0)
  const condition = minimum === 0 ? '无门槛' : minimum > 0 && Number.isFinite(minimum) ? `满${minimum}可用` : ''
  const scope = coupon.merchantId == null ? '平台券' : `店铺券 #${coupon.merchantId}`
  const end = coupon.endTime?.trim()
  const validity = end ? `有效期至 ${end.slice(0, 10)}` : '长期有效'
  return { name, discount: discountText(coupon), condition, scope, validity }
}

export function couponOptionLabel(coupon) {
  const { name, discount, condition, scope } = couponDisplay(coupon)
  return [name, discount, condition, scope].filter(Boolean).join(' · ')
}

function extendDuplicateLabels(options, suffix) {
  const counts = new Map()
  for (const { label } of options) counts.set(label, (counts.get(label) ?? 0) + 1)
  for (const option of options) {
    if (counts.get(option.label) > 1) option.label += ' · ' + suffix(option.coupon)
  }
}

export function buildCouponOptions(coupons) {
  const options = coupons.map(coupon => ({ id: coupon.userCouponId, label: couponOptionLabel(coupon), coupon }))
  extendDuplicateLabels(options, coupon => {
    const end = coupon.endTime?.trim()
    return end ? '有效期至 ' + end.replace('T', ' ') : couponDisplay(coupon).validity
  })
  extendDuplicateLabels(options, coupon => '#' + coupon.userCouponId)
  return options
}
