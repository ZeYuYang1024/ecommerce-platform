import { randomUUID } from 'node:crypto'
import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

test('管理端真实网关角色权限保留原有子权限并保存新增权限', async ({ page }) => {
  const headers = await signInAdmin(page)
  type Permission = { id: string; children?: Permission[] }
  type Role = { id: string; permissionIds: string[] }
  const api = '/api/v1/admin'
  const permissions = await gatewayData<Permission[]>(await page.request.get(`${api}/permissions`, { headers }))
  const parent = permissions.find(permission => permission.children?.length)!
  expect(parent, '测试需要至少一组父子权限').toBeDefined()
  const childIds = parent.children!.map(child => child.id)
  const extra = permissions.find(permission => !permission.children?.length)!
  expect(extra, '测试需要一个可独立选择的权限').toBeDefined()

  const code = `pw_${randomUUID().slice(0, 8)}`
  const role = await gatewayData<Role>(await page.request.post(`${api}/roles`, {
    headers, data: { code, name: code, permissionIds: childIds },
  }))
  const rolePath = `${api}/roles/${role.id}`
  try {
    const roleList = () => page.waitForResponse(response =>
      new URL(response.url()).pathname === `${api}/roles` && response.request().method() === 'GET')
    const listResponse = roleList()
    await page.goto('/roles')
    const list = await gatewayData<{ pages: string; records: Role[] }>(await listResponse)
    if (!list.records.some(record => record.id === role.id)) {
      const jump = page.locator('.el-pagination__jump input')
      await jump.fill(String(list.pages))
      await jump.press('Enter')
    }
    const row = page.getByRole('row').filter({ has: page.getByRole('cell', { name: code, exact: true }) })
    await row.getByRole('button', { name: '编辑' }).click()
    const node = (id: string) => page.locator(`[role="treeitem"][data-key="${id}"]`)
    await expect(node(parent.id)).toHaveAttribute('aria-checked', 'false')
    await node(parent.id).locator('.el-tree-node__expand-icon').first().click()
    for (const id of childIds) await expect(node(id)).toHaveAttribute('aria-checked', 'true')
    await node(extra.id).locator('.el-checkbox__inner').click()

    const saved = page.waitForResponse(response =>
      new URL(response.url()).pathname === rolePath && response.request().method() === 'PUT')
    const refreshed = roleList()
    await page.getByRole('button', { name: '保存', exact: true }).click()
    await gatewayData(await saved)
    const persisted = await gatewayData<{ records: Role[] }>(await refreshed)
    expect(persisted.records.find(record => record.id === role.id)?.permissionIds.sort())
      .toEqual([...childIds, extra.id].sort())
  } finally {
    await gatewayData(await page.request.delete(rolePath, { headers }))
  }
})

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

test('分页权限正确显示根级和子级，编辑时可以保留或清空图标', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const root = { id: '1987654321098765431', name: '订单管理', code: 'orders', type: 'api', parentId: '0', icon: 'List' }
  const child = { id: '1987654321098765432', name: '查看订单', code: 'orders:list', type: 'api', parentId: root.id }
  const records = [
    root,
    child,
    { id: '3', name: '商品管理', code: 'products', type: 'api', parentId: 0 },
    { id: '4', name: '用户管理', code: 'users', type: 'api', parentId: null },
  ]
  await page.route('**/api/v1/admin/permissions?*', route => route.fulfill({
    json: { code: 200, data: { records, total: '4' } },
  }))
  await page.route('**/api/v1/admin/permissions/*', route => {
    const id = new URL(route.request().url()).pathname.split('/').pop()
    Object.assign(records.find(record => record.id === id)!, route.request().postDataJSON())
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/permissions')
  const dialog = page.getByRole('dialog', { name: '编辑权限' })
  const parent = dialog.getByPlaceholder('根权限')
  const icon = dialog.getByPlaceholder('Element Plus 图标名')
  const edit = (name: string) => page.getByRole('row').filter({
    has: page.getByRole('cell', { name, exact: true }),
  }).getByRole('button', { name: '编辑' }).click()
  const save = async (id: string) => {
    const saved = page.waitForRequest(request => request.method() === 'PUT'
      && new URL(request.url()).pathname === `/api/v1/admin/permissions/${id}`)
    const refreshed = page.waitForResponse(response => response.request().method() === 'GET'
      && new URL(response.url()).pathname === '/api/v1/admin/permissions')
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    const payload = (await saved).postDataJSON()
    await refreshed
    await expect(dialog).toBeHidden()
    return payload
  }

  for (const name of ['商品管理', '用户管理']) {
    await edit(name)
    await expect(parent).toHaveValue('根权限')
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
  }

  await edit('└ 查看订单')
  expect(await save(child.id)).toMatchObject({ parentId: root.id })

  await edit('订单管理')
  await expect(parent).toHaveValue('根权限')
  await expect(icon).toHaveValue('List')
  await dialog.getByPlaceholder('权限名称').fill('订单中心')
  expect(await save(root.id)).toMatchObject({ name: '订单中心', icon: 'List' })

  await edit('订单中心')
  await expect(icon).toHaveValue('List')
  await icon.clear()
  expect(await save(root.id)).toMatchObject({ icon: '' })
  await edit('订单中心')
  await expect(icon).toHaveValue('')
})
