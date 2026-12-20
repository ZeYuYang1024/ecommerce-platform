import { expect, test } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

test('快速重复点击保存只创建一张优惠券', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let submissions = 0
  await page.route(/\/api\/v1\/admin\/coupons(?:\?.*)?$/, route => {
    if (route.request().method() === 'POST') submissions++
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  await page.goto('/coupons')
  await page.getByRole('button', { name: '新建优惠券' }).click()
  const dialog = page.getByRole('dialog', { name: '新建优惠券' })
  await dialog.getByLabel('券名称').fill('单张测试券')
  await dialog.getByLabel('减免金额').fill('5')
  await dialog.getByLabel('减免金额').blur()
  await dialog.getByRole('button', { name: '保存' }).evaluate((button: HTMLButtonElement) => {
    button.click()
    button.click()
  })
  await expect(dialog).toBeHidden()
  expect(submissions).toBe(1)
})

for (const { label, path, type, initialStatus } of [
  { label: '平台', path: '/coupons', type: 'super_admin', initialStatus: 1 },
  { label: '商家', path: '/merchant/coupons', type: 'merchant', initialStatus: 0 },
]) {
  test.describe(`${label}优惠券`, () => {
    const endpoint = `/api/v1/admin${path}`
    const listUrl = (url: URL) => url.pathname === endpoint

    test.beforeEach(async ({ page }) => {
      await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
      await page.addInitScript(userType => {
        localStorage.setItem('token', 'mock-token')
        localStorage.setItem('type', userType)
      }, type)
    })

    test('新建时拦截无效减免金额、折扣率和非递增有效期，修正后可保存', async ({ page }) => {
      const writes: unknown[] = []
      await page.route(listUrl, route => {
        if (route.request().method() === 'POST') writes.push(route.request().postDataJSON())
        return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
      })
      await page.goto(path)
      await page.getByRole('button', { name: '新建优惠券' }).click()
      const dialog = page.getByRole('dialog', { name: '新建优惠券' })
      const save = dialog.getByRole('button', { name: '保存' })
      await dialog.getByLabel('券名称').fill('折扣测试券')
      await save.click()
      await expect(page.getByText('减免金额必须大于 0')).toBeVisible()
      await dialog.getByRole('combobox', { name: '类型' }).press('Enter')
      await page.getByRole('option', { name: '折扣' }).click()
      const rate = dialog.getByLabel('折扣率')
      for (const invalid of ['0', '1.01']) {
        await rate.fill(invalid)
        await save.click()
        await expect(page.getByText('折扣率必须大于 0 且不超过 1').last()).toBeVisible()
        await expect(dialog).toBeVisible()
      }
      await rate.fill('1')
      const dates = dialog.locator('.el-date-editor input')
      const startTime = '2030-01-01 12:00:00'
      const endTime = '2030-01-01 12:00:01'
      await dates.first().fill(startTime)
      await dates.first().press('Enter')
      for (const invalid of ['2030-01-01 11:59:59', startTime]) {
        await dates.last().fill(invalid)
        await dates.last().press('Enter')
        await save.click()
        await expect(page.getByText('结束时间必须晚于开始时间').last()).toBeVisible()
      }
      expect(writes).toEqual([])
      await dates.last().fill(endTime)
      await dates.last().press('Enter')
      await save.click()
      await expect(dialog).toBeHidden()
      expect(writes).toMatchObject([{ type: 'DISCOUNT', discountRate: 1, startTime, endTime }])
    })

    test('编辑时不能清空已设置的起止时间，修正后可保存，新建仍可不设有效期', async ({ page }) => {
      const coupon = {
        id: '71', name: '限时券', type: 'FLAT', discountAmount: 5,
        startTime: '2030-01-01 12:00:00', endTime: '2030-01-02 12:00:00',
      }
      const writes: unknown[] = []
      await page.route(url => listUrl(url) || url.pathname === `${endpoint}/71`, route => {
        const request = route.request()
        if (request.method() !== 'GET') writes.push({ method: request.method(), ...request.postDataJSON() })
        return route.fulfill({ json: { code: 200, data: { records: [coupon], total: 1 } } })
      })
      await page.goto(path)
      await page.getByRole('button', { name: '编辑' }).click()
      const dialog = page.getByRole('dialog', { name: /优惠券$/ })
      const save = dialog.getByRole('button', { name: '保存' })
      const dates = dialog.locator('.el-date-editor')
      await dialog.getByLabel('券名称').fill('改期限时券')
      const startTime = '2030-01-01 13:00:00'
      const endTime = '2030-01-02 13:00:00'
      for (const [editor, label, value] of [
        [dates.first(), '开始时间', startTime], [dates.last(), '结束时间', endTime],
      ] as const) {
        await editor.hover()
        await editor.locator('.clear-icon').click()
        await save.click()
        await expect(page.getByText(`已设置的${label}不能清空，请重新选择`)).toBeVisible()
        await expect(editor.locator('input')).toHaveValue('')
        expect(writes).toEqual([])
        await editor.locator('input').fill(value)
        await editor.locator('input').press('Enter')
      }
      await save.click()
      await expect(dialog).toBeHidden()
      await page.getByRole('button', { name: '新建优惠券' }).click()
      await dialog.getByLabel('券名称').fill('常用券')
      await dialog.getByLabel('减免金额').fill('2')
      await save.click()
      await expect(dialog).toBeHidden()
      expect(writes).toMatchObject([
        { method: 'PUT', id: coupon.id, name: '改期限时券', startTime, endTime },
        { method: 'POST', name: '常用券', startTime: '', endTime: '' },
      ])
    })

    test('列表按适用范围展示最低消费，保存仍使用原始金额和商家 ID', async ({ page }) => {
      const merchantId = '9223372036854775807'
      const records = [
        { id: '1', name: '限额折扣', type: 'DISCOUNT', merchantId, minAmount: 120.5, discountRate: 0.85 },
        { id: '2', name: '限额立减', type: 'FLAT', merchantId: type === 'merchant' ? merchantId : null, minAmount: '50.25', discountAmount: 5 },
        { id: '3', name: '零门槛券', type: 'FLAT', merchantId, minAmount: '0.00', discountAmount: 3 },
        { id: '4', name: '满减测试', type: 'FULL_REDUCTION', merchantId, minAmount: 100, discountAmount: 20 },
        { id: '5', name: '直接打折', type: 'DISCOUNT', merchantId, minAmount: null, discountRate: 0.9 },
      ]
      await page.route(listUrl, route => route.fulfill({ json: { code: 200, data: { records, total: records.length } } }))
      await page.route(`**${endpoint}/1`, route => route.fulfill({ json: { code: 200 } }))
      await page.goto(path)
      const row = (name: string) => page.getByRole('row').filter({ hasText: name })
      const discount = row('限额折扣')
      await expect(discount).toContainText('店铺券')
      await expect(discount).toContainText(merchantId)
      await expect(discount).toContainText('8.5折')
      await expect(discount).toContainText('本店商品满 120.5 元可用')
      await expect(row('限额立减')).toContainText(type === 'merchant' ? '店铺券' : '平台券')
      await expect(row('限额立减')).toContainText(type === 'merchant' ? '本店商品满 50.25 元可用' : '订单满 50.25 元可用')
      await expect(row('限额立减')).toContainText('立减 5 元')
      await expect(row('满减测试')).toContainText('本店商品满 100 元可用')
      await expect(row('满减测试')).toContainText('减 20 元')
      await expect(row('零门槛券')).toContainText('无门槛')
      await expect(row('直接打折')).toContainText('无门槛')

      await discount.getByRole('button', { name: '编辑' }).click()
      const update = page.waitForRequest(req => req.method() === 'PUT' && new URL(req.url()).pathname === `${endpoint}/1`)
      await page.getByRole('dialog').getByRole('button', { name: '保存' }).click()
      const payload = (await update).postDataJSON()
      expect(payload).toMatchObject(records[0])
      expect(payload).not.toHaveProperty('remainingCount')
    })

    test('另一标签页切换启停状态后，保存旧草稿只更新券资料', async ({ page, context }) => {
      const coupon = { id: '71', name: '原名称', type: 'FLAT', discountAmount: 5, status: initialStatus, remainingCount: 9, totalCount: 10 }
      const updates: unknown[] = []
      await context.route(listUrl, route => route.fulfill({ json: { code: 200, data: {
        records: [coupon], total: 1,
      } } }))
      await context.route(url => url.pathname === `${endpoint}/71/status`, route => {
        coupon.status = Number(new URL(route.request().url()).searchParams.get('status'))
        return route.fulfill({ json: { code: 200 } })
      })
      await context.route(`**${endpoint}/71`, route => {
        const payload = route.request().postDataJSON()
        updates.push(payload)
        Object.assign(coupon, payload)
        return route.fulfill({ json: { code: 200 } })
      })
      await page.goto(path)
      await page.getByRole('button', { name: '编辑' }).click()
      const dialog = page.getByRole('dialog')
      await dialog.getByLabel('券名称').fill('新名称')

      const other = await context.newPage()
      await other.goto(path)
      const action = initialStatus ? '禁用' : '启用'
      const nextAction = initialStatus ? '启用' : '禁用'
      await other.getByRole('button', { name: action }).click()
      await expect(other.getByRole('button', { name: nextAction })).toBeVisible()
      await other.close()

      await dialog.getByRole('button', { name: '保存' }).click()
      await expect(page.getByRole('cell', { name: '新名称' })).toBeVisible()
      expect(updates).toMatchObject([{ name: '新名称', totalCount: 10 }])
      expect(updates[0]).not.toHaveProperty('status')
      expect(updates[0]).not.toHaveProperty('remainingCount')
      await expect(page.getByRole('button', { name: nextAction })).toBeVisible()
    })

    for (const firstEdit of [false, true]) {
      test(`${firstEdit ? '编辑' : '新建'}校验总量和每人限领的整数范围`, async ({ page }) => {
        const writes: unknown[] = []
        const coupon = { id: '71', name: '数量测试券', type: 'FLAT', discountAmount: 5, totalCount: 0, perUserLimit: 1 }
        await page.route(url => listUrl(url) || url.pathname === `${endpoint}/71`, route => {
          const request = route.request()
          if (request.method() !== 'GET') {
            writes.push({ method: request.method(), ...request.postDataJSON() })
          }
          return route.fulfill({ json: { code: 200, data: { records: [coupon], total: 1 } } })
        })
        await page.goto(path)
        await page.getByRole('button', { name: firstEdit ? '编辑' : '新建优惠券' }).click()
        const dialog = page.getByRole('dialog')
        const save = dialog.getByRole('button', { name: '保存' })
        if (firstEdit) {
          await expect(dialog.getByLabel('总量')).toHaveValue('0')
        } else {
          await dialog.getByLabel('券名称').fill(coupon.name)
          await dialog.getByLabel('减免金额').fill('5')
        }
        for (const [label, min] of [['总量', 0], ['每人限领', 1]] as const) {
          const input = dialog.getByLabel(label)
          for (const value of ['1.5', '2147483648', String(min - 1), '']) {
            await input.fill(value)
            await save.click()
            await expect(page.getByText(`${label}必须为 ${min} 到 2147483647 的整数`).last()).toBeVisible()
            await expect(input).toHaveValue(value)
            expect(writes).toEqual([])
          }
          await input.fill(firstEdit ? '2147483647' : String(min))
        }
        await save.click()
        await expect(dialog).toBeHidden()
        expect(writes).toMatchObject([firstEdit
          ? { method: 'PUT', id: '71', totalCount: 2147483647, perUserLimit: 2147483647 }
          : { method: 'POST', totalCount: 0, perUserLimit: 1 }])
      })

      test(`${firstEdit ? '编辑' : '新建'}保存失败后解除表单锁定，允许修改重试`, async ({ page }) => {
        let release!: () => void
        const delayed = new Promise<void>(resolve => { release = resolve })
        const names: string[] = []
        await page.route(url => listUrl(url) || url.pathname === `${endpoint}/71`, async route => {
          const request = route.request()
          if (request.method() === 'GET') {
            return route.fulfill({ json: { code: 200, data: {
              records: [{ id: '71', name: '原券', discountAmount: 5 }], total: 1,
            } } })
          }
          names.push(request.postDataJSON().name)
          if (names.length === 1) {
            await delayed
            return route.fulfill({ json: { code: 400, message: '券名称已存在' } })
          }
          return route.fulfill({ json: { code: 200 } })
        })
        await page.goto(path)
        await page.getByRole('button', { name: firstEdit ? '编辑' : '新建优惠券' }).click()
        const dialog = page.getByRole('dialog')
        const name = dialog.getByLabel('券名称')
        const save = dialog.getByRole('button', { name: '保存' })
        await name.fill('重复名称')
        if (!firstEdit) await dialog.getByLabel('减免金额').fill('5')
        try {
          await save.evaluate((button: HTMLButtonElement) => {
            button.click()
            button.click()
          })
          await expect.poll(() => names).toEqual(['重复名称'])
          await expect(dialog.locator('form input:enabled')).toHaveCount(0)
          await expect(save).toBeDisabled()
        } finally {
          release()
        }
        await expect(page.getByText('券名称已存在')).toBeVisible()
        await expect(name).toHaveValue('重复名称')
        await name.fill('新名称')
        await save.click()
        await expect(dialog).toBeHidden()
        expect(names).toEqual(['重复名称', '新名称'])
      })

      for (const success of [true, false]) {
        test(`${firstEdit ? '编辑' : '新建'}保存延迟${success ? '成功' : '失败'}时保留下一份草稿`, async ({ page }) => {
          let release!: () => void
          const delayed = new Promise<void>(resolve => { release = resolve })
          let loads = 0
          const submissions: string[] = []
          const creations: unknown[] = []
          await page.route(url => listUrl(url) || url.pathname === `${endpoint}/71`, async route => {
            const request = route.request()
            if (request.method() === 'GET') {
              loads++
              return route.fulfill({ json: { code: 200, data: {
                records: [{ id: '71', name: `列表券-${loads}`, type: 'FULL_REDUCTION', discountAmount: 5 }], total: 1,
              } } })
            }
            if (request.method() === 'POST') creations.push(request.postDataJSON())
            submissions.push(request.postDataJSON().name)
            if (submissions.length === 1) {
              await delayed
              if (!success) return route.fulfill({ json: { code: 503, message: '首张券保存失败' } })
            }
            return route.fulfill({ json: { code: 200 } })
          })

          try {
            await page.goto(path)
            await expect(page.getByRole('cell', { name: '列表券-1' })).toBeVisible()
            const open = (edit: boolean) => page.getByRole('button', {
              name: edit ? '编辑' : '新建优惠券', exact: true,
            }).click()
            const dialog = page.getByRole('dialog')
            const name = dialog.getByLabel('券名称')
            const save = dialog.getByRole('button', { name: '保存' })
            await open(firstEdit)
            await name.fill('首张券')
            if (!firstEdit) await dialog.getByLabel('减免金额').fill('3')
            await save.click()
            await expect.poll(() => submissions).toEqual(['首张券'])
            await expect(name).toBeDisabled()
            await dialog.getByRole('button', { name: '取消' }).click()
            await open(!firstEdit)
            await expect(name).toBeEnabled()
            await name.fill('下一份草稿')
            if (firstEdit) await dialog.getByLabel('减免金额').fill('3')

            release()
            if (success) {
              await expect(page.getByText('列表券-2', { exact: true })).toBeVisible()
            } else {
              await expect(page.getByText('首张券保存失败', { exact: true })).toBeVisible()
            }
            await expect(name).toHaveValue('下一份草稿')
            await save.click()
            await expect(dialog).toBeHidden()
            expect(submissions).toEqual(['首张券', '下一份草稿'])
            expect(creations).toMatchObject([{ status: 1, discountAmount: 3 }])
            expect(creations[0]).not.toHaveProperty('remainingCount')
          } finally {
            release()
          }
        })
      }
    }

    test('列表失败时隐藏旧数据，重试当前页', async ({ page }) => {
      const pageTwoQueries: Record<string, string>[] = []
      await page.route(listUrl, route => {
        const params = new URL(route.request().url()).searchParams
        const current = params.get('page')
        if (current === '2') {
          pageTwoQueries.push(Object.fromEntries(params))
          if (pageTwoQueries.length === 1) {
            return route.fulfill({ json: { code: 503, message: '优惠券查询暂不可用' } })
          }
          if (pageTwoQueries.length === 2) return route.fulfill({ status: 503 })
        }
        return route.fulfill({ json: { code: 200, data: {
          records: [{ id: current, name: `优惠券-${current}` }], total: '21',
        } } })
      })

      await page.goto(path)
      const firstRow = page.getByRole('cell', { name: '优惠券-1' })
      await expect(firstRow).toBeVisible()
      await page.locator('.el-pager').getByText('2', { exact: true }).click()
      const error = page.getByRole('alert')
      await expect(error).toHaveText('优惠券查询暂不可用')
      await expect(firstRow).toHaveCount(0)
      const retry = page.getByRole('button', { name: '重试', exact: true })
      await retry.click()
      await expect(error).toHaveText('优惠券列表加载失败')
      await retry.click()
      await expect(page.getByRole('cell', { name: '优惠券-2' })).toBeVisible()
      await expect(error).toHaveCount(0)
      expect(pageTwoQueries).toEqual(Array(3).fill({ page: '2', size: '10' }))
    })

    test('迟到的列表响应不会覆盖当前页', async ({ page }) => {
      let releasePage!: () => void
      const delayed = new Promise<void>(resolve => { releasePage = resolve })
      const secondPage = (url: URL) => listUrl(url) && url.searchParams.get('page') === '2'
      await page.route(listUrl, async route => {
        const url = new URL(route.request().url())
        const current = url.searchParams.get('page')
        if (secondPage(url)) await delayed
        return route.fulfill({ json: { code: 200, data: {
          records: [{ id: current, name: `优惠券-${current}` }], total: '21',
        } } })
      })

      try {
        await page.goto(path)
        await expect(page.getByRole('cell', { name: '优惠券-1' })).toBeVisible()
        const pager = page.locator('.el-pager')
        const request = page.waitForRequest(request => secondPage(new URL(request.url())))
        await pager.getByText('2', { exact: true }).click()
        await request
        await pager.getByText('3', { exact: true }).click()
        const currentRow = page.getByRole('cell', { name: '优惠券-3' })
        await expect(currentRow).toBeVisible()

        const response = page.waitForResponse(response => secondPage(new URL(response.url())))
        releasePage()
        await (await response).finished()
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
        await expect(currentRow).toBeVisible()
        await expect(page.getByRole('cell', { name: '优惠券-2' })).toHaveCount(0)
      } finally {
        releasePage()
      }
    })

    test('启停请求进行中防止重复提交，失败后可以重试', async ({ page }) => {
      let status = initialStatus
      const requestedStatuses: number[] = []
      const action = status === 1 ? '禁用' : '启用'
      const nextAction = status === 1 ? '启用' : '禁用'
      const statusUrl = (url: URL) => url.pathname === `${endpoint}/71/status`
      await page.route(listUrl, route => route.fulfill({ json: { code: 200, data: {
        records: [{ id: '71', name: '状态测试券', status }], total: '1',
      } } }))
      let releaseStatus!: () => void
      const delayed = new Promise<void>(resolve => { releaseStatus = resolve })
      await page.route(statusUrl, async route => {
        const newStatus = Number(new URL(route.request().url()).searchParams.get('status'))
        requestedStatuses.push(newStatus)
        if (requestedStatuses.length === 1) {
          await delayed
          return route.fulfill({ status: 503, json: { message: '优惠券状态服务暂不可用' } })
        }
        status = newStatus
        return route.fulfill({ json: { code: 200 } })
      })

      try {
        await page.goto(path)
        const row = page.getByRole('row').filter({ hasText: '状态测试券' })
        const button = row.getByRole('button', { name: action, exact: true })
        const request = page.waitForRequest(request => statusUrl(new URL(request.url())))
        await button.evaluate((element: HTMLButtonElement) => {
          element.click()
          element.click()
        })
        expect((await request).method()).toBe('PUT')
        await expect(button).toBeDisabled()

        releaseStatus()
        await expect(page.getByText('优惠券状态服务暂不可用', { exact: true })).toBeVisible()
        await expect(button).toBeEnabled()
        expect(requestedStatuses).toEqual([1 - initialStatus])
        await button.click()
        await expect(row.getByRole('button', { name: nextAction, exact: true })).toBeEnabled()
        expect(requestedStatuses).toEqual([1 - initialStatus, 1 - initialStatus])
      } finally {
        releaseStatus()
      }
    })
  })
}

test('优惠券列表业务错误后重试能从真实网关加载 @live', async ({ page }) => {
  const headers = await signInAdmin(page)
  const permission = await page.request.get('/api/v1/admin/coupons?size=1', { headers })
  test.skip(permission.status() === 403, '当前网关测试账号缺少优惠券权限')
  const listUrl = (url: URL) => url.pathname === '/api/v1/admin/coupons'
  await page.route(listUrl, route => route.fulfill({ json: { code: 503, message: '优惠券查询暂不可用' } }), { times: 1 })
  await page.goto('/coupons')
  const error = page.getByRole('alert')
  await expect(error).toHaveText('优惠券查询暂不可用')

  const response = page.waitForResponse(response => listUrl(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const listing = await response
  expect(Object.fromEntries(new URL(listing.url()).searchParams)).toEqual({ page: '1', size: '10' })
  const data = await gatewayData<{ total: string; records: { name: string }[] }>(listing)
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-table__body tr td:nth-child(2)')).toHaveText(data.records.map(record => record.name))
  await expect(page.locator('.el-pagination__total')).toContainText(String(data.total))
})
