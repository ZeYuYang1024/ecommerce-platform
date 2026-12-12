import { expect } from '@playwright/test'
import type { APIRequestContext, APIResponse, Page, Response } from '@playwright/test'

export async function gatewayData<T>(response: APIResponse | Response) {
  expect(response.ok(), `${response.url()} returned HTTP ${response.status()}`).toBeTruthy()
  const body = await response.json()
  expect(body.code, body.message).toBe(200)
  return body.data as T
}

export async function adminSession(request: APIRequestContext) {
  return gatewayData<{ token: string; username: string; type: string }>(
    await request.post('/api/v1/auth/admin/login', {
      data: { username: 'admin', password: 'admin123' },
    }),
  )
}

type Merchant = { id: string; name: string; status: number }

export async function prepareMerchant(request: APIRequestContext, shopName: string) {
  const admin = await adminSession(request)
  const headers = { Authorization: `Bearer ${admin.token}` }
  const merchantsPath = '/api/v1/admin/merchants'
  const size = 100
  let merchant: Merchant | undefined
  for (let page = 1; !merchant; page++) {
    const result = await gatewayData<{ total: string | number; records: Merchant[] }>(
      await request.get(merchantsPath, { headers, params: { page, size } }),
    )
    merchant = result.records.find(record => record.name === shopName)
    if (page * size >= Number(result.total)) break
  }

  merchant ??= await gatewayData<Merchant>(await request.post('/api/v1/merchants/register', {
    data: { name: shopName, contactName: 'Playwright', contactPhone: '13800000000', businessLicense: 'playwright-test' },
  }))
  expect([0, 1]).toContain(merchant.status)

  if (merchant.status === 0) {
    await gatewayData(await request.put(`${merchantsPath}/${merchant.id}/audit`, { headers, data: { action: 1 } }))
  }
  const { username } = await gatewayData<{ username: string }>(
    await request.post('/api/v1/admin/merchant-account', { headers, data: { merchantId: merchant.id } }),
  )
  return { username, password: `merchant_${merchant.id}`, merchantId: merchant.id }
}

export async function signInAdmin(page: Page) {
  const auth = await adminSession(page.request)
  await page.addInitScript(({ token, username, type }) => {
    localStorage.setItem('token', token)
    localStorage.setItem('username', username)
    localStorage.setItem('type', type)
  }, auth)
  return { Authorization: `Bearer ${auth.token}` }
}
