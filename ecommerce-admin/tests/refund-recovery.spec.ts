import { expect, test } from '@playwright/test'

test('退款响应丢失后重开弹窗仍查询并重试原请求', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const submissions: unknown[] = []
  let resolved = false
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [{
      id: '1', paymentNo: 'PAY-1', orderNo: 'ORD-1', amount: 100, status: 1, statusText: '已支付'
    }] } }
  }))
  await page.route('**/api/v1/admin/payment/ORD-1/refund', route => {
    submissions.push(route.request().postDataJSON())
    if (submissions.length === 1) return route.abort()
    resolved = true
    return route.fulfill({ json: { code: 200 } })
  })
  await page.route('**/api/v1/admin/payment/ORD-1/refund-requests/**', route => route.fulfill({
    json: { code: 200, data: resolved ? { status: 'SUCCESS', refundNo: 'REF-1' } : { status: 'UNKNOWN' } }
  }))

  await page.goto('/payments')
  await page.getByRole('button', { name: '退款', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '退款确认' })
  await dialog.getByLabel('退款金额').fill('20')
  await dialog.getByPlaceholder('必填').fill('退差价')
  await dialog.getByRole('button', { name: '确认退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款结果暂无法确认')
  await page.reload()
  await page.getByRole('button', { name: '查看退款' }).click()
  await expect(dialog.getByLabel('退款金额')).toBeDisabled()
  await dialog.getByRole('button', { name: '重试原退款' }).click()
  await expect(dialog.getByRole('status')).toContainText('退款成功，退款单号 REF-1')
  expect(submissions).toHaveLength(2)
  expect(submissions[1]).toEqual(submissions[0])
})

test('重新查询时服务端明确拒绝的退款可以编辑金额', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('pending-refund:/api/v1/admin/payment::ORD-2', JSON.stringify({
      id: 'refund-rejected', amount: '101', reason: '误填金额', mode: 'refund'
    }))
  })
  await page.route('**/api/v1/admin/payment?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [
      { id: '2', paymentNo: 'PAY-2', orderNo: 'ORD-2', amount: 100, status: 1, statusText: '已支付' }
    ] } }
  }))
  await page.route('**/api/v1/admin/payment/ORD-2/refund-requests/refund-rejected?*', route => route.fulfill({
    json: { code: 200, data: { status: 'REJECTED', failureReason: '当前订单状态或剩余可退金额不支持此次退款' } }
  }))
  await page.goto('/payments')
  await page.getByRole('button', { name: '查看退款' }).click()
  const dialog = page.getByRole('dialog', { name: '退款确认' })
  await expect(dialog.getByRole('status')).toContainText('剩余可退金额')
  await expect(dialog.getByLabel('退款金额')).toBeEditable()
  await expect(dialog.getByRole('button', { name: '确认退款' })).toBeEnabled()
})
