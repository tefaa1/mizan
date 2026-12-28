/**
 * Same-origin JSON client for the Mizan API (SPEC 2.4, 2.5, 2.8, 7).
 *
 * - Session: the backend keeps the JWT in the HttpOnly `MIZAN_SESSION` cookie, so every call sends same-origin
 *   credentials and never touches the token itself.
 * - CSRF: Spring Security writes the `XSRF-TOKEN` cookie (readable by JS); every state-changing request echoes it in
 *   the `X-XSRF-TOKEN` header. A missing cookie is primed with a cheap GET; a 403 is retried once when the refreshed
 *   cookie differs from the token sent.
 * - Session identity: the cookie is shared by every tab, so another tab can switch persona or reset the demo under
 *   this one. Every authenticated answer names its session (`X-Mizan-Session: <tenantId>:<userId>`), which the session
 *   observer compares with the session this tab shows; writes state the session they were meant for, and the API
 *   refuses them (409 `session_changed`) when it differs.
 * - Entity: `entity` sends `X-Mizan-Entity` (else the server uses the tenant's primary entity).
 * - Concurrency: `ifMatch` sends `If-Match: "<version>"` (412 `stale_version` on a miss); `idempotencyKey` sends
 *   `Idempotency-Key` (422 `idempotency_key_reused` when reused with another body).
 * - Errors: RFC 9457 `application/problem+json` bodies are thrown as {@link ProblemError} with `status`, `code`,
 *   `title`, `detail`, field `errors` and every other member of the problem (on the error and in `members`).
 * - 401: the registered unauthorized listener decides what happens (the app checks /me and goes to /login).
 */

import type { components } from '@/api/schema'

export type FieldViolation = { field: string; message: string }

/** RFC 9457 problem detail plus the Mizan extensions (`code`, `errors`, and per-error members). */
export type ProblemDetail = {
  type?: string
  title?: string
  status?: number
  detail?: string
  instance?: string
  code?: string
  errors?: FieldViolation[]
  [member: string]: unknown
}

type ProblemErrorInit = {
  status: number
  title: string
  detail?: string
  code?: string
  type?: string
  instance?: string
  errors?: FieldViolation[]
  problem?: ProblemDetail
  cause?: unknown
}

const STANDARD_MEMBERS = new Set(['type', 'title', 'status', 'detail', 'instance', 'code', 'errors'])
/** Members that would shadow the error's own fields or methods are kept in `members` only. */
const RESERVED = new Set([...STANDARD_MEMBERS, 'name', 'message', 'stack', 'cause', 'members', 'problem', 'member', 'constructor'])

export class ProblemError extends Error {
  readonly status: number
  readonly code: string | undefined
  readonly title: string
  readonly detail: string | undefined
  readonly type: string | undefined
  readonly instance: string | undefined
  readonly errors: FieldViolation[]
  /** Every non-standard member of the problem (e.g. `currentVersion`, `requiredPermission`, `approvalRequestId`). */
  readonly members: Readonly<Record<string, unknown>>
  readonly problem: ProblemDetail | undefined;
  /** Extension members are also readable directly on the error: `error.currentVersion`. */
  [member: string]: unknown

  constructor(init: ProblemErrorInit) {
    super(init.detail ? `${init.title}: ${init.detail}` : init.title, { cause: init.cause })
    this.name = 'ProblemError'
    this.status = init.status
    this.title = init.title
    this.detail = init.detail
    this.code = init.code
    this.type = init.type
    this.instance = init.instance
    this.errors = init.errors ?? []
    this.problem = init.problem
    const members: Record<string, unknown> = {}
    for (const [key, value] of Object.entries(init.problem ?? {})) {
      if (STANDARD_MEMBERS.has(key)) continue
      members[key] = value
      if (!RESERVED.has(key) && !(key in this)) this[key] = value
    }
    this.members = members
  }

  /** A problem member by name, typed by the caller (`error.member<number>('currentVersion')`). */
  member<T = unknown>(name: string): T | undefined {
    return this.members[name] as T | undefined
  }

  /** One sentence suitable for a toast or an inline alert. */
  get userMessage(): string {
    return this.detail ?? this.title
  }

  get isNetworkError(): boolean {
    return this.status === 0
  }

  get isUnauthorized(): boolean {
    return this.status === 401
  }

  get isForbidden(): boolean {
    return this.status === 403
  }

  get isNotFound(): boolean {
    return this.status === 404
  }

  get isConflict(): boolean {
    return this.status === 409
  }

  /** 412 `stale_version`: someone changed the record since it was read; reload and redo the edit. */
  get isStale(): boolean {
    return this.status === 412
  }

  /** Reference the server logged with the stack trace of an unexpected (500) error. */
  get errorId(): string | undefined {
    const value = this.members.errorId
    return typeof value === 'string' ? value : undefined
  }

  get isValidation(): boolean {
    return (this.status === 400 || this.status === 422) && this.errors.length > 0
  }
}

/** The name the Sanf port used; same class. */
export { ProblemError as ApiError }

export function isProblemError(error: unknown): error is ProblemError {
  return error instanceof ProblemError
}

/** Normalises anything thrown by a query or mutation into a ProblemError (keeps ProblemErrors as they are). */
export function toProblemError(error: unknown): ProblemError {
  if (error instanceof ProblemError) return error
  if (error instanceof Error) return new ProblemError({ status: -1, title: 'Unexpected error', detail: error.message, cause: error })
  return new ProblemError({ status: -1, title: 'Unexpected error', detail: String(error) })
}

export const isApiError = isProblemError
export const toApiError = toProblemError

// ---------------------------------------------------------------------------------------------------------
// URLs

type QueryScalar = string | number | boolean | null | undefined
export type QueryParams = Record<string, QueryScalar | readonly QueryScalar[]>

/** Builds `path?query`, skipping null/undefined/empty values and repeating keys for arrays. */
export function buildUrl(path: string, query?: QueryParams): string {
  if (!query) return path
  const params = new URLSearchParams()
  for (const [key, raw] of Object.entries(query)) {
    const values = Array.isArray(raw) ? raw : [raw]
    for (const value of values) {
      if (value === null || value === undefined || value === '') continue
      params.append(key, String(value))
    }
  }
  const qs = params.toString()
  if (!qs) return path
  return `${path}${path.includes('?') ? '&' : '?'}${qs}`
}

// ---------------------------------------------------------------------------------------------------------
// CSRF

export const CSRF_COOKIE = 'XSRF-TOKEN'
export const CSRF_HEADER = 'X-XSRF-TOKEN'
/** Any GET through the Spring Security filter chain renders the CSRF cookie; this one is public and cheap. */
const CSRF_PRIME_PATH = '/api/meta/ping'

export function readCookie(name: string): string | undefined {
  if (typeof document === 'undefined') return undefined
  const prefix = `${name}=`
  for (const part of document.cookie.split(';')) {
    const cookie = part.trim()
    if (cookie.startsWith(prefix)) return decodeURIComponent(cookie.slice(prefix.length))
  }
  return undefined
}

let csrfPriming: Promise<void> | undefined

async function primeCsrfCookie(): Promise<void> {
  csrfPriming ??= fetch(CSRF_PRIME_PATH, { credentials: 'same-origin', headers: { Accept: 'application/json' } })
    .then(() => undefined)
    .catch(() => undefined)
    .finally(() => {
      csrfPriming = undefined
    })
  return csrfPriming
}

async function ensureCsrfToken(refresh: boolean): Promise<string | undefined> {
  if (!refresh) {
    const existing = readCookie(CSRF_COOKIE)
    if (existing) return existing
  }
  await primeCsrfCookie()
  return readCookie(CSRF_COOKIE)
}

// ---------------------------------------------------------------------------------------------------------
// Unauthorized handling

type UnauthorizedListener = (error: ProblemError) => void
let unauthorizedListener: UnauthorizedListener | undefined

/**
 * Registers what happens when an authenticated call returns 401 (session expired or reset elsewhere).
 * Without a listener the client falls back to a hard redirect to /login.
 */
export function setUnauthorizedListener(listener: UnauthorizedListener | undefined): void {
  unauthorizedListener = listener
}

function notifyUnauthorized(error: ProblemError): void {
  if (unauthorizedListener) {
    unauthorizedListener(error)
    return
  }
  if (typeof window === 'undefined') return
  const { pathname, search } = window.location
  if (pathname.startsWith('/login')) return
  window.location.assign(`/login?next=${encodeURIComponent(pathname + search)}`)
}

// ---------------------------------------------------------------------------------------------------------
// Session identity and entity

/** Response header naming the session that answered (`<tenantId>:<userId>`); request header on writes. */
export const SESSION_HEADER = 'X-Mizan-Session'
/** Request header choosing the entity a call acts on (must be in the session's scope). */
export const ENTITY_HEADER = 'X-Mizan-Entity'

let sessionKeyProvider: (() => string | null) | undefined
let sessionObserver: ((sessionKey: string) => void) | undefined
let defaultEntity: string | null = null

/** Tells the client which session this tab shows; sent with every state-changing request. */
export function setSessionKeyProvider(provider: (() => string | null) | undefined): void {
  sessionKeyProvider = provider
}

/** Called with the session named by each response that carries one. */
export function setSessionObserver(observer: ((sessionKey: string) => void) | undefined): void {
  sessionObserver = observer
}

/**
 * Entity sent as `X-Mizan-Entity` when a call does not name one. Null (the default) sends nothing, and the server
 * uses the tenant's primary entity: R1 has one entity per tenant, so nothing sets this yet.
 */
export function setDefaultEntity(entity: string | null): void {
  defaultEntity = entity
}

// ---------------------------------------------------------------------------------------------------------
// Requests

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'

export type ApiOptions = {
  query?: QueryParams
  headers?: Record<string, string>
  signal?: AbortSignal
  /** `X-Mizan-Entity`: the entity (id or code) the call acts on. */
  entity?: string
  /** `If-Match`: the version the change was based on; numbers and bare strings are quoted (`"3"`). */
  ifMatch?: string | number
  /** `Idempotency-Key` for commands that create things from outside input (see {@link newIdempotencyKey}). */
  idempotencyKey?: string
  /** Default true. Set false for calls that expect 401 as a normal answer (for example "who am I?"). */
  notifyOnUnauthorized?: boolean
  /**
   * Default true: a state-changing request states the session this tab shows, so it fails (409 `session_changed`)
   * instead of acting as whoever another tab signed in meanwhile. Set false for requests meant for whatever session is
   * current (signing in, signing out).
   */
  expectSession?: boolean
}

export type RequestOptions = ApiOptions & {
  method?: HttpMethod
  body?: unknown
}

/** The response of {@link apiGetWithVersion}: data plus the `ETag` version for a later `If-Match`. */
export type Versioned<T> = { data: T; etag: string | undefined; version: string | undefined }

const SAFE_METHODS: ReadonlySet<HttpMethod> = new Set(['GET'])

/** `3` -> `"3"`, `"3"` -> `"3"`, `W/"3"` stays. */
export function quoteETag(version: string | number): string {
  const text = String(version).trim()
  if (text.startsWith('"') || text.startsWith('W/"')) return text
  return `"${text}"`
}

/** `"3"` -> `3`-as-string, `W/"3"` -> `3`. */
export function unquoteETag(etag: string | null | undefined): string | undefined {
  if (!etag) return undefined
  return etag.trim().replace(/^W\//, '').replace(/^"(.*)"$/, '$1')
}

/** A fresh `Idempotency-Key` (UUID v4). Create it once per user intent, not per retry. */
export function newIdempotencyKey(): string {
  return crypto.randomUUID()
}

function isJsonContentType(contentType: string | null): boolean {
  if (!contentType) return false
  const type = contentType.split(';')[0].trim().toLowerCase()
  return type === 'application/json' || type.endsWith('+json')
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

function fallbackTitle(status: number): string {
  if (status === 401) return 'Not signed in'
  if (status === 403) return 'Not allowed'
  if (status === 404) return 'Not found'
  if (status === 409) return 'Conflict'
  if (status === 412) return 'Changed by someone else'
  if (status === 429) return 'Too many requests'
  if (status === 502 || status === 503 || status === 504) return 'The Mizan API is unavailable'
  if (status >= 500) return 'Server error'
  return `Request failed (${status})`
}

function parseViolations(value: unknown): FieldViolation[] {
  if (!Array.isArray(value)) return []
  return value.flatMap((item): FieldViolation[] => {
    if (item && typeof item === 'object') {
      const record = item as Record<string, unknown>
      const field = typeof record.field === 'string' ? record.field : ''
      const message = typeof record.message === 'string' ? record.message : ''
      if (message) return [{ field, message }]
    }
    return []
  })
}

/** Turns an error response (problem+json, plain JSON or text) into a ProblemError. */
export function problemToError(status: number, body: unknown): ProblemError {
  if (body && typeof body === 'object' && !Array.isArray(body)) {
    const problem = body as ProblemDetail
    return new ProblemError({
      status,
      title: typeof problem.title === 'string' && problem.title ? problem.title : fallbackTitle(status),
      detail: typeof problem.detail === 'string' && problem.detail ? problem.detail : undefined,
      code: typeof problem.code === 'string' ? problem.code : undefined,
      type: typeof problem.type === 'string' ? problem.type : undefined,
      instance: typeof problem.instance === 'string' ? problem.instance : undefined,
      errors: parseViolations(problem.errors),
      problem,
    })
  }
  const text = typeof body === 'string' && body.length > 0 && body.length < 300 && !body.trimStart().startsWith('<') ? body : undefined
  return new ProblemError({ status, title: fallbackTitle(status), detail: text })
}

/** The Sanf port's name for {@link problemToError}. */
export const problemToApiError = problemToError

async function readBody(response: Response): Promise<unknown> {
  if (response.status === 204 || response.status === 205) return undefined
  const text = await response.text()
  if (!text) return undefined
  if (isJsonContentType(response.headers.get('Content-Type'))) {
    try {
      return JSON.parse(text) as unknown
    } catch {
      return text
    }
  }
  return text
}

type Sent = { payload: unknown; response: Response }

async function send(path: string, options: RequestOptions, attempt: number): Promise<Sent> {
  const method = options.method ?? 'GET'
  const headers: Record<string, string> = { Accept: 'application/json, application/problem+json', ...options.headers }
  let body: BodyInit | undefined
  if (options.body !== undefined) {
    if (options.body instanceof FormData || options.body instanceof Blob || typeof options.body === 'string') {
      body = options.body
    } else {
      body = JSON.stringify(options.body)
      headers['Content-Type'] ??= 'application/json'
    }
  }

  const entity = options.entity ?? defaultEntity
  if (entity) headers[ENTITY_HEADER] = entity
  if (options.ifMatch !== undefined && options.ifMatch !== '') headers['If-Match'] = quoteETag(options.ifMatch)
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey

  let csrfToken: string | undefined
  if (!SAFE_METHODS.has(method)) {
    // On a retry the 403 branch below has just refreshed the cookie, so read it as is.
    csrfToken = attempt > 0 ? readCookie(CSRF_COOKIE) : await ensureCsrfToken(false)
    if (csrfToken) headers[CSRF_HEADER] = csrfToken
    const expected = options.expectSession === false ? null : (sessionKeyProvider?.() ?? null)
    if (expected) headers[SESSION_HEADER] = expected
  }

  let response: Response
  try {
    response = await fetch(buildUrl(path, options.query), {
      method,
      headers,
      body,
      credentials: 'same-origin',
      signal: options.signal,
    })
  } catch (error) {
    if (isAbortError(error)) throw error
    throw new ProblemError({
      status: 0,
      title: "Can't reach the server",
      detail: 'Check your connection and try again.',
      cause: error,
    })
  }

  const answeredAs = response.headers.get(SESSION_HEADER)
  if (answeredAs && sessionObserver) sessionObserver(answeredAs)

  const payload = await readBody(response)
  if (response.ok) return { payload, response }

  // A rejected CSRF token is the one 403 worth retrying: only when a fresh cookie differs from what we sent.
  if (response.status === 403 && !SAFE_METHODS.has(method) && attempt === 0) {
    const fresh = await ensureCsrfToken(true)
    if (fresh && fresh !== csrfToken) return send(path, options, attempt + 1)
  }

  const error = problemToError(response.status, payload)
  if (response.status === 401 && options.notifyOnUnauthorized !== false) notifyUnauthorized(error)
  throw error
}

/** Performs a request and returns the parsed JSON body (undefined for 204). Throws ProblemError on failure. */
export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  return (await send(path, options, 0)).payload as T
}

export function apiGet<T>(path: string, options?: ApiOptions): Promise<T> {
  return request<T>(path, { ...options, method: 'GET' })
}

/** GET of a versioned resource: the body plus its `ETag` version for a later `If-Match`. */
export async function apiGetWithVersion<T>(path: string, options?: ApiOptions): Promise<Versioned<T>> {
  const { payload, response } = await send(path, { ...options, method: 'GET' }, 0)
  const etag = response.headers.get('ETag') ?? undefined
  return { data: payload as T, etag, version: unquoteETag(etag) }
}

export function apiPost<T>(path: string, body?: unknown, options?: ApiOptions): Promise<T> {
  return request<T>(path, { ...options, method: 'POST', body })
}

export function apiPut<T>(path: string, body?: unknown, options?: ApiOptions): Promise<T> {
  return request<T>(path, { ...options, method: 'PUT', body })
}

export function apiPatch<T>(path: string, body?: unknown, options?: ApiOptions): Promise<T> {
  return request<T>(path, { ...options, method: 'PATCH', body })
}

export function apiDelete<T>(path: string, options?: ApiOptions): Promise<T> {
  return request<T>(path, { ...options, method: 'DELETE' })
}

/** The same calls as an object (the Sanf port's shape, still used by the platform features). */
export const api = {
  get: apiGet,
  post: apiPost,
  put: apiPut,
  patch: apiPatch,
  delete: apiDelete,
}

// ---------------------------------------------------------------------------------------------------------
// Pages

/** Mirrors the backend record `PageResponse<T>(List<T> items, int page, int size, long total)`; page is 0-based. */
export type PageResponse<T> = {
  items: T[]
  page: number
  size: number
  total: number
}

/** Mirrors `platform.web.CursorPage<T>`: keyset pages for large ledgers (postings, statement lines, audit). */
export type CursorPage<T> = {
  items: T[]
  nextCursor: string | null
}

/** Accepts either a PageResponse or a bare array (endpoints that are not paginated yet) and returns a page. */
export function asPage<T>(value: PageResponse<T> | T[] | undefined | null): PageResponse<T> {
  if (Array.isArray(value)) return { items: value, page: 0, size: value.length, total: value.length }
  if (value && Array.isArray(value.items)) {
    return {
      items: value.items,
      page: Number(value.page ?? 0),
      size: Number(value.size ?? value.items.length),
      total: Number(value.total ?? value.items.length),
    }
  }
  return { items: [], page: 0, size: 0, total: 0 }
}

/** Accepts a CursorPage, a PageResponse or a bare array and returns a cursor page (no next page for the latter two). */
export function asCursorPage<T>(value: CursorPage<T> | PageResponse<T> | T[] | undefined | null): CursorPage<T> {
  if (Array.isArray(value)) return { items: value, nextCursor: null }
  if (value && Array.isArray(value.items)) {
    const next = 'nextCursor' in value && typeof value.nextCursor === 'string' && value.nextCursor ? value.nextCursor : null
    return { items: value.items, nextCursor: next }
  }
  return { items: [], nextCursor: null }
}

// ---------------------------------------------------------------------------------------------------------
// Step-up (r2a 6.1, 8): money commands may answer 403 `step_up_required` until the user re-enters a TOTP code.

/** Problem code of a command that needs a fresh second factor (member `maxAgeSeconds`). */
export const STEP_UP_REQUIRED = 'step_up_required'

export function isStepUpRequired(error: unknown): boolean {
  return (
    error instanceof ProblemError &&
    error.status === 403 &&
    (error.code === STEP_UP_REQUIRED || (error.type ?? '').endsWith('/step-up-required'))
  )
}

/** Opens the step-up dialog; resolves true once the code was accepted, false when the user cancelled. */
type StepUpHandler = () => Promise<boolean>
let stepUpHandler: StepUpHandler | undefined

/** Registered by the shells' `StepUpHost` (kit). Without a handler a `step_up_required` problem is simply thrown. */
export function setStepUpHandler(handler: StepUpHandler | undefined): void {
  stepUpHandler = handler
}

/**
 * Runs a command; on 403 `step_up_required` opens the step-up dialog (P1 `STEP_UP`) and, once the code is accepted,
 * runs the same command once more. The command closure keeps its own `Idempotency-Key` and `If-Match`, so the retry
 * is the same request. Cancelling the dialog rethrows the original problem.
 */
export async function withStepUp<T>(command: () => Promise<T>): Promise<T> {
  try {
    return await command()
  } catch (error) {
    if (!isStepUpRequired(error) || !stepUpHandler) throw error
    if (!(await stepUpHandler())) throw error
    return command()
  }
}

/**
 * The step-up wrapper for mutations: `const stepUp = useStepUp()` then
 * `mutationFn: () => stepUp(() => api.post(url, body, { idempotencyKey }))`. Needs the shell's `StepUpHost`.
 */
export function useStepUp(): typeof withStepUp {
  return withStepUp
}

/** P1 `POST /api/auth/credentials` with purpose STEP_UP: re-issues the session cookie with a fresh step-up time. */
export function postStepUp(totpCode: string): Promise<components['schemas']['CredentialsResponse']> {
  const body: components['schemas']['CredentialsRequest'] = { purpose: 'STEP_UP', totpCode }
  return apiPost('/api/auth/credentials', body)
}
