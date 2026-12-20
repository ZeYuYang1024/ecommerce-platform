import { test, expect } from '@playwright/test'
import type { Route } from '@playwright/test'
import type { App } from 'vue'

const MOCK_MERCHANTS = [
  { id: 1, name: '测试店铺A', contactName: '张三', contactPhone: '13800138000', status: 0, statusText: '待审核', createdAt: '2026-05-01T10:00:00' },
  { id: 2, name: '测试店铺B', contactName: '李四', contactPhone: '13900139000', status: 1, statusText: '已通过', createdAt: '2026-05-02T10:00:00' },
  { id: 3, name: '测试店铺C', contactName: '王五', contactPhone: '13700137000', status: 2, statusText: '已驳回', reason: '资质不全', createdAt: '2026-04-15T08:30:00' },
]

const merchantListUrl = '**/api/v1/admin/merchants?*'

function listQuery(url: string) {
  return Object.fromEntries(new URL(url).searchParams)
}

function fulfillList(route: Route, records: typeof MOCK_MERCHANTS, total = records.length) {
  return route.fulfill({ json: { code: 200, data: { records, total } } })
}

test.beforeEach(async ({ page }) => {
  await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
})

test.describe('Merchant List', () => {
  let accountRequests: unknown[]

  test.beforeEach(async ({ page }) => {
    accountRequests = []
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
    })

    await page.route('**/api/v1/admin/merchants*', async (route, req) => {
      const url = new URL(req.url())
      const status = url.searchParams.get('status')
      let filtered = [...MOCK_MERCHANTS]
      if (status !== null && status !== '') {
        filtered = filtered.filter(m => m.status === Number(status))
      }
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { records: filtered, total: filtered.length, current: 1, size: 10 }
        })
      })
    })

    await page.route('**/api/v1/admin/merchants/*/audit', route => {
      const status = route.request().postDataJSON().action
      return route.fulfill({ json: { code: 200, data: { ...MOCK_MERCHANTS[0], status } } })
    })

    await page.route('**/api/v1/admin/merchant-account', route => {
      accountRequests.push(route.request().postDataJSON())
      return route.fulfill({ json: { code: 200, data: { username: 'm_1', created: false } } })
    })

    await page.route('**/api/v1/admin/merchants/*', async (route) => {
      if (route.request().method() === 'GET') {
        const id = route.request().url().split('/').pop()
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_MERCHANTS.find(m => m.id === Number(id)) || MOCK_MERCHANTS[0] })
        })
      } else {
        await route.continue()
      }
    })

    await page.goto('/merchants')
    await expect(page.getByRole('row', { name: /测试店铺A/ })).toBeVisible()
  })

  // P0 核心场景 / P0 core scenarios
  test('P0: merchant list loads with data', async ({ page }) => {
    await expect(page.locator('.el-table__body tr')).not.toHaveCount(0)
  })

  test('P0: status filter works', async ({ page }) => {
    await page.click('.el-select')
    await page.locator('.el-select-dropdown__item:has-text("待审核")').click()
    await page.waitForTimeout(300)
    const rows = page.locator('.el-table__body tr')
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('测试店铺A')
  })

  test('P0: audit dialog opens', async ({ page }) => {
    await page.locator('button:has-text("审核")').first().click()
    await expect(page.locator('.el-dialog')).toBeVisible()
    await expect(page.locator('.el-dialog')).toContainText('测试店铺A')
  })

  test('P0: approve merchant', async ({ page }) => {
    await page.locator('button:has-text("审核")').first().click()
    const refresh = page.waitForRequest(merchantListUrl)
    await page.locator('.el-dialog button:has-text("通过")').click()
    await expect(page.getByRole('dialog', { name: '商家审核' })).toBeHidden()
    expect((await refresh).headers().authorization).toBe('Bearer mock-token')
    expect(accountRequests).toEqual([{ merchantId: '1' }])
  })

  test('P0: reject merchant', async ({ page }) => {
    await page.locator('button:has-text("审核")').first().click()
    const dialog = page.getByRole('dialog', { name: '商家审核' })
    const reject = dialog.getByRole('button', { name: '驳回' })
    await reject.click()
    await expect(page.getByText('请填写驳回原因')).toBeVisible()
    await expect(dialog).toBeVisible()
    await dialog.getByPlaceholder('驳回时请填写原因').fill('申请资料不全')
    const auditRequest = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/audit'))
    const refresh = page.waitForRequest(merchantListUrl)
    await reject.click()
    expect((await auditRequest).postDataJSON()).toEqual({ action: 2, comment: '申请资料不全' })
    await expect(dialog).not.toBeVisible()
    expect((await refresh).headers().authorization).toBe('Bearer mock-token')
    expect(accountRequests).toEqual([])
  })

  for (const [action, label] of [[1, '通过'], [2, '驳回']] as const) {
    test(`${label}请求期间切换账号，不用新身份开户或刷新列表`, async ({ page }) => {
      let refreshes = 0
      await page.route(merchantListUrl, route => {
        refreshes++
        return route.fallback()
      })
      await page.route('**/api/v1/admin/merchants/1/audit', async route => {
        expect(route.request().headers().authorization).toBe('Bearer mock-token')
        expect(route.request().postDataJSON().action).toBe(action)
        await page.evaluate(() => localStorage.setItem('token', 'other-admin'))
        return route.fulfill({ json: { code: 200, data: { ...MOCK_MERCHANTS[0], status: action } } })
      })
      await page.getByRole('button', { name: '审核', exact: true }).click()
      const dialog = page.getByRole('dialog', { name: '商家审核' })
      if (action === 2) await dialog.getByRole('textbox').fill('申请资料不全')
      await dialog.getByRole('button', { name: label, exact: true }).click()
      await expect(dialog).toBeHidden()
      await expect(page.getByText(/登录身份已变更.*审核结果/)).toBeVisible()
      if (action === 1) await expect(page.getByText(/审核已通过.*账号/)).toBeVisible()
      expect(accountRequests).toEqual([])
      expect(refreshes).toBe(0)
    })
  }

  test('审核弹窗打开后切换账号，阻止提交原账号的审核', async ({ page }) => {
    let audits = 0
    await page.route('**/api/v1/admin/merchants/1/audit', route => {
      audits++
      return route.fallback()
    })
    await page.getByRole('button', { name: '审核', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '商家审核' })
    await expect(dialog).toBeVisible()
    await page.evaluate(() => localStorage.setItem('token', 'other-admin'))
    await dialog.getByRole('button', { name: '通过', exact: true }).click()
    await expect(page.getByText(/登录身份已变更/)).toBeVisible()
    expect(audits).toBe(0)
    expect(accountRequests).toEqual([])
  })

  for (const beforeOpen of [true, false]) {
    test(`关停弹窗打开${beforeOpen ? '前' : '后'}切换账号，禁止以新身份关停原列表的商家`, async ({ page }) => {
      let writes = 0
      await page.route('**/api/v1/admin/merchants/*/audit', route => {
        writes++
        return route.fallback()
      })
      const open = page.getByRole('button', { name: '关停', exact: true })
      await expect(open).toBeVisible()
      const switchAccount = () => page.evaluate(() => localStorage.setItem('token', 'other-admin'))
      if (beforeOpen) await switchAccount()
      await open.click()
      const dialog = page.getByRole('dialog', { name: '关停商家' })
      await dialog.getByRole('textbox').fill('暂停经营')
      if (!beforeOpen) await switchAccount()
      await dialog.getByRole('button', { name: '确认关停' }).click()
      await expect(page.getByText(/登录身份已变更/)).toBeVisible()
      await expect(dialog.getByRole('textbox')).toHaveValue('暂停经营')
      expect(writes).toBe(0)
      expect(accountRequests).toEqual([])
    })
  }

  test('关停请求发出后切换账号，旧响应不触发新账号的列表刷新', async ({ page }) => {
    await page.getByRole('button', { name: '关停', exact: true }).click()
    let refreshes = 0
    await page.route(merchantListUrl, route => {
      refreshes++
      return route.fallback()
    })
    await page.route('**/api/v1/admin/merchants/2/audit', async route => {
      expect(route.request().headers().authorization).toBe('Bearer mock-token')
      await page.evaluate(() => localStorage.setItem('token', 'other-admin'))
      return route.fulfill({ json: { code: 200 } })
    })
    const dialog = page.getByRole('dialog', { name: '关停商家' })
    await dialog.getByRole('button', { name: '确认关停' }).click()
    await expect(page.getByText(/登录身份已变更.*关停结果/)).toBeVisible()
    await expect(dialog).toBeHidden()
    expect(refreshes).toBe(0)
    expect(accountRequests).toEqual([])
  })

  for (const scenario of [
    { button: '通过审核', result: '成功', data: { ...MOCK_MERCHANTS[0], status: 1, statusText: '已通过' } },
    { button: '通过审核', result: '缺少商家信息', data: null },
    { button: '驳回', result: '成功', data: { ...MOCK_MERCHANTS[0], status: 2, statusText: '已驳回' } },
    { button: '驳回', result: '失败', error: '旧账号审核失败' },
  ]) {
    test(`详情页点击${scenario.button}后切换账号，忽略旧回执（${scenario.result}）且不刷新详情`, async ({ page }) => {
      await page.getByRole('row', { name: /测试店铺A/ }).getByRole('button', { name: '查看' }).click()
      const comment = page.getByPlaceholder('审核意见（驳回时必填）')
      await comment.fill('审核备注')
      let refreshes = 0
      await page.route('**/api/v1/admin/merchants/1', route => {
        refreshes++
        return route.fallback()
      })
      await page.route('**/api/v1/admin/merchants/1/audit', async route => {
        expect(route.request().headers().authorization).toBe('Bearer mock-token')
        await page.evaluate(() => localStorage.setItem('token', 'other-admin'))
        return route.fulfill({ json: scenario.error
          ? { code: 500, message: scenario.error }
          : { code: 200, data: scenario.data } })
      })
      await page.getByRole('button', { name: scenario.button, exact: true }).click()
      await expect(page.getByText(/登录身份已变更.*审核结果/)).toBeVisible()
      await expect(page.getByText('旧账号审核失败')).toHaveCount(0)
      await expect(page.getByText('待审核', { exact: true })).toBeVisible()
      await expect(comment).toBeEnabled()
      await expect(comment).toHaveValue('审核备注')
      expect(refreshes).toBe(0)
      expect(accountRequests).toEqual([])
    })
  }

  test('详情驳回忽略其他商家的回执，重试后展示本商家审核结果', async ({ page }) => {
    await page.getByRole('row', { name: /测试店铺A/ }).getByRole('button', { name: '查看' }).click()
    let attempts = 0
    await page.route('**/api/v1/admin/merchants/1/audit', route => {
      const data = ++attempts === 1 ? MOCK_MERCHANTS[2]
        : { ...MOCK_MERCHANTS[0], status: 2, statusText: '已驳回', reason: '资质不全' }
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.getByPlaceholder('审核意见（驳回时必填）').fill('资质不全')
    const reject = page.getByRole('button', { name: '驳回', exact: true })
    await reject.click()
    await expect(page.getByText(/商家信息不匹配/)).toBeVisible()
    await expect(page.getByRole('heading', { name: '测试店铺A' })).toBeVisible()
    await reject.click()
    await expect(page.getByText('已驳回', { exact: true })).toBeVisible()
    await expect(page.getByText('资质不全', { exact: true })).toBeVisible()
    await expect(reject).toBeHidden()
    expect(accountRequests).toEqual([])
  })

  test('审核返回其他商家时不开通账号', async ({ page }) => {
    await page.route('**/api/v1/admin/merchants/1/audit', route =>
      route.fulfill({ json: { code: 200, data: MOCK_MERCHANTS[1] } }))
    await page.getByRole('button', { name: '审核', exact: true }).click()
    await page.getByRole('dialog').getByRole('button', { name: '通过', exact: true }).click()
    await expect(page.getByText(/商家信息不匹配/)).toBeVisible()
    expect(accountRequests).toEqual([])
  })

  test('并发开户返回 HTTP 500 时只重试一次开户，不重复审核', async ({ page }) => {
    let audits = 0
    await page.route('**/api/v1/admin/merchants/1/audit', route => {
      audits++
      return route.fallback()
    })
    await page.route('**/api/v1/admin/merchant-account', route => {
      accountRequests.push(route.request().postDataJSON())
      if (accountRequests.length === 1) return route.fulfill({ status: 500 })
      return route.fulfill({ json: { code: 200, data: { username: 'm_1', created: false } } })
    })
    await page.getByRole('button', { name: '审核', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '商家审核' })
    await dialog.getByRole('button', { name: '通过', exact: true }).click()
    await expect(dialog).toBeHidden()
    expect(audits).toBe(1)
    expect(accountRequests).toEqual([{ merchantId: '1' }, { merchantId: '1' }])
    await expect(page.getByText(/审核已通过.*账号/)).toHaveCount(0)
  })

  // P1 主要交互 / P1 main interactions
  test('P1: "查看" navigates to detail', async ({ page }) => {
    await page.locator('button:has-text("查看")').first().click()
    await page.waitForURL('**/merchants/*')
  })

  test('P1: ban merchant shows confirm', async ({ page }) => {
    // 先切到已通过标签 / switch to approved tab first
    await page.click('.el-select')
    await page.locator('.el-select-dropdown__item:has-text("已通过")').click()
    await page.waitForTimeout(300)
    await page.locator('button:has-text("关停")').first().click()
    await expect(page.locator('.el-dialog')).toBeVisible()
    await expect(page.locator('.el-dialog')).toContainText('关停')
  })

  test('P1: cancel audit dialog', async ({ page }) => {
    await page.locator('button:has-text("审核")').first().click()
    await page.locator('.el-dialog button:has-text("取消")').click()
    await page.waitForTimeout(300)
    await expect(page.locator('.el-dialog')).not.toBeVisible({ timeout: 3000 })
  })

  // P2 边界场景 / P2 edge scenarios
  test('P2: status tags show correct colors', async ({ page }) => {
    await expect(page.locator('.el-tag--warning').first()).toBeVisible()
  })

  test('P2: approved merchant shows no audit button', async ({ page }) => {
    await page.click('.el-select')
    await page.locator('.el-select-dropdown__item:has-text("已通过")').click()
    await page.waitForTimeout(300)
    await expect(page.locator('button:has-text("审核")')).toHaveCount(0)
  })
})

test('详情审核通过后按原始商家 ID 开通账号，开通失败仍保留审核结果', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const id = '2132242464185126913'
  const merchant = { ...MOCK_MERCHANTS[0], id }
  const path = `**/api/v1/admin/merchants/${id}`
  const calls: unknown[] = []
  await page.route(path, route => route.fulfill({ json: { code: 200, data: merchant } }))
  await page.route(`${path}/audit`, route => {
    calls.push('audit')
    return route.fulfill({ json: { code: 200, data: { ...merchant, status: 1, statusText: '已通过' } } })
  })
  await page.route('**/api/v1/admin/merchant-account', route => {
    calls.push(route.request().postDataJSON())
    return route.fulfill({ json: { code: 500, message: '账号服务暂不可用' } })
  })
  await page.goto(`/merchants/${id}`)
  const approve = page.getByRole('button', { name: '通过审核' })
  await approve.click()
  await expect(page.getByText('已通过', { exact: true })).toBeVisible()
  await expect(approve).toBeHidden()
  expect(calls).toEqual(['audit', { merchantId: id }])
  await expect(page.getByText(/审核已通过.*账号/)).toBeVisible()
})

test('营业商家关停失败保留弹窗，成功才更新列表', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let closed = false
  let submits = 0
  await page.route('**/api/v1/admin/merchants?*', route => route.fulfill({
    json: { code: 200, data: { records: [{
      ...MOCK_MERCHANTS[1], status: closed ? 3 : 1, statusText: closed ? '已关停' : '已通过'
    }], total: 1 } }
  }))
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/admin/merchants/2/audit', async route => {
    expect(route.request().postDataJSON()).toEqual({ action: 3, comment: '暂停经营' })
    submits++
    await pending
    closed = submits > 1
    return route.fulfill({ json: closed ? { code: 200 } : { code: 60010007, message: '暂时无法关停' } })
  })
  await page.goto('/merchants')
  await page.getByRole('button', { name: '关停', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '关停商家' })
  const reason = dialog.getByRole('textbox')
  const confirm = dialog.getByRole('button', { name: '确认关停' })
  await reason.fill('暂停经营')
  try {
    await confirm.click()
    await expect.poll(() => submits).toBe(1)
    await expect(reason).toBeDisabled()
    await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
    await expect(dialog.locator('.el-dialog__headerbtn')).toBeHidden()
    await page.keyboard.press('Escape')
    await page.mouse.click(5, 5)
    await expect(dialog).toBeVisible()
  } finally {
    release()
  }
  await expect(page.getByText('暂时无法关停')).toBeVisible()
  await expect(reason).toHaveValue('暂停经营')
  await expect(reason).toBeEnabled()
  await confirm.click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole('row', { name: /测试店铺B/ }).getByText('已关停', { exact: true })).toBeVisible()
  expect(submits).toBe(2)
})

test('商家详情在 HTTP 和业务失败后可重试', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let requests = 0
  await page.route('**/api/v1/admin/merchants/1', route => {
    if (++requests === 1) return route.fulfill({ status: 503, json: { message: '商家详情暂不可用' } })
    if (requests === 2) return route.fulfill({ json: { code: 500, message: '查询商家详情失败' } })
    return route.fulfill({ json: { code: 200, data: MOCK_MERCHANTS[0] } })
  })

  await page.goto('/merchants/1')
  const error = page.getByRole('alert')
  const retry = error.getByRole('button', { name: '重新加载' })
  await expect(error).toContainText('商家详情暂不可用')
  await expect(page.getByRole('button', { name: '通过审核' })).toHaveCount(0)
  await retry.click()
  await expect(error).toContainText('查询商家详情失败')
  await retry.click()
  await expect(page.getByRole('heading', { name: '测试店铺A' })).toBeVisible()
  await expect(error).toHaveCount(0)
  expect(requests).toBe(3)
})

test('站内切换商家后只展示当前详情', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const previousUrl = '**/api/v1/admin/merchants/1'
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route(previousUrl, async route => {
    await pending
    return route.fulfill({ json: { code: 200, data: MOCK_MERCHANTS[0] } })
  })
  await page.route('**/api/v1/admin/merchants/2', route => route.fulfill({ json: { code: 200, data: MOCK_MERCHANTS[1] } }))

  try {
    const previousRequest = page.waitForRequest(previousUrl)
    await page.goto('/merchants/1')
    await previousRequest
    await page.evaluate(async () => {
      const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
      await root.__vue_app__.config.globalProperties.$router.push('/merchants/2')
    })
    const heading = page.getByRole('heading', { name: '测试店铺B' })
    await expect(heading).toBeVisible()

    const previousResponse = page.waitForResponse(previousUrl)
    release()
    await (await previousResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(heading).toBeVisible()
    await expect(page.getByRole('heading', { name: '测试店铺A' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '通过审核' })).toHaveCount(0)
  } finally {
    release()
  }
})

test.describe('商家列表筛选和加载', () => {
  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  })

  test('深链接和站内导航同步筛选与分页', async ({ page }) => {
    const queries: ReturnType<typeof listQuery>[] = []
    await page.route(merchantListUrl, route => {
      const query = listQuery(route.request().url())
      queries.push(query)
      const records = query.status === '0' ? [MOCK_MERCHANTS[0]] : MOCK_MERCHANTS
      return fulfillList(route, records, 65)
    })

    const deepLink = '/merchants?status=0&page=2&size=20'
    await page.goto(deepLink)
    await expect(page.locator('.el-pager .is-active')).toHaveText('2')
    await expect(page.locator('.toolbar .el-select')).toContainText('待审核')
    await expect(page.locator('.el-pagination__sizes')).toContainText('20')
    await expect(page.getByText('测试店铺B', { exact: true })).toBeHidden()

    await page.getByRole('link', { name: '商家列表' }).click()
    await expect(page.getByText('测试店铺B', { exact: true })).toBeVisible()
    await expect(page.locator('.el-pager .is-active')).toHaveText('1')
    await expect(page.locator('.el-pagination__sizes')).toContainText('10')

    await page.goBack()
    await expect(page).toHaveURL(deepLink)
    await expect(page.locator('.el-pager .is-active')).toHaveText('2')
    expect(queries).toEqual([
      { status: '0', page: '2', size: '20' },
      { page: '1', size: '10' },
      { status: '0', page: '2', size: '20' },
    ])
  })

  test('翻页、清除筛选和修改每页条数同步到 URL 和请求', async ({ page }) => {
    const queries: ReturnType<typeof listQuery>[] = []
    await page.route(merchantListUrl, route => {
      const query = listQuery(route.request().url())
      queries.push(query)
      const records = query.status === '0' ? [MOCK_MERCHANTS[0]] : MOCK_MERCHANTS
      return fulfillList(route, records, 65)
    })

    await page.goto('/merchants?status=0&page=2&size=20')
    await page.locator('.el-pager').getByText('3', { exact: true }).click()
    await expect(page).toHaveURL('/merchants?status=0&page=3&size=20')
    await expect(page.locator('.el-pager .is-active')).toHaveText('3')

    const status = page.locator('.toolbar .el-select')
    await status.hover()
    await status.locator('.el-select__clear').click()
    await expect(page).toHaveURL('/merchants?size=20')
    await expect(page.getByText('测试店铺B', { exact: true })).toBeVisible()
    await expect(page.locator('.el-pager .is-active')).toHaveText('1')

    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    await expect(page.locator('.el-pager .is-active')).toHaveText('2')
    await page.locator('.el-pagination__sizes .el-select').click()
    await page.getByRole('option', { name: /50/ }).click()
    await expect(page).toHaveURL('/merchants?size=50')
    await expect(page.locator('.el-pagination__sizes')).toContainText('50')
    await expect(page.locator('.el-pager .is-active')).toHaveText('1')
    expect(queries).toEqual([
      { status: '0', page: '2', size: '20' },
      { status: '0', page: '3', size: '20' },
      { page: '1', size: '20' },
      { page: '2', size: '20' },
      { page: '1', size: '50' },
    ])
  })

  test('筛选结果不足当前页时回到有效页，仍可修改每页条数', async ({ page }) => {
    const queries: ReturnType<typeof listQuery>[] = []
    await page.route(merchantListUrl, route => {
      const query = listQuery(route.request().url())
      queries.push(query)
      return fulfillList(route, query.page === '2' ? [] : [MOCK_MERCHANTS[0]], 1)
    })

    await page.goto('/merchants?status=0&page=2&size=20')
    await expect(page).toHaveURL('/merchants?status=0&size=20')
    await expect(page.getByText('测试店铺A', { exact: true })).toBeVisible()
    await page.locator('.el-pagination__sizes .el-select').click()
    await page.getByRole('option', { name: /50/ }).click()
    await expect(page).toHaveURL('/merchants?status=0&size=50')
    await expect(page.getByText('测试店铺A', { exact: true })).toBeVisible()
    expect(queries).toEqual([
      { status: '0', page: '2', size: '20' },
      { status: '0', page: '1', size: '20' },
      { status: '0', page: '1', size: '50' },
    ])
  })

  for (const pendingRespondsFirst of [true, false]) {
    test(`待审核请求${pendingRespondsFirst ? '先' : '后'}返回时只采纳已通过请求`, async ({ page }) => {
      let releasePending!: () => void
      let releaseApproved!: () => void
      const pending = new Promise<void>(resolve => { releasePending = resolve })
      const approved = new Promise<void>(resolve => { releaseApproved = resolve })
      const hasStatus = (url: string, status: string) =>
        new URL(url).pathname === '/api/v1/admin/merchants' && listQuery(url).status === status

      await page.route(merchantListUrl, async route => {
        const { status } = listQuery(route.request().url())
        if (status === '0') {
          await pending
          return fulfillList(route, [MOCK_MERCHANTS[0]])
        }
        if (status === '1') {
          await approved
          return fulfillList(route, [MOCK_MERCHANTS[1]])
        }
        return fulfillList(route, MOCK_MERCHANTS)
      })

      try {
        const pendingRequest = page.waitForRequest(request => hasStatus(request.url(), '0'))
        await page.goto('/merchants?status=0')
        await pendingRequest
        const approvedRequest = page.waitForRequest(request => hasStatus(request.url(), '1'))
        await page.locator('.toolbar .el-select').click()
        await page.getByRole('option', { name: '已通过', exact: true }).click()
        await approvedRequest

        const pendingResponse = page.waitForResponse(response => hasStatus(response.url(), '0'))
        if (pendingRespondsFirst) {
          releasePending()
        } else {
          releaseApproved()
          await expect(page.getByText('测试店铺B', { exact: true })).toBeVisible()
          releasePending()
        }
        await (await pendingResponse).finished()
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
        await expect(page.getByText('测试店铺A', { exact: true })).toBeHidden()

        if (pendingRespondsFirst) {
          await expect(page.locator('.el-loading-mask')).toBeVisible()
          releaseApproved()
        }
        await expect(page.getByText('测试店铺B', { exact: true })).toBeVisible()
        await expect(page.locator('.el-loading-mask')).toBeHidden()
      } finally {
        releasePending()
        releaseApproved()
      }
    })
  }

  test('HTTP 和业务失败清除旧结果，重试沿用当前筛选与分页', async ({ page }) => {
    const queries: ReturnType<typeof listQuery>[] = []
    await page.route(merchantListUrl, route => {
      const query = listQuery(route.request().url())
      queries.push(query)
      if (queries.length === 2) return route.fulfill({ status: 503, json: { message: '暂时不可用' } })
      if (queries.length === 3) return route.fulfill({ json: { code: 500, message: '查询商家失败' } })
      const record = query.page === '1' ? MOCK_MERCHANTS[0] : { ...MOCK_MERCHANTS[0], id: 4, name: '第二页店铺' }
      return fulfillList(route, [record], 45)
    })

    await page.goto('/merchants?status=0&size=20')
    await expect(page.getByText('测试店铺A', { exact: true })).toBeVisible()
    await page.locator('.el-pager').getByText('2', { exact: true }).click()
    const error = page.getByRole('alert').filter({ hasText: '商家列表加载失败' })
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(error).toBeVisible()
    await expect(page.getByText('测试店铺A', { exact: true })).toBeHidden()
    await expect(page).toHaveURL('/merchants?status=0&size=20&page=2')

    const businessFailure = page.waitForResponse(response => response.url().includes('/api/v1/admin/merchants?'))
    await retry.click()
    expect((await businessFailure).ok()).toBe(true)
    await expect(error).toBeVisible()
    await retry.click()
    await expect(page.getByText('第二页店铺', { exact: true })).toBeVisible()
    await expect(error).toBeHidden()
    await expect(page.locator('.el-pager .is-active')).toHaveText('2')
    expect(queries).toEqual([
      { status: '0', page: '1', size: '20' },
      { status: '0', page: '2', size: '20' },
      { status: '0', page: '2', size: '20' },
      { status: '0', page: '2', size: '20' },
    ])
  })
})
