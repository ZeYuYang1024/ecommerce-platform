import { expect, test } from '@playwright/test'

test('homepage product fetch failure shows error and retry recovers product list', async ({ page }) => {
  let productCalls = 0
  await page.route('**/api/v1/products?page=1&size=12', route => {
    productCalls += 1
    if (productCalls === 1) return route.abort('failed')
    return route.fulfill({ json: { code: 200, data: { records: [{ id: 'retry-product', name: '恢复商品' }] } } })
  })
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '最新上架' })).toBeVisible()
  await expect(page.getByText('商品加载失败，请重试')).toBeVisible()
  await page.getByRole('button', { name: '重试加载商品' }).click()
  await expect(page.getByText('恢复商品')).toBeVisible()
  expect(productCalls).toBe(2)
})
