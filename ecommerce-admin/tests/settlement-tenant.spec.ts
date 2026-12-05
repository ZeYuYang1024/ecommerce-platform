import { test, expect } from '@playwright/test'

test('merchant settlement page should use merchant settlement endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let merchantEndpointHit = false
  await page.route('**/api/v1/admin/merchant/settlement*', async (route) => {
    merchantEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.route('**/api/v1/admin/settlements*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.goto('/merchant/settlement')

  await expect.poll(() => merchantEndpointHit).toBeTruthy()
  await expect(page.getByRole('button', { name: '核算已结束日期' })).toHaveCount(0)
  await expect(page.getByText('暂无本店结算记录')).toBeVisible()
})

test('平台结算列表重试当前页，迟到的分页结果不会覆盖它', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'super_admin')
  })
  let releasePageTwo!: () => void
  const delayed = new Promise<void>(resolve => { releasePageTwo = resolve })
  const queries: string[] = []
  let pageThreeAttempts = 0
  const pageTwoUrl = '**/api/v1/admin/settlements?page=2&size=10'
  await page.route('**/api/v1/admin/settlements?*', async route => {
    const { searchParams } = new URL(route.request().url())
    const pageNumber = searchParams.get('page')
    queries.push(searchParams.toString())
    if (pageNumber === '2') await delayed
    if (pageNumber === '3' && ++pageThreeAttempts === 1) {
      return route.fulfill({ status: 503, json: { message: '结算查询暂不可用' } })
    }
    return route.fulfill({
      json: { code: 200, data: { records: [{ settlementDate: `2026-11-0${pageNumber}` }], total: '40' } },
    })
  })

  try {
    await page.goto('/settlement')
    await expect(page.getByRole('cell', { name: '2026-11-01' })).toBeVisible()
    const pager = page.locator('.el-pager')
    const pageTwoRequest = page.waitForRequest(pageTwoUrl)
    await pager.getByText('2', { exact: true }).click()
    await pageTwoRequest
    await pager.getByText('3', { exact: true }).click()

    const alert = page.getByRole('alert')
    await expect(alert).toHaveText('结算查询暂不可用')
    await expect(page.getByText('2026-11-01')).toHaveCount(0)
    await expect(page.getByText('暂无结算记录')).toHaveCount(0)
    await page.getByRole('button', { name: '重试' }).click()
    await expect(page.getByRole('cell', { name: '2026-11-03' })).toBeVisible()

    const pageTwoResponse = page.waitForResponse(pageTwoUrl)
    releasePageTwo()
    await (await pageTwoResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.getByRole('cell', { name: '2026-11-03' })).toBeVisible()
    await expect(page.getByRole('cell', { name: '2026-11-02' })).toHaveCount(0)
    await expect(pager.getByText('3', { exact: true })).toHaveClass(/\bis-active\b/)
    expect(queries).toEqual(['page=1&size=10', 'page=2&size=10', 'page=3&size=10', 'page=3&size=10'])
  } finally {
    releasePageTwo()
  }
})
