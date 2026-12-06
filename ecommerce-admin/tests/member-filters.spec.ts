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

test.describe('手动发放积分', () => {
  const transactionsUrl = '**/api/v1/admin/member/points/transactions?*'
  const grantUrl = '**/api/v1/admin/member/points/grant'

  test('在发放请求前检查必填项、正整数和来源标识长度', async ({ page }) => {
    let submissions = 0
    await page.route(transactionsUrl, route => route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } }))
    await page.route(grantUrl, route => {
      submissions++
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/member/points')
    await page.getByRole('button', { name: '手动发放积分' }).click()
    const dialog = page.getByRole('dialog', { name: '手动发放积分' })
    const submit = dialog.getByRole('button', { name: '确认发放' })
    const error = dialog.getByRole('alert')
    await submit.click()
    await expect(error).toContainText('请填写用户ID、积分数量和来源标识')

    await dialog.getByPlaceholder('请输入用户ID').fill('9007199254740993')
    const source = dialog.getByPlaceholder('如活动ID')
    await source.fill('   ')
    await submit.click()
    await expect(error).toContainText('请填写用户ID、积分数量和来源标识')

    await source.fill('活动ID')
    const amount = dialog.getByRole('spinbutton')
    await amount.fill('')
    await submit.click()
    await expect(error).toContainText('请填写用户ID、积分数量和来源标识')
    for (const invalidAmount of ['0', '1.5', '2147483648']) {
      await amount.fill(invalidAmount)
      await submit.click()
      await expect(error).toContainText('积分数量须为 1 到 2147483647 的整数')
    }

    await amount.fill('1')
    await source.fill('a'.repeat(65))
    await submit.click()
    await expect(error).toContainText('来源标识不能超过 64 个字符')
    await expect(source).toHaveValue('a'.repeat(65))
    expect(submissions).toBe(0)
  })

  test('HTTP 和业务失败保留发放草稿，成功后按原用户 ID 提交并刷新积分流水', async ({ page }) => {
    const draft = { userId: '9007199254740993', amount: 15, sourceId: 'a'.repeat(64), remark: '活动赠送' }
    const submissions: unknown[] = []
    await page.route(transactionsUrl, route => route.fulfill({ json: { code: 200, data: {
      records: submissions.length === 3 ? [{ id: '新积分流水', direction: 'EARN', amount: draft.amount }] : [],
      total: submissions.length === 3 ? 1 : 0,
    } } }))
    await page.route(grantUrl, route => {
      submissions.push(route.request().postDataJSON())
      if (submissions.length === 1) return route.fulfill({ status: 400, json: { message: '积分发放请求校验失败' } })
      if (submissions.length === 2) return route.fulfill({ json: { code: 500, message: '积分服务暂不可用' } })
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/member/points')
    await page.getByRole('button', { name: '手动发放积分' }).click()
    const dialog = page.getByRole('dialog', { name: '手动发放积分' })
    const userId = dialog.getByPlaceholder('请输入用户ID')
    const amount = dialog.getByRole('spinbutton')
    const source = dialog.getByPlaceholder('如活动ID')
    const remark = dialog.getByPlaceholder('发放原因')
    await userId.fill(draft.userId)
    await amount.fill(String(draft.amount))
    await source.fill(draft.sourceId)
    await remark.fill(draft.remark)

    const submit = dialog.getByRole('button', { name: '确认发放' })
    for (const reason of ['积分发放请求校验失败', '积分服务暂不可用']) {
      await submit.click()
      await expect(dialog.getByRole('alert')).toContainText(reason)
      await expect(userId).toHaveValue(draft.userId)
      await expect(amount).toHaveValue(String(draft.amount))
      await expect(source).toHaveValue(draft.sourceId)
      await expect(remark).toHaveValue(draft.remark)
    }
    await submit.click()
    await expect(dialog).toBeHidden()
    await expect(page.getByText('新积分流水', { exact: true })).toBeVisible()
    expect(submissions).toEqual([draft, draft, draft])
  })
})
