import type { Page } from '@playwright/test'
import { BASE_URL } from './env'

/**
 * A test-side subscription to `GET /api/events` (SPEC 2.9) with the session of `page`, read with Node's fetch so the
 * test sees exactly what the server pushes. The server sends one `<topic>.snapshot` per topic, then `ready`, then live
 * events (e.g. `clock.changed`); comment heartbeats are skipped. The stream ends when the session ends or the persona
 * switches (the server closes it), so open it after the persona switch that precedes the action.
 *
 * Payloads are small JSON objects (ids, counts, states); `data` is the parsed JSON, or the raw text if it is not JSON.
 */

export type SseEvent = { event: string; data: unknown; text: string; id: string | undefined; receivedAt: number }

export type SsePredicate = (event: SseEvent) => boolean

export type SseStream = {
  readonly topics: readonly string[]
  /** Snapshots received before `ready`, by event name. */
  readonly snapshots: ReadonlyMap<string, SseEvent>
  /** Live events received after `ready`, oldest first. */
  readonly events: readonly SseEvent[]
  /** The first live event (already received or still to come) that matches. */
  waitFor(predicate: SsePredicate, options?: { timeout?: number; description?: string }): Promise<SseEvent>
  close(): Promise<void>
}

type Waiter = { predicate: SsePredicate; resolve: (event: SseEvent) => void; reject: (error: Error) => void }

/** Opens the stream and resolves once the server has sent `ready` (snapshots received, live events from here on). */
export async function openSse(page: Page, topics: readonly string[], options: { timeout?: number } = {}): Promise<SseStream> {
  const timeout = options.timeout ?? 30_000
  const cookies = await page.context().cookies(BASE_URL)
  const controller = new AbortController()
  const query = topics.map((topic) => encodeURIComponent(topic)).join(',')
  const response = await fetch(`${BASE_URL}/api/events?topics=${query}`, {
    headers: { Accept: 'text/event-stream', Cookie: cookies.map((cookie) => `${cookie.name}=${cookie.value}`).join('; ') },
    signal: controller.signal,
  })
  if (!response.ok || !response.body) {
    const body = await response.text().catch(() => '')
    controller.abort()
    throw new Error(`GET /api/events?topics=${topics.join(',')} answered ${response.status}: ${body.slice(0, 300)}`)
  }

  const snapshots = new Map<string, SseEvent>()
  const events: SseEvent[] = []
  const waiters = new Set<Waiter>()
  let ready = false
  let ended: Error | undefined
  let markReady!: () => void
  let failReady!: (error: Error) => void
  const readyPromise = new Promise<void>((resolve, reject) => {
    markReady = resolve
    failReady = reject
  })

  const dispatch = (event: SseEvent) => {
    if (!ready) {
      if (event.event === 'ready') {
        ready = true
        markReady()
      } else {
        snapshots.set(event.event, event)
      }
      return
    }
    events.push(event)
    for (const waiter of [...waiters]) {
      let matched = false
      try {
        matched = waiter.predicate(event)
      } catch {
        matched = false
      }
      if (matched) {
        waiters.delete(waiter)
        waiter.resolve(event)
      }
    }
  }

  const body = response.body
  const pump = (async () => {
    const reader = body.pipeThrough(new TextDecoderStream()).getReader()
    let buffer = ''
    let name = ''
    let id: string | undefined
    let data: string[] = []
    try {
      for (;;) {
        const { value, done } = await reader.read()
        if (done) break
        buffer += value
        let newline = buffer.indexOf('\n')
        while (newline >= 0) {
          const line = buffer.slice(0, newline).replace(/\r$/, '')
          buffer = buffer.slice(newline + 1)
          newline = buffer.indexOf('\n')
          if (line === '') {
            if (name || data.length > 0) {
              const text = data.join('\n')
              dispatch({ event: name || 'message', data: parseData(text), text, id, receivedAt: Date.now() })
            }
            name = ''
            data = []
            continue
          }
          if (line.startsWith(':')) continue
          const colon = line.indexOf(':')
          const field = colon < 0 ? line : line.slice(0, colon)
          const fieldValue = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '')
          if (field === 'event') name = fieldValue
          else if (field === 'data') data.push(fieldValue)
          else if (field === 'id') id = fieldValue
        }
      }
      ended = new Error(`The event stream for ${topics.join(',')} ended (session ended or persona switched)`)
    } catch (error) {
      ended = controller.signal.aborted
        ? new Error(`The event stream for ${topics.join(',')} was closed`)
        : error instanceof Error ? error : new Error(String(error))
    }
    failReady(ended)
    for (const waiter of waiters) waiter.reject(ended)
    waiters.clear()
  })()

  const close = async () => {
    controller.abort()
    await pump
  }

  let timer: NodeJS.Timeout | undefined
  try {
    await Promise.race([
      readyPromise,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`No "ready" event within ${timeout} ms for topics ${topics.join(',')}`)), timeout)
      }),
    ])
  } catch (error) {
    await close()
    throw error
  } finally {
    clearTimeout(timer)
  }

  return {
    topics,
    snapshots,
    events,
    close,
    waitFor: (predicate, waitOptions = {}) => {
      const seen = events.find((event) => {
        try {
          return predicate(event)
        } catch {
          return false
        }
      })
      if (seen) return Promise.resolve(seen)
      if (ended) return Promise.reject(ended)
      const limit = waitOptions.timeout ?? timeout
      return new Promise<SseEvent>((resolve, reject) => {
        const waiter: Waiter = {
          predicate,
          resolve: (event) => {
            clearTimeout(waiterTimer)
            resolve(event)
          },
          reject: (error) => {
            clearTimeout(waiterTimer)
            reject(error)
          },
        }
        const waiterTimer = setTimeout(() => {
          waiters.delete(waiter)
          const what = waitOptions.description ?? 'a matching event'
          const received = events.map((event) => event.event).join(', ') || 'none'
          reject(new Error(`No SSE event within ${limit} ms: ${what} (live events received: ${received})`))
        }, limit)
        waiters.add(waiter)
      })
    },
  }
}

/**
 * Waits for one live event on `topic` that matches `predicate`. With `action`, the stream is opened (and `ready`
 * received) before the action runs, so the event cannot be missed. Closes the stream either way.
 */
export async function waitForSse(
  page: Page,
  topic: string,
  predicate: SsePredicate,
  options: { action?: () => Promise<unknown>; timeout?: number; description?: string } = {},
): Promise<SseEvent> {
  const stream = await openSse(page, [topic], { timeout: options.timeout })
  try {
    const pending = stream.waitFor(predicate, { timeout: options.timeout, description: options.description })
    pending.catch(() => undefined) // reported below if the action succeeds
    if (options.action) await options.action()
    return await pending
  } finally {
    await stream.close()
  }
}

/** `event.data` as an object, for predicates: `sseData(event).fileId === id`. */
export function sseData(event: SseEvent): Record<string, unknown> {
  return event.data && typeof event.data === 'object' ? (event.data as Record<string, unknown>) : {}
}

function parseData(text: string): unknown {
  if (!text) return undefined
  try {
    return JSON.parse(text) as unknown
  } catch {
    return text
  }
}
