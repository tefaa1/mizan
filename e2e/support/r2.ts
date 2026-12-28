/**
 * Helpers and API shapes shared by the three R2 tours (PRODUCT 11; r2a 10, r2b 10, r2c 10). Written before the R2
 * screens and seed exist: the shapes are GENERATED aliases of `web/src/api/schema.d.ts`; the members the document
 * types as `JsonNode` are read through `field`/`num`/`str` (MIRRORED from the r2 specs' JSON shapes). Test ids come
 * from the r2 specs' screen tables until each feature's TESTIDS.md exists; ids the specs leave open are chosen here and
 * marked LANE in the tours; the web lanes copy them into their TESTIDS.md.
 */
import { expect, type Page } from '@playwright/test'
import { listAll, findFirst, problemOf, responseOf, type MizanApi, type RequestOptions } from './api'
import type { ApprovalRequest, BusinessEvent, ImportFileDetail, ImportFileUpload, Me, Problem, StatementDetail, Statement } from './contracts'
import { present } from './contracts'
import { demoFile, uploadFile } from './files'
import { SHELL } from './selectors'
import { eventually, eventuallyFind } from './wait'
import type { components } from '../../web/src/api/schema'

type Schemas = components['schemas']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: R2 shapes (r2-integration 7.1)

export type BillSummary = Schemas['BillSummary']
export type Bill = Schemas['BillDetail']
export type BillLine = Schemas['BillLineDto']
export type PaymentRunSummary = Schemas['PaymentRunSummary']
export type PaymentRun = Schemas['PaymentRunDetail']
export type PaymentSummary = Schemas['PaymentSummary']
export type Payment = Schemas['PaymentDetail']
export type Allocation = Schemas['AllocationDto']
export type PayablesReport = Schemas['PayablesReport']
export type PartyDetail = Schemas['PartyDetail']
export type BankAccount = Schemas['BankAccountDto']
export type RoleGrant = Schemas['RoleGrantDto']
export type CredentialsResponse = Schemas['CredentialsResponse']
export type PortalMe = Schemas['PortalMe']
export type PortalSpend = Schemas['PortalSpend']
export type PortalBills = Schemas['PortalBills']
export type PortalPayments = Schemas['PortalPayments']
export type PortalRequestResult = Schemas['PortalRequestResult']
export type Refund = Schemas['RefundDto']
export type ProviderReport = Schemas['ProviderReport']
export type EInvoice = Schemas['EInvoiceDto']
export type EInvoiceSyncAccepted = Schemas['EInvoiceSyncAccepted']
export type EvidenceResult = Schemas['EvidenceResult']
export type TaxEvidence = Schemas['TaxEvidenceView']
export type VatReturnSummary = Schemas['VatReturnSummary']
export type VatReturn = Schemas['VatReturnDetail']
export type CloseChecklist = Schemas['CloseChecklist']
export type CloseTask = Schemas['CloseTaskDto']
export type PeriodTransition = Schemas['PeriodTransition']
export type ProcedureResult = Schemas['ProcedureResult']
export type FinancialStatement = Schemas['FinancialStatement']
export type ManualJournalSubmission = Schemas['ManualJournalSubmission']
export type AuditEventPage = Schemas['AuditEventPage']
export type Forecast = Schemas['Forecast']
export type CashPosition = Schemas['CashPosition']
export type MarginReport = Schemas['MarginReport']
export type OrderMargin = Schemas['OrderMarginDetail']
export type Product = Schemas['ProductDto']
export type Order = Schemas['OrderSummary']

// ---------------------------------------------------------------------------------------------------------------
// Loose readers for JsonNode members

/** A JSON object as the API sent it (members the document types as `JsonNode` or `{[key]: unknown}`). */
export type Json = Record<string, unknown>

/** Member `path` (dot separated, array indexes allowed) of a JSON value, or undefined. */
export function field(value: unknown, path: string): unknown {
  let current: unknown = value
  for (const part of path.split('.')) {
    if (current === null || current === undefined || typeof current !== 'object') return undefined
    current = (current as Record<string, unknown>)[part]
  }
  return current
}

/** A number member (minor units, counts); fails naming the member when absent. */
export function num(value: unknown, path: string): number {
  const found = field(value, path)
  if (typeof found === 'number') return found
  if (typeof found === 'string' && /^-?\d+$/.test(found)) return Number(found)
  throw new Error(`The API answer has no number at ${path}: ${JSON.stringify(value)?.slice(0, 300)}`)
}

/** A string member; fails naming the member when absent. */
export function str(value: unknown, path: string): string {
  const found = field(value, path)
  if (typeof found === 'string') return found
  throw new Error(`The API answer has no string at ${path}: ${JSON.stringify(value)?.slice(0, 300)}`)
}

/** The objects of an array member (or the value itself when it is an array). */
export function rows(value: unknown, path?: string): Json[] {
  const found = path ? field(value, path) : value
  return Array.isArray(found) ? (found.filter((row) => row && typeof row === 'object') as Json[]) : []
}

/** The first row whose member `key` equals `expected`; fails naming the key when there is none. */
export function rowWhere(list: readonly Json[], key: string, expected: unknown): Json {
  const found = list.find((row) => field(row, key) === expected)
  if (!found) throw new Error(`No row with ${key} = ${String(expected)} among ${list.length} rows`)
  return found
}

/** Test-id qualifier from a business key or code: "SWF-2026 10:A" -> "swf-2026-10-a" (R1 tour convention). */
export const qualifier = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

/** Amount in minor units from a decimal written as in the specs: "32,376.00" -> 3237600 (2-decimal currencies). */
export function minor(decimal: string): number {
  const clean = decimal.replace(/,/g, '')
  const negative = clean.startsWith('-')
  const [whole, fraction = ''] = clean.replace('-', '').split('.')
  const value = Number(whole) * 100 + Number((fraction + '00').slice(0, 2))
  return negative ? -value : value
}

// ---------------------------------------------------------------------------------------------------------------
// Seed labels (r2a 9.5, r2b 9.4, r2c 9.6), served like the sample files

export const LABEL_FILES = { r2a: 'labels-r2a.json', r2b: 'labels-r2b.json', r2c: 'labels-r2c.json' } as const

/** The labels file of a milestone (`GET /api/demo/files/{name}`), parsed. */
export async function seedLabels(mz: MizanApi, name: (typeof LABEL_FILES)[keyof typeof LABEL_FILES]): Promise<Json> {
  const file = await demoFile(mz, name)
  return JSON.parse(file.buffer.toString('utf8')) as Json
}

// ---------------------------------------------------------------------------------------------------------------
// Sessions: entities, step-up

/** Id of the entity with `code` in the session (`GET /api/auth/me`). */
export function entityIdOf(me: Me, code: string): string {
  return present((me.entities ?? []).find((entity) => entity.code === code)?.id, `entity ${code} in /api/auth/me`)
}

/** Switches the current entity with the header switcher (r2c 8.5); the API calls then send `X-Mizan-Entity`. */
export async function switchEntity(page: Page, code: string): Promise<void> {
  await page.getByTestId(SHELL.entitySwitcher).click()
  await page.getByTestId(SHELL.entityOption(code)).click()
  await expect(page.getByTestId(SHELL.entitySwitcher), 'the switcher shows the current entity code').toContainText(code)
}

/**
 * Completes the step-up dialog (r2a 6.1): reads the current code from the demo authenticator panel, enters it and waits
 * for `POST /api/auth/credentials` `STEP_UP`. The kit then retries the refused request once with the same
 * Idempotency-Key, so the caller waits for that request's answer around this call.
 */
export async function completeStepUp(page: Page): Promise<CredentialsResponse> {
  const dialog = page.getByTestId(SHELL.stepUpDialog)
  await expect(dialog).toBeVisible()
  const code = ((await page.getByTestId(SHELL.demoAuthenticatorCode).textContent()) ?? '').replace(/\D/g, '')
  expect(code, 'the demo authenticator shows a 6-digit code').toMatch(/^\d{6}$/)
  await page.getByTestId(SHELL.stepUpCode).fill(code)
  const answer = await responseOf<CredentialsResponse>(page, 'POST', '/api/auth/credentials', () => page.getByTestId(SHELL.stepUpSubmit).click())
  expect(answer.data.purpose, 'the step-up answer').toBe('STEP_UP')
  await expect(dialog).toBeHidden()
  return answer.data
}

// ---------------------------------------------------------------------------------------------------------------
// Approvals, events, problems

/** The PENDING approval request of a subject (R1 tour helper, shared). */
export async function waitForPendingApproval(mz: MizanApi, subjectType: string, subjectId: string, options: RequestOptions = {}): Promise<ApprovalRequest> {
  return eventuallyFind(
    () => listAll<ApprovalRequest>(mz, '/api/approval-requests', { state: 'PENDING', subjectType, size: 200, ...(options.query ?? {}) }),
    (request) => request.state === 'PENDING' && request.subjectType === subjectType && request.subjectId === subjectId,
    { message: `a pending ${subjectType} approval request for ${subjectId}` },
  )
}

/** Approves a request from the approvals inbox (one-click Approve, R1 approvals TESTIDS.md); returns the answer. */
export async function approveInInbox(page: Page, requestId: string, options: { stepUp?: boolean } = {}): Promise<ApprovalRequest> {
  await page.goto(`/app/approvals?view=pending`)
  await expect(page.getByTestId(`approvals-row-${requestId}`)).toBeVisible()
  const decisions = `/api/approval-requests/${requestId}/decisions`
  if (!options.stepUp) {
    const decided = await responseOf<ApprovalRequest>(page, 'POST', decisions, () => page.getByTestId(`approvals-approve-${requestId}`).click())
    return decided.data
  }
  // The first answer is 403 step_up_required; the kit opens the dialog and retries after the code.
  const refused = await responseOf<Problem>(page, 'POST', decisions, () => page.getByTestId(`approvals-approve-${requestId}`).click(), { expectStatus: 403 })
  expect(refused.data.code, 'a decision that needs step-up').toBe('step_up_required')
  const retried = page.waitForResponse((response) => response.request().method() === 'POST' && new URL(response.url()).pathname === decisions && response.status() < 300)
  await completeStepUp(page)
  return (await (await retried).json()) as ApprovalRequest
}

/** Approves through the API (the decisions endpoint, If-Match = the request's version). */
export async function approveByApi(mz: MizanApi, requestId: string, options: RequestOptions = {}): Promise<ApprovalRequest> {
  const current = await mz.get<ApprovalRequest>(`/api/approval-requests/${requestId}`, options)
  return mz.post<ApprovalRequest>(`/api/approval-requests/${requestId}/decisions`, { decision: 'APPROVE' }, { ...options, ifMatch: present(current.version, 'approval version') })
}

/** The business event `eventKey` once POSTED (FAILED stops the wait). */
export async function waitForPostedEvent(mz: MizanApi, eventKey: string, options: RequestOptions = {}): Promise<BusinessEvent & { journalId: string }> {
  const event = await eventually(
    () => findFirst<BusinessEvent>(mz, '/api/business-events', (candidate) => candidate.eventKey === eventKey, { q: eventKey, limit: 200, ...(options.query ?? {}) }),
    (candidate) => (candidate?.status === 'POSTED' && !!candidate.journalId) || candidate?.status === 'FAILED',
    { message: `business event ${eventKey} to post` },
  )
  expect(event?.status, `business event ${eventKey}${event?.lastError ? ` (${event.lastError})` : ''}`).toBe('POSTED')
  return event as BusinessEvent & { journalId: string }
}

/** A refused call's status, problem code and problem, for `expect([...]).toEqual([...])` lines. */
export async function refusal(mz: MizanApi, method: string, path: string, options: Parameters<MizanApi['raw']>[2] = {}): Promise<{ status: number; code: string | undefined; problem: Problem }> {
  const { status, problem } = await problemOf(await mz.raw(method, path, options))
  return { status, code: problem.code, problem }
}

/** A problem body never shows database text (r2b step 6; SPEC 2.8). */
export function expectNoSqlText(problem: Problem): void {
  const text = JSON.stringify(problem)
  expect(text, 'a problem without SQL or SQLSTATE text').not.toMatch(/SQLSTATE|MZ0\d\d|ERROR:|violates|insert into|update .* set|PSQLException/i)
}

// ---------------------------------------------------------------------------------------------------------------
// Imports (R1 screen 7, intake TESTIDS.md)

const IMPORT_STOPS = ['NEEDS_MAPPING', 'REJECTED', 'UNVERIFIED', 'PUBLISHED']

/** Uploads a sample file on `/app/imports` and returns the created import file's id. */
export async function uploadImport(page: Page, mz: MizanApi, fileName: string): Promise<string> {
  await page.goto('/app/imports')
  const file = await demoFile(mz, fileName)
  const { data } = await responseOf<ImportFileUpload>(page, 'POST', '/api/import-files', () => uploadFile(page, 'imports-upload-input', file), {
    expectStatus: [200, 201],
  })
  const fileId = present(data.file?.id, `file.id of the upload of ${fileName}`)
  expect(data.duplicateOf ?? null, `${fileName} is a new file`).toBeNull()
  await expect(page.getByTestId(`imports-row-${fileId}`)).toBeVisible()
  return fileId
}

/** The import file once it reaches PUBLISHED, then its statement once it reaches one of `states`. */
export async function statementOfImport(mz: MizanApi, fileId: string, states: readonly string[], options: RequestOptions = {}): Promise<Statement> {
  const detail = await eventually(
    () => mz.get<ImportFileDetail>(`/api/import-files/${fileId}`, options),
    (candidate) => IMPORT_STOPS.includes(candidate.file?.state ?? ''),
    { message: `import file ${fileId} to stop` },
  )
  expect(detail.file?.state, `import file ${detail.file?.fileName} (${detail.file?.rejectReason ?? ''})`).toBe('PUBLISHED')
  const statementId = present(detail.file?.statementId, 'statementId of the import file')
  const statement = await eventually(
    () => mz.get<StatementDetail>(`/api/statements/${statementId}`, { ...options, query: { limit: 1 } }),
    (candidate) => states.includes(candidate.statement?.state ?? '') || candidate.statement?.state === 'DOES_NOT_FOOT',
    { message: `statement ${statementId} to reach ${states.join(' or ')}` },
  )
  expect(states, `state of statement ${statement.statement?.statementKey}`).toContain(statement.statement?.state)
  return present(statement.statement, 'statement')
}

/** The same client with `X-Mizan-Entity` on every call (r2c: SA01 and EG01 in one sandbox), list helpers included. */
export function withEntity(mz: MizanApi, entity: string): MizanApi {
  const scoped = <O extends RequestOptions | undefined>(options: O) => ({ ...(options ?? {}), entity }) as RequestOptions
  return {
    page: mz.page,
    get: (path, options) => mz.get(path, scoped(options)),
    getVersioned: (path, options) => mz.getVersioned(path, scoped(options)),
    post: (path, body, options) => mz.post(path, body, scoped(options)),
    put: (path, body, options) => mz.put(path, body, scoped(options)),
    upload: (path, file, options) => mz.upload(path, file, { ...(options ?? {}), entity }),
    request: (method, path, options) => mz.request(method, path, { ...(options ?? {}), entity }),
    raw: (method, path, options) => mz.raw(method, path, { ...(options ?? {}), entity }),
    download: (path, options) => mz.download(path, scoped(options)),
  }
}
