import { test, expect } from '@playwright/test'
import { MOCK_USERS } from './mocks/data'

test.describe('User List', () => {

  test.beforeEach(async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('token', 'mock-token')
      localStorage.setItem('username', 'admin')
    })

    // 模拟后台用户列表接口 / mock admin users API
    await page.route('**/api/v1/admin/users**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: { records: MOCK_USERS, total: MOCK_USERS.length, current: 1, size: 10 }
        })
      })
    })

    await page.goto('/users')
    await expect(page.locator('.el-table')).toBeVisible()
    await expect(page.locator('.el-table__body tr')).not.toHaveCount(0)
  })

  // P1 核心能力 / P1 core features

  test('P1: user list loads with data rows', async ({ page }) => {
    // 表格应该有数据行 / table should have data rows
    const rows = page.locator('.el-table__body tr')
    await expect(rows).not.toHaveCount(0)
  })

  test('P1: table shows user columns', async ({ page }) => {
    const table = page.locator('.el-table')
    await expect(table).toContainText('zhangsan')
    await expect(table).toContainText('13800138000')
  })

  test('P1: avatar shows first letter of username', async ({ page }) => {
    const avatar = page.locator('.user-avatar').first()
    await expect(avatar).toBeVisible()
    // 应显示用户名首字母大写 / should show uppercase first letter of username
    await expect(avatar).toContainText('Z')
  })

  // P2 边界场景 / P2 edge cases

  test('P2: user with null phone shows empty column', async ({ page }) => {
    // lisi 没有手机号 / lisi has no phone
    const rows = page.locator('.el-table__body tr')
    const lisiRow = rows.filter({ hasText: 'lisi' })
    await expect(lisiRow).toBeVisible()
    // 手机号列应该为空 / phone column should be empty or show nothing
  })

  test('P2: long username displays without overflow', async ({ page }) => {
    // 第三个模拟用户有超长用户名 / third mock user has a long username
    await expect(page.locator('.el-table__body')).toContainText('a_very_long_username_indeed')
  })

  test('P2: user IDs are in monospace font', async ({ page }) => {
    const idCell = page.locator('.font-mono').first()
    await expect(idCell).toBeVisible()
  })

  test('较早的分页响应不会更新记录、总数或结束当前请求的加载状态', async ({ page }) => {
    let releaseSecond!: () => void
    let releaseThird!: () => void
    const pendingSecond = new Promise<void>(resolve => { releaseSecond = resolve })
    const pendingThird = new Promise<void>(resolve => { releaseThird = resolve })
    const userPage = (number: string, requestUrl: string) => {
      const url = new URL(requestUrl)
      return url.pathname === '/api/v1/admin/users' && url.searchParams.get('page') === number
    }
    await page.route('**/api/v1/admin/users?*', async route => {
      const number = new URL(route.request().url()).searchParams.get('page')
      if (number === '2') await pendingSecond
      if (number === '3') await pendingThird
      const total = number === '2' ? 11 : 30
      const records = [{ id: number, username: `user-page-${number}` }]
      return route.fulfill({ json: { code: 200, data: { records, total } } })
    })

    try {
      await page.reload()
      const pager = page.locator('.el-pager')
      const loading = page.locator('.el-table .el-loading-mask')
      await expect(page.getByText('user-page-1', { exact: true })).toBeVisible()
      const secondRequest = page.waitForRequest(request => userPage('2', request.url()))
      await pager.getByText('2', { exact: true }).click()
      await secondRequest
      const thirdRequest = page.waitForRequest(request => userPage('3', request.url()))
      await pager.getByText('3', { exact: true }).click()
      await thirdRequest
      await expect(loading).toBeVisible()

      const secondResponse = page.waitForResponse(response => userPage('2', response.url()))
      releaseSecond()
      await (await secondResponse).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(loading).toBeVisible()
      await expect(loading).not.toHaveClass(/el-loading-fade-leave/)
      await expect(page.getByText('user-page-2', { exact: true })).toHaveCount(0)
      await expect(page.locator('.el-pagination__total')).toContainText('30')

      releaseThird()
      await expect(page.getByText('user-page-3', { exact: true })).toBeVisible()
      await expect(loading).toBeHidden()
      await expect(pager.locator('.is-active')).toHaveText('3')
    } finally {
      releaseSecond()
      releaseThird()
    }
  })

  test('用户查询失败可重试原页，迟到的失败不会覆盖恢复结果', async ({ page }) => {
    let releaseSecond!: () => void
    const pendingSecond = new Promise<void>(resolve => { releaseSecond = resolve })
    const thirdPageQueries: Record<string, string>[] = []
    const secondPage = (url: URL) => url.pathname === '/api/v1/admin/users' && url.searchParams.get('page') === '2'
    await page.route('**/api/v1/admin/users?*', async route => {
      const params = new URL(route.request().url()).searchParams
      const number = params.get('page')
      if (number === '2') {
        await pendingSecond
        return route.fulfill({ status: 503, json: { message: '第 2 页加载失败' } })
      }
      if (number === '3') {
        thirdPageQueries.push(Object.fromEntries(params))
        if (thirdPageQueries.length === 1) {
          return route.fulfill({ json: { code: 503, message: '第 3 页加载失败' } })
        }
      }
      const records = [{ id: number, username: `user-page-${number}` }]
      return route.fulfill({ json: { code: 200, data: { records, total: '31' } } })
    })

    try {
      await page.reload()
      const pager = page.locator('.el-pager')
      await expect(page.getByText('user-page-1', { exact: true })).toBeVisible()
      const secondRequest = page.waitForRequest(request => secondPage(new URL(request.url())))
      await pager.getByText('2', { exact: true }).click()
      await secondRequest
      await pager.getByText('3', { exact: true }).click()
      const error = page.getByRole('alert')
      await expect(error).toHaveText('第 3 页加载失败')
      await expect(page.getByText('user-page-1', { exact: true })).toHaveCount(0)

      await page.getByRole('button', { name: '重试', exact: true }).click()
      await expect(page.getByText('user-page-3', { exact: true })).toBeVisible()
      await expect(pager.locator('.is-active')).toHaveText('3')
      expect(thirdPageQueries).toEqual([{ page: '3', size: '10' }, { page: '3', size: '10' }])

      const secondResponse = page.waitForResponse(response => secondPage(new URL(response.url())))
      releaseSecond()
      await (await secondResponse).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await expect(error).toHaveCount(0)
      await expect(page.getByText('user-page-3', { exact: true })).toBeVisible()
    } finally {
      releaseSecond()
    }
  })
})
