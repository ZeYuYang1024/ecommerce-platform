import { test, expect } from '@playwright/test'
import { gatewayData, registerBuyer } from './liveGateway'

test.describe('PC User Member', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.route('https://fonts.googleapis.com/**', route => route.abort())
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'member-user', url: baseURL! }
    ])
  })

  test('会员零倍率按原值展示，字符串零门槛隐藏成长进度', async ({ page }) => {
    const profile = { level: { pointsMultiplier: 0 }, growthValue: 0, nextLevelGrowth: '0', availablePoints: 0 }
    await page.route('**/api/v1/member/profile', route => route.fulfill({ json: { code: 200, data: profile } }))
    await page.route('**/api/v1/member/check-in/status', route => route.fulfill({
      json: { code: 200, data: { checkedToday: false, pointsAwardedToday: 0 } },
    }))
    await page.goto('/user')
    await expect(page.getByText('积分倍率 0x', { exact: true })).toBeVisible()
    await expect(page.getByText(/下一等级/)).toHaveCount(0)
    profile.nextLevelGrowth = '100'
    await page.reload()
    await expect(page.getByText('下一等级 100')).toBeVisible()
    await expect(page.getByText('成长值 0')).toBeVisible()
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

  test('北京时间跨日时重新查询签到，网络失败不沿用昨日积分，恢复可见后同步服务端状态', async ({ page }) => {
    await page.clock.install({ time: new Date('2026-06-01T15:59:00Z') })
    let reads = 0
    await page.route('**/api/v1/member/profile', route => route.fulfill({ json: { code: 200, data: { availablePoints: 10 } } }))
    await page.route('**/api/v1/member/check-in/status', route => {
      if (++reads === 2) return route.abort()
      const points = reads === 1 ? 6 : reads === 3 ? 0 : 1
      return route.fulfill({ json: { code: 200, data: { checkedToday: points > 0, pointsAwardedToday: points } } })
    })
    await page.goto('/user')
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await page.clock.fastForward(60000)
    await expect(page.getByText('签到状态查询失败')).toBeVisible()
    await expect(page.getByText(/今日签到获得/)).toHaveCount(0)
    await expect(page.getByRole('button', { name: '每日签到' })).toHaveCount(0)
    await page.getByRole('button', { name: '重试查询签到状态' }).click()
    await expect(page.getByRole('button', { name: '每日签到' })).toBeEnabled()
    await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 1 积分')).toBeVisible()
    expect(reads).toBe(4)
  })

  test('签到写入跨日时等回执返回后再查询今日状态，不重复提交', async ({ page }) => {
    await page.clock.install({ time: new Date('2026-06-01T15:59:00Z') })
    let reads = 0
    let writes = 0
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    await page.route('**/api/v1/member/profile', route => route.fulfill({ json: { code: 200, data: { availablePoints: 10 } } }))
    await page.route('**/api/v1/member/check-in/status', route => {
      reads++
      return route.fulfill({ json: { code: 200, data: { checkedToday: false, pointsAwardedToday: 0 } } })
    })
    await page.route('**/api/v1/member/check-in', async route => {
      writes++
      await pending
      return route.fulfill({ json: { code: 200, data: { checkedToday: true, pointsAwardedToday: 6 } } })
    })
    await page.goto('/user')
    const checkIn = page.getByRole('button', { name: '每日签到' })
    // Cross midnight without triggering the five-second request timeout.
    await page.clock.pauseAt(new Date('2026-06-01T15:59:58Z'))
    await checkIn.click()
    try {
      await page.clock.fastForward(2000)
      await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
      await expect(page.getByRole('button', { name: '签到中…' })).toBeDisabled()
      expect(reads).toBe(1)
    } finally {
      release()
    }
    await expect(checkIn).toBeEnabled()
    await expect(page.getByText(/今日签到获得/)).toHaveCount(0)
    expect({ reads, writes }).toEqual({ reads: 2, writes: 1 })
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

  for (const afterCheckIn of [false, true]) {
    test(`${afterCheckIn ? '签到后刷新' : '首次加载'}会员资料超时后可独立重试，保留签到状态`, async ({ page }) => {
      let reads = 0
      let writes = 0
      let statusReads = 0
      await page.route('**/api/v1/member/profile', route => {
        if (++reads === (afterCheckIn ? 2 : 1)) return
        return route.fulfill({ json: { code: 200, data: { availablePoints: writes ? 43 : 37 } } })
      })
      await page.route('**/api/v1/member/check-in/status', route => {
        statusReads++
        return route.fulfill({ json: { code: 200, data: { checkedToday: false, pointsAwardedToday: 0 } } })
      })
      await page.route('**/api/v1/member/check-in', route => {
        writes++
        return route.fulfill({ json: { code: 200, data: { checkedToday: true, pointsAwardedToday: 6 } } })
      })

      await page.goto('/user')
      const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
      await expect(checkIn).toBeEnabled()
      if (afterCheckIn) {
        await expect(page.getByText('37', { exact: true })).toBeVisible()
        await checkIn.click()
        await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
      }
      await expect(page.getByText('会员资料加载中…')).toBeVisible()
      await expect(page.getByRole('alert')).toHaveText('会员资料加载超时', { timeout: 7000 })
      await expect(page.getByText('可用积分')).toHaveCount(0)
      await page.getByRole('button', { name: '重试加载会员资料' }).click()
      await expect(page.getByText(afterCheckIn ? '43' : '37', { exact: true })).toBeVisible()
      if (afterCheckIn) await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
      else await expect(checkIn).toBeEnabled()
      expect(writes).toBe(afterCheckIn ? 1 : 0)
      expect(statusReads).toBe(1)
    })
  }

  test('首次签到状态查询失败后重试发现已签到，重新读取服务端余额且不提交签到', async ({ page }) => {
    let profiles = 0
    let statusReads = 0
    let writes = 0
    await page.route('**/api/v1/member/profile', route => route.fulfill({
      json: { code: 200, data: { availablePoints: ++profiles === 1 ? 37 : 48 } },
    }))
    await page.route('**/api/v1/member/check-in/status', route => {
      if (++statusReads === 1) return route.abort()
      return route.fulfill({ json: { code: 200, data: { checkedToday: true, pointsAwardedToday: 6 } } })
    })
    await page.route('**/api/v1/member/check-in', route => {
      writes++
      return route.abort()
    })

    await page.goto('/user')
    await expect(page.getByText('37', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '重试查询签到状态' }).click()
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await expect(page.getByText('48', { exact: true })).toBeVisible()
    expect({ profiles, statusReads, writes }).toEqual({ profiles: 2, statusReads: 2, writes: 0 })
  })

  test('恢复可见后同步其他标签页的签到和服务端余额，不重复签到', async ({ page }) => {
    let checkedToday = false
    let profiles = 0
    let writes = 0
    await page.route('**/api/v1/member/profile', route => {
      profiles++
      return route.fulfill({ json: { code: 200, data: { availablePoints: checkedToday ? 48 : 37 } } })
    })
    await page.route('**/api/v1/member/check-in/status', route => route.fulfill({
      json: { code: 200, data: { checkedToday, pointsAwardedToday: checkedToday ? 6 : 0 } },
    }))
    await page.route('**/api/v1/member/check-in', route => {
      writes++
      return route.abort()
    })
    await page.goto('/user')
    await expect(page.getByText('37', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '每日签到' })).toBeEnabled()
    checkedToday = true
    await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await expect(page.getByText('48', { exact: true })).toBeVisible()
    expect({ profiles, writes }).toEqual({ profiles: 2, writes: 0 })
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

  test('签到响应丢失后只重试状态查询，确认后刷新积分并忽略旧资料', async ({ page }) => {
    let writes = 0
    let statusReads = 0
    let profileReads = 0
    let releaseOldProfile!: () => void
    const oldProfile = new Promise<void>(resolve => { releaseOldProfile = resolve })
    await page.route('**/api/v1/member/profile', async route => {
      const initial = ++profileReads === 1
      if (initial) await oldProfile
      await route.fulfill({ json: { code: 200, data: { availablePoints: initial ? 37 : 43 } } })
    })
    await page.route('**/api/v1/member/check-in/status', route => {
      if (++statusReads === 2) return route.abort()
      return route.fulfill({ json: {
        code: 200, data: { checkedToday: writes > 0, pointsAwardedToday: writes > 0 ? 6 : 0 },
      } })
    })
    await page.route('**/api/v1/member/check-in', route => {
      writes++
      return route.abort()
    })

    await page.goto('/user')
    const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
    await checkIn.click()
    await expect(page.getByText('签到结果待确认，请重试查询签到状态')).toBeVisible()
    await expect(checkIn).toHaveCount(0)
    await page.getByRole('button', { name: '重试查询签到状态' }).click()
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    await expect(page.getByText('今日签到获得 6 积分')).toBeVisible()
    await expect(page.getByText('43', { exact: true })).toBeVisible()
    const lateProfile = page.waitForResponse('**/api/v1/member/profile')
    releaseOldProfile()
    await (await lateProfile).finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(page.getByText('43', { exact: true })).toBeVisible()
    expect(writes).toBe(1)
    expect(statusReads).toBe(3)
  })

  test('签到回执不完整时查询到尚未签到，才可重新签到', async ({ page }) => {
    let writes = 0
    let reads = 0
    await page.route('**/api/v1/member/profile', route => route.fulfill({ json: { code: 200, data: { availablePoints: 4 } } }))
    await page.route('**/api/v1/member/check-in/status', route => {
      reads++
      return route.fulfill({ json: { code: 200, data: { checkedToday: false, pointsAwardedToday: 0 } } })
    })
    await page.route('**/api/v1/member/check-in', route => {
      return route.fulfill({ json: ++writes === 1 ? { code: 200 } : {
        code: 200, data: { checkedToday: true, pointsAwardedToday: 1 },
      } })
    })

    await page.goto('/user')
    const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
    await checkIn.click()
    await expect(page.getByText('今日尚未签到，可以重新签到')).toBeVisible()
    await expect(checkIn).toBeEnabled()
    expect(reads).toBe(2)
    expect(writes).toBe(1)
    await checkIn.click()
    await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
    expect(writes).toBe(2)
  })

  test('积分明细分页异常保留原页并允许重试', async ({ page }) => {
    const invalid = [{ total: 0 }, { records: [null], total: 0 }, { records: [1], total: 0 },
      { records: [], total: -1 }, { records: [], total: '' }, { records: [], total: '9007199254740992' }]
    await page.route('**/api/v1/member/points/transactions?*', route => {
      const current = new URL(route.request().url()).searchParams.get('page')
      const data = (current === '2' && invalid.shift()) || {
        records: [{ id: 1, remark: '积分第' + current + '页', direction: 'EARN', amount: 5, balanceAfter: 5 }], total: '35',
      }
      return route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/user/points')
    await page.getByRole('button', { name: '2', exact: true }).click()
    for (let attempt = 0; attempt < 6; attempt++) {
      await expect(page.getByRole('alert')).toBeVisible()
      await page.getByRole('button', { name: '重新加载' }).click()
    }
    await expect(page.getByText('积分第2页')).toBeVisible()
  })

  test('积分明细超时后重试当前页并忽略迟到的明细', async ({ page }) => {
    const requests: [string | null, string | null][] = []
    let deliverLateResponse!: () => Promise<void>
    await page.route('**/api/v1/member/points/transactions?*', async route => {
      const params = new URL(route.request().url()).searchParams
      requests.push([params.get('page'), params.get('size')])
      function respond(remark: string) {
        return route.fulfill({ json: { code: 200, data: {
          records: [{ id: remark, direction: 'EARN', amount: 5, balanceAfter: 5, remark }], total: 35,
        } } })
      }
      if (requests.length === 2) {
        deliverLateResponse = () => respond('迟到的积分记录')
        return
      }
      await respond(requests.length === 1 ? '第一页积分记录' : '第二页积分记录')
    })

    await page.goto('/user/points')
    await expect(page.getByText('第一页积分记录')).toBeVisible()
    await page.getByRole('button', { name: '2', exact: true }).click()
    await expect(page.getByRole('status')).toHaveText('积分明细加载中…')
    await expect(page.getByRole('alert')).toHaveText('积分明细加载超时', { timeout: 7000 })
    await page.getByRole('button', { name: '重新加载' }).click()
    await expect(page.getByText('第二页积分记录')).toBeVisible()
    await deliverLateResponse()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(page.getByText('第二页积分记录')).toBeVisible()
    await expect(page.getByText('迟到的积分记录')).toHaveCount(0)
    expect(requests).toEqual([['1', '20'], ['2', '20'], ['2', '20']])
  })

  test('切换账号后，迟到的签到确认不会改变当前账号的状态或积分', async ({ page }) => {
    let confirmingOldAccount = false
    let releaseOldStatus!: () => void
    const oldStatus = new Promise<void>(resolve => { releaseOldStatus = resolve })
    let profilesForNewAccount = 0
    const isOldAccount = (authorization?: string) => authorization === 'Bearer mock-token'
    await page.route('**/api/v1/member/profile', route => {
      const old = isOldAccount(route.request().headers().authorization)
      if (!old) profilesForNewAccount++
      return route.fulfill({ json: { code: 200, data: { availablePoints: old ? 37 : 12 } } })
    })
    await page.route('**/api/v1/member/check-in/status', async route => {
      const old = isOldAccount(route.request().headers().authorization)
      const checkedToday = old && confirmingOldAccount
      if (checkedToday) await oldStatus
      return route.fulfill({ json: { code: 200, data: { checkedToday, pointsAwardedToday: checkedToday ? 6 : 0 } } })
    })
    await page.route('**/api/v1/member/check-in', route => {
      confirmingOldAccount = true
      return route.fulfill({ status: 503, json: { code: 503 } })
    })

    await page.goto('/user')
    const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
    await expect(checkIn).toBeEnabled()
    const confirmation = page.waitForRequest('**/api/v1/member/check-in/status')
    await checkIn.click()
    await confirmation
    await expect(page.getByText('正在确认签到结果…')).toBeVisible()
    await page.evaluate(() => {
      const app = (document.getElementById('__nuxt') as any).__vue_app__
      const auth = app.config.globalProperties.$pinia._s.get('auth')
      auth.token = 'new-token'
      auth.username = 'new-user'
    })
    await expect(page.getByText('12', { exact: true })).toBeVisible()
    await expect(checkIn).toBeEnabled()
    const lateStatus = page.waitForResponse(response => response.url().endsWith('/member/check-in/status')
      && response.request().headers().authorization === 'Bearer mock-token')
    releaseOldStatus()
    await (await lateStatus).finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(checkIn).toBeEnabled()
    await expect(page.getByText('今日签到获得 6 积分')).toHaveCount(0)
    expect(profilesForNewAccount).toBe(1)
  })
})

test('真实签到写入成功后可恢复丢失的回执和积分', {
  tag: ['@live', '@live-web-check-in-reconcile'],
}, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const profilePath = '/api/v1/member/profile'
  const checkInPath = '/api/v1/member/check-in'
  const statusPath = `${checkInPath}/status`
  type CheckInStatus = { checkedToday: boolean; pointsAwardedToday: number }
  type MemberProfile = { availablePoints: string | number }

  const before = await gatewayData<MemberProfile>(await page.request.get(profilePath, { headers }))
  let writes = 0
  let statusReads = 0
  await page.route(`**${checkInPath}`, async route => {
    expect(route.request().method()).toBe('POST')
    writes++
    const written = await gatewayData<CheckInStatus>(await route.fetch({ maxRetries: 0 }))
    expect(written.checkedToday).toBe(true)
    expect(written.pointsAwardedToday).toBeGreaterThan(0)
    await route.abort()
  })
  await page.route(`**${statusPath}`, route => {
    if (++statusReads === 2) return route.abort()
    return route.continue()
  })

  await page.goto('/user')
  const pointsBalance = page.getByText('可用积分', { exact: true }).locator('..')
  await expect(pointsBalance.getByText(String(before.availablePoints), { exact: true })).toBeVisible()
  const checkIn = page.getByRole('button', { name: '每日签到', exact: true })
  await checkIn.click()
  await expect(page.getByText('签到结果待确认，请重试查询签到状态')).toBeVisible()
  await expect(checkIn).toHaveCount(0)

  const [recoveredResponse] = await Promise.all([
    page.waitForResponse(response => new URL(response.url()).pathname === statusPath),
    page.getByRole('button', { name: '重试查询签到状态' }).click(),
  ])
  const recovered = await gatewayData<CheckInStatus>(recoveredResponse)
  expect(recovered.checkedToday).toBe(true)
  expect(recovered.pointsAwardedToday).toBeGreaterThan(0)
  await expect(page.getByRole('button', { name: '今日已签到' })).toBeDisabled()
  await expect(page.getByText(`今日签到获得 ${recovered.pointsAwardedToday} 积分`)).toBeVisible()
  const expectedBalance = Number(before.availablePoints) + recovered.pointsAwardedToday
  await expect(pointsBalance.getByText(String(expectedBalance), { exact: true })).toBeVisible()
  expect({ writes, statusReads }).toEqual({ writes: 1, statusReads: 3 })
})
