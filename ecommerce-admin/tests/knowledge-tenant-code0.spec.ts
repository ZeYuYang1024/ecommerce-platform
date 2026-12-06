import { test, expect } from '@playwright/test'
import { signInAdmin } from './liveGateway'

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

test('商家可在保留文档草稿的同时创建并选中首个分类', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
  })
  const category = { id: '9007199254740993', name: '售后政策', code: 'after-sales' }
  const categorySubmissions: unknown[] = []
  await page.route('**/api/v1/admin/merchant/knowledge/categories', route => {
    if (route.request().method() === 'GET') return route.fulfill({ json: { code: 0, data: [] } })
    categorySubmissions.push(route.request().postDataJSON())
    return route.fulfill({ json: categorySubmissions.length === 1
      ? { code: 96010, message: '分类创建暂不可用' }
      : { code: 0, data: category } })
  })
  await page.route('**/api/v1/admin/merchant/knowledge/documents*', route => route.fulfill({ json: {
    code: 0, data: { records: [], total: 0 },
  } }))

  await page.goto('/merchant/knowledge')
  await page.getByRole('button', { name: '新建文档' }).click()
  const dialog = page.getByRole('dialog', { name: '新建文档' })
  const title = dialog.getByPlaceholder('文档标题')
  const content = dialog.getByPlaceholder('文档正文内容...')
  await title.fill('退换货规则')
  await content.fill('退换货流程说明')
  await dialog.getByRole('button', { name: '新建分类', exact: true }).click()
  const name = dialog.getByRole('textbox', { name: '分类名称' })
  const code = dialog.getByRole('textbox', { name: '分类编码' })
  const saveCategory = dialog.getByRole('button', { name: '保存分类' })

  await name.fill(` ${category.name} `)
  await code.fill('   ')
  await saveCategory.click()
  await expect(page.getByText('请输入分类名称和编码')).toBeVisible()
  expect(categorySubmissions).toHaveLength(0)

  await code.fill(` ${category.code} `)
  await saveCategory.click()
  await expect(page.getByText('分类创建暂不可用')).toBeVisible()
  await expect(title).toHaveValue('退换货规则')
  await expect(content).toHaveValue('退换货流程说明')
  await expect(name).toHaveValue(` ${category.name} `)
  await expect(code).toHaveValue(` ${category.code} `)

  await saveCategory.click()
  await expect(dialog.getByText(category.name, { exact: true })).toBeVisible()
  await expect(saveCategory).toBeHidden()
  expect(categorySubmissions).toEqual([
    { name: category.name, code: category.code },
    { name: category.name, code: category.code },
  ])

  const submission = page.waitForRequest(request => request.method() === 'POST' && request.url().endsWith('/documents'))
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  expect((await submission).postDataJSON()).toEqual({
    title: '退换货规则', categoryId: category.id, content: '退换货流程说明', sourceType: 'manual',
  })
  await expect(dialog).toBeHidden()
})

test('商家文档接受 code 0，创建可选择来源，编辑时来源只读', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
  })

  await page.route('**/api/v1/admin/merchant/knowledge/documents*', async (route) => {
    if (route.request().method() === 'POST') return route.fulfill({ json: { code: 0 } })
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
              content: 'Original document',
              sourceType: 'auto_sync',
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
  await page.route('**/api/v1/admin/merchant/knowledge/documents/101', route => route.fulfill({ json: { code: 0 } }))

  await page.route('**/api/v1/admin/merchant/knowledge/categories*', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, data: [{ id: 9, name: 'Merchant FAQ' }] })
    })
  })

  await page.goto('/merchant/knowledge')
  await expect(page.getByText('Merchant Shipping Policy')).toBeVisible()
  await expect(page.getByText('Merchant FAQ', { exact: true }).first()).toBeVisible()

  await page.getByRole('button', { name: '编辑', exact: true }).click()
  const edit = page.getByRole('dialog', { name: '编辑文档' })
  const source = edit.locator('.el-form-item').filter({ hasText: '来源' })
  await expect(source.getByText('自动同步')).toBeVisible()
  await expect(source.getByRole('combobox')).toHaveCount(0)
  await edit.getByPlaceholder('文档标题').fill('Updated Policy')
  const update = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/documents/101'))
  await edit.getByRole('button', { name: '保存' }).click()
  expect((await update).postDataJSON()).toEqual({
    title: 'Updated Policy', categoryId: 9, content: 'Original document', status: 'published',
  })
  await expect(edit).toBeHidden()

  await page.getByRole('button', { name: '新建文档' }).click()
  const create = page.getByRole('dialog', { name: '新建文档' })
  await create.getByPlaceholder('文档标题').fill('Imported Policy')
  await create.getByPlaceholder('文档正文内容...').fill('Imported document')
  await create.locator('.el-form-item').filter({ hasText: '分类' }).locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: 'Merchant FAQ' }).click()
  await create.locator('.el-form-item').filter({ hasText: '来源' }).locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: '批量导入' }).click()
  const submission = page.waitForRequest(request => request.method() === 'POST' && request.url().endsWith('/documents'))
  await create.getByRole('button', { name: '保存' }).click()
  expect((await submission).postDataJSON()).toEqual({
    title: 'Imported Policy', categoryId: 9, content: 'Imported document', sourceType: 'import',
  })
  await expect(create).toBeHidden()
})

test('知识文档筛选失败后按同一条件从真实网关重试 @live', async ({ page }) => {
  await signInAdmin(page)
  const drafts = (url: URL) => url.pathname === '/api/v1/admin/knowledge/documents'
    && url.searchParams.get('status') === 'draft'
  await page.route(drafts, route => route.fulfill({
    status: 503, json: { message: '文档筛选暂不可用' },
  }), { times: 1 })

  await page.goto('/knowledge')
  await page.locator('.filter-row .el-select').last().click()
  await page.getByRole('option', { name: '草稿' }).click()
  const error = page.getByRole('alert')
  await expect(error).toHaveText('文档筛选暂不可用')
  await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)

  const retried = page.waitForResponse(response => drafts(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  const response = await retried
  expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual({ page: '1', size: '20', status: 'draft' })
  expect(response.ok(), `知识文档列表返回 HTTP ${response.status()}`).toBeTruthy()
  const { code, data }: { code: number; data: { records: { title: string }[]; total: string | number } } = await response.json()
  expect(code).toBe(0)
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-loading-mask')).toBeHidden()
  await expect(page.locator('.el-table__body tbody tr td:nth-child(2)')).toHaveText(data.records.map(row => row.title))
  await expect(page.locator('.el-pagination__total')).toContainText(String(data.total))
})
