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

type CheckoutCoupon = CouponTerms & {
  name?: string | null
  userCouponId: string | number
  expiresAt: number
}

const platformTime = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium',
})

function expiryLabel(expiresAt: number) {
  if (expiresAt === Infinity) return '长期有效'
  const millis = new Date(expiresAt).getMilliseconds()
  const fraction = millis ? `.${String(millis).padStart(3, '0')}` : ''
  return `截止 ${platformTime.format(expiresAt)}${fraction}`
}

export function checkoutCouponOptions(coupons: CheckoutCoupon[]) {
  const options = coupons.map(coupon => ({
    userCouponId: coupon.userCouponId,
    label: `${coupon.name || '优惠券'} · ${couponTerms(coupon)}`,
  }))
  function distinguishDuplicates(suffix: (coupon: CheckoutCoupon) => string) {
    const counts = new Map<string, number>()
    for (const { label } of options) counts.set(label, (counts.get(label) ?? 0) + 1)
    options.forEach((option, index) => {
      if (counts.get(option.label)! > 1) option.label += ` · ${suffix(coupons[index])}`
    })
  }
  distinguishDuplicates(coupon => expiryLabel(coupon.expiresAt))
  distinguishDuplicates(coupon => `券 ID ${coupon.userCouponId}`)
  return options
}
