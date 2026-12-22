import { test, expect, type Page } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('**/api/v1/cart', route => route.fulfill({ json: { code: 200, data: [] } }))
})

async function openPage(page: Page, path = '/knowledge') {
  await page.goto(path)
  // The server-rendered input is visible before Vue attaches its listeners.
  await page.waitForFunction(() => !!(document.getElementById('__nuxt') as any)?.__vue_app__)
}

function sse(event: string, data: unknown, lineEnding = '\n') {
  return `event: ${event}${lineEnding}data: ${typeof data === 'string' ? data : JSON.stringify(data)}${lineEnding}${lineEnding}`
}

test('客服只继续当前页面的会话，不采用同一浏览器留下的旧会话', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-b', url: baseURL! }])
  await page.addInitScript(() => localStorage.setItem('kb_session', 'previous-buyer-session'))
  const sessions: unknown[] = []
  await page.route('**/api/v1/**', route => {
    if (!new URL(route.request().url()).pathname.endsWith('/chat/stream')) {
      return route.fulfill({ json: { code: 200, data: [] } })
    }
    sessions.push(route.request().postDataJSON().sessionId)
    return route.fulfill({
      contentType: 'text/event-stream; charset=utf-8',
      body: sse('start', '123456') + sse('answer', { answer: `回答 ${sessions.length}` }),
    })
  })
  await openPage(page)
  for (const turn of [1, 2]) {
    await page.getByPlaceholder('输入您的问题...').fill(`问题 ${turn}`)
    await page.getByRole('button', { name: '发送' }).click()
    await expect(page.getByText(`回答 ${turn}`)).toBeVisible()
  }
  expect(sessions).toEqual([undefined, '123456'])
})

test('客服显示不同换行格式的流式文本并保留空格和引号', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])

  let streamEndpointHit = false

  await page.route('**/api/v1/knowledge/chat/stream', async (route) => {
    streamEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'text/event-stream; charset=utf-8',
      body: [
        sse('start', 'stream-session'),
        sse('lightRoute', 'RAG_FAQ_CHANNEL'),
        sse('route', 'RAG_FAQ'),
        sse('chunk', '第一段', '\r\n'),
        sse('chunk', ' ', '\r'),
        sse('chunk', 'null'),
        sse('chunk', ' "保留引号" ', '\r\n'),
        sse('chunk', '第二段'),
        sse('done', 'stream-session'),
      ].join(''),
    })
  })

  await openPage(page)
  await page.getByPlaceholder('输入您的问题...').fill('平台退货规则是什么？')
  await page.getByRole('button', { name: '发送' }).click()

  await expect.poll(() => streamEndpointHit).toBeTruthy()
  await expect(page.getByText('第一段 null "保留引号" 第二段', { exact: true })).toBeVisible()
})

test('客服流提前结束时保留片段并提示中断，后续终止事件不会误报', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const replies = [
    sse('chunk', '部分回复') + 'event: done\ndata: incomplete',
    sse('chunk', '完整回复') + sse('done', 'session'),
    sse('chunk', '临时片段') + sse('answer', { answer: '最终回复' }) + sse('chunk', '迟到片段') + sse('done', 'session'),
    sse('chunk', '临时片段') + sse('error', '服务繁忙'),
  ]
  await page.route('**/api/v1/knowledge/chat/stream', route => route.fulfill({
    contentType: 'text/event-stream', body: replies.shift(),
  }))
  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  for (const expected of ['部分回复', '完整回复', '最终回复', '服务繁忙']) {
    await input.fill('如何退货？')
    await page.getByRole('button', { name: '发送' }).click()
    await expect(input).toBeEnabled()
    await expect(page.locator('.ai-msg').last()).toContainText(expected)
    await expect(page.getByRole('alert')).toHaveText('回答中断，内容可能不完整，请重新提问。')
  }
  await expect(page.locator('.ai-msg').first()).toContainText('部分回复')
  await expect(page.getByText('临时片段')).toHaveCount(0)
  await expect(page.locator('.ai-msg').nth(2)).toHaveText('最终回复')
})

test('客服读取部分回答后网络断开，保留已收到的内容并允许再次提问', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.addInitScript(chunk => {
    const fetch = window.fetch.bind(window)
    window.fetch = (resource, options) => {
      if (!String(resource).endsWith('/knowledge/chat/stream')) return fetch(resource, options)
      return Promise.resolve(new Response(new ReadableStream({
        start(controller) { controller.enqueue(new TextEncoder().encode(chunk)) },
        pull(controller) { controller.error(new TypeError('Network error')) },
      })))
    }
  }, sse('chunk', '第一步是提交申请'))
  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  await input.fill('如何退货？')
  await page.getByRole('button', { name: '发送' }).click()
  await expect(page.getByRole('alert')).toContainText('回答中断')
  await expect(page.getByText('第一步是提交申请')).toBeVisible()
  await expect(input).toBeEnabled()
})

test('客服流返回 401 时清除过期会话，登录后返回原地址', async ({ page, baseURL }) => {
  await page.context().addCookies([
    { name: 'token', value: 'expired-token', url: baseURL! },
    { name: 'username', value: 'buyer', url: baseURL! },
  ])
  const streamTokens: (string | undefined)[] = []
  await page.route('**/api/v1/knowledge/chat/stream', route => {
    const token = route.request().headers().authorization
    streamTokens.push(token)
    if (token === 'Bearer expired-token') return route.fulfill({ status: 401 })
    return route.fulfill({ contentType: 'text/event-stream', body: sse('answer', { answer: '登录后的客服回复' }) })
  })
  await page.route('**/api/v1/auth/login', route => {
    expect(route.request().headers().authorization).toBeUndefined()
    return route.fulfill({ json: { code: 200, data: { token: 'fresh-token', username: 'buyer' } } })
  })

  const destination = '/knowledge?source=orders#chat'
  await openPage(page, destination)
  await page.getByPlaceholder('输入您的问题...').fill('帮我查订单')
  await page.getByRole('button', { name: '发送' }).click()

  await expect(page.getByText('请先登录后再使用智能客服。')).toBeVisible()
  await expect(page.getByText('帮我查订单')).toHaveCount(0)
  await expect.poll(async () => (await page.context().cookies()).filter(cookie => ['token', 'username'].includes(cookie.name))).toEqual([])
  await page.getByRole('link', { name: '去登录' }).click()
  await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('returnTo') === destination)
  await page.getByPlaceholder('用户名').fill('buyer')
  await page.getByPlaceholder('密码').fill('test-pass')
  await page.getByRole('button', { name: '登录', exact: true }).click()

  await expect(page).toHaveURL(`${baseURL}${destination}`)
  await page.getByPlaceholder('输入您的问题...').fill('我能查看订单了吗？')
  await page.getByRole('button', { name: '发送' }).click()
  await expect(page.getByText('登录后的客服回复')).toBeVisible()
  expect(streamTokens).toEqual(['Bearer expired-token', 'Bearer fresh-token'])
  await page.route('**/api/v1/**', route => route.fulfill({ json: { code: 200, data: { records: [] } } }))
  await page.getByRole('button', { name: '返回' }).click()
  await expect(page).toHaveURL('/')
})

test('从购物车进入客服，完成注册后返回原站内页面', async ({ page }) => {
  await page.route('**/api/v1/auth/register', route => route.fulfill({
    json: { code: 200, data: { token: 'new-token', username: 'buyer' } },
  }))
  const source = '/cart?tab=items#selected'
  await openPage(page, source)
  await page.getByRole('link', { name: '智能客服' }).click()
  await page.getByRole('link', { name: '去登录' }).click()
  await page.getByRole('link', { name: '立即注册' }).click()
  await page.getByPlaceholder(/用户名/).fill('buyer')
  await page.getByPlaceholder(/密码/).fill('test-pass')
  await page.getByRole('button', { name: '注 册' }).click()
  await expect(page.getByPlaceholder('输入您的问题...')).toBeVisible()
  await page.getByRole('button', { name: '返回' }).click()
  await expect(page).toHaveURL(source)
})

test('切换账号再切回后，客服旧流迟到的 401 不会清除当前会话', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.addInitScript(() => {
    const fetch = window.fetch.bind(window)
    let firstStream = true
    window.fetch = (resource, options) => {
      if (firstStream && String(resource).endsWith('/knowledge/chat/stream')) {
        // Deliver the old response even after the page aborts the stream.
        firstStream = false
        return fetch(resource, { ...options, signal: undefined }).then(response => {
          document.documentElement.dataset.oldStreamStatus = String(response.status)
          return response
        })
      }
      return fetch(resource, options)
    }
  })
  let releaseOldStream!: () => void
  const oldStream = new Promise<void>(resolve => { releaseOldStream = resolve })
  const sessions: unknown[] = []
  const streamPath = '**/api/v1/knowledge/chat/stream'
  await page.route(streamPath, async route => {
    const { question, sessionId } = route.request().postDataJSON()
    if (question === '旧问题') {
      await oldStream
      return route.fulfill({ status: 401 })
    }
    sessions.push(sessionId)
    return route.fulfill({
      contentType: 'text/event-stream',
      body: sse('answer', { answer: `当前回答 ${sessions.length}`, sessionId: 'current-session' }),
    })
  })

  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  const send = page.getByRole('button', { name: '发送' })
  const oldRequest = page.waitForRequest(streamPath)
  try {
    await input.fill('旧问题')
    await send.click()
    await oldRequest
    await page.evaluate(() => {
      const auth = (document.getElementById('__nuxt') as any).__vue_app__.config.globalProperties.$pinia._s.get('auth')
      auth.token = 'buyer-b'
      auth.token = 'buyer-a'
    })
    await input.fill('当前问题')
    await send.click()
    await expect(page.getByText('当前回答 1')).toBeVisible()
  } finally {
    releaseOldStream()
  }

  await expect(page.locator('html')).toHaveAttribute('data-old-stream-status', '401')
  await expect(page.getByRole('link', { name: '去登录' })).toHaveCount(0)
  await expect(page.getByText('当前回答 1')).toBeVisible()
  await input.fill('继续当前会话')
  await send.click()
  await expect(page.getByText('当前回答 2')).toBeVisible()
  expect(sessions).toEqual([undefined, 'current-session'])
})

test('knowledge page should show light route and route only in debug mode', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'mock-token', url: baseURL! }])

  await page.addInitScript(() => {
    localStorage.setItem('kb_debug', '1')
  })

  await page.route('**/api/v1/knowledge/chat/stream', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'text/event-stream; charset=utf-8',
      body: [
        sse('start', 'stream-session'),
        sse('lightRoute', 'RAG_FAQ_CHANNEL'),
        sse('route', 'RAG_FAQ'),
        sse('answer', { answer: '调试答案', sessionId: 'stream-session', sources: [] }),
        sse('done', 'stream-session'),
      ].join(''),
    })
  })

  await openPage(page)
  await page.getByPlaceholder('输入您的问题...').fill('平台退货规则是什么？')
  await page.getByRole('button', { name: '发送' }).click()

  await expect(page.getByText('调试信息')).toBeVisible()
  await expect(page.getByText('轻量路由')).toBeVisible()
  await expect(page.getByText('RAG_FAQ_CHANNEL', { exact: true })).toBeVisible()
  await expect(page.getByText('业务路由')).toBeVisible()
  await expect(page.getByText('RAG_FAQ', { exact: true })).toBeVisible()
})

test('客服收到 done 或 error 后立即停止未关闭的流，并忽略后续片段', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.addInitScript(replies => {
    const fetch = window.fetch.bind(window)
    window.fetch = (resource, options) => {
      if (!String(resource).endsWith('/knowledge/chat/stream')) return fetch(resource, options)
      return Promise.resolve(new Response(new ReadableStream({
        start(controller) { controller.enqueue(new TextEncoder().encode(replies.shift())) },
      })))
    }
  }, [
    sse('chunk', '回答完毕') + sse('done', 'session') + sse('chunk', '迟到的片段'),
    sse('error', '请稍后再试') + sse('chunk', '迟到的片段'),
  ])
  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  for (const expected of ['回答完毕', '请稍后再试']) {
    await input.fill('查询订单')
    await page.getByRole('button', { name: '发送' }).click()
    await expect(page.locator('.ai-msg').last()).toHaveText(expected)
    await expect(input).toBeEnabled()
  }
})

test('客服等待首个事件或后续片段超时后取消请求，再次提问可正常完成', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  await page.clock.install()
  await page.addInitScript(({ chunk, done }) => {
    const fetch = window.fetch.bind(window)
    let turn = 0
    window.fetch = (resource, options) => {
      if (!String(resource).endsWith('/knowledge/chat/stream')) return fetch(resource, options)
      turn++
      if (turn === 3) return Promise.resolve(new Response(done))
      const signal = options!.signal!
      signal.addEventListener('abort', () => { document.documentElement.dataset.aborted = String(turn) })
      if (turn === 1) {
        return new Promise<Response>((_, reject) => signal.addEventListener('abort', () => reject(signal.reason)))
      }
      return Promise.resolve(new Response(new ReadableStream({
        start(controller) {
          // Browsers may report a generic AbortError while reading the response body.
          signal.addEventListener('abort', () => controller.error(new DOMException('Aborted', 'AbortError')))
          setTimeout(() => controller.enqueue(new TextEncoder().encode(chunk)), 40_000)
        },
      })))
    }
  }, { chunk: sse('chunk', '部分内容'), done: sse('answer', { answer: '恢复正常' }) })
  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  for (const turn of [1, 2, 3]) {
    await input.fill('查询订单')
    await page.getByRole('button', { name: '发送' }).click()
    const reply = page.locator('.ai-msg').last()
    if (turn === 2) {
      await page.clock.fastForward(41_000)
      await expect(reply).toContainText('部分内容')
      await page.clock.fastForward(25_000)
      await expect(input).toBeDisabled()
    }
    if (turn < 3) {
      await page.clock.fastForward(61_000)
      await expect(page.locator('html')).toHaveAttribute('data-aborted', String(turn))
      await expect(reply.getByRole('alert')).toContainText('超时')
      if (turn === 2) await expect(reply).toContainText('部分内容')
    } else {
      await expect(reply).toHaveText('恢复正常')
    }
    await expect(input).toBeEnabled()
  }
})

test('换号和返回站内来源会主动取消客服流，不提示超时', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-a', url: baseURL! }])
  await page.addInitScript(chunk => {
    const fetch = window.fetch.bind(window)
    let cancelled = 0
    window.fetch = (resource, options) => {
      if (!String(resource).endsWith('/knowledge/chat/stream')) return fetch(resource, options)
      const signal = options!.signal!
      return Promise.resolve(new Response(new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode(chunk))
          signal.addEventListener('abort', () => {
            document.documentElement.dataset.cancelled = `${++cancelled}:${signal.reason.name}`
            controller.error(new DOMException('Aborted', 'AbortError'))
          })
        },
      })))
    }
  }, sse('chunk', '尚未完成'))
  await openPage(page, '/cart')
  await page.getByRole('link', { name: '智能客服' }).click()
  for (const turn of [1, 2]) {
    await page.getByPlaceholder('输入您的问题...').fill('查询订单')
    await page.getByRole('button', { name: '发送' }).click()
    await expect(page.getByText('尚未完成')).toBeVisible()
    if (turn === 1) {
      await page.evaluate(() => {
        const app = (document.getElementById('__nuxt') as any).__vue_app__
        app.config.globalProperties.$pinia._s.get('auth').token = 'buyer-b'
      })
    } else {
      await page.getByRole('button', { name: '返回' }).click()
      await expect(page).toHaveURL('/cart')
    }
    await expect(page.locator('html')).toHaveAttribute('data-cancelled', `${turn}:AbortError`)
    await expect(page.getByText('尚未完成')).toHaveCount(0)
    await expect(page.getByRole('alert')).toHaveCount(0)
  }
})

test('客服异常 answer 不覆盖片段或会话，提示后允许重新提问', async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: 'token', value: 'buyer-token', url: baseURL! }])
  const replies = [
    sse('start', 'valid') + sse('chunk', '片段一') + sse('answer', '{"answer":'),
    sse('chunk', '片段二') + sse('answer', { answer: { text: '错误' }, sessionId: 'invalid' }),
    sse('answer', { answer: '  ' }),
    sse('answer', { answer: '恢复正常' }),
  ]
  const sessions: unknown[] = []
  await page.route('**/api/v1/knowledge/chat/stream', route => {
    sessions.push(route.request().postDataJSON().sessionId)
    return route.fulfill({ contentType: 'text/event-stream', body: replies.shift() + sse('done', 'valid') })
  })
  await openPage(page)
  const input = page.getByPlaceholder('输入您的问题...')
  for (const expected of ['片段一', '片段二', '', '恢复正常']) {
    await input.fill('查询订单')
    await page.getByRole('button', { name: '发送' }).click()
    await expect(input).toBeEnabled()
    const reply = page.locator('.ai-msg').last()
    if (expected === '恢复正常') {
      await expect(reply).toHaveText(expected)
    } else {
      await expect(reply.getByRole('alert')).toContainText('格式异常')
      await expect(reply).toHaveText(expected + ' 回答格式异常，请重新提问。')
    }
  }
  expect(sessions).toEqual([undefined, 'valid', 'valid', 'valid'])
})
