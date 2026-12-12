import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import { adminSession, gatewayData, prepareMerchant } from './liveGateway'

const platformPath = '/api/v1/admin/reconciliation'

type Batch = { id: string; status: number; totalOrderCount: number; totalPaymentCount: number }
type BatchDetail = Batch & { details: unknown[] }
type MerchantSession = { token: string; userId: string; username: string; type: string; merchantId: string }

test('merchant live smoke should show unavailable state for foreign reconciliation detail', async ({ page, request }) => {
  test.setTimeout(60000)

  const admin = await adminSession(request)
  const headers = { Authorization: `Bearer ${admin.token}` }
  const { records } = await gatewayData<{ records: Batch[] }>(await request.get(platformPath, { headers }))
  const batch = records.find(record => record.status === 1 && (record.totalOrderCount > 0 || record.totalPaymentCount > 0))
    ?? await gatewayData<Batch>(await request.post(`${platformPath}/run`, { headers }))
  const platformDetail = await gatewayData<BatchDetail>(
    await request.get(`${platformPath}/${batch.id}`, { headers }),
  )
  expect(platformDetail).toMatchObject({ id: batch.id, status: 1 })
  expect(platformDetail.details.length, '平台对账批次应包含真实明细').toBeGreaterThan(0)

  const { username, password, merchantId } = await prepareMerchant(request, 'Playwright 对账隔离测试店铺')
  const login = async () => gatewayData<MerchantSession>(
    await request.post('/api/v1/auth/admin/login', { data: { username, password } }),
  )
  const { userId } = await login()
  const userRolesPath = `/api/v1/admin/users/${userId}/roles`
  const rolesPath = '/api/v1/admin/roles'
  const permissions = await gatewayData<{ id: string; code: string }[]>(
    await request.get('/api/v1/admin/permissions', { headers }),
  )
  const permission = permissions.find(entry => entry.code === 'reconciliation')
  if (!permission) throw new Error('共享网关缺少对账权限定义')
  const roleIds = await gatewayData<string[]>(await request.get(userRolesPath, { headers }))
  const role = await gatewayData<{ id: string }>(await request.post(rolesPath, {
    headers,
    data: { name: 'Playwright 对账测试', code: `pw-recon-${randomUUID()}`, permissionIds: [permission.id] },
  }))

  try {
    await gatewayData(await request.put(userRolesPath, { headers, data: { roleIds: [...roleIds, role.id] } }))
    const auth = await login()
    expect(auth).toMatchObject({ username, type: 'merchant', merchantId })
    await page.addInitScript(({ token, username, type, merchantId }) => {
      localStorage.setItem('token', token)
      localStorage.setItem('username', username)
      localStorage.setItem('type', type)
      localStorage.setItem('merchantId', merchantId)
    }, auth)

    const detailPath = `/merchant/reconciliation/${batch.id}`
    const endpoint = `/api/v1/admin${detailPath}`
    const [detailResponse] = await Promise.all([
      page.waitForResponse(
        response => new URL(response.url()).pathname === endpoint && response.request().method() === 'GET',
        { timeout: 15000 },
      ),
      page.goto(detailPath),
    ])
    expect(detailResponse.ok(), `Merchant reconciliation returned HTTP ${detailResponse.status()}`).toBeTruthy()
    expect(await detailResponse.json()).toMatchObject({ code: 50010006 })
    await expect(page).toHaveURL(url => url.pathname === detailPath)
    await expect(page.locator('.detail-empty-title')).toHaveText('无法查看该对账记录')
    await expect(page.locator('.detail-empty-text')).toHaveText('对账记录不存在')
    await expect(page.locator('.summary-card')).toHaveCount(0)
  } finally {
    await gatewayData(await request.delete(`${rolesPath}/${role.id}`, { headers }))
  }
})
