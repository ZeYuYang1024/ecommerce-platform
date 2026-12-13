import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

const platformBrandList = /\/api\/v1\/admin\/brands(?:\?.*)?$/

test.beforeEach(async ({ page }) => {
  await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
})

test('merchant brand page should use merchant brand endpoint and show merchant empty state', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  let merchantEndpointHit = false
  let platformEndpointHit = false

  await page.route('**/api/v1/admin/merchant/brands*', async (route) => {
    merchantEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.route('**/api/v1/admin/brands*', async (route) => {
    platformEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
    })
  })

  await page.goto('/merchant/brands')

  await expect.poll(() => merchantEndpointHit).toBeTruthy()
  expect(platformEndpointHit).toBeFalsy()
  await expect(page.getByRole('button', { name: '申请品牌' })).toBeVisible()
  await expect(page.getByText('暂无自有品牌，可先申请品牌')).toBeVisible()
})

test('平台可以审核商家待审品牌', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let approved = false
  await page.route('**/api/v1/admin/brands?*', route => route.fulfill({
    json: { code: 200, data: { total: 1, records: [{
      id: '71', name: '待审测试品牌', sourceType: 'merchant', auditStatus: approved ? 'approved' : 'pending'
    }] } }
  }))
  await page.route('**/api/v1/admin/brands/71/audit?*', route => {
    approved = new URL(route.request().url()).searchParams.get('status') === 'approved'
    return route.fulfill({ json: { code: 200 } })
  })
  await page.goto('/brands')
  const row = page.getByRole('row', { name: /待审测试品牌/ })
  await row.getByRole('button', { name: '通过', exact: true }).click()
  await expect(row.getByText('已通过', { exact: true })).toBeVisible()
  await expect(row.getByRole('button', { name: '通过', exact: true })).toHaveCount(0)
})

for (const scenario of [
  {
    type: 'super_admin', path: '/brands', create: '新增品牌', submit: '保存', success: '保存成功',
    failure: { json: { code: 500, message: '查询失败' } },
  },
  {
    type: 'merchant', path: '/merchant/brands', create: '申请品牌', submit: '提交申请', success: '品牌申请已提交',
    failure: { status: 503, json: { message: '服务不可用' } },
  },
]) {
  test(`${scenario.type} 连续提交只发送一次品牌请求，失败保留草稿并允许重试`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', type)
    }, scenario.type)
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    const submissions: string[] = []
    await page.route(`**/api/v1/admin${scenario.path}*`, async route => {
      if (route.request().method() === 'GET') {
        return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
      }
      submissions.push(route.request().postDataJSON().name)
      if (submissions.length === 1) {
        await pending
        return route.fulfill(scenario.failure)
      }
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto(scenario.path)
    await page.getByRole('button', { name: scenario.create, exact: true }).click()
    const dialog = page.getByRole('dialog')
    const name = dialog.getByPlaceholder('品牌名称')
    const submit = dialog.getByRole('button', { name: scenario.submit, exact: true })
    await name.fill('保留品牌草稿')
    try {
      await submit.evaluate((button: HTMLButtonElement) => {
        button.click()
        button.click()
      })
      await expect(submit).toBeDisabled()
      await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()
      await page.keyboard.press('Escape')
      await expect(dialog).toBeVisible()
      await expect.poll(() => submissions.length).toBe(1)
    } finally {
      release()
    }
    await expect(page.getByText(scenario.failure.json.message, { exact: true })).toBeVisible()
    await expect(name).toHaveValue('保留品牌草稿')
    await expect(submit).toBeEnabled()
    await submit.click()
    await expect(dialog).toBeHidden()
    await expect(page.getByText(scenario.success, { exact: true })).toBeVisible()
    expect(submissions).toEqual(['保留品牌草稿', '保留品牌草稿'])
  })

  test(`${scenario.type} 保存成功后可单独重试失败的品牌列表请求`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', type)
    }, scenario.type)

    const requests: string[] = []
    const name = '新增测试品牌'
    await page.route(`**/api/v1/admin${scenario.path}*`, route => {
      const method = route.request().method()
      requests.push(method)
      if (method === 'POST') return route.fulfill({ json: { code: 200 } })
      if (requests.length === 3) return route.fulfill(scenario.failure)
      const records = requests.includes('POST') ? [{ id: '72', name, auditStatus: 'pending' }] : []
      return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
    })

    await page.goto(scenario.path)
    await expect(page.locator('.el-loading-mask')).toHaveCount(0)
    await page.getByRole('button', { name: scenario.create, exact: true }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('品牌名称').fill(name)
    await dialog.getByRole('button', { name: scenario.submit, exact: true }).click()

    await expect(dialog).toBeHidden()
    await expect(page.getByText(scenario.success, { exact: true })).toBeVisible()
    await expect(page.getByText('品牌列表加载失败', { exact: true })).toBeVisible()
    expect(requests).toEqual(['GET', 'POST', 'GET'])

    await page.getByRole('button', { name: '重试', exact: true }).click()
    await expect(page.getByText(name, { exact: true })).toBeVisible()
    await expect(page.getByText('品牌列表加载失败', { exact: true })).toBeHidden()
    expect(requests).toEqual(['GET', 'POST', 'GET', 'GET'])
  })

  test(`${scenario.type} 较早的品牌列表回包不会覆盖已加载的新一页`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', type)
    }, scenario.type)
    let releasePage!: () => void
    const delayed = new Promise<void>(resolve => { releasePage = resolve })
    const endpoint = `/api/v1/admin${scenario.path}`
    await page.route(url => url.pathname === endpoint, async route => {
      const pageNumber = new URL(route.request().url()).searchParams.get('page')
      if (pageNumber === '2') {
        await delayed
        if (scenario.type === 'super_admin') return route.fulfill(scenario.failure)
      }
      return route.fulfill({ json: { code: 200, data: {
        records: [{ id: pageNumber, name: `第 ${pageNumber} 页的品牌` }], total: 30,
      } } })
    })

    try {
      await page.goto(scenario.path)
      await expect(page.getByText('第 1 页的品牌', { exact: true })).toBeVisible()
      const pages = page.locator('.el-pager')
      const secondPage = (value: string) => {
        const url = new URL(value)
        return url.pathname === endpoint && url.searchParams.get('page') === '2'
      }
      const request = page.waitForRequest(request => secondPage(request.url()))
      await pages.getByText('2', { exact: true }).click()
      await request
      await pages.getByText('3', { exact: true }).click()
      await expect(page.getByText('第 3 页的品牌', { exact: true })).toBeVisible()

      const response = page.waitForResponse(response => secondPage(response.url()))
      releasePage()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(page.getByText('第 3 页的品牌', { exact: true })).toBeVisible()
      await expect(page.getByText('品牌列表加载失败', { exact: true })).toBeHidden()
    } finally {
      releasePage()
    }
  })
}

test('切换品牌路由后旧保存响应不会关闭新弹窗', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'super_admin')
  })
  let release!: () => void
  const pending = new Promise<void>(resolve => { release = resolve })
  await page.route(/\/api\/v1\/admin\/(merchant\/)?brands(\?.*)?$/, async route => {
    if (route.request().method() === 'POST') await pending
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  try {
    await page.goto('/merchant/brands')
    await expect(page.getByText('暂无自有品牌，可先申请品牌')).toBeVisible()
    await page.locator('a[href="/brands"]').click()
    await page.getByRole('button', { name: '新增品牌' }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('品牌名称').fill('平台品牌')
    const submitted = page.waitForRequest(req => req.method() === 'POST' && platformBrandList.test(req.url()))
    await dialog.getByRole('button', { name: '保存' }).click()
    const request = await submitted
    await page.goBack()
    await expect(dialog).toBeHidden()
    await page.getByRole('button', { name: '申请品牌' }).click()
    const name = dialog.getByPlaceholder('品牌名称')
    await name.fill('新申请')

    const response = page.waitForResponse(res => res.request() === request)
    release()
    await (await response).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(name).toHaveValue('新申请')
    await expect(dialog.getByRole('button', { name: '提交申请' })).toBeEnabled()
    await expect(page.getByText('保存成功')).toBeHidden()
  } finally {
    release()
  }
})

test('品牌列表业务错误后重试能从真实网关加载列表 @live', async ({ page }) => {
  await signInAdmin(page)
  await page.route(platformBrandList, route => route.fulfill({ json: { code: 500, message: '查询失败' } }), { times: 1 })
  await page.goto('/brands')
  await expect(page.getByText('品牌列表加载失败', { exact: true })).toBeVisible()

  const response = page.waitForResponse(platformBrandList)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(listing.request().method()).toBe('GET')
  const data = await gatewayData<{ total: string; records: { name: string }[] }>(listing)
  await expect(page.getByText('品牌列表加载失败', { exact: true })).toBeHidden()
  await expect(page.locator('.brand-name')).toHaveText(data.records.map(brand => brand.name))
  await expect(page.locator('.el-pagination__total')).toContainText(data.total)
})
