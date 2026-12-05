import { test, expect } from '@playwright/test'

test.describe('PC User Member', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'member-user', url: baseURL! }
    ])
  })

  test('member center uses a single api prefix for member requests', async ({ page }) => {
    const requestedUrls: string[] = []

    await page.route('**/api/v1/member/profile', async (route) => {
      requestedUrls.push(route.request().url())
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            level: { name: '普通会员', levelCode: 'REGULAR', sortOrder: 1, pointsMultiplier: '1.00' },
            growthValue: 20,
            totalGrowthValue: 20,
            nextLevelGrowth: 1000,
            availablePoints: 5
          }
        })
      })
    })

    await page.route('**/api/v1/member/check-in/status', async (route) => {
      requestedUrls.push(route.request().url())
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 200,
          data: {
            checkedToday: false,
            consecutiveDays: 0,
            pointsAwardedToday: 0
          }
        })
      })
    })

    await page.goto('/user')

    await expect(page.locator('h1')).toContainText('个人中心')
    await expect(page.getByText('普通会员')).toBeVisible()
    await expect(page.getByRole('button', { name: '每日签到', exact: true })).toBeEnabled()

    expect(requestedUrls.some((url) => url.includes('/api/v1/api/v1/member/'))).toBeFalsy()
    expect(requestedUrls.some((url) => url.endsWith('/api/v1/member/profile'))).toBeTruthy()
    expect(requestedUrls.some((url) => url.endsWith('/api/v1/member/check-in/status'))).toBeTruthy()
  })

  test('会员资料与签到查询失败后可分别重试', async ({ page }) => {
    let memberRequests = 0
    let statusRequests = 0
    let checkIns = 0
    await page.route('**/api/v1/member/profile', route => {
      if (++memberRequests === 1) return route.fulfill({ json: { code: 200, data: null } })
      return route.fulfill({ json: { code: 200, data: {
        level: { name: '黄金会员', levelCode: 'GOLD', sortOrder: 3, pointsMultiplier: 1.5 },
        growthValue: 20, totalGrowthValue: 20, nextLevelGrowth: 1000, availablePoints: checkIns ? 43 : 37,
      } } })
    })
    await page.route('**/api/v1/member/check-in/status', route => {
      if (++statusRequests === 1) return route.fulfill({ status: 503, json: { code: 503 } })
      return route.fulfill({ json: { code: 200, data: { checkedToday: false, consecutiveDays: 6, pointsAwardedToday: 0 } } })
    })
    await page.route('**/api/v1/member/check-in', route => {
      checkIns++
      return route.fulfill({ json: { code: 200, data: { checkedToday: true, consecutiveDays: 7, pointsAwardedToday: 6 } } })
    })

    await page.goto('/user')
    const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
    await expect(page.getByRole('alert').filter({ hasText: '会员资料加载失败' })).toBeVisible()
    await expect(page.getByRole('alert').filter({ hasText: '签到状态查询失败' })).toBeVisible()
    await expect(page.getByText('可用积分')).toHaveCount(0)
    await expect(page.getByText('普通会员')).toHaveCount(0)
    await expect(checkIn).toHaveCount(0)

    await page.getByRole('button', { name: '重试加载会员资料' }).click()
    await expect(page.getByText('黄金会员')).toBeVisible()
    await expect(page.getByText('37', { exact: true })).toBeVisible()
    await expect(checkIn).toHaveCount(0)
    expect(statusRequests).toBe(1)

    await page.getByRole('button', { name: '重试查询签到状态' }).click()
    await expect(checkIn).toBeEnabled()
    await expect(page.getByText(/今日签到获得/)).toHaveCount(0)
    expect(memberRequests).toBe(2)
    await checkIn.click()
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await expect(page.getByText('43', { exact: true })).toBeVisible()
    expect(checkIns).toBe(1)
  })

  test('其他页面已完成签到时重新查询实际奖励', async ({ page }) => {
    let checkedToday = false
    await page.route('**/api/v1/member/profile', route => route.fulfill({
      json: { code: 200, data: { availablePoints: checkedToday ? 43 : 37 } },
    }))
    await page.route('**/api/v1/member/check-in/status', route => route.fulfill({
      json: { code: 200, data: { checkedToday, pointsAwardedToday: checkedToday ? 6 : 0 } },
    }))
    await page.route('**/api/v1/member/check-in', route => {
      checkedToday = true
      return route.fulfill({ json: { code: 10020003, message: '今日已签到' } })
    })

    await page.goto('/user')
    await page.getByRole('button', { name: '每日签到', exact: true }).click()
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await expect(page.getByText('43', { exact: true })).toBeVisible()
  })
})
