import { test, expect } from '@playwright/test'

function makeJwt(payload) {
  const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
  return `${encode({ alg: 'HS256', typ: 'JWT' })}.${encode(payload)}.signature`
}

function makeJwtFromRawPayload(payloadJson) {
  const encode = (value) => Buffer.from(value).toString('base64url')
  return `${encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))}.${encode(payloadJson)}.signature`
}

test.describe('Merchant auth and shop follow-ups', () => {
  test('入驻申请只提交一次，失败保留草稿，成功后关闭表单', async ({ page }) => {
    const submissions: unknown[] = []
    await page.route('**/api/v1/merchants/register', route => {
      expect(route.request().method()).toBe('POST')
      submissions.push(route.request().postDataJSON())
      return submissions.length === 1
        ? route.fulfill({ status: 400, json: { code: 400, message: '请核对申请资料' } })
        : route.fulfill({ json: { code: 200 } })
    })

    await page.goto('/merchant/register')
    const submit = page.getByRole('button', { name: '提交入驻申请', exact: true })
    await submit.click()
    await expect(page.getByText('请输入店铺名称', { exact: true })).toBeVisible()
    await expect(submit).toBeEnabled()
    expect(submissions).toHaveLength(0)

    const draft = {
      name: '回归测试店铺', contactName: '联系人', contactPhone: '13800000000',
      businessLicense: 'https://example.com/license.png', logo: 'https://example.com/logo.png',
    }
    const fields = {
      name: page.getByPlaceholder('您的店铺叫什么？'),
      contactName: page.getByPlaceholder('联系人姓名'),
      contactPhone: page.getByPlaceholder('手机号码'),
      businessLicense: page.getByPlaceholder('营业执照图片链接'),
      logo: page.getByPlaceholder('店铺 Logo 图片链接'),
    }
    for (const field of Object.keys(draft) as (keyof typeof draft)[]) await fields[field].fill(draft[field])

    await fields.contactPhone.fill('1'.repeat(21))
    await fields.logo.press('Enter')
    await expect(page.getByText('联系电话不能超过 20 个字符', { exact: true })).toBeVisible()
    await expect(submit).toBeEnabled()
    expect(submissions).toHaveLength(0)
    await fields.contactPhone.fill(draft.contactPhone)

    await fields.logo.press('Enter')
    await expect(page.getByText('请核对申请资料', { exact: true })).toBeVisible()
    await expect(submit).toBeEnabled()
    for (const field of Object.keys(draft) as (keyof typeof draft)[]) await expect(fields[field]).toHaveValue(draft[field])
    expect(submissions).toEqual([draft])

    await submit.evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    await expect(page.getByText('申请已提交', { exact: true })).toBeVisible()
    await expect(submit).toHaveCount(0)
    await expect(fields.name).toHaveCount(0)
    expect(submissions).toEqual([draft, draft])
    await page.getByRole('button', { name: '去登录', exact: true }).click()
    await expect(page).toHaveURL(/\/login$/)
  })

  test('merchant login should persist merchantId and land on merchant dashboard', async ({ page }) => {
    await page.route('**/api/v1/admin/merchant/products*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { total: 0, records: [] } })
      })
    })

    await page.route('**/api/v1/admin/merchant/orders*', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { total: 0, records: [] } })
      })
    })

    await page.route('**/api/v1/auth/admin/login', async (route, req) => {
      const body = JSON.parse(req.postData() || '{}')
      if (body.username === 'merchant-a' && body.password === 'merchant123') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 200,
            message: 'success',
            data: {
              token: 'merchant-token',
              userId: 2001,
              username: 'merchant-a',
              type: 'merchant',
              merchantId: 2001
            }
          })
        })
        return
      }

      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 10100001, message: 'login failed' })
      })
    })

    await page.goto('/login')
    await page.locator('.login-form input').nth(0).fill('merchant-a')
    await page.locator('.login-form input').nth(1).fill('merchant123')
    await page.locator('.submit-btn').click()

    await page.waitForURL('**/merchant/dashboard')
    const storage = await page.evaluate(() => ({
      token: localStorage.getItem('token'),
      username: localStorage.getItem('username'),
      type: localStorage.getItem('type'),
      merchantId: localStorage.getItem('merchantId')
    }))

    expect(storage).toEqual({
      token: 'merchant-token',
      username: 'merchant-a',
      type: 'merchant',
      merchantId: '2001'
    })
  })

  test('工作台保留成功统计，单独重试失败的统计并显示零值', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    })
    let productRequests = 0
    let orderRequests = 0
    let pendingRequests = 0
    await page.route('**/api/v1/admin/merchant/products?*', route => {
      if (++productRequests === 1) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: { total: '0' } } })
    })
    await page.route('**/api/v1/admin/merchant/orders?*', route => {
      const { searchParams } = new URL(route.request().url())
      if (searchParams.get('status') === '0') {
        if (++pendingRequests === 1) return route.fulfill({ json: { code: 503, message: '暂不可用' } })
        if (pendingRequests === 2) return route.fulfill({ json: { code: 200, data: {} } })
        return route.fulfill({ json: { code: 200, data: { total: 0 } } })
      }
      orderRequests++
      return route.fulfill({ json: { code: 200, data: { total: '12' } } })
    })
    await page.goto('/merchant/dashboard')
    const stat = (label: string) => page.locator('.stat-card').filter({ hasText: label }).locator('.stat-value')
    await expect(stat('总订单')).toHaveText('12')
    await expect(stat('在售商品')).toHaveText('暂不可用')
    await expect(stat('待付款')).toHaveText('暂不可用')

    const productRetry = page.getByRole('button', { name: '重试在售商品统计' })
    const pendingRetry = page.getByRole('button', { name: '重试待付款统计' })
    await productRetry.click()
    await expect(stat('在售商品')).toHaveText('0')
    await expect(productRetry).toHaveCount(0)
    await expect(stat('待付款')).toHaveText('暂不可用')

    await pendingRetry.click()
    await expect.poll(() => pendingRequests).toBe(2)
    await expect(stat('待付款')).toHaveText('暂不可用')
    await pendingRetry.click()
    await expect(stat('待付款')).toHaveText('0')
    await expect(pendingRetry).toHaveCount(0)
    await expect(stat('总订单')).toHaveText('12')
    expect(productRequests).toBe(2)
    expect(orderRequests).toBe(1)
    expect(pendingRequests).toBe(3)
  })

  test('merchant shop page should load current shop and save updates', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    })

    let currentMerchant = {
      id: 2001,
      name: 'Old Store',
      logo: 'https://cdn.example.com/old-logo.png',
      contactName: 'Old Owner',
      contactPhone: '13800000000',
      businessLicense: 'https://cdn.example.com/license-old.png',
      status: 1,
      statusText: '已通过',
      createdAt: '2026-05-17 09:00:00',
      reason: ''
    }

    let updatePayload = null

    await page.route('**/api/v1/admin/merchants/2001', async (route, request) => {
      if (request.method() === 'GET') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: currentMerchant })
        })
        return
      }

      updatePayload = JSON.parse(request.postData() || '{}')
      currentMerchant = { ...currentMerchant, ...updatePayload }
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: currentMerchant })
      })
    })

    await page.goto('/merchant/shop')
    await expect(page.locator('text=Old Store')).toBeVisible()

    await page.locator('[data-testid=\"shop-edit-button\"]').click()
    await page.getByPlaceholder('请输入店铺名称').fill('New Store')
    await page.getByPlaceholder('请输入联系人').fill('New Owner')
    await page.getByPlaceholder('请输入联系电话').fill('13911112222')
    await page.getByPlaceholder('请输入营业执照地址').fill('https://cdn.example.com/license-new.png')
    await page.getByPlaceholder('请输入店铺 Logo 地址').fill('https://cdn.example.com/new-logo.png')
    await page.locator('[data-testid=\"shop-save-button\"]').click()

    expect(updatePayload).toEqual({
      name: 'New Store',
      logo: 'https://cdn.example.com/new-logo.png',
      contactName: 'New Owner',
      contactPhone: '13911112222',
      businessLicense: 'https://cdn.example.com/license-new.png'
    })
    await expect(page.locator('text=New Store')).toBeVisible()
    await expect(page.locator('[data-testid=\"shop-edit-button\"]')).toBeVisible()
  })

  test('店铺加载出错时显示失败原因并按当前商家重试', async ({ page }) => {
    const tokenFor = (merchantId: number) => makeJwt({ type: 'merchant', merchantId })
    await page.addInitScript(token => {
      localStorage.setItem('token', token)
      localStorage.setItem('type', 'merchant')
    }, tokenFor(2001))
    const requestedMerchantIds: string[] = []
    await page.route('**/api/v1/admin/merchants/*', route => {
      const merchantId = new URL(route.request().url()).pathname.split('/').pop()!
      requestedMerchantIds.push(merchantId)
      if (requestedMerchantIds.length === 1) {
        return route.fulfill({ status: 503, json: { message: '店铺服务暂不可用' } })
      }
      if (requestedMerchantIds.length === 2) {
        return route.fulfill({ json: { code: 503, message: '店铺资料加载超时' } })
      }
      return route.fulfill({ json: { code: 200, data: { id: merchantId, name: 'Recovered Shop' } } })
    })

    await page.goto('/merchant/shop')
    const error = page.getByRole('alert')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(error).toHaveText('店铺服务暂不可用')
    await expect(page.getByText('暂无店铺信息', { exact: true })).toHaveCount(0)

    await page.evaluate(token => localStorage.setItem('token', token), tokenFor(3001))
    await retry.click()
    await expect(error).toHaveText('店铺资料加载超时')
    await retry.click()
    await expect(page.getByRole('heading', { name: 'Recovered Shop' })).toBeVisible()
    await expect(page.getByText('商家 ID 3001')).toBeVisible()
    await expect(error).toHaveCount(0)
    expect(requestedMerchantIds).toEqual(['2001', '3001', '3001'])
  })

  test('成功返回空店铺时显示空状态', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    })
    await page.route('**/api/v1/admin/merchants/2001', route => route.fulfill({ json: { code: 200, data: null } }))
    await page.goto('/merchant/shop')

    await expect(page.getByText('暂无店铺信息', { exact: true })).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '重试', exact: true })).toHaveCount(0)
  })

  test('merchant shop should restore merchantId from token claims when local storage is missing it', async ({ page }) => {
    await page.addInitScript((token) => {
      localStorage.setItem('token', token)
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.removeItem('merchantId')
    }, makeJwt({
      sub: '9001',
      username: 'merchant-a',
      role: 'admin',
      type: 'merchant',
      merchantId: 2001
    }))

    await page.route('**/api/v1/admin/merchants/2001', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            id: 2001,
            name: 'Recovered Store',
            logo: '',
            contactName: 'Recovered Owner',
            contactPhone: '13800000000',
            businessLicense: 'https://cdn.example.com/license.png',
            status: 1,
            statusText: '宸查€氳繃',
            createdAt: '2026-05-17 09:00:00',
            reason: ''
          }
        })
      })
    })

    await page.goto('/merchant/shop')

    await expect(page.locator('text=Recovered Store')).toBeVisible()
    await expect.poll(() => page.evaluate(() => localStorage.getItem('merchantId'))).toBe('2001')
  })

  test('merchant shop should replace stale merchantId in local storage with token claims', async ({ page }) => {
    const requestedMerchantIds = []

    await page.addInitScript((token) => {
      localStorage.setItem('token', token)
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('merchantId', '2001')
    }, makeJwt({
      sub: '9001',
      username: 'merchant-a',
      role: 'admin',
      type: 'merchant',
      merchantId: 3001
    }))

    await page.route('**/api/v1/admin/merchants/*', async (route, request) => {
      const merchantId = request.url().split('/').pop()
      requestedMerchantIds.push(merchantId)

      if (merchantId === '3001') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 200,
            data: {
              id: 3001,
              name: 'Token Store',
              logo: '',
              contactName: 'Token Owner',
              contactPhone: '13800000000',
              businessLicense: 'https://cdn.example.com/license.png',
              status: 1,
              statusText: '审核通过',
              createdAt: '2026-05-17 09:00:00',
              reason: ''
            }
          })
        })
        return
      }

      await route.fulfill({
        status: 404,
        contentType: 'application/json',
        body: JSON.stringify({ code: 404, message: 'merchant not found' })
      })
    })

    await page.goto('/merchant/shop')

    await expect(page.locator('text=Token Store')).toBeVisible()
    await expect.poll(() => page.evaluate(() => localStorage.getItem('merchantId'))).toBe('3001')
    expect(requestedMerchantIds).toEqual(['3001'])
  })

  test('merchant shop should preserve large merchantId from token claims', async ({ page }) => {
    const merchantId = '2053411485924855808'
    const requestedMerchantIds = []

    await page.addInitScript((token) => {
      localStorage.setItem('token', token)
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
      localStorage.removeItem('merchantId')
    }, makeJwtFromRawPayload(`{"sub":"9001","username":"merchant-a","role":"admin","type":"merchant","merchantId":${merchantId}}`))

    await page.route('**/api/v1/admin/merchants/*', async (route, request) => {
      const requestedMerchantId = request.url().split('/').pop()
      requestedMerchantIds.push(requestedMerchantId)

      if (requestedMerchantId === merchantId) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 200,
            data: {
              id: merchantId,
              name: 'Large Token Store',
              logo: '',
              contactName: 'Token Owner',
              contactPhone: '13800000000',
              businessLicense: 'https://cdn.example.com/license.png',
              status: 1,
              statusText: '审核通过',
              createdAt: '2026-05-17 09:00:00',
              reason: ''
            }
          })
        })
        return
      }

      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 60010006, message: '没有操作该商家的权限' })
      })
    })

    await page.goto('/merchant/shop')

    await expect(page.locator('text=Large Token Store')).toBeVisible()
    await expect.poll(() => page.evaluate(() => localStorage.getItem('merchantId'))).toBe(merchantId)
    expect(requestedMerchantIds).toEqual([merchantId])
  })
})
