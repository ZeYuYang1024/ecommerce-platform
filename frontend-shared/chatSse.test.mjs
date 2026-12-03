import test from 'node:test'
import assert from 'node:assert/strict'

import {
  createSseEventStreamParser,
  postJsonSse,
} from './chatSse.mjs'

test('createSseEventStreamParser should emit parsed events across split chunks', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))

  parser.pushChunk('event:chunk\ndata:第一')
  parser.pushChunk('段\n\nevent:answer\ndata:{"answer":"ok"}\n\n')
  parser.flush()

  assert.deepEqual(events, [
    { event: 'chunk', data: '第一段' },
    { event: 'answer', data: { answer: 'ok' } },
  ])
})

test('createSseEventStreamParser should join multi-line data frames', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))

  parser.pushChunk('event:chunk\ndata:第一行\ndata:第二行\n\n')

  assert.deepEqual(events, [
    { event: 'chunk', data: '第一行\n第二行' },
  ])
})

test('createSseEventStreamParser should preserve plain-text chat payloads', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))
  const expected = [
    { event: 'start', data: '123' },
    { event: 'chunk', data: '  保留空白 \t\n\t缩进\n' },
    { event: 'chunk', data: ' ' },
    { event: 'chunk', data: 'null' },
    { event: 'chunk', data: '"保留引号"' },
    { event: 'chunk', data: '{"原文":true}' },
    { event: 'error', data: 'false' },
    { event: 'done', data: '123' },
  ]

  for (const { event, data } of expected) {
    const fields = data.split('\n').map((line) => `data: ${line}`).join('\n')
    parser.pushChunk(`event: ${event}\n${fields}\n\n`)
  }

  assert.deepEqual(events, expected)
})

test('createSseEventStreamParser should handle mixed line endings across chunks', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))

  parser.pushChunk('\uFEFFevent:chunk\r')
  parser.pushChunk('')
  parser.pushChunk('\n: heartbeat\rdata:第一段\r')
  parser.pushChunk('\n')
  assert.deepEqual(events, [])

  parser.pushChunk('\revent:answer\rdata: {"answer":"完成"}\n\r')

  assert.deepEqual(events, [
    { event: 'chunk', data: '第一段' },
    { event: 'answer', data: { answer: '完成' } },
  ])
})

test('createSseEventStreamParser should handle empty data fields and default event names', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))

  parser.pushChunk('event:ignored\n: heartbeat\nid:42\n\ndata\n\n')
  parser.pushChunk('event:chunk\nevent\ndata:next\n\n')

  assert.deepEqual(events, [
    { event: 'message', data: '' },
    { event: 'message', data: 'next' },
  ])
})

test('createSseEventStreamParser should discard a frame without a closing blank line', () => {
  const events = []
  const parser = createSseEventStreamParser((event) => events.push(event))

  parser.pushChunk('event:chunk\ndata:完整\n\nevent:answer\ndata:{"answer":"未完成"}\n')
  parser.flush()

  assert.deepEqual(events, [{ event: 'chunk', data: '完整' }])
})

test('postJsonSse should throw status error for non-2xx responses', async () => {
  await assert.rejects(
    () =>
      postJsonSse({
        url: 'http://example.test/stream',
        payload: { question: 'test' },
        fetchImpl: async () => ({
          ok: false,
          status: 401,
        }),
      }),
    (error) => {
      assert.equal(error.message, 'HTTP 401')
      assert.equal(error.status, 401)
      return true
    }
  )
})

test('postJsonSse should throw when response body is empty', async () => {
  await assert.rejects(
    () =>
      postJsonSse({
        url: 'http://example.test/stream',
        payload: { question: 'test' },
        fetchImpl: async () => ({
          ok: true,
          status: 200,
          body: null,
        }),
      }),
    /Stream body is empty/
  )
})

test('postJsonSse should decode split UTF-8 characters and release the stream reader', async () => {
  const bytes = new TextEncoder().encode('\uFEFFevent:chunk\r\ndata: 中文🙂\r\n\r\n')
  const body = new ReadableStream({
    start(controller) {
      for (const byte of bytes) {
        controller.enqueue(Uint8Array.of(byte))
      }
      controller.close()
    },
  })
  const events = []

  await postJsonSse({
    url: 'http://example.test/stream',
    payload: { question: 'test' },
    fetchImpl: async () => new Response(body),
    onEvent: (event) => events.push(event),
  })

  assert.deepEqual(events, [{ event: 'chunk', data: '中文🙂' }])
  assert.equal(body.locked, false)
})

test('postJsonSse should cancel and release the reader when the event handler fails', async () => {
  const failure = new Error('event handler failed')
  let cancelled = false
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(new TextEncoder().encode('event:chunk\ndata:test\n\n'))
    },
    cancel() {
      cancelled = true
    },
  })

  await assert.rejects(
    () => postJsonSse({
      url: 'http://example.test/stream',
      payload: { question: 'test' },
      fetchImpl: async () => new Response(body),
      onEvent() {
        throw failure
      },
    }),
    (error) => error === failure,
  )

  assert.equal(cancelled, true)
  assert.equal(body.locked, false)
})
