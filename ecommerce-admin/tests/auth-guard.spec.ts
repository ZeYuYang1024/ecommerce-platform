import { test, expect } from '@playwright/test'

const fulfillmentLinks = [
  ['物流公司', '/logistics/providers'],
  ['运费模板', '/logistics/template'],
  ['发货单管理', '/logistics/shipping'],
  ['批量发货', '/logistics/batch'],
  ['仓库管理', '/warehouse/list'],
  ['入库单', '/warehouse/inbound'],
  ['出库单', '/warehouse/outbound'],
  ['库存查询', '/warehouse/stock'],
  ['盘点管理', '/warehouse/check'],
]

test.describe('Auth Guard & Layout', () => {

  // ---- P0: Critical path ----

  test('P0: unauthenticated user is redirected to /login', async ({ page }) => {
    await page.addInitScript(() => localStorage.clear())
    await page.goto('/products')
    await page.reload() // force SPA to re-check router guard
    await page.waitForURL('**/login', { timeout: 5000 })
  })

  test('P0: unauthenticated user accessing /dashboard is redirected', async ({ page }) => {
    await page.addInitScript(() => localStorage.clear())
    await page.goto('/dashboard')
    await page.reload()
    await page.waitForURL('**/login', { timeout: 5000 })
  })

  for (const replaceSession of [false, true]) {
    test(replaceSession ? '旧会话迟到的 401 保留新会话' : '当前会话的 401 清理登录信息并返回登录页', async ({ page }) => {
      const originalSession = { token: 'old-token', username: 'old-merchant', type: 'merchant', merchantId: '101' }
      const newSession = { token: 'new-token', username: 'new-merchant', type: 'merchant', merchantId: '202' }
      await page.addInitScript(session => {
        for (const [key, value] of Object.entries(session)) localStorage.setItem(key, value)
      }, originalSession)

      let releaseResponse!: () => void
      const pendingResponse = new Promise<void>(resolve => { releaseResponse = resolve })
      const productsPath = '**/api/v1/admin/merchant/products?*'
      await page.route(productsPath, async route => {
        await pendingResponse
        await route.fulfill({ status: 401, json: { message: '会话已过期' } })
      })

      try {
        const request = page.waitForRequest(productsPath)
        await page.goto('/merchant/products')
        expect(await (await request).headerValue('authorization')).toBe('Bearer old-token')
        if (replaceSession) {
          await page.evaluate(session => {
            for (const [key, value] of Object.entries(session)) localStorage.setItem(key, value)
          }, newSession)
        }

        releaseResponse()
        if (replaceSession) {
          await expect(page.getByText('会话已过期', { exact: true })).toBeVisible()
          await expect(page).toHaveURL(/\/merchant\/products$/)
        } else {
          await expect(page).toHaveURL(/\/login$/)
        }
        const session = await page.evaluate(keys => Object.fromEntries(
          keys.map(key => [key, localStorage.getItem(key)]),
        ), Object.keys(originalSession))
        expect(session).toEqual(replaceSession ? newSession : {
          token: null, username: null, type: null, merchantId: null,
        })
      } finally {
        releaseResponse()
      }
    })
  }

  // ---- P1: Core features ----

  test('P1: sidebar navigation between pages', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })

    // generic API mock
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0, current: 1, size: 10 } })
      })
    })

    await page.goto('/dashboard')
    await page.waitForTimeout(300)

    // click sidebar nav to products
    await page.click('.nav-item:has-text("商品管理")')
    await page.waitForTimeout(300)
    expect(page.url()).toContain('/products')
  })

  test('P1: breadcrumb shows current page title', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/products')
    await page.waitForTimeout(300)
    await expect(page.locator('.crumb')).toBeVisible()
  })

  test('P1: logout button clears token and redirects', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/dashboard')
    await page.click('.logout-btn')
    await page.waitForURL('**/login')
    const token = await page.evaluate(() => localStorage.getItem('token'))
    expect(token).toBeNull()
  })

  test('P1: sidebar shows username and avatar initial', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'AdminUser')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/dashboard')
    await page.waitForTimeout(300)
    await expect(page.locator('.user-chip .user-name')).toContainText('AdminUser')
  })

  test('P1: active nav item is highlighted', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/dashboard')
    await page.waitForTimeout(300)
    await expect(page.locator('.nav-item.active')).toBeVisible()
  })

  test('P1: clock is displayed in topbar', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/dashboard')
    await page.waitForTimeout(300)
    await expect(page.locator('.clock')).toBeVisible()
  })

  test('P1: merchant sidebar hides platform category entry', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'merchant-a')
      localStorage.setItem('type', 'merchant')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/merchant/dashboard')
    await page.waitForTimeout(300)
    await expect(page.getByText('类目管理')).toHaveCount(0)
    await expect(page.getByText('品牌管理')).toBeVisible()
  })

  test('P1: merchant visiting platform category route is redirected', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', 'merchant')
      localStorage.setItem('username', 'merchant-a')
    })
    await page.route('**/api/**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: { records: [], total: 0 } })
      })
    })
    await page.goto('/categories')
    await page.waitForURL('**/merchant/dashboard')
  })

  test('平台工作台提供物流与仓储侧栏入口', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/**', route => route.fulfill({ json: { code: 200, data: {} } }))

    await page.goto('/dashboard')
    const sidebar = page.getByRole('navigation')
    for (const [label, path] of fulfillmentLinks) {
      await expect(sidebar.getByRole('link', { name: label, exact: true })).toHaveAttribute('href', path)
    }
  })

  test('商家侧栏隐藏物流与仓储入口，直接访问平台仓配路由时回到商家工作台', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('type', 'merchant')
    })
    await page.route('**/api/**', route => route.fulfill({ json: { code: 200, data: {} } }))

    await page.goto('/logistics/shipping/21')
    await expect(page).toHaveURL(/\/merchant\/dashboard$/)
    const sidebar = page.getByRole('navigation')
    await expect(sidebar.getByRole('link', { name: '工作台' })).toBeVisible()
    await expect(sidebar.locator('a[href^="/logistics/"], a[href^="/warehouse/"]')).toHaveCount(0)

    await page.goto('/warehouse/list')
    await expect(page).toHaveURL(/\/merchant\/dashboard$/)
  })
})

test.describe('运营权限', () => {
  test.beforeEach(async ({ page }) => {
    await page.route('**/api/**', route => route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } }))
  })

  test('运营权限按网关范围和令牌取交集，订单只可查看和筛选', async ({ page }) => {
    await page.addInitScript(() => {
      const permissions = ['dashboard', 'orders', 'coupons', 'seckill', 'products', 'users', 'merchants']
      localStorage.setItem('token', 'header.' + btoa(JSON.stringify({ type: 'ops', permissions })) + '.sig')
      localStorage.setItem('type', 'super_admin')
    })
    await page.route('**/api/v1/admin/orders?*', route => route.fulfill({ json: { code: 200, data: {
      total: 2, records: [
        { orderNo: 'ORD-SHIP', status: 1, inventoryReserved: true },
        { orderNo: 'ORD-REFUND', status: 4, compensationRefundPending: true },
      ],
    } } }))
    await page.goto('/payments')
    await expect(page).toHaveURL('/dashboard')
    await expect(page.locator('.nav-item')).toHaveText(['数据概览', '订单管理'])
    await page.getByRole('link', { name: '订单管理' }).click()
    await expect(page.getByText('ORD-SHIP')).toBeVisible()
    await expect(page.getByText('ORD-REFUND')).toBeVisible()
    await expect(page.getByRole('button', { name: /售后申请|发货|释放过期占用|重试补偿退款/ })).toHaveCount(0)
    await page.locator('.toolbar .el-select').click()
    const filtered = page.waitForRequest('**/api/v1/admin/orders?*status=1')
    await page.getByRole('option', { name: '已支付' }).click()
    await filtered
  })

  test('运营没有概览权限时回到获授权的页面，允许对账明细', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('type', 'ops')
      localStorage.setItem('token', 'header.' + btoa(JSON.stringify({ permissions: ['reconciliation'] })) + '.sig')
    })
    await page.goto('/dashboard')
    await expect(page).toHaveURL('/reconciliation')
    await expect(page.locator('.nav-item')).toHaveText(['对账管理'])
    await page.goto('/reconciliation/123')
    await expect(page.locator('.crumb')).toHaveText('对账明细')
  })

  test('运营没有可用权限时返回登录页且不请求后台数据', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('type', 'ops')
      localStorage.setItem('token', 'header.' + btoa(JSON.stringify({ permissions: [] })) + '.sig')
    })
    const requests: string[] = []
    page.on('request', request => {
      if (request.url().includes('/api/v1/admin/')) requests.push(request.url())
    })
    await page.goto('/orders')
    await expect(page).toHaveURL('/login')
    expect(requests).toEqual([])
  })
})
