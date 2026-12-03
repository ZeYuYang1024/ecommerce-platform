import { test, expect } from '@playwright/test'

test('业务校验失败时保留知识文档草稿', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
  })
  await page.route('**/api/v1/admin/merchant/knowledge/**', route => {
    const response = route.request().method() === 'POST'
      ? { code: 96010, message: '分类暂不可用' }
      : { code: 0, data: { records: [], total: 0 } }
    const data = new URL(route.request().url()).pathname.endsWith('/categories') ? [] : response.data
    return route.fulfill({ json: { ...response, data } })
  })
  await page.goto('/merchant/knowledge')
  await page.getByRole('button', { name: '新建文档' }).click()
  const dialog = page.getByRole('dialog', { name: '新建文档' })
  await dialog.getByPlaceholder('文档标题').fill('已输入标题')
  await dialog.getByPlaceholder('文档正文内容...').fill('已输入内容')
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(page.getByText('分类暂不可用')).toBeVisible()
  await expect(dialog.getByPlaceholder('文档标题')).toHaveValue('已输入标题')
  await expect(dialog.getByPlaceholder('文档正文内容...')).toHaveValue('已输入内容')
})

test('merchant knowledge page should treat code 0 as success for knowledge responses', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  await page.route('**/api/v1/admin/merchant/knowledge/documents*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 0,
        data: {
          records: [
            {
              id: 101,
              title: 'Merchant Shipping Policy',
              categoryId: 9,
              categoryName: 'Merchant FAQ',
              status: 'published',
              chunkCount: 2,
              updateTime: '2026-05-16 23:53:00'
            }
          ],
          total: 1,
          current: 1,
          size: 20
        }
      })
    })
  })

  await page.route('**/api/v1/admin/merchant/knowledge/categories*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, data: [{ id: 9, name: 'Merchant FAQ' }] })
    })
  })

  await page.goto('/merchant/knowledge')
  await page.waitForTimeout(300)

  await expect(page.getByText('Merchant Shipping Policy')).toBeVisible()
  await expect(page.getByText('Merchant FAQ', { exact: true }).first()).toBeVisible()
})
