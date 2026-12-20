import { test, expect } from '@playwright/test'
import { gatewayData, registerBuyer } from './liveGateway'
import { MOCK_CART_ITEMS, MOCK_PRODUCT_DETAIL } from './mocks/data'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
})

test('删除商品并回读后返回详情清理成功提示，保留另一规格待核对的请求', async ({ page, baseURL }) => {
  const token = `mock.${Buffer.from(JSON.stringify({ sub: '71' })).toString('base64url')}.signature`
  await page.context().addCookies([{ name: 'token', value: token, url: baseURL! }])
  let inCart = false
  let pendingId = ''
  await page.route('**/api/v1/**', route => {
    const request = route.request()
    const { pathname } = new URL(request.url())
    if (pathname.endsWith('/cart/items')) {
      const payload = request.postDataJSON()
      if (payload.skuId === 102) {
        pendingId = payload.clientRequestId
        return route.abort()
      }
      inCart = true
    }
    if (pathname.endsWith('/cart/items/101') && request.method() === 'DELETE') inCart = false
    const data = pathname.endsWith('/products/1') ? { ...MOCK_PRODUCT_DETAIL, spu: { ...MOCK_PRODUCT_DETAIL.spu, mainImage: '' } }
      : pathname.endsWith('/cart') && inCart ? [{ ...MOCK_CART_ITEMS[0], skuId: '101' }]
      : pathname.includes('/cart/add-requests/') ? false : []
    return route.fulfill({ json: { code: 200, data } })
  })

  await page.goto('/products/1?sku=102')
  const add = page.getByRole('button', { name: '加入购物车', exact: true })
  await add.click()
  await expect(page.getByText('加购结果待确认')).toBeVisible()
  await page.getByRole('button', { name: /128GB/ }).click()
  await add.click()
  await expect(page.getByText('已加入购物车')).toBeVisible()
  await page.getByRole('link', { name: '购物车', exact: true }).click()
  await page.getByRole('button', { name: '删除' }).click()
  await expect(page.getByText('购物车是空的')).toBeVisible()
  await page.goBack()
  await expect(add).toBeEnabled()
  await expect(page.getByText('已加入购物车')).toHaveCount(0)
  await page.getByRole('button', { name: /256GB/ }).click()
  await expect(page.getByText('加购结果待确认')).toBeVisible()
  await expect(add).toBeDisabled()
  const saved = await page.evaluate(() => JSON.parse(sessionStorage.getItem('pending-cart-additions:buyer:71') || '{}'))
  expect(saved['102'].payload.clientRequestId).toBe(pendingId)
})

test.describe('PC Cart', () => {

  test.beforeEach(async ({ page, baseURL }) => {
    await page.context().addCookies([
      { name: 'token', value: 'mock-token', url: baseURL! },
      { name: 'username', value: 'testuser', url: baseURL! }
    ])
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: MOCK_CART_ITEMS } }))
    await page.goto('/cart')
  })

  test('P0: cart shows items', async ({ page }) => {
    await expect(page.locator('text=iPhone')).toBeVisible({ timeout: 5000 })
  })

  test('同名同价商品显示完整 SKU，勾选、增量和删除只操作目标规格', async ({ page }) => {
    const first = { skuId: '9007199254740992', name: '上衣', quantity: 1, price: 12, checked: true }
    const target = { ...first, skuId: '9007199254740993' }
    const items = [first, target, { ...first, skuId: '31', name: '裤子' }, { ...first, skuId: '32', name: '' }]
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: items } }))
    await page.route(`**/api/v1/cart/items/${target.skuId}/check`, route => {
      target.checked = route.request().postDataJSON().checked
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route(`**/api/v1/cart/items/${target.skuId}/quantity-adjustment`, route => {
      target.quantity += route.request().postDataJSON().delta
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route(`**/api/v1/cart/items/${target.skuId}`, route => {
      expect(route.request().method()).toBe('DELETE')
      items.splice(items.indexOf(target), 1)
      return route.fulfill({ json: { code: 200 } })
    })

    await page.reload()
    for (const name of [`上衣 - SKU ${first.skuId}`, `上衣 - SKU ${target.skuId}`, '裤子', 'SKU 32']) {
      await expect(page.getByText(name, { exact: true })).toBeVisible()
    }
    const row = page.getByRole('group', { name: `上衣 - SKU ${target.skuId}` })
    await row.getByRole('checkbox').click()
    await expect(row.getByRole('checkbox')).not.toBeChecked()
    await row.getByRole('button', { name: '+' }).click()
    await expect(row.getByText('2', { exact: true })).toBeVisible()
    await row.getByRole('button', { name: '删除' }).click()
    await expect(page.getByText('上衣', { exact: true })).toBeVisible()
    const remaining = page.getByRole('group', { name: '上衣', exact: true })
    await expect(remaining.getByRole('checkbox')).toBeChecked()
    await expect(remaining.getByText('1', { exact: true })).toBeVisible()
  })

  test('购物车中使用同一图片的商品共用一次重签请求', async ({ page }) => {
    const source = 'shared-cart.jpg'
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: MOCK_CART_ITEMS.map(item => ({ ...item, image: source })) },
    }))
    let signatures = 0
    const renewed = '/signed-cart.svg?signature=renewed'
    await page.route('**/api/v1/files/shared-cart.jpg/url', route => route.fulfill({
      json: { code: 200, data: ++signatures === 1 ? '/signed-cart.svg?signature=expired' : renewed },
    }))
    await page.route('**/signed-cart.svg?*', route => {
      if (route.request().url().endsWith('expired')) return route.fulfill({ status: 403 })
      return route.fulfill({
        contentType: 'image/svg+xml',
        body: '<svg xmlns="http://www.w3.org/2000/svg" width="1" height="1"><path d="M0 0h1v1H0z"/></svg>',
      })
    })

    await page.reload()
    for (const item of MOCK_CART_ITEMS) {
      const image = page.getByRole('img', { name: item.name })
      await expect(image).toHaveAttribute('src', renewed)
      await expect(image).toHaveJSProperty('naturalWidth', 1)
    }
    expect(signatures).toBe(2)
  })

  test('P0: checkout button navigates', async ({ page }) => {
    await page.route('**/api/v1/users/addresses', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.getByRole('button', { name: '去结算' }).click()
    await expect(page).toHaveURL(/\/checkout$/)
    await expect(page.getByRole('heading', { name: '确认订单' })).toBeVisible()
  })

  test('返回购物车后，迟到的旧查询不能覆盖新查询失败', async ({ page }) => {
    await page.route('**/api/v1/users/addresses', route => route.fulfill({ json: { code: 200, data: [] } }))
    await page.route('**/api/v1/coupons/mine/summaries', route => route.fulfill({ json: { code: 200, data: [] } }))
    const checkout = page.getByRole('button', { name: '去结算' })
    await expect(checkout).toBeEnabled()
    let releaseOld!: () => void
    const oldCart = new Promise<void>(resolve => { releaseOld = resolve })
    let queries = 0
    await page.route('**/api/v1/cart', async route => {
      if (++queries === 1) await oldCart
      else if (queries === 2) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { code: 200, data: MOCK_CART_ITEMS } })
    })

    const [oldRequest] = await Promise.all([
      page.waitForRequest('**/api/v1/cart'),
      checkout.click(),
    ])
    const retry = page.getByRole('button', { name: '重试', exact: true })
    try {
      await page.goBack()
      await expect(retry).toBeVisible()
      await expect(checkout).toHaveCount(0)
    } finally {
      releaseOld()
    }
    await (await oldRequest.response())?.finished()
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(retry).toBeVisible()
    await expect(checkout).toHaveCount(0)
    await retry.click()
    await expect(checkout).toBeEnabled()
  })

  test('P0: can remove item', async ({ page }) => {
    let removed = false
    const [firstItem, otherItem] = MOCK_CART_ITEMS
    await page.route('**/api/v1/cart/items/' + firstItem.skuId, route => {
      expect(route.request().method()).toBe('DELETE')
      removed = true
      return route.fulfill({ json: { code: 200 } })
    })
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: removed ? [otherItem] : MOCK_CART_ITEMS }
    }))
    await expect(page.getByText(firstItem.name)).toBeVisible()
    await page.getByRole('group', { name: firstItem.name }).getByRole('button', { name: '删除' }).click()
    await expect(page.getByText(firstItem.name)).toHaveCount(0)
    await expect(page.getByText(otherItem.name)).toBeVisible()
    expect(removed).toBe(true)
  })

  test('购物车连续减量到一件后禁用减号，队列丢弃多余请求', async ({ page }) => {
    const item = { skuId: 11, name: '测试商品', quantity: 2, price: 12, checked: true }
    const adjustments: number[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [item] } }))
    await page.route('**/api/v1/cart/items/11/quantity-adjustment', route => {
      const { delta } = route.request().postDataJSON()
      adjustments.push(delta)
      item.quantity += delta
      return route.fulfill({ json: { code: 200 } })
    })
    await page.reload()
    const row = page.getByRole('group', { name: item.name })
    const minus = row.getByRole('button', { name: '−' })
    await minus.evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    await expect(page.getByRole('button', { name: '去结算' })).toBeEnabled()
    expect(adjustments).toEqual([-1])
    await expect(row.getByText('1', { exact: true })).toBeVisible()
    await expect(minus).toBeDisabled()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await row.getByRole('button', { name: '+' }).click()
    await expect(minus).toBeEnabled()
  })

  test('rapid quantity clicks apply in order and rejected updates are visible', async ({ page }) => {
    const item = { skuId: 11, spuId: 12, name: '测试商品', quantity: 1, price: 12, checked: true }
    let available = true
    const adjustments: number[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({
      json: { code: 200, data: available ? [item] : [] },
    }))
    await page.route('**/api/v1/cart/items/11/quantity-adjustment', async route => {
      if (!available) {
        await route.fulfill({ json: { code: 35010001, message: '购物车商品不存在' } })
        return
      }
      const { delta } = route.request().postDataJSON()
      adjustments.push(delta)
      await new Promise(resolve => setTimeout(resolve, 200))
      item.quantity += delta
      await route.fulfill({ json: { code: 200 } })
    })
    await page.reload()
    await expect(page.getByText(item.name)).toBeVisible()
    const plus = page.getByRole('button', { name: '+', exact: true })
    await plus.dblclick()
    await expect(page.getByText('¥36.00', { exact: true }).first()).toBeVisible()
    expect(adjustments).toEqual([1, 1])

    available = false
    await plus.click()
    await expect(page.getByText('购物车是空的')).toBeVisible()
    await expect(page.getByRole('alert')).toHaveText('购物车商品不存在')
  })

  test('购物车显示旧勾选状态时按用户点击的目标设置', async ({ page }) => {
    const item = { skuId: 11, name: '跨标签页修改的商品', quantity: 1, price: 12, checked: true }
    const changes: boolean[] = []
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [item] } }))
    await page.route('**/api/v1/cart/items/11/check', route => {
      expect(route.request().method()).toBe('PUT')
      const payload = route.request().postDataJSON() as { checked: boolean } | null
      item.checked = payload?.checked ?? !item.checked
      changes.push(item.checked)
      return route.fulfill({ json: { code: 200 } })
    })

    await page.reload()
    const checkbox = page.getByRole('checkbox')
    const checkout = page.getByRole('button', { name: '去结算' })
    await expect(checkbox).toBeChecked()
    await expect(checkout).toBeEnabled()

    item.checked = false
    await checkbox.click()
    await expect(checkbox).not.toBeChecked()
    await expect(checkout).toBeDisabled()

    item.checked = true
    await checkbox.click()
    await expect(checkbox).toBeChecked()
    await expect(checkout).toBeEnabled()
    expect(changes).toEqual([false, true])
  })

  test('同一 SKU 的勾选在写入和回读期间锁定', async ({ page }) => {
    const item = { skuId: 11, name: '慢响应商品', quantity: 1, price: 12, checked: true }
    const other = { skuId: 12, name: '其他商品', quantity: 1, price: 20, checked: true }
    const changes: boolean[] = []
    let releaseWrite!: () => void
    let releaseRead!: () => void
    const write = new Promise<void>(resolve => { releaseWrite = resolve })
    const read = new Promise<void>(resolve => { releaseRead = resolve })
    let reading = false
    await page.route('**/api/v1/cart', async route => {
      if (changes.length === 1) {
        reading = true
        await read
      }
      await route.fulfill({ json: { code: 200, data: [item, other] } })
    })
    await page.route('**/api/v1/cart/items/11/check', async route => {
      const { checked } = route.request().postDataJSON()
      changes.push(checked)
      await write
      item.checked = checked
      await route.fulfill({ json: { code: 200 } })
    })

    await page.reload()
    const [checkbox, otherCheckbox] = [page.getByRole('checkbox').first(), page.getByRole('checkbox').last()]
    const checkout = page.getByRole('button', { name: '去结算' })
    try {
      await expect(checkbox).toBeChecked()
      await checkbox.click()
      await expect.poll(() => changes).toEqual([false])
      await expect(checkbox).toBeDisabled()
      await expect(otherCheckbox).toBeEnabled()
      await checkbox.dispatchEvent('click')
      releaseWrite()
      await expect.poll(() => reading).toBe(true)
      await expect(checkbox).toBeChecked()
      await expect(checkbox).toBeDisabled()
      await expect(checkout).toBeDisabled()
      await checkbox.dispatchEvent('click')
    } finally {
      releaseWrite()
      releaseRead()
    }
    await expect(checkout).toBeEnabled()
    await expect(checkbox).not.toBeChecked()
    await checkbox.click()
    await expect(checkbox).toBeChecked()
    expect(changes).toEqual([false, true])
  })

  test('购物车勾选切换会话后释放旧锁并独立等待新会话', async ({ page }) => {
    const item = { skuId: 11, name: '两会话共有商品', quantity: 1, price: 12, checked: true }
    const writes: { token: string; checked: boolean }[] = []
    let releaseOldWrite!: () => void
    let releaseNewWrite!: () => void
    const oldWrite = new Promise<void>(resolve => { releaseOldWrite = resolve })
    const newWrite = new Promise<void>(resolve => { releaseNewWrite = resolve })
    await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [item] } }))
    await page.route('**/api/v1/cart/items/11/check', async route => {
      const token = route.request().headers().authorization
      const { checked } = route.request().postDataJSON()
      writes.push({ token, checked })
      if (token === 'Bearer mock-token') {
        await oldWrite
      } else {
        await newWrite
        item.checked = checked
      }
      await route.fulfill({ json: { code: 200 } })
    })

    await page.reload()
    const checkbox = page.getByRole('checkbox')
    try {
      await checkbox.click()
      await expect.poll(() => writes.length).toBe(1)
      await expect(checkbox).toBeDisabled()

      await page.evaluate(() => {
        const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
        auth.token = 'next-token'
      })
      await expect(checkbox).toBeEnabled()
      await checkbox.click()
      await expect.poll(() => writes).toEqual([
        { token: 'Bearer mock-token', checked: false },
        { token: 'Bearer next-token', checked: false },
      ])
      releaseOldWrite()
      await expect(checkbox).toBeDisabled()
    } finally {
      releaseOldWrite()
      releaseNewWrite()
    }
    await expect(checkbox).not.toBeChecked()
    await expect(checkbox).toBeEnabled()
  })

  for (const action of ['quantity-adjustment', 'check', 'remove'] as const) {
    test(`${action} 超时后读取服务端结果，队列继续且只写入一次`, async ({ page }) => {
      const item = { skuId: 11, name: '待修改商品', quantity: 1, price: 12, checked: true }
      const other = { skuId: 12, name: '下一项商品', quantity: 1, price: 20, checked: true }
      const path = '**/api/v1/cart/items'
      const mutationPath = action === 'remove' ? `${path}/11` : `${path}/11/${action}`
      let mutations = 0
      let reconciliationReads = 0
      let releaseRead!: () => void
      const waitForRead = new Promise<void>(resolve => { releaseRead = resolve })
      await page.route(mutationPath, route => {
        mutations++
        if (action === 'quantity-adjustment') item.quantity++
        if (action === 'check') item.checked = route.request().postDataJSON().checked
      })
      await page.route(`${path}/12/quantity-adjustment`, route => {
        other.quantity += route.request().postDataJSON().delta
        return route.fulfill({ json: { code: 200 } })
      })
      await page.route('**/api/v1/cart', async route => {
        if (mutations && ++reconciliationReads === 1) await waitForRead
        return route.fulfill({ json: { code: 200, data: action === 'remove' && mutations ? [other] : [item, other] } })
      })

      await page.reload()
      const checkout = page.getByRole('button', { name: '去结算' })
      const row = page.getByRole('group', { name: item.name, exact: true })
      const control = action === 'quantity-adjustment' ? row.getByRole('button', { name: '+', exact: true })
        : action === 'check' ? row.getByRole('checkbox')
        : row.getByRole('button', { name: '删除', exact: true })
      const otherPlus = page.getByRole('group', { name: other.name, exact: true }).getByRole('button', { name: '+', exact: true })
      try {
        await expect(checkout).toBeEnabled()
        await control.click()
        await otherPlus.click()
        await expect.poll(() => reconciliationReads, { timeout: 8000 }).toBe(1)
        await expect(checkout).toBeDisabled()
        if (action === 'check') await expect(control).toBeDisabled()
        expect(other.quantity).toBe(1)
      } finally {
        releaseRead()
      }
      await expect(checkout).toBeEnabled()
      await expect(page.getByRole('alert')).toHaveText('购物车更新超时，请核对当前购物车')
      if (action === 'quantity-adjustment') await expect(row.getByText('¥24.00', { exact: true })).toBeVisible()
      if (action === 'check') {
        await expect(control).not.toBeChecked()
        await expect(control).toBeEnabled()
      }
      if (action === 'remove') await expect(page.getByText(item.name)).toHaveCount(0)
      expect(mutations).toBe(1)
      expect(other.quantity).toBe(2)
    })
  }

  test('P1: not logged in shows login prompt', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto('/cart')
    await expect(page.locator('text=请先登录后查看购物车')).toBeVisible({ timeout: 3000 })
  })
})

test('真实购物车数量变更响应丢失时查询结果且不重复增减', { tag: ['@live', '@live-web-cart-reconcile'] }, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const path = '/api/v1/cart'
  const itemPath = `${path}/items/1`
  await gatewayData(await page.request.post(`${path}/items`, { headers, data: { skuId: '1', quantity: 1 } }))
  let writes = 0
  let refreshed = false
  try {
    await page.route(`**${itemPath}/quantity-adjustment`, async route => {
      expect(route.request().postDataJSON()).toEqual({ delta: 1 })
      writes++
      await gatewayData(await route.fetch({ maxRetries: 0 }))
      return route.abort()
    })
    await page.route(`**${path}`, route => {
      if (writes) refreshed = true
      return route.continue()
    })
    await page.goto('/cart')
    const checkout = page.getByRole('button', { name: '去结算' })
    await expect(checkout).toBeEnabled()
    await page.getByRole('button', { name: '+', exact: true }).click()
    await expect(page.getByRole('alert')).toBeVisible()
    await expect(checkout).toBeEnabled()
    const items = await gatewayData<Array<{ skuId: string; quantity: number }>>(await page.request.get(path, { headers }))
    expect(items.find(item => String(item.skuId) === '1')?.quantity).toBe(2)
    await expect(page.getByRole('main').getByText('2', { exact: true })).toBeVisible()
    expect({ writes, refreshed }).toEqual({ writes: 1, refreshed: true })
  } finally {
    await gatewayData(await page.request.delete(itemPath, { headers }))
  }
})

test('真实购物车勾选在慢写入和回读期间锁定', { tag: ['@live', '@live-web-cart-check'] }, async ({ page, baseURL }) => {
  const { headers } = await registerBuyer(page, baseURL!)
  const path = '/api/v1/cart'
  const skuId = '1'
  const itemPath = `${path}/items/${skuId}`
  await gatewayData(await page.request.post(`${path}/items`, { headers, data: { skuId, quantity: 1 } }))

  const writes: boolean[] = []
  let refreshing = false
  let releaseWrite!: () => void
  let releaseRead!: () => void
  const pendingWrite = new Promise<void>(resolve => { releaseWrite = resolve })
  const pendingRead = new Promise<void>(resolve => { releaseRead = resolve })
  try {
    await page.route(`**${itemPath}/check`, async route => {
      expect(route.request().method()).toBe('PUT')
      const { checked } = route.request().postDataJSON()
      writes.push(checked)
      const response = await route.fetch({ maxRetries: 0 })
      await gatewayData(response)
      await pendingWrite
      await route.fulfill({ response })
    })
    await page.route(`**${path}`, async route => {
      if (!writes.length || refreshing) return route.continue()
      refreshing = true
      const response = await route.fetch({ maxRetries: 0 })
      await gatewayData(response)
      await pendingRead
      await route.fulfill({ response })
    })

    await page.goto('/cart')
    const checkbox = page.getByRole('checkbox')
    const checkout = page.getByRole('button', { name: '去结算' })
    await expect(checkbox).toBeChecked()
    await expect(checkout).toBeEnabled()
    await checkbox.click()
    await expect.poll(() => writes).toEqual([false])
    await expect(checkbox).toBeDisabled()
    await expect(checkout).toBeDisabled()
    await checkbox.dispatchEvent('click')

    releaseWrite()
    await expect.poll(() => refreshing).toBe(true)
    await expect(checkbox).toBeChecked()
    await expect(checkbox).toBeDisabled()
    await expect(checkout).toBeDisabled()
    await checkbox.dispatchEvent('click')
    releaseRead()

    await expect(checkbox).not.toBeChecked()
    await expect(checkbox).toBeEnabled()
    await expect(checkout).toBeDisabled()
    expect(writes).toEqual([false])
    const items = await gatewayData<{ skuId: string; checked: boolean }[]>(await page.request.get(path, { headers }))
    expect(items.find(item => String(item.skuId) === skuId)?.checked).toBe(false)

    await checkbox.click()
    await expect(checkbox).toBeChecked()
    await expect(checkout).toBeEnabled()
    expect(writes).toEqual([false, true])
  } finally {
    releaseWrite()
    releaseRead()
    await gatewayData(await page.request.delete(itemPath, { headers }))
  }
})
