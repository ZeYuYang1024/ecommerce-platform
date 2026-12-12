import { test, expect } from '@playwright/test'
import type { App } from 'vue'

test('merchant reconciliation page should use merchant reconciliation endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let merchantEndpointHit = false
  let platformEndpointHit = false

  await page.route('**/api/**', async (route) => {
    const url = route.request().url()

    if (url.includes('/api/v1/admin/merchant/reconciliation')) {
      merchantEndpointHit = true
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { records: [], total: 0, current: 1, size: 10 },
        }),
      })
      return
    }

    if (url.includes('/api/v1/admin/reconciliation')) {
      platformEndpointHit = true
    }

    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } }),
    })
  })

  await page.goto('/merchant/reconciliation')

  await expect.poll(() => merchantEndpointHit).toBeTruthy()
  expect(platformEndpointHit).toBeFalsy()
  await expect(page.getByRole('button', { name: '执行对账' })).toHaveCount(0)
  await expect(page.getByText('暂无本店对账结果')).toBeVisible()
})

test('merchant reconciliation detail should stay on merchant route', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  await page.route('**/api/**', async (route) => {
    const url = route.request().url()

    if (url.includes('/api/v1/admin/merchant/reconciliation/1')) {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            id: 1,
            batchNo: 'REC001',
            totalOrderCount: 1,
            totalPaymentCount: 1,
            matchedCount: 1,
            unmatchedCount: 0,
            status: 1,
            statusText: '已完成',
            details: [
              { recordType: 'REFUND', orderNo: 'ORD-REFUND', amount: 0, matchStatus: 'REFUND_ONLY' },
              { recordType: 'ORDER', orderNo: 'ORD-NO-AMOUNT', amount: null, matchStatus: 'ORDER_ONLY' },
            ],
          },
        }),
      })
      return
    }

    if (url.includes('/api/v1/admin/merchant/reconciliation')) {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            records: [
              {
                id: 1,
                batchNo: 'REC001',
                totalOrderCount: 1,
                totalPaymentCount: 1,
                matchedCount: 1,
                unmatchedCount: 0,
                status: 1,
                statusText: '已完成',
                createdAt: '2026-05-16T10:00:00',
              },
            ],
            total: 1,
            current: 1,
            size: 10,
          },
        }),
      })
      return
    }

    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: {} }),
    })
  })

  await page.goto('/merchant/reconciliation')
  await page.getByRole('button', { name: '查看明细' }).click()

  await expect(page).toHaveURL(/\/merchant\/reconciliation\/1$/)
  await expect(page.locator('.summary-card')).toBeVisible()
  const refundRow = page.getByRole('row').filter({ hasText: 'ORD-REFUND' })
  await expect(refundRow.getByRole('cell', { name: '¥0', exact: true })).toBeVisible()
  await expect(refundRow.getByRole('cell', { name: '仅有退款' })).toBeVisible()
  const noAmountRow = page.getByRole('row').filter({ hasText: 'ORD-NO-AMOUNT' })
  await expect(noAmountRow.getByRole('cell', { name: '¥-', exact: true })).toBeVisible()
})

test('merchant reconciliation detail should show an explicit unavailable state when detail is forbidden', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  await page.route('**/api/**', async (route) => {
    const url = route.request().url()

    if (url.includes('/api/v1/admin/merchant/reconciliation/99')) {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 50010006,
          message: '对账记录不存在',
        }),
      })
      return
    }

    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: {} }),
    })
  })

  await page.goto('/merchant/reconciliation/99')

  await expect(page).toHaveURL(/\/merchant\/reconciliation\/99$/)
  await expect(page.locator('.detail-empty')).toContainText('对账记录不存在')
  await expect(page.locator('.summary-card')).toHaveCount(0)
})

test('切换对账详情时清除旧批次并忽略迟到的响应', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'super_admin')
  })
  const previousUrl = '**/api/v1/admin/reconciliation/202'
  const currentUrl = '**/api/v1/admin/merchant/reconciliation/202'
  let releasePrevious!: () => void
  const previousPending = new Promise<void>(resolve => { releasePrevious = resolve })
  let releaseCurrent!: () => void
  const currentPending = new Promise<void>(resolve => { releaseCurrent = resolve })
  await page.route('**/api/v1/admin/reconciliation/101', route => route.fulfill({
    json: { code: 200, data: { batchNo: '平台批次-101' } },
  }))
  await page.route(previousUrl, async route => {
    await previousPending
    await route.fulfill({ json: { code: 200, data: { batchNo: '平台批次-202' } } })
  })
  await page.route(currentUrl, async route => {
    await currentPending
    await route.fulfill({ json: { code: 200, data: { batchNo: '商家批次-202' } } })
  })

  const navigate = (path: string) => page.evaluate(async to => {
    const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
    await root.__vue_app__.config.globalProperties.$router.push(to)
  }, path)

  try {
    await page.goto('/reconciliation/101')
    await expect(page.locator('.summary-card')).toContainText('平台批次-101')
    const previousRequest = page.waitForRequest(previousUrl)
    await navigate('/reconciliation/202')
    await previousRequest
    await expect(page.locator('.summary-card')).toHaveCount(0)
    await expect(page.locator('.detail-empty')).toHaveCount(0)

    const currentRequest = page.waitForRequest(currentUrl)
    await navigate('/merchant/reconciliation/202')
    await currentRequest
    releaseCurrent()
    await expect(page.locator('.summary-card')).toContainText('商家批次-202')

    const lateResponse = page.waitForResponse(previousUrl)
    releasePrevious()
    await (await lateResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(page.locator('.summary-card')).toContainText('商家批次-202')
    await expect(page.getByText('平台批次-202')).toHaveCount(0)
  } finally {
    releasePrevious()
    releaseCurrent()
  }
})

test('商家对账列表显示请求错误，按原页码和每页条数重试', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
  })
  const queries: [string | null, string | null][] = []
  let pageTwoAttempts = 0
  await page.route('**/api/v1/admin/merchant/reconciliation?*', route => {
    const { searchParams } = new URL(route.request().url())
    const pageNumber = searchParams.get('page')
    const pageSize = searchParams.get('size')
    queries.push([pageNumber, pageSize])
    if (pageNumber === '2') {
      pageTwoAttempts++
      if (pageTwoAttempts === 1) return route.fulfill({ status: 403 })
      if (pageTwoAttempts === 2) {
        return route.fulfill({ json: { code: 503, message: '商家对账查询暂不可用' } })
      }
    }
    return route.fulfill({
      json: { code: 200, data: { records: [{ id: pageNumber, batchNo: `REC-${pageNumber}-${pageSize}` }], total: '65' } },
    })
  })

  await page.goto('/merchant/reconciliation')
  await expect(page.getByRole('cell', { name: 'REC-1-10' })).toBeVisible()
  await page.locator('.el-pagination').getByText('10条/页', { exact: true }).click()
  await page.getByRole('option', { name: '20条/页', exact: true }).click()
  await expect(page.getByRole('cell', { name: 'REC-1-20' })).toBeVisible()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()

  const alert = page.getByRole('alert')
  const retry = page.getByRole('button', { name: '重试' })
  await expect(alert).toHaveText('当前账号没有查看对账记录的权限')
  await expect(page.getByText('REC-1-20')).toHaveCount(0)
  await expect(page.getByText('暂无本店对账结果')).toHaveCount(0)

  await retry.click()
  await expect(alert).toHaveText('商家对账查询暂不可用')
  await retry.click()
  await expect(page.getByRole('cell', { name: 'REC-2-20' })).toBeVisible()
  await expect(alert).toHaveCount(0)
  expect(queries).toEqual([['1', '10'], ['1', '20'], ['2', '20'], ['2', '20'], ['2', '20']])
})
