import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Page, Response } from '@playwright/test'
import { adminSession, gatewayData, prepareMerchant } from './liveGateway'

const loginPath = '/api/v1/auth/admin/login'
const rolesPath = '/api/v1/admin/roles'
const couponsPath = '/api/v1/admin/merchant/coupons'
const sessionsPath = '/api/v1/admin/merchant/seckill/sessions'
const itemsPath = '/api/v1/admin/merchant/seckill/items'

type Headers = { Authorization: string }
type MerchantSession = { userId: string; merchantId: string; type: string; token: string }
type MarketingRecord = { id: string; merchantId: string; name: string }
type MarketingPage = { records: MarketingRecord[]; total: number | string }

async function createMarketingRole(request: APIRequestContext, headers: Headers) {
  const path = '/api/v1/admin/permissions'
  type Permission = { id: string; code: string; children: Permission[] }
  const tree = await gatewayData<Permission[]>(await request.get(path, { headers }))
  function flatten(nodes: Permission[]): Permission[] {
    return nodes.flatMap(node => [node, ...flatten(node.children ?? [])])
  }
  const permissions = flatten(tree)
  const permissionIds: string[] = []
  // Older installations lack these gateway permission codes. Reuse the definitions
  // across runs because soft-deleting a permission still reserves its unique code.
  for (const [code, name] of [['coupons', '优惠券管理'], ['seckill', '秒杀管理']]) {
    const existing = permissions.find(entry => entry.code === code)
    const permission = existing ?? await gatewayData<Permission>(await request.post(path, {
      headers, data: { code, name, type: 'menu', path: `/${code}`, parentId: 0 },
    }))
    permissionIds.push(permission.id)
  }
  return gatewayData<{ id: string }>(await request.post(rolesPath, {
    headers, data: { name: 'Playwright 营销测试', code: `pw-marketing-${randomUUID()}`, permissionIds },
  }))
}

async function prepareShop(request: APIRequestContext, headers: Headers, roleId: string, label: string) {
  const { username, password, merchantId } = await prepareMerchant(request, `Playwright 营销隔离测试店铺 ${label}`)
  const credentials = { username, password }
  const auth = await gatewayData<MerchantSession>(await request.post(loginPath, { data: credentials }))
  expect(auth).toMatchObject({ type: 'merchant', merchantId })
  const path = `/api/v1/admin/users/${auth.userId}/roles`
  const roleIds = await gatewayData<string[]>(await request.get(path, { headers }))
  await gatewayData(await request.put(path, { headers, data: { roleIds: [...roleIds, roleId] } }))
  return { credentials, merchantId }
}

async function seedMarketing(request: APIRequestContext, auth: MerchantSession, label: string, count: number) {
  const headers = { Authorization: `Bearer ${auth.token}` }
  async function ensureRecords(path: string, inputs: { name: string; [key: string]: unknown }[]) {
    const { records } = await gatewayData<MarketingPage>(await request.get(path, { headers }))
    const result: MarketingRecord[] = []
    for (const data of inputs) {
      const record = records.find(row => row.name === data.name)
        ?? await gatewayData<MarketingRecord>(await request.post(path, { headers, data }))
      expect(record.merchantId).toBe(auth.merchantId)
      result.push(record)
    }
    return result
  }

  // Keep fixtures inactive and reuse them on the shared stack.
  const times = { startTime: '2025-01-01 00:00:00', endTime: '2025-01-02 00:00:00' }
  const coupons = await ensureRecords(couponsPath, Array.from({ length: count }, (_, i) => ({
    name: `Playwright 店铺${label}优惠券${i + 1}`, ...times, type: 'FLAT', discountAmount: 1, totalCount: 1, status: 0,
  })))
  const sessions = await ensureRecords(sessionsPath, [{ name: `Playwright 店铺${label}场次`, ...times, status: 2 }])
  const items = await ensureRecords(itemsPath, Array.from({ length: count }, (_, i) => ({
    name: `Playwright 店铺${label}秒杀商品${i + 1}`, sessionId: sessions[0].id, spuId: i + 1, skuId: i + 1,
    originalPrice: 2, seckillPrice: 1, stockCount: 0, remainingCount: 0, status: 0,
  })))
  return { coupons, sessions, items }
}

function waitForList(page: Page, path: string) {
  return page.waitForResponse(response => response.request().method() === 'GET'
    && new URL(response.url()).pathname === path)
}

async function expectTenantList(page: Page, response: Response, own: MarketingRecord[], other: MarketingRecord[]) {
  const { records, total } = await gatewayData<MarketingPage>(response)
  expect(Number(total)).toBe(own.length)
  for (const record of records) expect(record.merchantId).toBe(own[0].merchantId)
  for (const { id, name } of own) {
    expect(records).toContainEqual(expect.objectContaining({ id, name }))
    await expect(page.getByRole('cell', { name, exact: true })).toBeVisible()
  }
  for (const { name } of other) {
    expect(records.map(record => record.name)).not.toContain(name)
    await expect(page.locator('body')).not.toContainText(name)
  }
}

test('merchant live smoke for coupon and seckill tenant pages', async ({ page, request }) => {
  test.setTimeout(60000)
  const admin = await adminSession(request)
  const headers = { Authorization: `Bearer ${admin.token}` }
  const role = await createMarketingRole(request, headers)
  try {
    const shop = await prepareShop(request, headers, role.id, 'A')
    const otherShop = await prepareShop(request, headers, role.id, 'B')
    expect(shop.merchantId).not.toBe(otherShop.merchantId)
    const otherAuth = await gatewayData<MerchantSession>(await request.post(loginPath, { data: otherShop.credentials }))
    expect(otherAuth.merchantId).toBe(otherShop.merchantId)
    const other = await seedMarketing(request, otherAuth, 'B', 1)

    await page.goto('/login')
    await page.getByLabel('用户名').fill(shop.credentials.username)
    await page.getByLabel('密码', { exact: true }).fill(shop.credentials.password)
    const [login] = await Promise.all([
      page.waitForResponse(response => new URL(response.url()).pathname === loginPath),
      page.getByRole('button', { name: '登录', exact: true }).click(),
    ])
    const auth = await gatewayData<MerchantSession>(login)
    expect(auth).toMatchObject({ type: 'merchant', merchantId: shop.merchantId })
    await expect(page).toHaveURL(/\/merchant\/dashboard$/)
    const own = await seedMarketing(request, auth, 'A', 2)

    const [coupons] = await Promise.all([waitForList(page, couponsPath), page.goto('/merchant/coupons')])
    await expectTenantList(page, coupons, own.coupons, other.coupons)

    const [sessions, items] = await Promise.all([
      waitForList(page, sessionsPath),
      waitForList(page, itemsPath),
      page.goto('/merchant/seckill'),
    ])
    await expectTenantList(page, sessions, own.sessions, other.sessions)
    await page.getByRole('tab', { name: '秒杀商品' }).click()
    await expectTenantList(page, items, own.items, other.items)
  } finally {
    await gatewayData(await request.delete(`${rolesPath}/${role.id}`, { headers }))
  }
})
