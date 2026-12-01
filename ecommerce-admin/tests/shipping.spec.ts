import { expect, test } from '@playwright/test'

test('发货单筛选回到第一页并能打开详情', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const shipping = {
    id: '21', shippingNo: 'SH-21', orderNo: 'ORD-21', shippingStatus: 1,
    shippingStatusText: '已交运', trackingNo: 'TRACK-21',
  }
  await page.route('**/api/v1/admin/logistics/shipping?*', route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = params.get('page')
    const filtered = params.get('orderNo') === shipping.orderNo
    const records = filtered
      ? pageNumber === '1' ? [shipping] : []
      : pageNumber === '2' ? [shipping] : [{ ...shipping, id: '1', orderNo: 'ORD-01' }]
    return route.fulfill({ json: { code: 200, data: { records, total: filtered ? 1 : 21 } } })
  })
  await page.route('**/api/v1/admin/logistics/shipping/21', route => route.fulfill({
    json: { code: 200, data: { ...shipping, items: [{ id: '1', orderItemId: '77', skuId: '88', quantity: 2 }] } },
  }))

  await page.goto('/logistics/shipping')
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await expect(page.getByText(shipping.orderNo)).toBeVisible()
  await page.getByPlaceholder('订单号').fill(shipping.orderNo)
  const filteredRequest = page.waitForRequest(request => new URL(request.url()).searchParams.get('orderNo') === shipping.orderNo)
  await page.getByRole('button', { name: '查询' }).click()
  expect(new URL((await filteredRequest).url()).searchParams.get('page')).toBe('1')
  await expect(page.getByText(shipping.orderNo)).toBeVisible()
  await page.getByRole('button', { name: '详情' }).click()
  await expect(page).toHaveURL(/\/logistics\/shipping\/21$/)
  await expect(page.getByText(shipping.trackingNo)).toBeVisible()
  await expect(page.getByRole('cell', { name: '88' })).toBeVisible()
})
