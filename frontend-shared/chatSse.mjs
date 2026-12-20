const plainTextEvents = new Set(['start', 'lightRoute', 'route', 'chunk', 'done', 'error'])

function parseEventData(event, data) {
  if (!data || plainTextEvents.has(event)) {
    return data
  }

  try {
    return JSON.parse(data)
  } catch {
    return data
  }
}

export function createSseEventStreamParser(onEvent) {
  let pendingLine = ''
  let eventName = ''
  let atStart = true
  let skipLeadingLf = false
  const dataLines = []

  function processLine(line) {
    if (line === '') {
      const event = eventName || 'message'
      const data = dataLines.length ? dataLines.join('\n') : null
      eventName = ''
      dataLines.length = 0
      if (data !== null) {
        onEvent({ event, data: parseEventData(event, data) })
      }
      return
    }

    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    const value = colon === -1 ? '' : line.slice(colon + 1).replace(/^ /, '')
    if (field === 'event') {
      eventName = value
    } else if (field === 'data') {
      dataLines.push(value)
    }
  }

  return {
    pushChunk(chunk) {
      if (!chunk) return

      if (atStart) {
        chunk = chunk.replace(/^\uFEFF/, '')
        atStart = false
      }

      if (skipLeadingLf && chunk.startsWith('\n')) {
        chunk = chunk.slice(1)
      }
      skipLeadingLf = chunk.endsWith('\r')

      const lines = chunk.split(/\r\n?|\n/)
      lines[0] = pendingLine + lines[0]
      pendingLine = lines.pop()
      for (const line of lines) {
        processLine(line)
      }
    },
    flush() {
      pendingLine = ''
      eventName = ''
      dataLines.length = 0
      atStart = true
      skipLeadingLf = false
    },
  }
}

export async function postJsonSse({
  url,
  payload,
  headers = {},
  fetchImpl = fetch,
  onEvent,
  signal = undefined,
}) {
  const response = await fetchImpl(url, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      ...headers,
    },
    body: JSON.stringify(payload),
    signal,
  })

  if (!response.ok) {
    const error = new Error(`HTTP ${response.status}`)
    error.status = response.status
    throw error
  }

  if (!response.body) {
    throw new Error('Stream body is empty')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8', { ignoreBOM: true })
  let reachedEof = false
  let receivedTerminal = false
  const parser = createSseEventStreamParser((frame) => {
    // A single read can contain more frames after the terminal event.
    if (receivedTerminal) return
    receivedTerminal = frame.event === 'done' || frame.event === 'error'
    onEvent(frame)
  })

  try {
    while (!receivedTerminal) {
      const { value, done } = await reader.read()
      if (done) {
        reachedEof = true
        parser.pushChunk(decoder.decode())
        parser.flush()
        return
      }

      parser.pushChunk(decoder.decode(value, { stream: true }))
    }
  } finally {
    if (!reachedEof) {
      void reader.cancel().catch(() => {})
    }
    reader.releaseLock()
  }
}
