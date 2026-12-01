export function checkoutSignature(order) {
  const items = new Map()
  for (const item of order.items || []) {
    const skuId = String(item.skuId)
    items.set(skuId, (items.get(skuId) || 0) + Number(item.quantity))
  }
  return JSON.stringify([
    order.receiverName, order.receiverPhone, order.receiverAddress,
    String(order.userCouponId ?? ''), [...items.entries()].sort()
  ])
}

export function retainCartSnapshots(previous, previousPayload, payload, lines) {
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

export function acceptedCartLines(pending, order, matchedSubmission) {
  if (matchedSubmission) return pending.cartLines
  return pending.cartSnapshots?.find(snapshot => snapshot.signature === checkoutSignature(order))?.lines
}
