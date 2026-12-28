/**
 * Helpers of the R3 tour (PRODUCT 11, r3.md 11): the AI mode of the stack, the AI call log and trace, the bank files and
 * the month-end rush. The R3 members of the API are read through `field`/`num`/`str`, so these helpers compile against
 * any generated schema.
 */
import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { expect, type APIRequestContext, type Page } from '@playwright/test'
import { listAll, responseOf, type MizanApi } from './api'
import { SSE, type AiStatus, type BankLine, type ImportFileDetail, type MatchGroup } from './contracts'
import { JOB_TIMEOUT_MS } from './env'
import { field, num, rows, statementOfImport, str, uploadImport, waitForPostedEvent, type Json } from './r2'
import { AI_CONTROL_SELECTOR } from './selectors'
import { openSse, sseData } from './sse'
import { eventually } from './wait'
import { present } from './contracts'

/** The stack runs in the AI mode a test group needs; a mismatch fails (r3.md 11), so a wrong stack never passes. */
export async function expectAiMode(request: APIRequestContext, mode: 'mock' | 'off'): Promise<void> {
  const response = await request.get('/api/meta/ai')
  expect(((await response.json()) as AiStatus).mode, 'AI mode of the stack under test').toBe(mode)
}

/** No AI control of the tenant on this page. `data-ai-admin` may stay: the installation still runs with AI on. */
export async function expectNoTenantAiControls(page: Page): Promise<void> {
  await expect(page.locator(AI_CONTROL_SELECTOR), 'AI controls with the tenant switch off').toHaveCount(0)
}

/** What feature A and the manual mapper must both produce for the hard file (eval/template-draft/hero.expected.json). */
export async function heroExpected(): Promise<{ canonicalLinesSha256: string; oracleMethod: string }> {
  const file = fileURLToPath(new URL('../../eval/template-draft/hero.expected.json', import.meta.url))
  const hero = JSON.parse(await readFile(file, 'utf8')) as Json
  return { canonicalLinesSha256: str(hero, 'canonicalLinesSha256'), oracleMethod: str(hero, 'oracleMethod') }
}

export function importFile(mz: MizanApi, fileId: string): Promise<ImportFileDetail> {
  return mz.get<ImportFileDetail>(`/api/import-files/${fileId}`)
}

/** Calls and trace events of one AI run (`GET /api/ai/calls?correlationId=`), calls in turn order. */
export async function aiRun(mz: MizanApi, correlationId: string): Promise<{ calls: Json[]; events: Json[] }> {
  const body = await mz.get<Json>('/api/ai/calls', { query: { correlationId } })
  return {
    calls: rows(body, 'items').sort((a, b) => num(a, 'turn') - num(b, 'turn')),
    events: rows(body, 'trace.events').sort((a, b) => num(a, 'seq') - num(b, 'seq')),
  }
}

/** Every call is a replay of a hand-authored fixture: no cost, not billed. */
export function expectAuthoredReplays(calls: readonly Json[]): void {
  for (const call of calls) {
    expect([call.mode, String(call.provenance).toLowerCase(), call.billed], 'an authored replay').toEqual(['MOCK', 'authored', false])
    expect(call.costUsdMicros ?? null, 'a replay has no cost').toBeNull()
  }
}

/** `expected` occurs in `events` in this order; other events may sit between them. */
export function expectEventOrder(events: readonly Json[], expected: readonly { name: string; match: (event: Json) => boolean }[]): void {
  let from = 0
  for (const { name, match } of expected) {
    const found = events.findIndex((event, index) => index >= from && match(event))
    expect(found, `trace event "${name}" after position ${from} in ${events.map((event) => String(event.kind)).join(', ')}`).toBeGreaterThanOrEqual(from)
    from = found + 1
  }
}

/** Uploads a bank statement and waits until auto-match has finished with it; returns its lines by line number. */
export async function uploadBankStatement(page: Page, mz: MizanApi, fileName: string): Promise<(lineNo: number) => Promise<BankLine>> {
  await page.goto('/app/imports')
  const stream = await openSse(page, [SSE.matching.topic])
  let statementId: string
  try {
    const fileId = await uploadImport(page, mz, fileName)
    const detail = await eventually(
      () => importFile(mz, fileId),
      (candidate) => ['PUBLISHED', 'REJECTED', 'UNVERIFIED', 'NEEDS_MAPPING'].includes(candidate.file?.state ?? ''),
      { message: `${fileName} to be published` },
    )
    expect(detail.file?.state, `${fileName} (${detail.file?.rejectReason ?? ''})`).toBe('PUBLISHED')
    statementId = present(detail.file?.statementId, `statementId of ${fileName}`)
    await stream.waitFor((event) => event.event === SSE.matching.autoMatchProgress && sseData(event).done === true, {
      description: `auto-match to finish with ${fileName}`,
      timeout: JOB_TIMEOUT_MS,
    })
  } finally {
    await stream.close()
  }
  return async (lineNo) => {
    const lines = await listAll<BankLine>(mz, '/api/bank-lines', { statementId, limit: 200 })
    return present(lines.find((line) => line.statementId === statementId && line.lineNo === lineNo), `line ${lineNo} of ${fileName}`)
  }
}

export function bankLineId(line: BankLine): string {
  return present(line.id, 'bank line id')
}

/** The hard file's statement once it posted, so its remittance is an open item the bank files can match. */
export async function waitForHardStatement(mz: MizanApi, fileId: string): Promise<void> {
  await eventually(() => importFile(mz, fileId), (detail) => detail.file?.state !== 'NEEDS_MAPPING', {
    message: 'the activated template to resume the waiting file',
  })
  const statement = await statementOfImport(mz, fileId, ['POSTED', 'BANKED', 'CLOSED'])
  await waitForPostedEvent(mz, `RemittanceVerified:${present(statement.id, 'statement id')}`)
}

/** Approves the match group shown in the workbench with the keyboard (`a`, banking TESTIDS.md) and waits for its journal. */
export async function approveMatchWithKeyboard(page: Page, mz: MizanApi, group: MatchGroup, approverId: string | undefined): Promise<void> {
  const groupId = present(group.id, 'match group id')
  const requestId = present(group.approvalRequestId, 'approval request of the match group')
  await expect(page.getByTestId('workbench-approve')).toBeEnabled()
  await responseOf(page, 'POST', `/api/approval-requests/${requestId}/decisions`, () => page.keyboard.press('a'))
  const approved = await eventually(() => mz.get<MatchGroup>(`/api/match-groups/${groupId}`), (candidate) => candidate.state === 'APPROVED', {
    message: `match group ${groupId} to be approved`,
  })
  expect(approved.approvedBy, 'the approver').toBe(approverId)
  await waitForPostedEvent(mz, `BankLineMatched:${groupId}`)
}

/** Open item keys a match group allocates, sorted. */
export function allocatedItems(group: MatchGroup): string[] {
  return (group.allocations ?? []).map((allocation) => allocation.openItemKey ?? '').sort()
}

/** Violations over all invariant checks of the sandbox (`GET /api/invariants`). */
export async function invariantViolations(mz: MizanApi): Promise<number> {
  const checks = rows(await mz.get<unknown>('/api/invariants'))
  expect(checks.length, 'invariant checks').toBeGreaterThan(0)
  return checks.reduce((sum, check) => sum + num(check, 'violations'), 0)
}

/** A lag in seconds of the finished rush's summary. */
export function rushFigure(summary: unknown, name: string): number {
  const value = field(summary, name)
  if (typeof value !== 'number') throw new Error(`The rush summary has no number ${name}: ${JSON.stringify(summary)?.slice(0, 400)}`)
  return value
}
