/**
 * Test-only helpers of the intake, commerce and integrations screens (not imported by app code). A page renders inside
 * a memory router with a fresh QueryClient and a persona session; `mockApi` replaces fetch at the api.ts boundary with
 * handlers keyed by "METHOD /path" (the query string is in `call.query`), and `stubEventSource` replaces EventSource
 * so SSE handlers can be driven from the test.
 */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import type { ReactNode } from 'react'
import { createMemoryRouter, Outlet, RouterProvider } from 'react-router'
import { vi } from 'vitest'
import { TooltipProvider } from '@/components/ui/tooltip'
import { createSession, SessionContext } from '@/features/auth/session'
import type { Me } from '@/features/auth/types'
import { PERSONA_PERMISSIONS } from '@/test/personas'

export type Persona = 'owner' | 'finance_manager' | 'accountant' | 'analyst' | 'treasurer' | 'auditor' | 'admin'

export const SEED_ENTITY_ID = '00000000-0000-0000-0004-000000000001'
export const ANALYST_ID = '00000000-0000-0000-0002-000000000004'

export function meOf(persona: Persona): Me {
  return {
    user: { id: ANALYST_ID, displayName: 'Amir Saleh', title: 'Analyst', persona, app: 'backoffice', locale: 'en' },
    tenant: { id: '00000000-0000-0000-0001-0000000000aa', name: 'Sahra Botanicals (fictional)', kind: 'SANDBOX', createdAt: '2026-12-02T08:00:00Z' },
    permissions: [...PERSONA_PERMISSIONS[persona]],
    personas: [],
  } as Me
}

export type ApiCall = { method: string; path: string; query: URLSearchParams; body: unknown; headers: Record<string, string> }
export type ApiReply = { status?: number; body?: unknown; etag?: string }
export type ApiHandler = (call: ApiCall) => ApiReply | unknown

function isReply(value: unknown): value is ApiReply {
  return !!value && typeof value === 'object' && ('status' in value || 'etag' in value) && Object.keys(value).every((key) => key === 'status' || key === 'body' || key === 'etag')
}

function headersOf(init: RequestInit): Record<string, string> {
  const out: Record<string, string> = {}
  new Headers(init.headers).forEach((value, key) => {
    out[key.toLowerCase()] = value
  })
  return out
}

/** Stubs fetch with handlers keyed by "METHOD /path"; unknown routes answer 404 problem+json. Returns the calls. */
export function mockApi(routes: Record<string, ApiHandler>) {
  const calls: ApiCall[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string | URL | Request, init: RequestInit = {}) => {
      const url = new URL(typeof input === 'string' ? input : input instanceof URL ? input.href : input.url, 'http://localhost')
      const method = (init.method ?? 'GET').toUpperCase()
      const body = typeof init.body === 'string' && init.body ? (JSON.parse(init.body) as unknown) : init.body
      const call: ApiCall = { method, path: url.pathname, query: url.searchParams, body, headers: headersOf(init) }
      calls.push(call)
      const handler = routes[`${method} ${url.pathname}`]
      if (!handler) {
        return new Response(JSON.stringify({ title: 'Not found', status: 404, code: 'not_found' }), { status: 404, headers: { 'Content-Type': 'application/problem+json' } })
      }
      const result = handler(call)
      if (result instanceof Response) return result
      const reply: ApiReply = isReply(result) ? result : { body: result }
      const status = reply.status ?? 200
      const headers: Record<string, string> = { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json' }
      if (reply.etag) headers.ETag = reply.etag
      return new Response(reply.body === undefined || status === 204 ? null : JSON.stringify(reply.body), { status, headers })
    }),
  )
  return calls
}

type Listener = (event: MessageEvent<string>) => void

/** A fake EventSource: `emit(name, data)` delivers an SSE event to every open source listening for it. */
export function stubEventSource() {
  const sources: FakeEventSource[] = []
  class FakeEventSource {
    url: string
    onopen: (() => void) | null = null
    onerror: (() => void) | null = null
    listeners = new Map<string, Listener[]>()
    closed = false
    constructor(url: string) {
      this.url = url
      sources.push(this)
      queueMicrotask(() => this.onopen?.())
    }
    addEventListener(name: string, listener: Listener) {
      this.listeners.set(name, [...(this.listeners.get(name) ?? []), listener])
    }
    close() {
      this.closed = true
    }
  }
  vi.stubGlobal('EventSource', FakeEventSource)
  return {
    sources,
    emit(name: string, data: unknown) {
      for (const source of sources) {
        if (source.closed) continue
        for (const listener of source.listeners.get(name) ?? []) listener(new MessageEvent(name, { data: JSON.stringify(data) }))
      }
    },
  }
}

/** Renders `element` at `path` as `persona`, with the route pattern `pattern` (default: the path). */
export function renderPage(element: ReactNode, { persona = 'analyst', path = '/app/x', pattern }: { persona?: Persona; path?: string; pattern?: string } = {}) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 0 }, mutations: { retry: false } } })
  const session = createSession(meOf(persona))
  const routePath = pattern ?? path.split('?')[0]
  const router = createMemoryRouter(
    [
      {
        element: (
          <QueryClientProvider client={queryClient}>
            <SessionContext value={session}>
              <TooltipProvider>
                <Outlet />
              </TooltipProvider>
            </SessionContext>
          </QueryClientProvider>
        ),
        children: [
          { path: routePath, element },
          { path: '*', element: <p data-testid="navigated-away">{'elsewhere'}</p> },
        ],
      },
    ],
    { initialEntries: [path] },
  )
  const view = render(<RouterProvider router={router} />)
  return { ...view, router, queryClient }
}

/** jsdom has no matchMedia: every query answers "no match". */
export function stubMatchMedia(): () => void {
  const saved = window.matchMedia
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    addListener: () => undefined,
    removeListener: () => undefined,
    dispatchEvent: () => false,
  })) as typeof window.matchMedia
  return () => {
    window.matchMedia = saved
  }
}

/** A PageResponse body as the backend sends it. */
export function pageOf<T>(items: T[], total = items.length) {
  return { items, page: 0, size: Math.max(50, items.length), total }
}
