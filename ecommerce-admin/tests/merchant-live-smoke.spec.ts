import { expect, test } from '@playwright/test'
import type { APIRequestContext, APIResponse, Page, Request, Response } from '@playwright/test'
import { gatewayData, prepareMerchant, signInAdmin } from './liveGateway'

const loginPath = '/api/v1/auth/admin/login'
const merchantsPath = '/api/v1/admin/merchants'
const productsPath = '/api/v1/admin/merchant/products'
const ordersPath = '/api/v1/admin/merchant/orders'
const inventoryPath = '/api/v1/admin/merchant/inventory'
const shopName = 'Playwright 商家工作台测试店铺'
const productName = 'Playwright 商家工作台测试商品'
const skuName = 'Playwright 工作台标准规格'
const stock = 42

type Merchant = { id: string; name: string; status: number }
type Product = { id: string; name: string }
type PageTotal = { total: string | number }
type ResultPage<T> = PageTotal & { records: T[] }

async function prepareInventory(request: APIRequestContext, token: string) {
  const headers = { Authorization: `Bearer ${token}` }
  const { records } = await gatewayData<ResultPage<Product>>(
    await request.get(productsPath, { headers, params: { keyword: productName } }),
  )
  let product = records.find(record => record.name === productName)
  if (!product) {
    const categories = await gatewayData<{ id: string; children?: { id: string }[] }[]>(
      await request.get('/api/v1/categories'),
    )
    expect(categories.length, 'A product category is required for the merchant smoke test').toBeGreaterThan(0)
    const category = categories[0].children?.[0] ?? categories[0]
    product = await gatewayData<Product>(await request.post(productsPath, {
      headers,
      data: { spu: { name: productName, categoryId: category.id }, skus: [{ name: skuName, price: '1.00' }] },
    }))
  }

  const { skus } = await gatewayData<{ skus: { id: string; name: string }[] }>(
    await request.get(`${productsPath}/${product.id}`, { headers }),
  )
  const skuId = skus.find(record => record.name === skuName)?.id
  if (!skuId) throw new Error(`Missing test SKU ${skuName} on product ${product.id}`)
  await gatewayData(await request.post(`${inventoryPath}/${skuId}`, { headers, data: { totalStock: stock } }))
  return skuId
}

function statRequest(path: string, status: string | null) {
  return (url: URL) => url.pathname === path && url.searchParams.get('status') === status
    && url.searchParams.get('size') === '1'
}

function waitForGet(page: Page, matches: (url: URL) => boolean) {
  return page.waitForResponse(response => response.request().method() === 'GET' && matches(new URL(response.url())))
}

async function knowledgeData<T>(response: APIResponse | Response) {
  expect(response.ok(), `知识库接口返回 HTTP ${response.status()}`).toBeTruthy()
  const body = await response.json()
  expect(body.code, body.message).toBe(0)
  return body.data as T
}

test('会员等级可通过真实网关保存十进制字符串门槛 @live', async ({ page }) => {
  await signInAdmin(page)
  const levelsPath = '/api/v1/admin/member/levels'
  const listResponse = () => waitForGet(page, url => url.pathname === levelsPath)
  type Level = { id: string; name: string; growthThreshold: string }
  const initial = listResponse()
  await page.goto('/member/levels')
  const [level] = await gatewayData<Level[]>(await initial)
  expect(level.growthThreshold).toMatch(/^\d+$/)

  const row = page.getByRole('row').filter({ has: page.getByRole('cell', { name: level.name, exact: true }) })
  await row.getByRole('button', { name: '编辑', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '编辑等级' })
  await expect(dialog.getByRole('textbox', { name: '成长值门槛' })).toHaveValue(level.growthThreshold)
  const saved = page.waitForResponse(response => response.request().method() === 'PUT'
    && new URL(response.url()).pathname === `${levelsPath}/${level.id}`)
  const refreshed = listResponse()
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  const response = await saved
  expect(response.request().postDataJSON().growthThreshold).toBe(level.growthThreshold)
  await gatewayData(response)
  const levels = await gatewayData<Level[]>(await refreshed)
  expect(levels.find(item => item.id === level.id)).toMatchObject(level)
  await expect(dialog).toBeHidden()
})

test('平台页面通过审核后，新商家可登录并读取商品、订单和店铺', {
  tag: ['@live', '@live-merchant-approval'],
}, async ({ page }) => {
  test.setTimeout(60000)

  const name = `Playwright 审核开通 ${Date.now()}-${process.pid}`
  await page.goto('/merchant/register')
  await page.getByPlaceholder('您的店铺叫什么？').fill(name)
  await page.getByPlaceholder('联系人姓名').fill('Playwright')
  await page.getByPlaceholder('手机号码').fill('13800000000')
  await page.getByPlaceholder('营业执照图片链接').fill('https://example.com/playwright-test.png')
  const isRegistration = (request: Request) => request.method() === 'POST'
    && new URL(request.url()).pathname === '/api/v1/merchants/register'
  let submissions = 0
  const countRegistration = (request: Request) => {
    if (isRegistration(request)) submissions++
  }
  page.on('request', countRegistration)
  const registerResponse = page.waitForResponse(response => isRegistration(response.request()))
  const submit = page.getByRole('button', { name: '提交入驻申请', exact: true })
  await submit.evaluate((button: HTMLButtonElement) => {
    button.click()
    button.click()
  })
  const merchant = await gatewayData<Merchant>(await registerResponse)
  expect(merchant).toMatchObject({ name, status: 0 })
  await expect(page.getByText('申请已提交', { exact: true })).toBeVisible()
  await expect(submit).toHaveCount(0)
  expect(submissions).toBe(1)
  page.off('request', countRegistration)

  const headers = await signInAdmin(page)
  const shopPath = `${merchantsPath}/${merchant.id}`
  const auditPath = `${shopPath}/audit`
  let approved = false

  try {
    await page.goto('/merchants?status=0&size=100')
    const merchantRow = page.getByRole('row').filter({ hasText: name })
    await merchantRow.getByRole('button', { name: '审核', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '商家审核' })
    await expect(dialog).toContainText(name)
    const auditResponse = page.waitForResponse(response => response.request().method() === 'PUT'
      && new URL(response.url()).pathname === auditPath)
    await dialog.getByRole('button', { name: '通过', exact: true }).click()
    const audited = await gatewayData<Merchant>(await auditResponse)
    approved = audited.status === 1
    expect(audited).toMatchObject({ id: merchant.id, name, status: 1 })
    await expect(dialog).toBeHidden()
    await expect(merchantRow).toHaveCount(0)

    const merchantDetail = (url: URL) => url.pathname === shopPath
    await page.route(merchantDetail, route => route.fulfill({ status: 503 }), { times: 1 })
    await page.goto(`/merchants/${merchant.id}`)
    const detailError = page.getByRole('alert').filter({ hasText: '商家详情加载失败' })
    await expect(detailError).toBeVisible()
    const [detailResponse] = await Promise.all([
      waitForGet(page, merchantDetail),
      detailError.getByRole('button', { name: '重新加载' }).click(),
    ])
    expect(await gatewayData(detailResponse)).toMatchObject({ id: merchant.id, name, status: 1 })
    await expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
    await expect(detailError).toHaveCount(0)

    const credentials = { username: `m_${merchant.id}`, password: `merchant_${merchant.id}` }
    await expect.poll(async () => {
      const response = await page.request.post(loginPath, { data: credentials })
      return response.ok() ? (await response.json()).code : response.status()
    }, { timeout: 25000, message: '审核通过事件应自动开通商家账号' }).toBe(200)

    await page.locator('.logout-btn').click()
    await page.waitForURL('**/login')
    await page.getByPlaceholder('请输入用户名').fill(credentials.username)
    await page.getByPlaceholder('请输入密码').fill(credentials.password)
    const loginResponse = page.waitForResponse(response => new URL(response.url()).pathname === loginPath)
    await page.getByRole('button', { name: '登录', exact: true }).click()
    const { token, ...identity } = await gatewayData<{
      token: string; type: string; username: string; merchantId: string
    }>(await loginResponse)
    expect(identity).toMatchObject({
      type: 'merchant', username: credentials.username, merchantId: merchant.id,
    })
    const claims = JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString('utf8'))
    expect(claims.permissions, '审核开通的商家令牌应包含工作台权限').toEqual(
      expect.arrayContaining(['products', 'orders', 'merchants']),
    )
    await expect(page).toHaveURL(/\/merchant\/dashboard$/)

    const sidebar = page.getByRole('navigation')
    for (const [label, path] of [['商品管理', productsPath], ['订单管理', ordersPath]]) {
      const [response] = await Promise.all([
        waitForGet(page, url => url.pathname === path && url.searchParams.get('size') === '10'),
        sidebar.getByRole('link', { name: label, exact: true }).click(),
      ])
      expect((await gatewayData<ResultPage<unknown>>(response)).records).toEqual([])
    }
    const [shopResponse] = await Promise.all([
      waitForGet(page, url => url.pathname === shopPath),
      sidebar.getByRole('link', { name: '店铺信息', exact: true }).click(),
    ])
    expect(await gatewayData(shopResponse)).toMatchObject({ id: merchant.id, name, status: 1 })
    await expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
  } finally {
    if (approved) {
      await gatewayData(await page.request.put(auditPath, {
        headers, data: { action: 3, comment: 'Playwright 测试结束' },
      }))
    }
  }
})

test('merchant live smoke recovers dashboard statistics and shows products, inventory and shop', async ({ page }) => {
  test.setTimeout(60000)

  const { username, password, merchantId } = await prepareMerchant(page.request, shopName)
  const listedProducts = statRequest(productsPath, '1')
  const allOrders = statRequest(ordersPath, null)
  const pendingOrders = statRequest(ordersPath, '0')
  let orderRequests = 0
  page.on('request', request => {
    const url = new URL(request.url())
    if (request.method() === 'GET' && (allOrders(url) || pendingOrders(url))) orderRequests++
  })

  await page.route(listedProducts, route => route.fulfill({ status: 503 }), { times: 1 })
  await page.goto('/login')
  await page.getByPlaceholder('请输入用户名').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  const [session, allOrdersResponse, pendingOrdersResponse] = await Promise.all([
    page.waitForResponse(response => new URL(response.url()).pathname === loginPath)
      .then(gatewayData<{ token: string; type: string; merchantId: string }>),
    waitForGet(page, allOrders),
    waitForGet(page, pendingOrders),
    page.waitForURL('**/merchant/dashboard'),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  expect(session.type).toBe('merchant')
  expect(session.merchantId).toBe(merchantId)

  const stat = (label: string) => page.locator('.stat-card').filter({ hasText: label }).locator('.stat-value')
  const total = async (response: Response) => String((await gatewayData<PageTotal>(response)).total)
  const allOrdersTotal = await total(allOrdersResponse)
  const pendingOrdersTotal = await total(pendingOrdersResponse)
  await expect(stat('总订单')).toHaveText(allOrdersTotal)
  await expect(stat('待付款')).toHaveText(pendingOrdersTotal)
  await expect(stat('在售商品')).toHaveText('暂不可用')

  const retryButton = page.getByRole('button', { name: '重试在售商品统计' })
  const [retried] = await Promise.all([waitForGet(page, listedProducts), retryButton.click()])
  await expect(stat('在售商品')).toHaveText(await total(retried))
  await expect(retryButton).toHaveCount(0)
  await expect(stat('总订单')).toHaveText(allOrdersTotal)
  await expect(stat('待付款')).toHaveText(pendingOrdersTotal)
  expect(orderRequests).toBe(2)

  const skuId = await prepareInventory(page.request, session.token)
  await page.goto('/merchant/products')
  await expect(page.getByRole('cell', { name: productName, exact: true })).toBeVisible()

  await page.goto(`/merchant/inventory?skuId=${skuId}`)
  const skuRow = page.getByRole('row').filter({ has: page.getByRole('cell', { name: skuName, exact: true }) })
  await expect(skuRow.getByRole('cell').nth(4)).toHaveText(String(stock))

  const shopRequest = (url: URL) => url.pathname === `${merchantsPath}/${merchantId}`
  await page.route(shopRequest, route => route.fulfill({ status: 503 }), { times: 1 })
  await page.goto('/merchant/shop')
  const shopError = page.getByRole('alert')
  await expect(shopError).toHaveText('店铺信息加载失败')
  const [shopResponse] = await Promise.all([
    waitForGet(page, shopRequest),
    page.getByRole('button', { name: '重试', exact: true }).click(),
  ])
  await gatewayData(shopResponse)
  await expect(page.getByRole('heading', { name: shopName, exact: true })).toBeVisible()
  await expect(shopError).toHaveCount(0)
})

test('商家可通过真实网关在文档表单中创建分类并保存文档 @live', async ({ page }) => {
  test.setTimeout(60000)

  const { username, password } = await prepareMerchant(page.request, shopName)
  const session = await gatewayData<{ token: string; type: string; merchantId: string }>(
    await page.request.post(loginPath, { data: { username, password } }),
  )
  await page.addInitScript(({ token, type, merchantId, username }) => {
    localStorage.setItem('token', token)
    localStorage.setItem('type', type)
    localStorage.setItem('merchantId', merchantId)
    localStorage.setItem('username', username)
  }, { ...session, username })

  const categoryPath = '/api/v1/admin/merchant/knowledge/categories'
  const documentPath = '/api/v1/admin/merchant/knowledge/documents'
  const headers = { Authorization: `Bearer ${session.token}` }
  const suffix = `${Date.now()}-${process.pid}`
  const category = { name: `测试分类 ${suffix}`, code: `pw-${suffix}` }
  const title = `测试文档 ${suffix}`
  const content = '工作台知识库分类与文档创建回归。'
  const postResponse = (path: string) => page.waitForResponse(response => (
    response.request().method() === 'POST' && new URL(response.url()).pathname === path
  ))
  let categoryId: string | undefined
  let documentId: string | undefined
  try {
    await page.goto('/merchant/knowledge')
    await page.getByRole('button', { name: '新建文档' }).click()
    const dialog = page.getByRole('dialog', { name: '新建文档' })
    await dialog.getByPlaceholder('文档标题').fill(title)
    await dialog.getByPlaceholder('文档正文内容...').fill(content)
    await dialog.getByRole('button', { name: '新建分类', exact: true }).click()
    await dialog.getByRole('textbox', { name: '分类名称' }).fill(category.name)
    await dialog.getByRole('textbox', { name: '分类编码' }).fill(category.code)
    const categoryResponse = postResponse(categoryPath)
    await dialog.getByRole('button', { name: '保存分类' }).click()
    const createdCategory = await knowledgeData<{ id: string }>(await categoryResponse)
    categoryId = createdCategory.id
    expect(createdCategory).toMatchObject(category)
    await expect(dialog.getByText(category.name, { exact: true })).toBeVisible()

    const documentResponse = postResponse(documentPath)
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    const document = await knowledgeData<{ id: string }>(await documentResponse)
    documentId = document.id
    expect(document).toMatchObject({ title, content, categoryId })
    await expect(dialog).toBeHidden()
    await expect(page.getByRole('row', { name: new RegExp(title) })).toContainText(category.name)
  } finally {
    if (documentId) await knowledgeData(await page.request.delete(`${documentPath}/${documentId}`, { headers }))
    if (categoryId) await knowledgeData(await page.request.delete(`${categoryPath}/${categoryId}`, { headers }))
  }
})
