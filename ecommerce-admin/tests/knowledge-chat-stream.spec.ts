import { test, expect } from '@playwright/test'
import type { App } from 'vue'

test.beforeEach(async ({ page }) => {
  await page.route('https://{fonts.googleapis.com,ui-avatars.com}/**', route => route.abort())
})

function sse(event: string, data: unknown) {
  return `event:${event}\ndata:${typeof data === 'string' ? data : JSON.stringify(data)}\n\n`
}

test('platform knowledge chat page should stream from admin knowledge endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'ops')
    localStorage.setItem('username', 'ops-a')
  })

  let streamEndpointHit = false

  await page.route('**/api/v1/admin/knowledge/chat/stream', async (route) => {
    streamEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'text/event-stream; charset=utf-8',
      body: [
        sse('start', 'admin-session'),
        sse('lightRoute', 'RAG_FAQ_CHANNEL'),
        sse('route', 'RAG_FAQ'),
        sse('chunk', '平台'),
        sse('chunk', '知识库'),
        sse('answer', { answer: '平台知识库', sessionId: 'admin-session', sources: [] }),
        sse('done', 'admin-session'),
      ].join(''),
    })
  })

  await page.goto('/knowledge/chat')
  await page.getByPlaceholder('输入问题或调试语句').fill('平台规则是什么')
  await page.getByRole('button', { name: '发送' }).click()

  await expect.poll(() => streamEndpointHit).toBeTruthy()
  await expect(page.locator('.conversation-panel').getByText('平台知识库', { exact: true })).toBeVisible()
  await expect(page.getByText('轻量路由')).toBeVisible()
  await expect(page.getByText('RAG_FAQ_CHANNEL', { exact: true })).toBeVisible()
  await expect(page.getByText('业务路由')).toBeVisible()
  await expect(page.getByText('RAG_FAQ', { exact: true })).toBeVisible()
  await expect(page.getByText('最终答案')).toBeVisible()
  await expect(page.getByText('{"answer":"平台知识库","sessionId')).toHaveCount(0)
})

test('merchant knowledge chat page should stream from merchant knowledge endpoint', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'merchant')
    localStorage.setItem('username', 'merchant-a')
    localStorage.setItem('merchantId', '9001')
  })

  let streamEndpointHit = false

  await page.route('**/api/v1/admin/merchant/knowledge/chat/stream', async (route) => {
    streamEndpointHit = true
    await route.fulfill({
      status: 200,
      contentType: 'text/event-stream; charset=utf-8',
      body: [
        sse('start', 'merchant-session'),
        sse('lightRoute', 'RAG_FAQ_CHANNEL'),
        sse('route', 'RAG_FAQ'),
        sse('chunk', '商家'),
        sse('chunk', '发货'),
        sse('answer', { answer: '商家发货', sessionId: 'merchant-session', sources: [] }),
        sse('done', 'merchant-session'),
      ].join(''),
    })
  })

  await page.goto('/merchant/knowledge/chat')
  await page.getByPlaceholder('输入问题或调试语句').fill('商家发货规则是什么')
  await page.getByRole('button', { name: '发送' }).click()

  await expect.poll(() => streamEndpointHit).toBeTruthy()
  await expect(page.locator('.conversation-panel').getByText('商家发货', { exact: true })).toBeVisible()
})

test('知识问答处理 CRLF 多行事件，忽略未结束的答案并沿用会话', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'ops')
  })
  const payloads: { question: string; sessionId?: string }[] = []
  await page.route('**/api/v1/admin/knowledge/chat/stream', route => {
    payloads.push(route.request().postDataJSON())
    return route.fulfill({
      contentType: 'text/event-stream; charset=utf-8',
      body: payloads.length === 1
        ? [
          ': 心跳', '',
          'event: start', 'data: session-21', '',
          'event: chunk', 'data: 第一行', 'data: 第二行', '',
          'event: done', 'data: session-21', '',
          'event: answer', 'data: {"answer":"未结束的答案"}',
        ].join('\r\n')
        : sse('answer', { answer: '继续回答', sessionId: 'session-21' }),
    })
  })

  await page.goto('/knowledge/chat')
  const input = page.getByPlaceholder('输入问题或调试语句')
  await input.fill('第一个问题')
  await page.getByRole('button', { name: '发送' }).click()
  await expect(input).toBeEnabled()
  const answer = page.locator('.conversation-panel .assistant .message-content')
  await expect(answer).toHaveJSProperty('textContent', '第一行\n第二行')
  await expect(page.getByText('未结束的答案', { exact: true })).toHaveCount(0)

  await input.fill('第二个问题')
  await page.getByRole('button', { name: '发送' }).click()
  await expect(answer.last()).toHaveText('继续回答')
  expect(payloads).toEqual([{ question: '第一个问题' }, { question: '第二个问题', sessionId: 'session-21' }])
})

test('问答流仅返回片段就关闭时保留片段并提示中断，后续明确的错误不会被替换', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'ops')
  })
  const replies = [
    sse('chunk', '已收到') + sse('chunk', '部分回答'),
    sse('error', '知识库暂不可用'),
  ]
  await page.route('**/api/v1/admin/knowledge/chat/stream', route => route.fulfill({
    contentType: 'text/event-stream; charset=utf-8',
    body: replies.shift(),
  }))
  await page.goto('/knowledge/chat')
  const input = page.getByPlaceholder('输入问题或调试语句')
  const answers = page.locator('.conversation-panel .assistant .message-content')
  await input.fill('平台规则是什么')
  await input.press('Enter')
  await expect(answers.first()).toContainText('已收到部分回答')
  await expect(answers.first()).toContainText('回答异常中断')
  await input.fill('再次提问')
  await input.press('Enter')
  await expect(answers.nth(1)).toHaveText('知识库暂不可用')
})

test('platform knowledge chat page should show login expired message on 401 stream response', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('token', 'mock-token')
    localStorage.setItem('type', 'ops')
    localStorage.setItem('username', 'ops-a')
  })

  await page.route('**/api/v1/admin/knowledge/chat/stream', async (route) => {
    await route.fulfill({
      status: 401,
      contentType: 'application/json',
      body: JSON.stringify({ code: 401, message: 'Unauthorized' }),
    })
  })

  await page.goto('/knowledge/chat')
  await page.getByPlaceholder('输入问题或调试语句').fill('平台规则是什么')
  await page.getByRole('button', { name: '发送' }).click()

  await expect(page.getByText('登录已失效，请重新登录')).toBeVisible()
})

for (const [type, path] of [['ops', '/knowledge/chat'], ['merchant', '/merchant/knowledge/chat']]) {
  test(`${path} 异常最终答案保留片段并提示重试，不污染后续会话`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('type', type)
      localStorage.setItem('token', 'mock-token')
      if (type === 'merchant') localStorage.setItem('merchantId', '9001')
    }, type)
    const invalid = [
      { answer: { text: '错误答案' }, sessionId: '错误会话' },
      { answer: '   ', sessionId: '错误会话' },
      { answer: '错误答案', sessionId: 123 },
      { answer: '错误答案', sessionId: '  ' },
      { sessionId: '错误会话' },
      null,
    ]
    const sessions: unknown[] = []
    await page.route(`**/api/v1/admin${path}/stream`, route => {
      const index = sessions.length
      sessions.push(route.request().postDataJSON().sessionId)
      const body = index < invalid.length
        ? (index === 0 ? sse('start', '有效会话') : '') + sse('chunk', '已收到片段')
          + sse('answer', invalid[index]) + sse('done', 'ok')
        : sse('answer', '正常回答')
      return route.fulfill({ contentType: 'text/event-stream', body })
    })
    await page.goto(path)
    const input = page.getByPlaceholder('输入问题或调试语句')
    const answers = page.locator('.conversation-panel .assistant .message-content')
    for (const index of invalid.keys()) {
      await input.fill(`问题${index}`)
      await input.press('Enter')
      await expect(answers.nth(index)).toHaveText(/^已收到片段\s+.*请重试$/)
      await expect(page.getByText('最终答案', { exact: true })).toHaveCount(0)
    }
    await input.fill('重试')
    await input.press('Enter')
    await expect(answers.last()).toHaveText('正常回答')
    expect(sessions).toEqual([undefined, ...invalid.map(() => '有效会话')])
  })

  test(`${path} 空闲超时取消请求，收到事件后重新计时并保留已有回答`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('type', type)
      localStorage.setItem('token', 'mock-token')
      if (type === 'merchant') localStorage.setItem('merchantId', '9001')
    }, type)
    await page.goto(path)
    await page.clock.install()
    const state = await page.evaluateHandle(({ chunk, answer, done }) => {
      const original = window.fetch
      const state = { requests: 0, aborts: 0 }
      window.fetch = async (url, init) => {
        if (!String(url).endsWith('/knowledge/chat/stream')) return original(url, init)
        const request = ++state.requests
        const signal = init!.signal!
        signal.addEventListener('abort', () => { state.aborts++ })
        if (request === 1) {
          return new Promise<Response>((_, reject) => signal.addEventListener('abort', () => reject(signal.reason)))
        }
        return new Response(new ReadableStream({
          start(controller) {
            signal.addEventListener('abort', () => controller.error(new DOMException('取消', 'AbortError')))
            const send = (frames: string) => controller.enqueue(new TextEncoder().encode(frames))
            if (request === 2) setTimeout(() => send(chunk), 40_000)
            else if (request === 3) send(answer)
            else send(done)
          },
        }))
      }
      return state
    }, { chunk: sse('chunk', '部分回答'), answer: sse('answer', { answer: '完整回答' }),
      done: sse('chunk', '恢复正常') + sse('done', 'ok') })

    const input = page.getByPlaceholder('输入问题或调试语句')
    const answers = page.locator('.conversation-panel .assistant .message-content')
    await input.fill('未收到响应')
    await input.press('Enter')
    await expect(input).toBeDisabled()
    await page.clock.fastForward(61_000)
    await expect(input).toBeEnabled()
    await expect(answers.first()).toHaveText('问答响应超时，请重试')

    await input.fill('部分响应')
    await input.press('Enter')
    await page.clock.fastForward(40_000)
    await expect(answers.nth(1)).toHaveText('部分回答')
    await page.clock.fastForward(30_000)
    await expect(input).toBeDisabled()
    await page.clock.fastForward(31_000)
    await expect(input).toBeEnabled()
    await expect(answers.nth(1)).toHaveJSProperty('textContent', '部分回答\n\n问答响应超时，请重试')

    await input.fill('收到答案但未关闭')
    await input.press('Enter')
    await expect(answers.nth(2)).toHaveText('完整回答')
    await page.clock.fastForward(61_000)
    await expect(input).toBeEnabled()
    await expect(answers.nth(2)).toHaveText('完整回答')

    await input.fill('重试')
    await input.press('Enter')
    await expect(input).toBeEnabled()
    await page.clock.fastForward(61_000)
    await expect(answers.last()).toHaveText('恢复正常')
    expect(await state.jsonValue()).toEqual({ requests: 4, aborts: 3 })
  })

  test(`${path} 读取失败保留片段或最终答案，收到终止事件即可继续发送`, async ({ page }) => {
    await page.addInitScript(type => {
      localStorage.setItem('type', type)
      localStorage.setItem('token', 'mock-token')
      if (type === 'merchant') localStorage.setItem('merchantId', '9001')
    }, type)
    await page.goto(path)
    const replies = [
      { frames: sse('chunk', '已读片段'), fail: true, expected: '已读片段\n\n回答异常中断，请重试' },
      { frames: sse('answer', { answer: '完整回答' }), fail: true, expected: '完整回答' },
      { frames: sse('error', '知识库维护中'), fail: false, expected: '知识库维护中' },
      { frames: sse('chunk', '已生成') + sse('error', '生成失败'), fail: false, expected: '已生成\n\n生成失败' },
      { frames: sse('chunk', '恢复正常') + sse('done', 'ok'), fail: false, expected: '恢复正常' },
    ]
    await page.evaluate(({ replies, late }) => {
      const original = window.fetch
      window.fetch = async (url, init) => {
        if (!String(url).endsWith('/knowledge/chat/stream')) return original(url, init)
        const { frames, fail } = replies.shift()!
        const bytes = new TextEncoder().encode(fail ? frames : frames + late)
        // 终止事件之后保持连接打开，其他响应在下一次读取时断开。
        return new Response(new ReadableStream({
          start(controller) { controller.enqueue(bytes) },
          pull(controller) {
            if (fail) controller.error(new TypeError('connection lost'))
          },
        }, { highWaterMark: 0 }))
      }
    }, { replies, late: sse('chunk', '迟到片段') })

    const input = page.getByPlaceholder('输入问题或调试语句')
    const answers = page.locator('.conversation-panel .assistant .message-content')
    for (const [index, reply] of replies.entries()) {
      await input.fill(`问题${index}`)
      await input.press('Enter')
      await expect(input).toBeEnabled()
      await expect(answers.nth(index)).toHaveJSProperty('textContent', reply.expected)
      await expect(page.getByText('迟到片段')).toHaveCount(0)
    }
  })
}

test('切换问答入口及离页时取消旧请求，隔离迟到的会话和回答', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('token', 'mock-token'))
  await page.goto('/knowledge/chat')
  const state = await page.evaluateHandle(({ start, late }) => {
    const original = window.fetch
    const state = { aborts: 0, payloads: [] as unknown[] }
    window.fetch = async (url, init) => {
      if (!String(url).endsWith('/knowledge/chat/stream')) return original(url, init)
      state.payloads.push(JSON.parse(String(init?.body)))
      return new Response(new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode(start))
          init?.signal?.addEventListener('abort', () => {
            state.aborts++
            controller.enqueue(new TextEncoder().encode(late))
            controller.close()
          })
        },
      }))
    }
    return state
  }, { start: sse('start', '旧会话'), late: sse('answer', { answer: '迟到答案', sessionId: '迟到会话' }) })
  const input = page.getByPlaceholder('输入问题或调试语句')
  await input.fill('平台问题')
  await input.press('Enter')
  await expect(page.getByText('旧会话')).toBeVisible()
  await page.evaluate(async () => {
    const root = document.querySelector<HTMLElement & { __vue_app__: App }>('#app')!
    await root.__vue_app__.config.globalProperties.$router.push('/merchant/knowledge/chat')
  })
  await expect(page.getByRole('heading', { name: '商家知识问答工作台' })).toBeVisible()
  await expect(input).toBeEnabled()
  await expect(page.locator('.message-row, .event-item')).toHaveCount(0)
  await input.fill('商家问题')
  await input.press('Enter')
  await expect(input).toBeDisabled()
  await page.route('**/api/v1/admin/merchants?*', route => route.fulfill({ json: { code: 200, data: {} } }))
  await page.getByRole('link', { name: '商家列表' }).click()
  await expect(input).toHaveCount(0)
  expect(await state.jsonValue()).toEqual({ aborts: 2, payloads: [{ question: '平台问题' }, { question: '商家问题' }] })
})
