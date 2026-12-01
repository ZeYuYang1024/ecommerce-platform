type Line = { skuId: string | number; quantity: number; lineId: string; addedCount: string | number }
type OrderInput = {
  receiverName?: string
  receiverPhone?: string
  receiverAddress?: string
  userCouponId?: string | number | null
  items?: { skuId: string | number; quantity: number }[]
}
export type CartSnapshot = { signature: string; lines?: Line[] }
type Pending = { cartSnapshots?: CartSnapshot[]; cartLines?: Line[] }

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

export function retainCartSnapshots(previous: Pending | null, previousPayload: OrderInput | undefined, payload: OrderInput, lines: Line[]) {
  const snapshots = [...(previous?.cartSnapshots || [])]
  if (!snapshots.length && previousPayload && previous?.cartLines?.length) {
    snapshots.push({ signature: checkoutSignature(previousPayload), lines: previous.cartLines })
  }
  const signature = checkoutSignature(payload)
  const known = snapshots.find(snapshot => snapshot.signature === signature)
  if (known) return { cartSnapshots: snapshots, cartLines: known.lines }
  const hasUntrustedPreviousCheckout = Boolean(previous && !snapshots.length)
  const snapshotLines = hasUntrustedPreviousCheckout ? undefined : lines
  snapshots.push({ signature, lines: snapshotLines })
  return { cartSnapshots: snapshots, cartLines: snapshotLines }
}

export function acceptedCartLines(pending: Pending, order: OrderInput, matchedSubmission: boolean) {
  if (matchedSubmission) return pending.cartLines
  return pending.cartSnapshots?.find(snapshot => snapshot.signature === checkoutSignature(order))?.lines
}
