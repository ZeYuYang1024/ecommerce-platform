import { test, expect } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('username', 'admin')
  })
})

const scenarios = [
  {
    name: '会员等级',
    path: '/member/profiles',
    endpoint: '/api/v1/admin/member/profiles',
    select: '.toolbar-right .el-select',
    option: '金卡会员',
    parameter: 'levelCode',
    value: 'GOLD',
    oldRow: { userId: 'member-old' },
    currentRow: { userId: 'member-gold', level: { name: '金卡会员', sortOrder: 3 } },
    oldText: 'member-old',
    currentText: 'member-gold'
  },
  {
    name: '积分流水退款来源',
    path: '/member/points',
    endpoint: '/api/v1/admin/member/points/transactions',
    select: '.filter-row .el-select',
    option: '退款',
    parameter: 'sourceType',
    value: 'REFUND',
    oldRow: { id: 'points-old', sourceType: 'ORDER' },
    currentRow: { id: 'points-refund', sourceType: 'REFUND' },
    oldText: 'points-old',
    currentText: 'points-refund'
  }
]

for (const scenario of scenarios) {
  test(`${scenario.name}筛选保留最新记录与总数`, async ({ page }) => {
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    const matchesFilter = (url: string, value: string | null) => {
      const { pathname, searchParams } = new URL(url)
      return pathname === scenario.endpoint && searchParams.get(scenario.parameter) === value
    }
    await page.route(`**${scenario.endpoint}?*`, async route => {
      const filtered = matchesFilter(route.request().url(), scenario.value)
      if (!filtered) await pending
      return route.fulfill({ json: { code: 200, data: {
        records: [filtered ? scenario.currentRow : scenario.oldRow],
        total: filtered ? 23 : 62
      } } })
    })

    try {
      const initial = page.waitForRequest(request => matchesFilter(request.url(), null))
      await page.goto(scenario.path)
      await initial
      const filtered = page.waitForRequest(request => matchesFilter(request.url(), scenario.value))
      await page.locator(scenario.select).click()
      await page.getByRole('option', { name: scenario.option, exact: true }).click()
      await filtered
      await expect(page.getByText(scenario.currentText, { exact: true })).toBeVisible()
      await expect(page.locator('.el-loading-mask')).toBeHidden()

      const completed = page.waitForResponse(response => matchesFilter(response.url(), null))
      release()
      await (await completed).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.getByText(scenario.currentText, { exact: true })).toBeVisible()
      await expect(page.getByText(scenario.oldText, { exact: true })).toBeHidden()
      await expect(page.locator('.el-pagination__total')).toContainText('23')
    } finally {
      release()
    }
  })
}
