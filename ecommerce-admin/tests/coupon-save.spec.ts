import { expect, test } from '@playwright/test'

test('快速重复点击保存只创建一张优惠券', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  let submissions = 0
  await page.route(/\/api\/v1\/admin\/coupons(?:\?.*)?$/, route => {
    if (route.request().method() === 'POST') submissions++
    return route.fulfill({ json: { code: 200, data: { records: [], total: 0 } } })
  })
  await page.goto('/coupons')
  await page.getByRole('button', { name: '新建优惠券' }).click()
  const dialog = page.getByRole('dialog', { name: '新建优惠券' })
  await dialog.getByLabel('券名称').fill('单张测试券')
  await dialog.getByRole('button', { name: '保存' }).evaluate((button: HTMLButtonElement) => {
    button.click()
    button.click()
  })
  await expect(dialog).toBeHidden()
  expect(submissions).toBe(1)
})
