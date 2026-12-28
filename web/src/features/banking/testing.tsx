/**
 * Test-only helpers for the providers, banking and disputes screens. Not imported by app code. A page renders inside
 * a memory router with a fresh QueryClient and a persona session; `mockApi` replaces fetch at the api.ts boundary with
 * handlers keyed by "METHOD /path" (the query string is in `call.query`); `FakeEventSource` stands in for SSE.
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

/** Seed users (SPEC 6): ids 00000000-0000-0000-0002-0000000000NN. */
export const SEED_USERS = {
  owner: { id: '00000000-0000-0000-0002-000000000001', displayName: 'Laila Farouk', title: 'Owner' },
  finance_manager: { id: '00000000-0000-0000-0002-000000000002', displayName: 'Tarek Mansour', title: 'Finance manager' },
  accountant: { id: '00000000-0000-0000-0002-000000000003', displayName: 'Nadia Helmy', title: 'Accountant' },
  analyst: { id: '00000000-0000-0000-0002-000000000004', displayName: 'Amir Saleh', title: 'Analyst' },
  treasurer: { id: '00000000-0000-0000-0002-000000000005', displayName: 'Rania Gaber', title: 'Treasurer' },
  auditor: { id: '00000000-0000-0000-0002-000000000006', displayName: 'Hossam Fikry', title: 'Auditor' },
  admin: { id: '00000000-0000-0000-0002-000000000007', displayName: 'Dina Wahba', title: 'Admin' },
} as const

export type SeedPersona = keyof typeof SEED_USERS

export const SYSTEM_USER_ID = '00000000-0000-0000-0002-000000000099'

export function meOf(persona: SeedPersona): Me {
  const user = SEED_USERS[persona]
  return {
    user: { id: user.id, displayName: user.displayName, title: user.title, persona, app: 'backoffice', locale: 'en' },
    tenant: { id: '00000000-0000-0000-0001-0000000000aa', name: 'Sahra Botanicals (fictional)', kind: 'SANDBOX', createdAt: '2026-12-02T08:00:00Z' },
    permissions: [...PERSONA_PERMISSIONS[persona]],
    personas: [],
  }
}

export type ApiCall = { method: string; path: string; query: URLSearchParams; body: unknown; headers: Record<string, string> }
export type ApiReply = { status?: number; body?: unknown; etag?: string }
export type ApiHandler = (call: ApiCall) => ApiReply | unknown

function isReply(value: unknown): value is ApiReply {
  return (
    !!value &&
    typeof value === 'object' &&
    ('status' in value || 'etag' in value) &&
    Object.keys(value).every((key) => key === 'status' || key === 'body' || key === 'etag')
  )
}

/** Stubs fetch. Unknown routes answer 404 problem+json. Returns the recorded calls. */
export function mockApi(routes: Record<string, ApiHandler>) {
  const calls: ApiCall[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string, init: RequestInit = {}) => {
      const url = new URL(input, 'http://localhost')
      const method = (init.method ?? 'GET').toUpperCase()
      const body = typeof init.body === 'string' && init.body ? (JSON.parse(init.body) as unknown) : undefined
      const call: ApiCall = { method, path: url.pathname, query: url.searchParams, body, headers: { ...(init.headers as Record<string, string> | undefined) } }
      calls.push(call)
      const handler = routes[`${method} ${url.pathname}`]
      if (!handler) {
        return new Response(JSON.stringify({ title: 'Not found', status: 404, code: 'not_found' }), {
          status: 404,
          headers: { 'Content-Type': 'application/problem+json' },
        })
      }
      const result = handler(call)
      const reply: ApiReply = isReply(result) ? result : { body: result }
      const status = reply.status ?? 200
      const headers: Record<string, string> = { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json' }
      if (reply.etag) headers.ETag = reply.etag
      return new Response(reply.body === undefined || status === 204 ? null : JSON.stringify(reply.body), { status, headers })
    }),
  )
  return calls
}

/** Renders `element` at `path` (under /app) as `persona`, with the route pattern `pattern` (default: the path). */
export function renderPage(
  element: ReactNode,
  { persona = 'finance_manager', path = '/app/x', pattern }: { persona?: SeedPersona; path?: string; pattern?: string } = {},
) {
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
export function stubMatchMedia(matches: (query: string) => boolean = () => false): () => void {
  const saved = window.matchMedia
  window.matchMedia = ((query: string) => ({
    matches: matches(query),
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

/** A CursorPage body. */
export function cursorOf<T>(items: T[], nextCursor: string | null = null) {
  return { items, nextCursor }
}

/** EventSource stand-in: `FakeEventSource.emit(name, data)` delivers to every open source listening for `name`. */
export class FakeEventSource {
  static instances: FakeEventSource[] = []
  readonly url: string
  onopen: (() => void) | null = null
  onerror: (() => void) | null = null
  closed = false
  private listeners = new Map<string, ((event: MessageEvent<string>) => void)[]>()

  constructor(url: string) {
    this.url = url
    FakeEventSource.instances.push(this)
    queueMicrotask(() => this.onopen?.())
  }

  addEventListener(name: string, listener: (event: MessageEvent<string>) => void) {
    this.listeners.set(name, [...(this.listeners.get(name) ?? []), listener])
  }

  close() {
    this.closed = true
  }

  static emit(name: string, data: unknown) {
    for (const source of FakeEventSource.instances) {
      if (source.closed) continue
      for (const listener of source.listeners.get(name) ?? []) listener(new MessageEvent(name, { data: JSON.stringify(data) }))
    }
  }

  static install() {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
  }
}
