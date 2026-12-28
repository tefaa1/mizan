import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  api,
  apiGet,
  apiGetWithVersion,
  apiPost,
  apiPut,
  asCursorPage,
  asPage,
  buildUrl,
  ENTITY_HEADER,
  ProblemError,
  problemToApiError,
  problemToError,
  quoteETag,
  SESSION_HEADER,
  setDefaultEntity,
  setSessionKeyProvider,
  setSessionObserver,
  setUnauthorizedListener,
  toApiError,
  unquoteETag,
} from './api'

type Call = { url: string; init: RequestInit }

function jsonResponse(status: number, body: unknown, contentType = 'application/json'): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), { status, headers: { 'Content-Type': contentType } })
}

/** A fake browser: a cookie jar plus a scripted fetch that can set cookies like the backend would. */
function installFakeBrowser(handler: (call: Call, jar: Map<string, string>) => Response | Promise<Response>) {
  const jar = new Map<string, string>()
  const calls: Call[] = []
  vi.stubGlobal('document', {
    get cookie() {
      return [...jar.entries()].map(([k, v]) => `${k}=${v}`).join('; ')
    },
  })
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit = {}) => {
      const call = { url, init }
      calls.push(call)
      return handler(call, jar)
    }),
  )
  return { jar, calls }
}

function header(call: Call, name: string): string | undefined {
  return (call.init.headers as Record<string, string> | undefined)?.[name]
}

beforeEach(() => {
  setDefaultEntity(null)
  setUnauthorizedListener(undefined)
  setSessionKeyProvider(undefined)
  setSessionObserver(undefined)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('buildUrl', () => {
  it('skips empty values and repeats array keys', () => {
    expect(buildUrl('/api/audit', { entityType: 'order', entityId: '', page: 0, size: 25, x: null, y: undefined })).toBe(
      '/api/audit?entityType=order&page=0&size=25',
    )
    expect(buildUrl('/api/x', { sort: ['at,desc', 'id,asc'] })).toBe('/api/x?sort=at%2Cdesc&sort=id%2Casc')
    expect(buildUrl('/api/x')).toBe('/api/x')
  })
})

describe('problem+json mapping', () => {
  it('maps title, detail, code and field errors', () => {
    const error = problemToApiError(400, {
      type: 'about:blank',
      title: 'Validation failed',
      status: 400,
      detail: 'Two fields are invalid',
      code: 'VALIDATION',
      errors: [{ field: 'hours', message: 'must be positive' }, { field: 'x' }, 'junk'],
    })
    expect(error).toBeInstanceOf(ApiError)
    expect(error.status).toBe(400)
    expect(error.title).toBe('Validation failed')
    expect(error.code).toBe('VALIDATION')
    expect(error.errors).toEqual([{ field: 'hours', message: 'must be positive' }])
    expect(error.isValidation).toBe(true)
    expect(error.userMessage).toBe('Two fields are invalid')
  })

  it('falls back to a readable title and never leaks HTML error pages', () => {
    const error = problemToApiError(502, '<html><body>Bad gateway</body></html>')
    expect(error.title).toBe('The Mizan API is unavailable')
    expect(error.detail).toBeUndefined()
  })

  it('wraps unknown errors', () => {
    expect(toApiError(new Error('boom')).detail).toBe('boom')
    const original = new ApiError({ status: 409, title: 'Conflict' })
    expect(toApiError(original)).toBe(original)
  })
})

describe('requests', () => {
  it('sends same-origin credentials and parses JSON', async () => {
    const { calls } = installFakeBrowser(() => jsonResponse(200, { ok: true }))
    await expect(api.get('/api/meta/ping')).resolves.toEqual({ ok: true })
    expect(calls[0].init.credentials).toBe('same-origin')
    expect(calls[0].init.method).toBe('GET')
    expect(header(calls[0], 'X-XSRF-TOKEN')).toBeUndefined()
  })

  it('primes the CSRF cookie before the first state-changing request', async () => {
    const { calls } = installFakeBrowser((call, jar) => {
      if (call.url === '/api/meta/ping') {
        jar.set('XSRF-TOKEN', 'token-1')
        return jsonResponse(200, { status: 'ok' })
      }
      return jsonResponse(200, { done: true })
    })
    await api.post('/api/auth/demo-login', { persona: 'owner' })
    expect(calls.map((c) => c.url)).toEqual(['/api/meta/ping', '/api/auth/demo-login'])
    expect(header(calls[1], 'X-XSRF-TOKEN')).toBe('token-1')
    expect(header(calls[1], 'Content-Type')).toBe('application/json')
    expect(calls[1].init.body).toBe('{"persona":"owner"}')
  })

  it('retries once when a refreshed CSRF cookie differs from the one sent', async () => {
    let posts = 0
    const { jar, calls } = installFakeBrowser((call, cookies) => {
      if (call.url === '/api/meta/ping') {
        cookies.set('XSRF-TOKEN', 'fresh')
        return jsonResponse(200, {})
      }
      posts += 1
      return header(call, 'X-XSRF-TOKEN') === 'fresh'
        ? new Response(null, { status: 204 })
        : jsonResponse(403, { title: 'Forbidden', status: 403 }, 'application/problem+json')
    })
    jar.set('XSRF-TOKEN', 'stale')
    await expect(api.post('/api/auth/logout')).resolves.toBeUndefined()
    expect(posts).toBe(2)
    expect(calls.filter((c) => c.url === '/api/meta/ping')).toHaveLength(1)
  })

  it('does not retry a genuine permission denial', async () => {
    const { jar } = installFakeBrowser((call) =>
      call.url === '/api/meta/ping' ? jsonResponse(200, {}) : jsonResponse(403, { title: 'Access denied', status: 403 }, 'application/problem+json'),
    )
    jar.set('XSRF-TOKEN', 'same')
    const error = await api.post('/api/demo/reset').catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).isForbidden).toBe(true)
  })

  it('notifies the unauthorized listener on 401 unless told not to', async () => {
    installFakeBrowser(() => jsonResponse(401, { title: 'Unauthorized', status: 401 }, 'application/problem+json'))
    const listener = vi.fn()
    setUnauthorizedListener(listener)
    await expect(api.get('/api/audit')).rejects.toBeInstanceOf(ApiError)
    expect(listener).toHaveBeenCalledTimes(1)
    await expect(api.get('/api/auth/me', { notifyOnUnauthorized: false })).rejects.toMatchObject({ status: 401 })
    expect(listener).toHaveBeenCalledTimes(1)
  })

  it('states the session this tab shows on writes, unless told not to', async () => {
    const { jar, calls } = installFakeBrowser(() => new Response(null, { status: 204 }))
    jar.set('XSRF-TOKEN', 'token')
    setSessionKeyProvider(() => 'tenant-1:user-1')

    await api.post('/api/demo/clock/advance', { businessDays: 1 })
    await api.get('/api/audit')
    await api.post('/api/auth/logout', undefined, { expectSession: false })

    expect(header(calls[0], SESSION_HEADER)).toBe('tenant-1:user-1')
    expect(header(calls[1], SESSION_HEADER)).toBeUndefined()
    expect(header(calls[2], SESSION_HEADER)).toBeUndefined()

    setSessionKeyProvider(() => null) // signed out: nothing to state
    await api.post('/api/auth/demo-login', { persona: 'owner' })
    expect(header(calls[3], SESSION_HEADER)).toBeUndefined()
  })

  it('reports the session that answered, errors included', async () => {
    installFakeBrowser((call) =>
      call.url === '/api/demo/reset'
        ? new Response(JSON.stringify({ title: 'Conflict', status: 409, code: 'session_changed' }), {
            status: 409,
            headers: { 'Content-Type': 'application/problem+json', [SESSION_HEADER]: 'tenant-1:user-2' },
          })
        : new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json', [SESSION_HEADER]: 'tenant-1:user-2' } }),
    )
    const observed: string[] = []
    setSessionObserver((key) => observed.push(key))

    await api.get('/api/auth/me')
    const error = (await api.post('/api/demo/reset').catch((e: unknown) => e)) as ApiError

    expect(error.code).toBe('session_changed')
    expect(error.isConflict).toBe(true)
    expect(observed).toEqual(['tenant-1:user-2', 'tenant-1:user-2'])
  })

  it('turns network failures into status 0 errors', async () => {
    installFakeBrowser(() => {
      throw new TypeError('Failed to fetch')
    })
    const error = (await api.get('/api/meta/ping').catch((e: unknown) => e)) as ApiError
    expect(error.isNetworkError).toBe(true)
    expect(error.title).toBe("Can't reach the server")
  })
})

describe('asPage', () => {
  it('accepts pages and bare arrays', () => {
    expect(asPage({ items: [1, 2], page: 1, size: 2, total: 9 })).toEqual({ items: [1, 2], page: 1, size: 2, total: 9 })
    expect(asPage(['a'])).toEqual({ items: ['a'], page: 0, size: 1, total: 1 })
    expect(asPage(undefined)).toEqual({ items: [], page: 0, size: 0, total: 0 })
  })
})

describe('ProblemError', () => {
  it('is the same class the Sanf port called ApiError', () => {
    expect(ApiError).toBe(ProblemError)
    expect(problemToApiError).toBe(problemToError)
  })

  it('keeps every member of the problem, on the error and in members', () => {
    const error = problemToError(412, {
      type: 'https://mizan.example/problems/stale-version',
      title: 'Changed by someone else',
      status: 412,
      detail: 'Version 3 is no longer current.',
      instance: '/api/entities/e1/settings',
      code: 'stale_version',
      currentVersion: 4,
      message: 'must not shadow Error.message',
    })
    expect(error).toMatchObject({ status: 412, code: 'stale_version', title: 'Changed by someone else', detail: 'Version 3 is no longer current.' })
    expect(error.type).toBe('https://mizan.example/problems/stale-version')
    expect(error.instance).toBe('/api/entities/e1/settings')
    expect(error.isStale).toBe(true)
    expect(error.currentVersion).toBe(4)
    expect(error.member<number>('currentVersion')).toBe(4)
    expect(error.members).toEqual({ currentVersion: 4, message: 'must not shadow Error.message' })
    expect(error.message).toBe('Changed by someone else: Version 3 is no longer current.')
  })
})

describe('entity, If-Match and Idempotency-Key', () => {
  it('quotes versions for If-Match and reads them back from ETags', () => {
    expect(quoteETag(3)).toBe('"3"')
    expect(quoteETag('"3"')).toBe('"3"')
    expect(quoteETag('W/"3"')).toBe('W/"3"')
    expect(unquoteETag('"7"')).toBe('7')
    expect(unquoteETag('W/"7"')).toBe('7')
    expect(unquoteETag(null)).toBeUndefined()
  })

  it('sends the headers a command asks for', async () => {
    const { jar, calls } = installFakeBrowser(() => new Response(null, { status: 204 }))
    jar.set('XSRF-TOKEN', 'token')
    await apiPut('/api/entities/e1/settings', { weekend: ['FRI', 'SAT'] }, { ifMatch: 3, entity: 'EG01' })
    await apiPost('/api/import-files', 'raw', { idempotencyKey: 'key-1' })
    expect(header(calls[0], 'If-Match')).toBe('"3"')
    expect(header(calls[0], ENTITY_HEADER)).toBe('EG01')
    expect(header(calls[1], 'Idempotency-Key')).toBe('key-1')
    expect(header(calls[1], 'If-Match')).toBeUndefined()
    expect(header(calls[1], ENTITY_HEADER)).toBeUndefined()
  })

  it('uses the default entity unless a call names another', async () => {
    const { calls } = installFakeBrowser(() => jsonResponse(200, {}))
    setDefaultEntity('EG01')
    await apiGet('/api/journals')
    await apiGet('/api/journals', { entity: 'SA01' })
    expect(header(calls[0], ENTITY_HEADER)).toBe('EG01')
    expect(header(calls[1], ENTITY_HEADER)).toBe('SA01')
  })

  it('returns the ETag version of a versioned resource', async () => {
    installFakeBrowser(() => new Response('{"id":"e1"}', { status: 200, headers: { 'Content-Type': 'application/json', ETag: '"5"' } }))
    await expect(apiGetWithVersion('/api/entities/current')).resolves.toEqual({ data: { id: 'e1' }, etag: '"5"', version: '5' })
  })
})

describe('asCursorPage', () => {
  it('accepts cursor pages, offset pages and arrays', () => {
    expect(asCursorPage({ items: [1], nextCursor: 'abc' })).toEqual({ items: [1], nextCursor: 'abc' })
    expect(asCursorPage({ items: [1], nextCursor: null })).toEqual({ items: [1], nextCursor: null })
    expect(asCursorPage({ items: [1], page: 0, size: 1, total: 5 })).toEqual({ items: [1], nextCursor: null })
    expect(asCursorPage([2])).toEqual({ items: [2], nextCursor: null })
    expect(asCursorPage(null)).toEqual({ items: [], nextCursor: null })
  })
})
