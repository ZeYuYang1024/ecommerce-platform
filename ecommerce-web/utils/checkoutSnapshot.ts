type Line = { skuId: string | number; quantity: number; lineId: string; addedCount: string | number }
type OrderInput = {
  receiverName?: string
  receiverPhone?: string
  receiverAddress?: string
  userCouponId?: string | number | null
  items?: { skuId: string | number; quantity: number }[]
}
export type CartSnapshot = { signature: string; lines?: Line[]; expectedCents?: number }
type Pending = { cartSnapshots?: CartSnapshot[]; cartLines?: Line[]; expectedCents?: number }

export function checkoutSignature(order: OrderInput) {
  const items = new Map<string, number>()
  for (const item of order.items || []) {
    const skuId = String(item.skuId)
    items.set(skuId, (items.get(skuId) || 0) + Number(item.quantity))
  }
  return JSON.stringify([
    order.receiverName, order.receiverPhone, order.receiverAddress,
    String(order.userCouponId ?? ''), [...items.entries()].sort()
  ])
}

export function retainCartSnapshots(previous: Pending | null, previousPayload: OrderInput | undefined, payload: OrderInput, lines: Line[], expectedCents?: number) {
  const snapshots = [...(previous?.cartSnapshots || [])]
  if (!snapshots.length && previousPayload && previous?.cartLines?.length) {
    snapshots.push({ signature: checkoutSignature(previousPayload), lines: previous.cartLines, expectedCents: previous.expectedCents })
  }
  const signature = checkoutSignature(payload)
  const known = snapshots.findIndex(snapshot => snapshot.signature === signature)
  if (known >= 0) {
    snapshots[known] = { ...snapshots[known], expectedCents }
    return { cartSnapshots: snapshots, cartLines: snapshots[known].lines, expectedCents }
  }
  const hasUntrustedPreviousCheckout = Boolean(previous && !snapshots.length)
  const snapshotLines = hasUntrustedPreviousCheckout ? undefined : lines
  snapshots.push({ signature, lines: snapshotLines, expectedCents })
  return { cartSnapshots: snapshots, cartLines: snapshotLines, expectedCents }
}

export function acceptedCartSnapshot(pending: Pending, order: OrderInput, matchedSubmission: boolean) {
  if (matchedSubmission) return { lines: pending.cartLines, expectedCents: pending.expectedCents }
  const signature = checkoutSignature(order)
  const snapshot = pending.cartSnapshots?.find(snapshot => snapshot.signature === signature)
  return { lines: snapshot?.lines, expectedCents: snapshot?.expectedCents ?? pending.expectedCents }
}

// Parse decimal currency without coercing missing values to zero or rounding a fractional cent.
export function amountCents(value: unknown): number | undefined {
  if (typeof value !== 'number' && typeof value !== 'string') return
  const match = /^(\d+)(?:\.(\d{1,2})0*)?$/.exec(String(value).trim())
  if (!match) return
  const cents = Number(match[1] + (match[2] ?? '').padEnd(2, '0'))
  if (Number.isSafeInteger(cents)) return cents
}
