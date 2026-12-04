import { expect } from '@playwright/test'
import type { APIResponse, Page, Response } from '@playwright/test'

export async function gatewayData<T>(response: APIResponse | Response) {
  expect(response.ok(), `${response.url()} returned HTTP ${response.status()}`).toBeTruthy()
  const body = await response.json()
  expect(body.code, body.message).toBe(200)
  return body.data as T
}

export async function signInAdmin(page: Page) {
  const auth = await gatewayData<{ token: string; username: string; type: string }>(
    await page.request.post('/api/v1/auth/admin/login', {
      data: { username: 'admin', password: 'admin123' },
    }),
  )
  await page.addInitScript(({ token, username, type }) => {
    localStorage.setItem('token', token)
    localStorage.setItem('username', username)
    localStorage.setItem('type', type)
  }, auth)
  return { Authorization: `Bearer ${auth.token}` }
}
