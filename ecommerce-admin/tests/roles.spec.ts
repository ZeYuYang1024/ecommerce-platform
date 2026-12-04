import { test, expect } from '@playwright/test'

test('role permissions load for the selected role and are saved', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('username', 'admin')
  })

  await page.route('**/api/v1/admin/roles**', async (route) => {
    if (route.request().method() === 'PUT') {
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200 }) })
      return
    }

    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 200,
        data: {
          records: [
            { id: 1, name: '订单管理员', code: 'order_admin', permissionIds: [2] },
            { id: 2, name: '商品管理员', code: 'product_admin', permissionIds: [3] },
          ],
          total: 2,
        },
      }),
    })
  })

  await page.route('**/api/v1/admin/permissions', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 200,
        data: [
          { id: 2, name: '查看订单' },
          { id: 3, name: '管理商品' },
        ],
      }),
    })
  })

  let savedPermissions: number[] = []
  await page.route('**/api/v1/admin/roles/2', async (route) => {
    if (route.request().method() === 'PUT') {
      savedPermissions = route.request().postDataJSON().permissionIds
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200 }) })
      return
    }
    await route.fallback()
  })

  await page.goto('/roles')
  const orderRole = page.locator('.el-table__body tr').filter({ hasText: '订单管理员' })
  const productRole = page.locator('.el-table__body tr').filter({ hasText: '商品管理员' })

  await orderRole.getByRole('button', { name: '编辑' }).click()
  const orderPermission = page.locator('.el-tree-node').filter({ hasText: '查看订单' }).locator('.el-checkbox__input')
  const productPermission = page.locator('.el-tree-node').filter({ hasText: '管理商品' }).locator('.el-checkbox__input')
  await expect(orderPermission).toHaveClass(/is-checked/)
  await expect(productPermission).not.toHaveClass(/is-checked/)
  await page.getByRole('button', { name: '取消' }).click()

  await productRole.getByRole('button', { name: '编辑' }).click()
  await expect(orderPermission).not.toHaveClass(/is-checked/)
  await expect(productPermission).toHaveClass(/is-checked/)
  await page.getByRole('button', { name: '保存' }).click()

  await expect.poll(() => savedPermissions).toEqual([3])
})

test('editing a role waits for the permission tree and keeps its existing permissions', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/roles?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: 1, name: '订单管理员', permissionIds: [2] }], total: 1 } },
  }))
  let permissionRequests = 0
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({
    json: ++permissionRequests === 1
      ? { code: 503, message: '权限列表暂不可用' }
      : { code: 200, data: [{ id: 2, name: '订单管理', children: [{ id: 3, name: '取消订单' }] }] },
  }))
  await page.route('**/api/v1/admin/roles/1', route => route.fulfill({ json: { code: 200 } }))

  await page.goto('/roles')
  await page.getByRole('row').filter({ hasText: '订单管理员' }).getByRole('button', { name: '编辑' }).click()
  await page.getByPlaceholder('角色说明').fill('只修改描述')
  const save = page.getByRole('button', { name: '保存', exact: true })
  await expect(page.getByRole('alert')).toHaveText('权限列表暂不可用')
  await expect(save).toBeDisabled()
  await page.getByRole('button', { name: '重试' }).click()
  await expect(save).toBeEnabled()
  await page.locator('[role="treeitem"][data-key="2"] .el-tree-node__expand-icon').first().click()
  await expect(page.locator('[role="treeitem"][data-key="3"]')).toHaveAttribute('aria-checked', 'false')
  const saved = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/roles/1'))
  await save.click()
  expect((await saved).postDataJSON()).toMatchObject({ permissionIds: [2], description: '只修改描述' })
})

test('添加单个权限不会授予已勾选子权限的父权限', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const existingIds = ['1987654321098765432', '1987654321098765433']
  const parentId = '1987654321098765431'
  const addedId = '1987654321098765434'
  await page.route('**/api/v1/admin/roles?*', route => route.fulfill({
    json: { code: 200, data: { records: [{ id: '1', name: '订单管理员', permissionIds: existingIds }], total: 1 } },
  }))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({
    json: { code: 200, data: [
      {
        id: parentId,
        name: '订单管理',
        children: [{ id: existingIds[0], name: '查看订单' }, { id: existingIds[1], name: '取消订单' }],
      },
      { id: addedId, name: '查看商品' },
    ] },
  }))
  await page.route('**/api/v1/admin/roles/1', route => route.fulfill({ json: { code: 200 } }))

  await page.goto('/roles')
  await page.getByRole('row').filter({ hasText: '订单管理员' }).getByRole('button', { name: '编辑' }).click()
  const parent = page.locator(`[role="treeitem"][data-key="${parentId}"]`)
  await expect(parent).toHaveAttribute('aria-checked', 'false')
  await parent.locator('.el-tree-node__expand-icon').first().click()
  for (const id of existingIds) {
    await expect(parent.locator(`[role="treeitem"][data-key="${id}"]`)).toHaveAttribute('aria-checked', 'true')
  }
  await page.locator(`[role="treeitem"][data-key="${addedId}"] .el-checkbox__inner`).click()
  const saved = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/roles/1'))
  await page.getByRole('button', { name: '保存', exact: true }).click()
  expect((await saved).postDataJSON().permissionIds.sort()).toEqual([...existingIds, addedId])
})
