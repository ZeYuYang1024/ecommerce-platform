import { randomUUID } from 'node:crypto'
import { expect } from '@playwright/test'
import type { APIResponse, Page, Response } from '@playwright/test'

export async function gatewayData<T>(response: APIResponse | Response) {
  expect(response.ok(), `${response.url()} returned HTTP ${response.status()}`).toBeTruthy()
  const body = await response.json()
  expect(body.code, body.message).toBe(200)
  return body.data as T
}

export async function registerBuyer(page: Page, baseURL: string, phone?: string) {
  const username = `e2e_${randomUUID().slice(0, 12)}`
  const { token } = await gatewayData<{ token: string }>(await page.request.post('/api/v1/auth/register', {
    data: { username, password: randomUUID().slice(0, 30), phone },
  }))
  await page.context().addCookies([
    { name: 'token', value: token, url: baseURL },
    { name: 'username', value: username, url: baseURL },
  ])
  return { headers: { Authorization: `Bearer ${token}` }, username }
}
