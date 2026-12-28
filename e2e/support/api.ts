import { randomUUID } from 'node:crypto'
import type { APIResponse, Page, Response } from '@playwright/test'
import type { CursorPage, PageResponse, Problem } from './contracts'
import { BASE_URL } from './env'

/**
 * The Mizan API as the signed-in browser sees it. `page.request` shares the browser context's cookie jar, so every
 * call carries the HttpOnly `MIZAN_SESSION` cookie and follows persona switches and resets made in the UI. Writes add
 * the CSRF double-submit pair (the `XSRF-TOKEN` cookie echoed in `X-XSRF-TOKEN`, SPEC 2.6), primed with a cheap GET
 * when the cookie is missing and refreshed once on a 403, like `web/src/lib/api.ts`. `If-Match` and `Idempotency-Key`
 * follow SPEC 2.4. Errors are problem+json (SPEC 2.5) and surface as `ApiError` with the problem's `code`.
 */

export const CSRF_COOKIE = 'XSRF-TOKEN'
export const CSRF_HEADER = 'X-XSRF-TOKEN'
export const ENTITY_HEADER = 'X-Mizan-Entity'
/** Public and cheap: any GET through the security filter chain writes the CSRF cookie. */
const CSRF_PRIME_PATH = '/api/meta/ping'

export type QueryValue = string | number | boolean | null | undefined
export type Query = Record<string, QueryValue | readonly QueryValue[]>

export type RequestOptions = {
  query?: Query
  /** `If-Match: "<version>"` (412 `stale_version` on a miss). */
  ifMatch?: string | number
  /** `Idempotency-Key`; `true` makes a fresh UUID for this call (kept across the CSRF retry). */
  idempotencyKey?: string | true
  /** `X-Mizan-Entity`; R1 has one entity per tenant, so the tours rarely need it. */
  entity?: string
  headers?: Record<string, string>
  /** Statuses that count as success. Default: any 2xx. */
  expectStatus?: number | readonly number[]
  timeout?: number
}

export type FilePart = { name: string; mimeType: string; buffer: Buffer }
export type MultipartValue = string | number | boolean | FilePart

export type SendOptions = RequestOptions & { body?: unknown; multipart?: Record<string, MultipartValue> }

export type ApiResult<T> = { status: number; data: T; headers: Record<string, string> }

export type DownloadedFile = FilePart & { text(): string }

export class ApiError extends Error {
  readonly method: string
  readonly path: string
  readonly status: number
  readonly problem: Problem | undefined
  readonly bodyText: string

  constructor(method: string, path: string, status: number, problem: Problem | undefined, bodyText: string) {
    const reason = problem ? [problem.code, problem.detail ?? problem.title].filter(Boolean).join(': ') : bodyText.slice(0, 300)
    super(`${method} ${path} answered ${status}${reason ? ` (${reason})` : ''}`)
    this.name = 'ApiError'
    this.method = method
    this.path = path
    this.status = status
    this.problem = problem
    this.bodyText = bodyText
  }

  get code(): string | undefined {
    return this.problem?.code
  }
}

export type MizanApi = {
  readonly page: Page
  get<T>(path: string, options?: RequestOptions): Promise<T>
  /** GET of a versioned resource: body plus the `ETag` version for a later `If-Match`. */
  getVersioned<T>(path: string, options?: RequestOptions): Promise<{ data: T; version: string | undefined }>
  post<T>(path: string, body?: unknown, options?: RequestOptions): Promise<T>
  put<T>(path: string, body?: unknown, options?: RequestOptions): Promise<T>
  /**
   * Multipart upload (`file` field by default) with status and headers, e.g. to see 201 versus 200 `duplicateOf`. Sends
   * a fresh `Idempotency-Key` unless one is given (`POST /api/import-files` requires it: 400 `idempotency_key_required`).
   */
  upload<T>(path: string, file: FilePart, options?: RequestOptions & { field?: string; fields?: Record<string, string> }): Promise<ApiResult<T>>
  /** Any request, status checked against `expectStatus` (default 2xx), with status and headers. */
  request<T>(method: string, path: string, options?: SendOptions): Promise<ApiResult<T>>
  /** Any request without a status check, for tests of refusals (409, 412, 422, 404). */
  raw(method: string, path: string, options?: SendOptions): Promise<APIResponse>
  /** Bytes of a file endpoint (documents, demo files, CSV downloads). */
  download(path: string, options?: RequestOptions): Promise<DownloadedFile>
}

/** The API client of the session open in `page`. Cheap: create one per step or once per test. */
export function api(page: Page): MizanApi {
  async function request<T>(method: string, path: string, options: SendOptions = {}): Promise<ApiResult<T>> {
    const response = await send(page, method, path, options)
    const bodyText = await response.text()
    if (!statusAccepted(response.status(), options.expectStatus)) {
      throw new ApiError(method, path, response.status(), parseProblem(response, bodyText), bodyText)
    }
    return { status: response.status(), data: parseBody(response, bodyText) as T, headers: response.headers() }
  }

  return {
    page,
    request,
    get: async <T>(path: string, options?: RequestOptions) => (await request<T>('GET', path, options)).data,
    getVersioned: async <T>(path: string, options?: RequestOptions) => {
      const result = await request<T>('GET', path, options)
      return { data: result.data, version: unquoteETag(result.headers.etag) }
    },
    post: async <T>(path: string, body?: unknown, options?: RequestOptions) =>
      (await request<T>('POST', path, { ...options, body })).data,
    put: async <T>(path: string, body?: unknown, options?: RequestOptions) =>
      (await request<T>('PUT', path, { ...options, body })).data,
    upload: <T>(path: string, file: FilePart, options: RequestOptions & { field?: string; fields?: Record<string, string> } = {}) => {
      const { field = 'file', fields = {}, idempotencyKey = true, ...rest } = options
      return request<T>('POST', path, { ...rest, idempotencyKey, multipart: { ...fields, [field]: file } })
    },
    raw: (method: string, path: string, options: SendOptions = {}) => send(page, method, path, options),
    download: async (path: string, options: RequestOptions = {}) => {
      const response = await send(page, 'GET', path, { ...options, headers: { Accept: '*/*', ...options.headers } })
      const buffer = await response.body()
      if (!statusAccepted(response.status(), options.expectStatus)) {
        const text = buffer.toString('utf8')
        throw new ApiError('GET', path, response.status(), parseProblem(response, text), text)
      }
      const headers = response.headers()
      const fallbackName = decodeURIComponent(path.split('?')[0].split('/').pop() ?? 'download')
      return {
        name: fileNameOf(headers['content-disposition']) ?? fallbackName,
        mimeType: (headers['content-type'] ?? 'application/octet-stream').split(';')[0].trim(),
        buffer,
        text: () => buffer.toString('utf8'),
      }
    },
  }
}

function statusAccepted(status: number, expected: number | readonly number[] | undefined): boolean {
  if (expected === undefined) return status >= 200 && status < 300
  return typeof expected === 'number' ? status === expected : expected.includes(status)
}

async function send(page: Page, method: string, path: string, options: SendOptions, attempt = 0): Promise<APIResponse> {
  const resolved: SendOptions = options.idempotencyKey === true ? { ...options, idempotencyKey: randomUUID() } : options
  const headers: Record<string, string> = { Accept: 'application/json, application/problem+json', ...resolved.headers }
  if (resolved.ifMatch !== undefined && resolved.ifMatch !== '') headers['If-Match'] = quoteETag(resolved.ifMatch)
  if (typeof resolved.idempotencyKey === 'string') headers['Idempotency-Key'] = resolved.idempotencyKey
  if (resolved.entity) headers[ENTITY_HEADER] = resolved.entity

  const verb = method.toUpperCase()
  const unsafe = verb !== 'GET' && verb !== 'HEAD'
  let token: string | undefined
  if (unsafe) {
    token = await csrfToken(page, attempt > 0)
    if (token) headers[CSRF_HEADER] = token
  }

  const response = await page.request.fetch(withQuery(path, resolved.query), {
    method: verb,
    headers,
    ...(resolved.body !== undefined ? { data: resolved.body } : {}),
    ...(resolved.multipart !== undefined ? { multipart: resolved.multipart } : {}),
    failOnStatusCode: false,
    maxRedirects: 0,
    ...(resolved.timeout !== undefined ? { timeout: resolved.timeout } : {}),
  })

  // A rejected CSRF token is the one 403 worth one retry, and only when a fresh cookie differs from the token sent.
  if (unsafe && response.status() === 403 && attempt === 0) {
    const fresh = await csrfToken(page, true)
    if (fresh && fresh !== token) return send(page, method, path, resolved, 1)
  }
  return response
}

async function csrfToken(page: Page, refresh: boolean): Promise<string | undefined> {
  const read = async () => {
    const cookie = (await page.context().cookies(BASE_URL)).find((candidate) => candidate.name === CSRF_COOKIE)
    return cookie ? decodeURIComponent(cookie.value) : undefined
  }
  if (!refresh) {
    const existing = await read()
    if (existing) return existing
  }
  await page.request.get(CSRF_PRIME_PATH, { failOnStatusCode: false })
  return read()
}

export function withQuery(path: string, query?: Query): string {
  if (!query) return path
  const params = new URLSearchParams()
  for (const [key, raw] of Object.entries(query)) {
    const values: readonly QueryValue[] = Array.isArray(raw) ? raw : [raw as QueryValue]
    for (const value of values) {
      if (value === null || value === undefined || value === '') continue
      params.append(key, String(value))
    }
  }
  const qs = params.toString()
  return qs ? `${path}${path.includes('?') ? '&' : '?'}${qs}` : path
}

/** `3` -> `"3"`; quoted and weak ETags stay as they are. */
export function quoteETag(version: string | number): string {
  const text = String(version).trim()
  return text.startsWith('"') || text.startsWith('W/"') ? text : `"${text}"`
}

export function unquoteETag(etag: string | undefined): string | undefined {
  return etag ? etag.trim().replace(/^W\//, '').replace(/^"(.*)"$/, '$1') : undefined
}

function isJson(contentType: string | undefined): boolean {
  const type = (contentType ?? '').split(';')[0].trim().toLowerCase()
  return type === 'application/json' || type.endsWith('+json')
}

function parseBody(response: APIResponse, text: string): unknown {
  if (!text) return undefined
  if (!isJson(response.headers()['content-type'])) return text
  try {
    return JSON.parse(text) as unknown
  } catch {
    return text
  }
}

function parseProblem(response: APIResponse, text: string): Problem | undefined {
  const body = parseBody(response, text)
  return body && typeof body === 'object' && !Array.isArray(body) ? (body as Problem) : undefined
}

function fileNameOf(disposition: string | undefined): string | undefined {
  if (!disposition) return undefined
  const star = /filename\*\s*=\s*(?:UTF-8'')?([^;]+)/i.exec(disposition)
  if (star) return decodeURIComponent(star[1].trim().replace(/^"(.*)"$/, '$1'))
  const plain = /filename\s*=\s*("?)([^";]+)\1/i.exec(disposition)
  return plain ? plain[2].trim() : undefined
}

// ---------------------------------------------------------------------------------------------------------------
// Lists

/**
 * One page of a list, whatever its shape: a bare array (one page), a `PageResponse` (the next page is asked with
 * `page`, counted from 0) or a `CursorPage` (the next page is asked with `cursor` = `nextCursor`; a null or absent
 * `nextCursor` ends the list). `next` is undefined on the last page.
 */
function pageOf<T>(path: string, list: unknown): { items: T[]; next: Query | undefined } {
  if (Array.isArray(list)) return { items: list as T[], next: undefined }
  if (list && typeof list === 'object' && Array.isArray((list as { items?: unknown }).items)) {
    const body = list as PageResponse<T> & CursorPage<T>
    const items = body.items ?? []
    if (typeof body.total === 'number' || typeof body.page === 'number') {
      const page = body.page ?? 0
      const loaded = (page + 1) * Math.max(1, body.size ?? items.length)
      return { items, next: items.length === 0 || loaded >= (body.total ?? 0) ? undefined : { page: page + 1 } }
    }
    return { items, next: body.nextCursor ? { cursor: body.nextCursor } : undefined }
  }
  throw new Error(`${path} did not answer a list (array, PageResponse or CursorPage)`)
}

/**
 * The pages of a list nested in a larger answer, with that answer: `pick` selects the list, e.g. the settlement lines
 * of `GET /api/statements/{id}/settlement` (`body => body.lines`). Page sizes keep their endpoint's own parameter
 * (`size` for `PageResponse` lists and the settlement lines, `limit` for the other cursor lists): pass it in `query`
 * with the filters, and use only filters the OpenAPI document defines. Spring ignores unknown parameters, so a
 * misspelt filter silently answers the whole list.
 */
export async function* nestedPages<B, T>(
  mz: MizanApi,
  path: string,
  pick: (body: B) => unknown,
  query: Query = {},
  maxPages = 50,
): AsyncGenerator<{ body: B; items: T[] }> {
  let position: Query = {}
  for (let count = 0; count < maxPages; count += 1) {
    const body = await mz.get<B>(path, { query: { ...query, ...position } })
    const { items, next } = pageOf<T>(path, pick(body))
    yield { body, items }
    if (!next) return
    position = next
  }
  throw new Error(`${path} has more than ${maxPages} pages; narrow the query`)
}

/** The pages of a list endpoint: a bare array, a `PageResponse` or a `CursorPage` (see `nestedPages`). */
export async function* listPages<T>(mz: MizanApi, path: string, query: Query = {}, maxPages = 50): AsyncGenerator<T[]> {
  for await (const { items } of nestedPages<unknown, T>(mz, path, (body) => body, query, maxPages)) yield items
}

/** Every item of a list endpoint (see `listPages`). */
export async function listAll<T>(mz: MizanApi, path: string, query: Query = {}, maxPages = 50): Promise<T[]> {
  const items: T[] = []
  for await (const page of listPages<T>(mz, path, query, maxPages)) items.push(...page)
  return items
}

/** Every item of a list nested in a larger answer, plus the first answer (for its header members). */
export async function listNested<B, T>(
  mz: MizanApi,
  path: string,
  pick: (body: B) => unknown,
  query: Query = {},
  maxPages = 50,
): Promise<{ first: B; items: T[] }> {
  const pages: B[] = []
  const items: T[] = []
  for await (const page of nestedPages<B, T>(mz, path, pick, query, maxPages)) {
    pages.push(page.body)
    items.push(...page.items)
  }
  return { first: pages[0] as B, items }
}

/** The first item matching `predicate`, reading page by page; undefined when no page has one. */
export async function findFirst<T>(
  mz: MizanApi,
  path: string,
  predicate: (item: T) => boolean,
  query: Query = {},
  maxPages = 50,
): Promise<T | undefined> {
  for await (const page of listPages<T>(mz, path, query, maxPages)) {
    const found = page.find(predicate)
    if (found !== undefined) return found
  }
  return undefined
}

/**
 * The status and problem+json body of a refused request made with `raw`, for asserting the refusal's `code` and its
 * extra members (`rule`, `currentVersion`, ...).
 */
export async function problemOf(response: APIResponse): Promise<{ status: number; problem: Problem }> {
  const text = await response.text()
  return { status: response.status(), problem: parseProblem(response, text) ?? { detail: text.slice(0, 300) } }
}

// ---------------------------------------------------------------------------------------------------------------
// The API answer behind a UI action

export type CapturedResponse<T> = { status: number; data: T; url: string; response: Response }

/**
 * Runs a UI action and returns the JSON answer of the API call it makes, e.g. the import file created by an upload:
 * `const { data } = await responseOf<ImportFileUpload>(page, 'POST', '/api/import-files', () => uploadFile(...))`.
 * `url` is a path (compared with the request path, query excluded) or a pattern tested against the path. Fails when
 * the answer is not one of `expectStatus` (default 2xx).
 */
export async function responseOf<T>(
  page: Page,
  method: string,
  url: string | RegExp,
  action: () => Promise<unknown>,
  options: { expectStatus?: number | readonly number[]; timeout?: number } = {},
): Promise<CapturedResponse<T>> {
  const verb = method.toUpperCase()
  const matches = (response: Response) => {
    if (response.request().method() !== verb) return false
    const path = new URL(response.url()).pathname
    return typeof url === 'string' ? path === url : url.test(path)
  }
  const [response] = await Promise.all([page.waitForResponse(matches, { timeout: options.timeout }), action()])
  const text = await response.text()
  const status = response.status()
  let data: unknown = text
  try {
    data = text ? (JSON.parse(text) as unknown) : undefined
  } catch {
    // not JSON: keep the text
  }
  if (!statusAccepted(status, options.expectStatus)) {
    const problem = data && typeof data === 'object' ? (data as Problem) : undefined
    throw new ApiError(verb, new URL(response.url()).pathname, status, problem, text)
  }
  return { status, data: data as T, url: response.url(), response }
}
