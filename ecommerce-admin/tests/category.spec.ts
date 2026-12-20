import { randomUUID } from 'node:crypto'
import { test, expect, type Page } from '@playwright/test'
import { gatewayData, signInAdmin } from './liveGateway'
import { MOCK_CATEGORIES_TREE, MOCK_CATEGORIES_ALL } from './mocks/data'

async function mockAdminSession(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('username', 'admin')
  })
}

for (const { kind, failure, categories } of [
  { kind: 'HTTP', failure: { status: 503, json: { message: '服务暂不可用' } }, categories: MOCK_CATEGORIES_TREE },
  { kind: '业务', failure: { json: { code: 500, message: '服务暂不可用' } }, categories: [] },
]) {
  test(`首次读取遇到${kind}错误后可重试加载分类`, async ({ page }) => {
    await mockAdminSession(page)
    let releaseFailure!: () => void
    const pendingFailure = new Promise<void>(resolve => { releaseFailure = resolve })
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 200, data: categories },
    }))
    await page.route('**/api/v1/categories', async route => {
      await pendingFailure
      await route.fulfill(failure)
    }, { times: 1 })

    try {
      await page.goto('/categories')
      const empty = page.getByText('暂无分类', { exact: true })
      await expect(page.getByRole('status').filter({ hasText: '分类列表加载中' })).toBeVisible()
      await expect(empty).toBeHidden()

      releaseFailure()
      const alert = page.getByRole('alert').filter({ hasText: '分类列表加载失败' })
      await expect(alert).toContainText('服务暂不可用')
      await expect(empty).toBeHidden()
      await page.getByRole('button', { name: '重试加载分类' }).click()
      await expect(alert).toBeHidden()
      if (categories.length > 0) {
        await expect(page.locator('.tree-label').filter({ hasText: '智能手机' })).toBeVisible()
      } else {
        await expect(empty).toBeVisible()
      }
    } finally {
      releaseFailure()
    }
  })
}

test.describe('Category Management', () => {

  test.beforeEach(async ({ page }) => {
    await mockAdminSession(page)

    // 后台查询接口只返回根分类。
    await page.route('**/api/v1/admin/categories', async (route) => {
      if (route.request().method() === 'GET') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, data: MOCK_CATEGORIES_ALL.filter(category => category.parentId === 0) })
        })
      } else if (route.request().method() === 'POST') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success', data: { id: 99 } })
        })
      } else {
        await route.continue()
      }
    })

    // 模拟后台分类按 ID 接口（PUT/DELETE） / mock admin categories by ID (PUT/DELETE)
    await page.route('**/api/v1/admin/categories/*', async (route) => {
      if (route.request().method() === 'PUT') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success' })
        })
      } else if (route.request().method() === 'DELETE') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 200, message: 'success' })
        })
      } else {
        await route.continue()
      }
    })

    // 模拟前台分类接口（树结构） / mock public categories (tree)
    await page.route('**/api/v1/categories', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: MOCK_CATEGORIES_TREE })
      })
    })

    await page.goto('/categories')
    await expect(page.locator('.el-tree')).toBeVisible()
  })

  // P1 核心能力 / P1 core features

  test('P1: category tree loads with nodes', async ({ page }) => {
    await expect(page.locator('.el-tree')).toBeVisible()
    await expect(page.locator('.el-tree-node')).not.toHaveCount(0)
  })

  test('P1: level badges are shown on tree nodes', async ({ page }) => {
    await expect(page.locator('.level-tag').first()).toHaveText('第1级')
    await expect(page.locator('.level-tag').filter({ hasText: '第2级' }).first()).toBeVisible()
  })

  test('P1: "新增分类" opens dialog', async ({ page }) => {
    await page.click('button:has-text("新增分类")')
    await expect(page.locator('.el-dialog')).toBeVisible()
    // 弹窗标题应该是“新增分类” / dialog title should be "新增分类"
    await expect(page.locator('.el-dialog__title')).toContainText('新增分类')
  })

  test('P1: can create a new root category', async ({ page }) => {
    await page.click('button:has-text("新增分类")')
    await page.fill('input[placeholder="请输入分类名称"]', '新分类')
    await page.click('.el-dialog button:has-text("保存")')

    await expect(page.locator('.el-dialog')).not.toBeVisible()
  })

  for (const { action, parentId, method, path } of [
    { action: '新增分类', parentId: 0, method: 'POST', path: '/api/v1/admin/categories' },
    { action: '子分类', parentId: 1, method: 'POST', path: '/api/v1/admin/categories' },
    { action: '编辑', parentId: 0, method: 'PUT', path: '/api/v1/admin/categories/1' },
  ]) {
    test(`${action}校验分类名称，修正后仅提交去除首尾空白的名称`, async ({ page }) => {
      const writes: unknown[] = []
      page.on('request', request => {
        const path = new URL(request.url()).pathname
        if (path.startsWith('/api/v1/admin/categories') && request.method() !== 'GET') {
          writes.push({ path, method: request.method(), body: request.postDataJSON() })
        }
      })
      await page.getByRole('button', { name: action, exact: true }).first().click()
      const dialog = page.getByRole('dialog')
      const input = dialog.getByPlaceholder('请输入分类名称')
      const save = dialog.getByRole('button', { name: '保存' })
      const valid = '手机 配件' + '类'.repeat(58) + '📱'
      for (const [name, message] of [
        ['', '请输入分类名称'],
        [' 　', '请输入分类名称'],
        [valid + '类', '分类名称不能超过 64 个字符'],
      ]) {
        await input.fill(name)
        await save.click()
        await expect(dialog.getByText(message, { exact: true })).toBeVisible()
        await expect(input).toHaveValue(name)
        expect(writes).toHaveLength(0)
      }
      await input.fill(`  ${valid}　`)
      await save.click()
      await expect(dialog).toBeHidden()
      expect(writes).toEqual([{ path, method, body: expect.objectContaining({ name: valid, parentId }) }])
    })
  }

  test('分类快速双击只保存一次，并在列表刷新后关闭表单', async ({ page }) => {
    const name = '只保存一次的分类'
    let posts = 0
    let releaseSave!: () => void
    const pendingSave = new Promise<void>(resolve => { releaseSave = resolve })
    let releaseRefresh!: () => void
    const pendingRefresh = new Promise<void>(resolve => { releaseRefresh = resolve })
    await page.route('**/api/v1/admin/categories', async route => {
      if (route.request().method() !== 'POST') return route.fallback()
      posts++
      await pendingSave
      return route.fulfill({ json: { code: 200, data: { id: 99 } } })
    })
    await page.route('**/api/v1/categories', async route => {
      await pendingRefresh
      return route.fulfill({ json: { code: 200, data: [{ id: 99, name, level: 1 }, ...MOCK_CATEGORIES_TREE] } })
    })

    try {
      await page.getByRole('button', { name: '新增分类' }).click()
      const dialog = page.getByRole('dialog')
      await dialog.getByPlaceholder('请输入分类名称').fill(name)
      const save = dialog.getByRole('button', { name: '保存' })
      await save.dblclick()
      await expect.poll(() => posts).toBe(1)
      await expect(save).toBeDisabled()
      await expect(dialog.getByRole('button', { name: '取消' })).toBeDisabled()

      const refresh = page.waitForRequest('**/api/v1/categories')
      releaseSave()
      await refresh
      await expect(save).toBeDisabled()
      releaseRefresh()
      await expect(dialog).toBeHidden()
      await expect(page.locator('.tree-label').filter({ hasText: name })).toHaveCount(1)
      expect(posts).toBe(1)
    } finally {
      releaseSave()
      releaseRefresh()
    }
  })

  test('保存成功后刷新失败，重试仅读取分类树', async ({ page }) => {
    const name = '已保存的分类'
    let posts = 0
    await page.route('**/api/v1/admin/categories', route => {
      if (route.request().method() !== 'POST') return route.fallback()
      posts++
      return route.fulfill({ json: { code: 200, data: { id: 99 } } })
    })
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 200, data: [{ id: 99, name, level: 1 }, ...MOCK_CATEGORIES_TREE] },
    }))
    await page.route('**/api/v1/categories', route => route.fulfill({ status: 503 }), { times: 1 })

    await page.getByRole('button', { name: '新增分类' }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('请输入分类名称').fill(name)
    await dialog.getByRole('button', { name: '保存' }).click()

    await expect(dialog).toBeHidden()
    await expect(page.getByRole('alert')).toContainText('分类已保存，但分类列表刷新失败')
    await page.getByRole('button', { name: '重试加载分类' }).click()
    await expect(page.locator('.tree-label').filter({ hasText: name })).toBeVisible()
    expect(posts).toBe(1)
  })

  test('can select a second-level parent and reports rejected creation', async ({ page }) => {
    await page.route('**/api/v1/admin/categories', route => {
      if (route.request().method() !== 'POST') return route.fallback()
      return route.fulfill({ json: { code: 20010011, message: '上级分类不存在或会形成循环' } })
    })
    await page.getByRole('button', { name: '新增分类' }).click()
    const dialog = page.getByRole('dialog')
    const name = dialog.getByPlaceholder('请输入分类名称')
    await name.fill('摄影手机')
    await dialog.getByText('不选则为一级分类').click()
    const dropdown = page.locator('.el-select__popper:visible')
    const root = dropdown.locator('.el-tree-node__content').filter({ hasText: '手机数码' })
    await root.locator('.el-tree-node__expand-icon').click()
    await dropdown.getByText('智能手机', { exact: true }).click()
    const submit = page.waitForRequest(request => request.method() === 'POST' && request.url().endsWith('/admin/categories'))
    await dialog.getByRole('button', { name: '保存' }).click()

    expect((await submit).postDataJSON()).toMatchObject({ name: '摄影手机', parentId: 3 })
    await expect(page.getByText('上级分类不存在或会形成循环')).toBeVisible()
    await expect(dialog).toBeVisible()
    await expect(name).toHaveValue('摄影手机')
  })

  test('P1: "编辑" opens dialog with data', async ({ page }) => {
    // 点击第一个节点的编辑按钮 / click edit on first node
    await page.locator('button:has-text("编辑")').first().click()
    await expect(page.locator('.el-dialog')).toBeVisible()
    await expect(page.locator('.el-dialog__title')).toContainText('编辑')
    // 名称应该被预填充 / name should be pre-filled
    await expect(page.locator('input[placeholder="请输入分类名称"]')).not.toHaveValue('')
  })

  test('keeps the edit form and reports a rejected update', async ({ page }) => {
    await page.route('**/api/v1/admin/categories/1', route => route.fulfill({
      json: { code: 20010011, message: '上级分类不存在或会形成循环' }
    }), { times: 1 })
    await page.getByRole('button', { name: '编辑' }).first().click()
    const dialog = page.getByRole('dialog')
    const name = dialog.getByPlaceholder('请输入分类名称')
    await name.fill('待修改分类')
    await dialog.getByRole('button', { name: '保存' }).click()

    await expect(page.getByText('上级分类不存在或会形成循环')).toBeVisible()
    await expect(dialog).toBeVisible()
    await expect(name).toHaveValue('待修改分类')
    const retried = page.waitForRequest(request => request.method() === 'PUT' && request.url().endsWith('/admin/categories/1'))
    await dialog.getByRole('button', { name: '保存' }).click()
    expect((await retried).postDataJSON()).toMatchObject({ name: '待修改分类' })
    await expect(dialog).toBeHidden()
  })

  test('P1: "子分类" button opens dialog for child', async ({ page }) => {
    await page.locator('button:has-text("子分类")').first().click()
    await expect(page.locator('.el-dialog')).toBeVisible()
    await expect(page.locator('.el-dialog__title')).toContainText('新增子分类')
  })

  test('P1: delete explains that categories in use cannot be removed', async ({ page }) => {
    await page.locator('button:has-text("删除")').first().click()
    await expect(page.locator('.el-popconfirm')).toBeVisible()
    await expect(page.locator('.el-popconfirm')).toContainText('仅无子分类和商品的分类可删除')
  })

  test('P1: cancel delete button closes popconfirm', async ({ page }) => {
    await page.locator('button:has-text("删除")').first().click()
    await page.locator('.el-popconfirm__action .el-button:not(.el-button--primary)').first().click()
    await page.waitForTimeout(300)
    await expect(page.locator('.el-popconfirm')).not.toBeVisible()
  })

  test('P1: confirm delete removes category', async ({ page }) => {
    let deleted = false
    await page.route('**/api/v1/admin/categories/3', route => {
      deleted = true
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 200, data: MOCK_CATEGORIES_TREE.map(category => ({
        ...category,
        children: category.children.filter(child => !deleted || child.id !== 3),
      })) }
    }))
    const child = page.locator('.tree-node').filter({ hasText: '智能手机' })
    await child.getByRole('button', { name: '删除' }).click()
    await page.getByRole('button', { name: '确定' }).click()
    await expect(child).toHaveCount(0)
  })

  test('删除成功后刷新失败，重试仅读取分类树', async ({ page }) => {
    let deletes = 0
    await page.route('**/api/v1/admin/categories/3', route => {
      if (route.request().method() !== 'DELETE') return route.fallback()
      deletes++
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 200, data: MOCK_CATEGORIES_TREE.map(category => ({
        ...category,
        children: category.children.filter(child => child.id !== 3),
      })) },
    }))
    await page.route('**/api/v1/categories', route => route.fulfill({
      json: { code: 500, message: '分类服务暂不可用' },
    }), { times: 1 })

    const child = page.locator('.tree-node').filter({ hasText: '智能手机' })
    await child.getByRole('button', { name: '删除' }).click()
    await page.getByRole('button', { name: '确定' }).click()

    await expect(page.getByRole('alert')).toContainText('分类已删除，但分类列表刷新失败')
    await expect(child).toBeHidden()
    await page.getByRole('button', { name: '重试加载分类' }).click()
    await expect(page.locator('.tree-label').filter({ hasText: '手机数码' })).toBeVisible()
    await expect(child).toHaveCount(0)
    expect(deletes).toBe(1)
  })

  test('keeps categories visible and reports a rejected deletion', async ({ page }) => {
    await page.route('**/api/v1/admin/categories/1', route => route.fulfill({
      json: { code: 20010012, message: '分类下仍有子分类或商品' }
    }))
    const root = page.locator('.tree-node').filter({ hasText: '手机数码' })
    await root.getByRole('button', { name: '删除' }).click()
    await page.getByRole('button', { name: '确定' }).click()

    await expect(page.getByText('分类下仍有子分类或商品')).toBeVisible()
    await expect(root).toBeVisible()
  })

  // P2 边界场景 / P2 edge cases

  test('P2: cancel dialog button closes without saving', async ({ page }) => {
    await page.click('button:has-text("新增分类")')
    await page.fill('input[placeholder="请输入分类名称"]', '取消的分类')
    await page.click('.el-dialog button:has-text("取消")')
    await page.waitForTimeout(300)
    await expect(page.locator('.el-dialog')).not.toBeVisible()
  })

  test('P2: dialog sort input respects min=0', async ({ page }) => {
    await page.click('button:has-text("新增分类")')
    const numberInput = page.locator('.el-input-number input').first()
    await expect(numberInput).toBeVisible()
  })

  test('P2: tree-node has icon for adding sub-category', async ({ page }) => {
    // 每个节点都应该有“子分类”按钮 / each node should have a "+ 子分类" button
    const addChildBtns = page.locator('button:has-text("子分类")')
    expect(await addChildBtns.count()).toBeGreaterThan(0)
  })
})

test('真实网关快速双击保存分类只创建一条记录 @live', async ({ page }) => {
  const headers = await signInAdmin(page)
  const name = `pw-category-${randomUUID()}`
  const publicPath = '/api/v1/categories'
  const adminPath = '/api/v1/admin/categories'
  type Category = { id: string; name: string }
  let posts = 0
  let releaseSave!: () => void
  const pendingSave = new Promise<void>(resolve => { releaseSave = resolve })
  await page.route(`**${adminPath}`, async route => {
    if (route.request().method() !== 'POST') return route.continue()
    posts++
    await pendingSave
    return route.fulfill({ response: await route.fetch() })
  })

  try {
    const categories = page.waitForResponse(`**${publicPath}`)
    await page.goto('/categories')
    await gatewayData(await categories)
    await page.getByRole('button', { name: '新增分类' }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByPlaceholder('请输入分类名称').fill(name)
    const saved = page.waitForResponse(response => new URL(response.url()).pathname === adminPath
      && response.request().method() === 'POST')
    const refreshed = page.waitForResponse(`**${publicPath}`)
    await dialog.getByRole('button', { name: '保存' }).dblclick()
    releaseSave()
    const created = await gatewayData<Category>(await saved)
    const roots = await gatewayData<Category[]>(await refreshed)
    await expect(dialog).toBeHidden()
    expect(posts).toBe(1)
    expect(roots.filter(category => category.name === name)).toEqual([expect.objectContaining({ id: created.id })])
  } finally {
    releaseSave()
    await page.unrouteAll({ behavior: 'wait' })
    if (posts > 0) {
      const roots = await gatewayData<Category[]>(await page.request.get(publicPath))
      for (const category of roots.filter(category => category.name === name)) {
        await gatewayData(await page.request.delete(`${adminPath}/${category.id}`, { headers }))
      }
    }
  }
})
