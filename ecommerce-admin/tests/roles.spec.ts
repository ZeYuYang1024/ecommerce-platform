import { randomUUID } from 'node:crypto'
import { test, expect } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'

const rolesPath = '/api/v1/admin/roles'
const isRoleList = (url: URL) => url.pathname === rolesPath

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

test('角色列表加载失败后按原条件从真实网关重试', async ({ page }) => {
  await signInAdmin(page)
  await page.route(isRoleList, route => route.fulfill({
    status: 503, json: { message: '角色列表暂不可用' },
  }), { times: 1 })

  await page.goto('/roles')
  const error = page.getByRole('alert')
  await expect(error).toHaveText('角色列表暂不可用')
  const retried = page.waitForResponse(response => isRoleList(new URL(response.url())))
  await page.getByRole('button', { name: '重试', exact: true }).click()

  const response = await retried
  expect(Object.fromEntries(new URL(response.url()).searchParams)).toEqual({ page: '1', size: '10' })
  const data = await gatewayData<{ records: { name: string }[]; total: string | number }>(response)
  await expect(error).toHaveCount(0)
  await expect(page.locator('.el-loading-mask')).toBeHidden()
  await expect(page.locator('.el-table__body tbody tr td:first-child')).toHaveText(data.records.map(role => role.name))
  await expect(page.locator('.el-pagination__total')).toContainText(String(data.total))
})

test('迟到的角色列表响应不会覆盖当前页或结束加载', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({ json: { code: 200, data: [] } }))
  const releases: Record<string, () => void> = {}
  const pending = new Map(['2', '3', '4'].map(number => [number, new Promise<void>(resolve => {
    releases[number] = resolve
  })]))
  const isPage = (requestUrl: string, number: string) => {
    const url = new URL(requestUrl)
    return isRoleList(url) && url.searchParams.get('page') === number
  }
  await page.route(isRoleList, async route => {
    const number = new URL(route.request().url()).searchParams.get('page')!
    await pending.get(number)
    if (number === '3') return route.fulfill({ status: 503, json: { message: '第 3 页加载失败' } })
    const total = number === '2' ? 25 : 42
    return route.fulfill({ json: { code: 200, data: { records: [{ id: number, name: `角色-${number}` }], total } } })
  })

  try {
    await page.goto('/roles')
    await expect(page.getByRole('cell', { name: '角色-1' })).toBeVisible()
    const pager = page.locator('.el-pager')
    for (const number of ['2', '3', '4']) {
      const requested = page.waitForRequest(request => isPage(request.url(), number))
      await pager.getByText(number, { exact: true }).click()
      await requested
    }

    const finishPage = async (number: string) => {
      const response = page.waitForResponse(response => isPage(response.url(), number))
      releases[number]()
      await (await response).finished()
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    }
    await finishPage('3')
    await expect(page.getByRole('alert')).toHaveCount(0)
    const loading = page.locator('.el-table .el-loading-mask')
    await expect(loading).toBeVisible()
    await expect(loading).not.toHaveClass(/el-loading-fade-leave/)

    const currentRole = page.getByRole('cell', { name: '角色-4' })
    releases['4']()
    await expect(currentRole).toBeVisible()
    await expect(loading).toBeHidden()
    await finishPage('2')
    await expect(currentRole).toBeVisible()
    await expect(pager.locator('.is-active')).toHaveText('4')
    await expect(page.locator('.el-pagination__total')).toContainText('42')
  } finally {
    Object.values(releases).forEach(release => release())
  }
})

test('角色列表业务和 HTTP 错误都可重试当前页和每页条数', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({ json: { code: 200, data: [] } }))
  const secondPageQueries: Record<string, string>[] = []
  await page.route(isRoleList, route => {
    const params = new URL(route.request().url()).searchParams
    const number = params.get('page')
    if (number === '2') {
      secondPageQueries.push(Object.fromEntries(params))
      if (secondPageQueries.length === 1) return route.fulfill({ json: { code: 503, message: '角色查询失败' } })
      if (secondPageQueries.length === 2) return route.fulfill({ status: 503, body: '' })
    }
    return route.fulfill({ json: { code: 200, data: { records: [{ id: number, name: `角色-${number}` }], total: 42 } } })
  })

  await page.goto('/roles')
  const firstRole = page.getByRole('cell', { name: '角色-1' })
  await expect(firstRole).toBeVisible()
  await page.locator('.el-pagination__sizes .el-select').click()
  await page.getByRole('option', { name: '20条/页' }).click()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  const error = page.getByRole('alert')
  const retry = page.getByRole('button', { name: '重试', exact: true })
  await expect(error).toHaveText('角色查询失败')
  await expect(firstRole).toHaveCount(0)
  await retry.click()
  await expect(error).toHaveText('角色列表加载失败')
  await retry.click()
  await expect(page.getByRole('cell', { name: '角色-2' })).toBeVisible()
  await expect(error).toHaveCount(0)
  expect(secondPageQueries).toEqual(Array(3).fill({ page: '2', size: '20' }))
})

test('删除角色失败保留记录并显示错误，成功后才刷新列表', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({ json: { code: 200, data: [] } }))
  let deleteRequests = 0
  let listRequests = 0
  await page.route(isRoleList, route => {
    listRequests++
    const records = deleteRequests === 3 ? [] : [{ id: 1, name: '订单管理员' }]
    return route.fulfill({ json: { code: 200, data: { records, total: records.length } } })
  })
  await page.route(`**${rolesPath}/1`, route => {
    deleteRequests++
    if (deleteRequests === 1) return route.fulfill({ json: { code: 409, message: '角色仍被使用' } })
    if (deleteRequests === 2) return route.fulfill({ status: 503, json: { message: '删除服务暂不可用' } })
    return route.fulfill({ json: { code: 200 } })
  })

  await page.goto('/roles')
  const row = page.getByRole('row').filter({ hasText: '订单管理员' })
  const removeRole = async () => {
    await row.getByRole('button', { name: '删除', exact: true }).click()
    await page.locator('.el-popconfirm__action .el-button--primary').click()
  }
  for (const message of ['角色仍被使用', '删除服务暂不可用']) {
    await removeRole()
    await expect(page.getByText(message, { exact: true })).toBeVisible()
    await expect(row).toBeVisible()
    expect(listRequests).toBe(1)
  }
  await removeRole()
  await expect(row).toHaveCount(0)
  expect(listRequests).toBe(2)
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

for (const { path, label } of [
  { path: '/roles', label: '角色' },
  { path: '/permissions', label: '权限' },
]) {
  test(`${label}保存失败保留草稿，重试期间禁止关闭、切换草稿和重复提交`, async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
    const records = [
      { id: '1', name: '订单管理', code: 'orders', type: 'api', permissionIds: ['3'] },
      { id: '2', name: '商品管理', code: 'products', type: 'api' },
    ]
    await page.route(`**/api/v1/admin${path}?*`, route => route.fulfill({
      json: { code: 200, data: { records, total: records.length } },
    }))
    await page.route('**/api/v1/admin/permissions', route => route.fulfill({
      json: { code: 200, data: [{ id: '3', name: '查看订单' }, { id: '4', name: '修改订单' }] },
    }))
    let release!: () => void
    const pending = new Promise<void>(resolve => { release = resolve })
    const submissions: unknown[] = []
    await page.route(`**/api/v1/admin${path}/1`, async route => {
      submissions.push(route.request().postDataJSON())
      if (submissions.length === 1) return route.fulfill({ json: { code: 409, message: '名称已存在' } })
      await pending
      return route.fulfill({ json: { code: 200 } })
    })

    await page.goto(path)
    const edit = page.getByRole('button', { name: '编辑', exact: true })
    await edit.first().click()
    const dialog = page.getByRole('dialog', { name: `编辑${label}` })
    const name = dialog.getByPlaceholder(`${label}名称`)
    const save = dialog.getByRole('button', { name: '保存', exact: true })
    const cancel = dialog.getByRole('button', { name: '取消' })
    const extra = dialog.getByRole('treeitem').filter({ hasText: '修改订单' })
    await name.fill('订单维护')
    if (path === '/roles') await extra.locator('.el-checkbox__inner').click()
    await save.click()
    await expect(page.getByText('名称已存在', { exact: true })).toBeVisible()
    await expect(name).toHaveValue('订单维护')
    await expect(cancel).toBeEnabled()
    if (path === '/roles') {
      await expect(extra.getByRole('checkbox')).toBeEnabled()
      await expect(extra.getByRole('checkbox')).toBeChecked()
    }
    await name.fill('订单维护组')
    try {
      await save.evaluate((button: HTMLButtonElement) => {
        button.click()
        button.click()
      })
      await expect(save).toBeDisabled()
      await expect(cancel).toBeDisabled()
      await expect(name).toBeDisabled()
      await expect(dialog.locator('.el-dialog__headerbtn')).toBeHidden()
      if (path === '/roles') {
        await expect(extra.getByRole('checkbox')).toBeDisabled()
        await extra.getByText('修改订单').click()
        await expect(extra.getByRole('checkbox')).toBeChecked()
      }
      await page.keyboard.press('Escape')
      await page.mouse.click(5, 5)
      await edit.last().dispatchEvent('click')
      await page.getByRole('button', { name: `新增${label}`, exact: true }).dispatchEvent('click')
      await expect(dialog).toBeVisible()
      await expect(name).toHaveValue('订单维护组')
      await expect.poll(() => submissions.length).toBe(2)
    } finally {
      release()
    }
    await expect(page.getByText('更新成功', { exact: true })).toBeVisible()
    await expect(dialog).toBeHidden()
    const permissions = path === '/roles' ? { permissionIds: ['3', '4'] } : {}
    expect(submissions).toMatchObject([
      { name: '订单维护', ...permissions },
      { name: '订单维护组', ...permissions },
    ])
  })
}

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
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({
    json: { code: 200, data: [{ ...root, children: [child] }, ...records.slice(2)] },
  }))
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
    const refreshed = page.waitForResponse(response => new URL(response.url()).searchParams.has('page')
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

test('权限列表使用完整权限树显示跨页祖先的层级和父级名称', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  const root = { id: '1987654321098765431', name: '订单管理', parentId: '0', type: 'api' }
  const parent = { id: '1987654321098765432', name: '查看订单', parentId: root.id, type: 'api' }
  const leaf = { id: '1987654321098765433', name: '查看明细', parentId: parent.id, type: 'api' }
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({
    json: { code: 200, data: [{ ...root, children: [{ ...parent, children: [leaf] }] }] },
  }))
  await page.route('**/api/v1/admin/permissions?*', route => {
    const { searchParams } = new URL(route.request().url())
    const records = searchParams.get('page') === '2' ? [leaf] : [root, parent]
    return route.fulfill({ json: { code: 200, data: { records, total: '11' } } })
  })
  await page.route(`**/api/v1/admin/permissions/${leaf.id}`, route => route.fulfill({ json: { code: 200 } }))

  await page.goto('/permissions')
  await expect(page.getByRole('cell', { name: root.name, exact: true }).locator('span')).toHaveCSS('padding-left', '0px')
  await expect(page.getByRole('cell', { name: `└ ${parent.name}`, exact: true }).locator('span')).toHaveCSS('padding-left', '24px')
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  const leafCell = page.getByRole('cell', { name: `└ ${leaf.name}`, exact: true })
  await expect(leafCell.locator('span')).toHaveCSS('padding-left', '48px')
  await expect(page.getByRole('cell', { name: `└ ${parent.name}`, exact: true })).toHaveCount(0)
  await expect(page.locator('.el-pagination__total')).toContainText('11')

  await page.getByRole('row').filter({ has: leafCell }).getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑权限' })
  await expect(dialog.getByPlaceholder('根权限')).toHaveValue(parent.name)
  const saved = page.waitForRequest(request => request.method() === 'PUT'
    && new URL(request.url()).pathname === `/api/v1/admin/permissions/${leaf.id}`)
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  expect((await saved).postDataJSON()).toMatchObject({ parentId: parent.id })
  await expect(dialog).toBeHidden()
})

test('权限列表忽略迟到的响应，加载失败后按原页码和每页条数重试', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({ json: { code: 200, data: [] } }))
  const listUrl = '**/api/v1/admin/permissions?*'
  let releaseSecond!: () => void
  const pendingSecond = new Promise<void>(resolve => { releaseSecond = resolve })
  const pageThreeQueries: Record<string, string>[] = []
  await page.route(listUrl, async route => {
    const params = new URL(route.request().url()).searchParams
    const number = params.get('page')
    if (number === '2') await pendingSecond
    if (number === '3') {
      pageThreeQueries.push(Object.fromEntries(params))
      if (pageThreeQueries.length === 1) {
        return route.fulfill({ json: { code: 503, message: '权限查询暂不可用' } })
      }
      if (pageThreeQueries.length === 2) return route.fulfill({ status: 503 })
    }
    return route.fulfill({
      json: { code: 200, data: { records: [{ id: number, name: `权限-${number}` }], total: '61' } },
    })
  })

  try {
    await page.goto('/permissions')
    await expect(page.getByRole('cell', { name: '权限-1' })).toBeVisible()
    await page.locator('.el-pagination__sizes .el-select').click()
    await page.getByRole('option', { name: '20条/页' }).click()
    const pager = page.locator('.el-pager')
    const secondRequested = page.waitForRequest(request =>
      new URL(request.url()).searchParams.get('page') === '2')
    await pager.getByText('2', { exact: true }).click()
    await secondRequested
    await pager.getByText('3', { exact: true }).click()
    const error = page.getByRole('alert')
    const retry = page.getByRole('button', { name: '重试', exact: true })
    await expect(error).toHaveText('权限查询暂不可用')
    await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)

    await retry.click()
    await expect(error).toHaveText('权限列表加载失败')
    await retry.click()
    const currentPermission = page.getByRole('cell', { name: '权限-3' })
    await expect(currentPermission).toBeVisible()
    const lateResponse = page.waitForResponse(response =>
      new URL(response.url()).searchParams.get('page') === '2')
    releaseSecond()
    await (await lateResponse).finished()
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
    await expect(currentPermission).toBeVisible()
    await expect(page.getByRole('cell', { name: '权限-2' })).toHaveCount(0)
    await expect(error).toHaveCount(0)
    expect(pageThreeQueries).toEqual(Array(3).fill({ page: '3', size: '20' }))
  } finally {
    releaseSecond()
  }
})

test('权限列表空结果显示服务端返回的零条记录', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.route('**/api/v1/admin/permissions', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/api/v1/admin/permissions?*', route => {
    const size = new URL(route.request().url()).searchParams.get('size')
    const data = size === '20'
      ? { records: [], total: '0' }
      : { records: [{ id: '1', name: '旧权限' }], total: '1' }
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/permissions')
  await expect(page.getByRole('cell', { name: '旧权限' })).toBeVisible()
  await page.locator('.el-pagination__sizes .el-select').click()
  await page.getByRole('option', { name: '20条/页' }).click()
  await expect(page.getByText('暂无数据', { exact: true })).toBeVisible()
  await expect(page.locator('.el-pagination__total')).toContainText('0')
})
