import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

const renamedLevel = { name: '臻享会员', levelCode: 'GOLD', sortOrder: 3 }

const mockTest = test.extend({
  page: async ({ page }, use) => {
    await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
    })
    await page.route('**/api/v1/admin/member/levels', route => route.fulfill({
      json: { code: 200, data: [renamedLevel] },
    }))
    await use(page)
  },
})

const scenarios = [
  {
    name: '会员等级',
    path: '/member/profiles',
    endpoint: '/api/v1/admin/member/profiles',
    select: '.toolbar-right .el-select',
    option: renamedLevel.name,
    parameter: 'levelCode',
    value: 'GOLD',
    oldRow: { userId: 'member-old' },
    currentRow: { userId: 'member-gold', level: renamedLevel },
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
  mockTest(`${scenario.name}筛选及翻页失败时隐藏旧结果，重试保留查询条件和页码`, async ({ page }) => {
    const queries: Record<string, string>[] = []
    const userId = '9007199254740993'
    await page.route(`**${scenario.endpoint}?*`, route => {
      const params = Object.fromEntries(new URL(route.request().url()).searchParams)
      if (!params[scenario.parameter]) {
        return route.fulfill({ json: { code: 200, data: { records: [scenario.oldRow], total: 62 } } })
      }
      queries.push(params)
      if (queries.length === 1) return route.fulfill({ status: 503, json: { message: '查询服务暂不可用' } })
      if (queries.length === 3) return route.fulfill({ json: { code: 500, message: '第二页加载失败' } })
      const records = params.page === '1' ? [scenario.currentRow] : []
      return route.fulfill({ json: { code: 200, data: { records, total: 23 } } })
    })

    await page.goto(scenario.path)
    const total = page.locator('.el-pagination__total')
    await expect(total).toContainText('62')
    if (scenario.parameter === 'sourceType') {
      await page.getByPlaceholder('用户ID', { exact: true }).fill(userId)
    }
    await page.locator(scenario.select).click()
    await page.getByRole('option', { name: scenario.option, exact: true }).click()
    const error = page.getByRole('alert')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(error).toHaveText('查询服务暂不可用')
    await expect(page.getByText(scenario.oldText, { exact: true })).toBeHidden()
    await expect(total).toBeHidden()
    await retry.click()
    await expect(page.getByText(scenario.currentText, { exact: true })).toBeVisible()
    await expect(total).toContainText('23')

    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(error).toHaveText('第二页加载失败')
    await expect(page.getByText(scenario.currentText, { exact: true })).toBeHidden()
    await expect(total).toBeHidden()
    await retry.click()
    await expect(page.locator('.el-pager .is-active')).toHaveText('2')
    await expect(error).toBeHidden()
    await expect(page.getByText('暂无数据', { exact: true })).toBeVisible()
    expect(queries).toEqual(['1', '1', '2', '2'].map(page => ({
      page, size: '20', [scenario.parameter]: scenario.value,
      ...(scenario.parameter === 'sourceType' ? { userId } : {}),
    })))
  })

  mockTest(`${scenario.name}筛选保留最新记录与总数`, async ({ page }) => {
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

mockTest('会员等级选项加载失败不影响列表，重试显示改名后的等级', async ({ page }) => {
  await page.route('**/api/v1/admin/member/levels', route => route.fulfill({
    json: { code: 503, message: '会员等级暂不可用' },
  }), { times: 1 })
  await page.route('**/api/v1/admin/member/profiles?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ userId: '101', level: renamedLevel }], total: 1 } },
  }))
  await page.goto('/member/profiles')
  await expect(page.getByRole('cell', { name: renamedLevel.name })).toBeVisible()
  await expect(page.getByRole('alert')).toHaveText('会员等级暂不可用')
  await page.getByRole('button', { name: '重试加载等级' }).click()
  await page.locator('.toolbar-right .el-select').click()
  await expect(page.getByRole('option')).toHaveText([renamedLevel.name])
})

mockTest('会员成长进度仅在下一级门槛为有效正数时显示', async ({ page }) => {
  const records = ['0', 0, '-10', '无效', 'Infinity', '100'].map((nextLevelGrowth, index) => ({
    userId: String(101 + index), growthValue: '25', nextLevelGrowth,
  }))
  await page.route('**/api/v1/admin/member/profiles?*', route => route.fulfill({
    json: { code: 200, data: { records, total: records.length } },
  }))
  await page.goto('/member/profiles')
  await expect(page.getByRole('cell', { name: '101', exact: true })).toBeVisible()
  await expect(page.getByRole('progressbar')).toHaveCount(1)
  await expect(page.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '25')
  await expect(page.getByText(/^\s*\/ /)).toHaveText(['/ 100'])
})

mockTest.describe('会员等级管理', () => {
  const levelsUrl = '**/api/v1/admin/member/levels'
  const level = {
    id: '9007199254740995', name: '金卡会员', levelCode: 'GOLD', sortOrder: 3,
    growthThreshold: '9007199254740993', pointsMultiplier: 1.5, birthdayGiftPoints: 20,
    discountRate: 0.9, freeShipping: 1, prioritySupport: 0, earlyAccess: 0,
  }

  mockTest('会员等级列表加载失败时可重试，查询成功后显示空结果', async ({ page }) => {
    let attempts = 0
    await page.route(levelsUrl, route => {
      if (++attempts === 1) return route.fulfill({ status: 503, json: { message: '会员等级接口暂不可用' } })
      if (attempts === 2) return route.fulfill({ json: { code: 500, message: '无法读取会员等级' } })
      return route.fulfill({ json: { code: 200, data: [] } })
    })

    await page.goto('/member/levels')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    const empty = page.getByText('暂无会员等级', { exact: true })
    for (const reason of ['会员等级接口暂不可用', '无法读取会员等级']) {
      await expect(page.getByRole('alert')).toHaveText(reason)
      await expect(empty).toHaveCount(0)
      await retry.click()
    }
    await expect(empty).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
  })

  mockTest('仅编辑名称时保留 Long 精度，HTTP 和业务保存失败后可重试原草稿', async ({ page }) => {
    const submissions: unknown[] = []
    const updatedName = '金卡会员（新名称）'
    await page.route(levelsUrl, route => route.fulfill({ json: { code: 200, data: [
      { ...level, name: submissions.length === 3 ? updatedName : level.name },
    ] } }))
    await page.route(`${levelsUrl}/${level.id}`, route => {
      submissions.push(route.request().postDataJSON())
      if (submissions.length === 1) return route.fulfill({ status: 503, json: { message: '保存接口暂不可用' } })
      if (submissions.length === 2) return route.fulfill({ json: { code: 500, message: '无法保存会员等级' } })
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/member/levels')
    await page.getByRole('button', { name: '编辑', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '编辑等级' })
    const name = dialog.getByRole('textbox', { name: '等级名称' })
    const threshold = dialog.getByRole('textbox', { name: '成长值门槛' })
    const save = dialog.getByRole('button', { name: '保存', exact: true })
    await expect(threshold).toHaveValue(level.growthThreshold)
    await name.fill(updatedName)
    for (const reason of ['保存接口暂不可用', '无法保存会员等级']) {
      await save.click()
      await expect(page.getByText(reason, { exact: true })).toBeVisible()
      await expect(name).toHaveValue(updatedName)
      await expect(threshold).toHaveValue(level.growthThreshold)
    }
    await save.click()
    await expect(dialog).toBeHidden()
    await expect(page.getByText(updatedName, { exact: true })).toBeVisible()
    expect(submissions).toHaveLength(3)
    for (const submission of submissions) {
      expect(submission).toMatchObject({ name: updatedName, growthThreshold: level.growthThreshold })
    }
  })

  mockTest('会员等级保存期间禁止关闭、切换草稿和重复提交', async ({ page }) => {
    const other = { ...level, id: '2', name: '银卡会员', levelCode: 'SILVER' }
    await page.route(levelsUrl, route => route.fulfill({ json: { code: 200, data: [level, other] } }))
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    const submissions: string[] = []
    await page.route(`${levelsUrl}/${level.id}`, async route => {
      submissions.push(route.request().postDataJSON().name)
      await pending
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/member/levels')
    const edit = page.getByRole('button', { name: '编辑', exact: true })
    await edit.first().click()
    const dialog = page.getByRole('dialog', { name: '编辑等级' })
    const name = dialog.getByRole('textbox', { name: '等级名称' })
    const save = dialog.getByRole('button', { name: '保存', exact: true })
    await name.fill('金卡会员升级')
    try {
      await save.evaluate((button: HTMLButtonElement) => {
        button.click()
        button.click()
      })
      await expect(save).toBeDisabled()
      await expect(name).toBeDisabled()
      await expect(dialog.getByRole('switch').first()).toBeDisabled()
      await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
      await expect(dialog.locator('.el-dialog__headerbtn')).toBeHidden()
      await page.keyboard.press('Escape')
      await page.mouse.click(5, 5)
      await edit.last().dispatchEvent('click')
      await expect(dialog).toBeVisible()
      await expect(name).toHaveValue('金卡会员升级')
      await expect.poll(() => submissions.length).toBe(1)
    } finally {
      release()
    }
    await expect(page.getByText('保存成功', { exact: true })).toBeVisible()
    await expect(dialog).toBeHidden()
    expect(submissions).toEqual(['金卡会员升级'])
    await edit.last().click()
    await expect(name).toHaveValue(other.name)
    await expect(name).toBeEnabled()
  })

  mockTest('成长值门槛只接受 Long 范围内的非负十进制整数', async ({ page }) => {
    const thresholds: unknown[] = []
    await page.route(levelsUrl, route => route.fulfill({ json: { code: 200, data: [level] } }))
    await page.route(`${levelsUrl}/${level.id}`, route => {
      thresholds.push(route.request().postDataJSON().growthThreshold)
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/member/levels')
    const edit = page.getByRole('button', { name: '编辑', exact: true })
    await edit.click()
    const dialog = page.getByRole('dialog', { name: '编辑等级' })
    const threshold = dialog.getByRole('textbox', { name: '成长值门槛' })
    const save = dialog.getByRole('button', { name: '保存', exact: true })
    for (const invalid of ['', '-1', '1.5', '1e3', '9223372036854775808']) {
      await threshold.fill(invalid)
      await save.click()
      await expect(dialog.getByText('成长值门槛须为 0 到 9223372036854775807 的整数')).toBeVisible()
    }
    expect(thresholds).toEqual([])

    await threshold.fill('9223372036854775807')
    await save.click()
    await expect(dialog).toBeHidden()
    await edit.click()
    await threshold.fill('0')
    await save.click()
    await expect(dialog).toBeHidden()
    expect(thresholds).toEqual(['9223372036854775807', '0'])
  })
})

mockTest.describe('手动发放积分', () => {
  const transactionsUrl = '**/api/v1/admin/member/points/transactions?*'
  const grantUrl = '**/api/v1/admin/member/points/grant'

  mockTest('在发放请求前检查必填项、用户ID、积分数量和来源标识长度', async ({ page }) => {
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

    const userId = dialog.getByPlaceholder('请输入用户ID')
    await userId.fill('9007199254740993')
    const source = dialog.getByPlaceholder('如活动ID')
    await source.fill('   ')
    await submit.click()
    await expect(error).toContainText('请填写用户ID、积分数量和来源标识')

    await source.fill('活动ID')
    for (const invalidId of ['0', '-1', '1.5', '1e3', '9223372036854775808']) {
      await userId.fill(invalidId)
      await submit.click()
      await expect(error).toContainText('请输入有效的用户ID')
      await expect(userId).toHaveValue(invalidId)
      await expect(source).toHaveValue('活动ID')
    }
    await userId.fill('9007199254740993')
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

  mockTest('重复来源返回成功时提示核对流水，刷新后仍只显示原有的倍率积分', async ({ page }) => {
    const draft = { userId: '9007199254740993', amount: 10, sourceId: '春季活动', remark: '' }
    const record = { id: '原有流水', direction: 'EARN', sourceType: 'CAMPAIGN', sourceId: draft.sourceId, amount: 15 }
    const submissions: unknown[] = []
    let reads = 0
    await page.route(transactionsUrl, route => {
      reads++
      return route.fulfill({ json: { code: 200, data: { records: [record], total: 1 } } })
    })
    await page.route(grantUrl, route => {
      submissions.push(route.request().postDataJSON())
      return route.fulfill({ json: { code: 200 } })
    })
    await page.goto('/member/points')
    const row = page.getByRole('row').filter({ hasText: record.sourceId })
    await expect(row).toContainText('+15')
    await page.getByRole('button', { name: '手动发放积分' }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText('同一用户使用相同来源标识只发放一次')
    await expect(dialog).toContainText('会员积分倍率')
    await dialog.getByPlaceholder('请输入用户ID').fill(draft.userId)
    await dialog.getByPlaceholder('如活动ID').fill(draft.sourceId)
    await dialog.getByRole('button', { name: '确认发放' }).click()
    await expect(page.getByText('发放请求已处理，请在积分流水中核对实际到账积分')).toBeVisible()
    await expect(page.getByText('发放成功')).toHaveCount(0)
    await expect(dialog).toBeHidden()
    await expect.poll(() => reads).toBe(2)
    await expect(row).toHaveCount(1)
    await expect(row).toContainText('+15')
    expect(submissions).toEqual([draft])
  })

  mockTest('HTTP 和业务失败保留发放草稿，成功后按原用户 ID 提交并刷新积分流水', async ({ page }) => {
    const draft = { userId: '9223372036854775807', amount: 15, sourceId: 'a'.repeat(64), remark: '活动赠送' }
    const rawUserId = `  ${draft.userId}  `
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
    await userId.fill(rawUserId)
    await amount.fill(String(draft.amount))
    await source.fill(draft.sourceId)
    await remark.fill(draft.remark)

    const submit = dialog.getByRole('button', { name: '确认发放' })
    for (const reason of ['积分发放请求校验失败', '积分服务暂不可用']) {
      await submit.click()
      await expect(dialog.getByRole('alert')).toContainText(reason)
      await expect(userId).toHaveValue(rawUserId)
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

test('会员等级读取失败后重试恢复真实网关列表', { tag: ['@live', '@live-admin-member-levels'] }, async ({ page }) => {
  await signInAdmin(page)
  const levelsUrl = '**/api/v1/admin/member/levels'
  const failure = '会员等级接口暂不可用'
  await page.route(levelsUrl, route => route.fulfill({ status: 503, json: { message: failure } }), { times: 1 })

  await page.goto('/member/levels')
  const error = page.getByRole('alert')
  const retry = page.getByRole('button', { name: '重试', exact: true })
  const editButtons = page.getByRole('button', { name: '编辑', exact: true })
  await expect(error).toHaveText(failure)
  await expect(editButtons).toHaveCount(0)
  await expect(page.getByText('暂无会员等级', { exact: true })).toHaveCount(0)

  const response = page.waitForResponse(levelsUrl)
  await retry.click()
  const levels = await gatewayData<{ name: string; levelCode: string }[]>(await response)
  expect(levels.length).toBeGreaterThan(0)
  await expect(error).toHaveCount(0)
  await expect(retry).toHaveCount(0)
  await expect(editButtons).toHaveCount(levels.length)
  for (const level of levels) {
    const row = page.getByRole('row').filter({ has: page.getByRole('cell', { name: level.levelCode, exact: true }) })
    await expect(row.getByRole('cell', { name: level.name, exact: true })).toBeVisible()
  }
})
