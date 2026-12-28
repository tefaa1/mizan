import { useEffect, useRef, useState } from 'react'

/**
 * Server-Sent Events from `GET /api/events?topics=a,b` (EventHub, tenant-scoped, same-origin cookie auth).
 *
 * - Handlers are keyed by SSE event name (`event:` line) and receive the parsed JSON `data:`.
 *   The hub sends a snapshot for the requested topics on every (re)connect, so missed events are covered.
 * - Reconnects with exponential backoff and jitter (1 s .. 30 s) after errors, and immediately when the
 *   browser comes back online. Changing handler functions does not reconnect; changing topics or the set
 *   of event names does.
 * - Browsers allow ~6 HTTP/1.1 connections per origin: open one stream per screen, not one per widget.
 */

export type StreamStatus = 'idle' | 'connecting' | 'open' | 'reconnecting'

export type EventHandlers<TEvents extends Record<string, unknown>> = {
  [K in keyof TEvents & string]?: (data: TEvents[K], event: MessageEvent<string>) => void
}

export type UseEventStreamOptions = {
  enabled?: boolean
  /** After every successful (re)connection. */
  onOpen?: () => void
  /** After every failure, with the count of consecutive failures (e.g. re-check the session after a few). */
  onError?: (consecutiveFailures: number) => void
  initialRetryMs?: number
  maxRetryMs?: number
}

export type EventStreamState = {
  status: StreamStatus
  /** Epoch millis of the last event received (any name), or null. */
  lastEventAt: number | null
}

const EVENTS_PATH = '/api/events'

export function eventStreamUrl(topics: readonly string[]): string {
  const unique = [...new Set(topics.map((topic) => topic.trim()).filter(Boolean))].sort()
  return `${EVENTS_PATH}?topics=${unique.map(encodeURIComponent).join(',')}`
}

/** "Equal jitter" backoff: half the exponential delay fixed, half random. */
export function backoffDelay(attempt: number, initialMs: number, maxMs: number, random: () => number = Math.random): number {
  const ceiling = Math.min(maxMs, initialMs * 2 ** Math.max(0, attempt))
  return Math.round(ceiling / 2 + random() * (ceiling / 2))
}

function parseData(raw: string): unknown {
  if (!raw) return undefined
  try {
    return JSON.parse(raw) as unknown
  } catch {
    return raw
  }
}

export function useEventStream<TEvents extends Record<string, unknown>>(
  topics: readonly string[],
  handlers: EventHandlers<TEvents>,
  options: UseEventStreamOptions = {},
): EventStreamState {
  const { enabled = true, initialRetryMs = 1_000, maxRetryMs = 30_000 } = options
  const [status, setStatus] = useState<StreamStatus>('connecting')
  const [lastEventAt, setLastEventAt] = useState<number | null>(null)

  const handlersRef = useRef(handlers)
  const optionsRef = useRef(options)
  useEffect(() => {
    handlersRef.current = handlers
    optionsRef.current = options
  })

  const topicsKey = [...new Set(topics.map((topic) => topic.trim()).filter(Boolean))].sort().join(',')
  const namesKey = Object.keys(handlers).sort().join(',')
  const active = enabled && topicsKey.length > 0

  useEffect(() => {
    if (!active) return
    let source: EventSource | null = null
    let retryTimer: ReturnType<typeof setTimeout> | undefined
    let failures = 0
    let disposed = false

    const connect = () => {
      if (disposed) return
      setStatus(failures === 0 ? 'connecting' : 'reconnecting')
      const current = new EventSource(eventStreamUrl(topicsKey.split(',')))
      source = current
      current.onopen = () => {
        failures = 0
        setStatus('open')
        optionsRef.current.onOpen?.()
      }
      current.onerror = () => {
        // Take over from the browser's fixed-interval retry so failures back off.
        current.close()
        if (source === current) source = null
        if (disposed) return
        failures += 1
        setStatus('reconnecting')
        optionsRef.current.onError?.(failures)
        retryTimer = setTimeout(connect, backoffDelay(failures - 1, initialRetryMs, maxRetryMs))
      }
      for (const name of namesKey.split(',').filter(Boolean)) {
        current.addEventListener(name, (event) => {
          const message = event as MessageEvent<string>
          setLastEventAt(Date.now())
          const handler = (handlersRef.current as Record<string, ((data: never, event: MessageEvent<string>) => void) | undefined>)[name]
          handler?.(parseData(message.data) as never, message)
        })
      }
    }

    const reconnectNow = () => {
      if (disposed || source) return
      clearTimeout(retryTimer)
      failures = 0
      connect()
    }

    window.addEventListener('online', reconnectNow)
    connect()
    return () => {
      disposed = true
      clearTimeout(retryTimer)
      source?.close()
      window.removeEventListener('online', reconnectNow)
    }
  }, [active, topicsKey, namesKey, initialRetryMs, maxRetryMs])

  return { status: active ? status : 'idle', lastEventAt }
}
