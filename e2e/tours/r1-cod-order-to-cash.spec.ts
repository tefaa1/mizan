import { readFile } from 'node:fs/promises'
import { expect, test, type Download, type Page } from '@playwright/test'
import {
  addBusinessDays,
  api,
  assertAiOff,
  axeCheck,
  choose,
  clickAndFollow,
  csvCellsSafe,
  csvRecords,
  demoFile,
  eventually,
  eventuallyFind,
  expectMoney,
  expectNoAiControls,
  expectState,
  findFirst,
  formatInputAmount,
  getClock,
  JOB_TIMEOUT_MS,
  listAll,
  listNested,
  listPages,
  mapNileHardLayout,
  openDemo,
  openSse,
  present,
  problemOf,
  R1_STEPS,
  resetDemo,
  responseOf,
  routePattern,
  ROUTES,
  SAMPLE_FILES,
  SEED,
  SHELL,
  SSE,
  sseData,
  sumMinor,
  shot,
  switchPersona,
  uploadFile,
  type Account,
  type ApprovalRequest,
  type AutoMatchProgress,
  type BankLine,
  type BusinessEvent,
  type Claim,
  type ClaimLine,
  type ClockView,
  type Cockpit,
  type ExceptionItem,
  type ExportJob,
  type GoLive,
  type GoLiveSubmission,
  type ImportFile,
  type ImportFileDetail,
  type ImportFileUpload,
  type ImportTemplate,
  type InvariantCheck,
  type Journal,
  type LineChange,
  type MatchCandidates,
  type MatchGroup,
  type Me,
  type MizanApi,
  type MoneyAccount,
  type MoneyJourney,
  type OpenItem,
  type OutboxEmail,
  type ProofJson,
  type Provider,
  type ProviderContract,
  type Shipment,
  type Statement,
  type StatementDetail,
  type StatementDiff,
  type StatementSettlement,
  type SettlementLine,
  type TieOutCheck,
  type TieOutRun,
  type TrialBalance,
  type WaterfallReport,
} from '../support/index'

/** Test-id qualifier from a business key or code: "SWF-2026 10:A" -> "swf-2026-10-a" (uuids pass unchanged). */
const q = (value: string) => value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')

// Every selector this tour uses, in one place. Feature ids follow SPEC 7 (`<feature>-<element>[-<qualifier>]`); the
// shell's ids live in support/selectors.ts (SPEC 7 fixes them). Every group is CONFIRMED: reconciled with
// web/src/features/*/TESTIDS.md and exercised by the green R1 tour (integration phase, 2026-12-16).
const SELECTORS = {
  shell: SHELL,
  /** CONFIRMED (web/src/components/kit). */
  kit: {
    gridColumnHeader: (column: number) => `[data-pos="-1:${column}"]`,
    gridRowHeader: (row: number) => `[data-pos="${row}:-1"]`,
    connectorSvg: 'connector-svg',
    connection: 'g[data-connection]',
    waterfall: 'figure[data-balanced]',
    waterfallBar: (key: string) => `[data-bar="${key}"]`,
    printRoot: '[data-print-lang]',
  },
  attr: {
    /** CONFIRMED: `business-date` carries the ISO date, `tenant-badge` the tenant kind. */
    date: 'data-date',
    kind: 'data-kind',
    mapped: 'data-mapped',
    balanced: 'data-balanced',
    printLang: 'data-print-lang',
    /** CONFIRMED (proof TESTIDS.md). */
    violations: 'data-violations',
    uncovered: 'data-uncovered',
  },
  /** CONFIRMED: `a` approves the focused row (approvals TESTIDS.md) and the selected group (banking TESTIDS.md). */
  keys: { approve: 'a' },
  /** CONFIRMED (cockpit TESTIDS.md; tile keys from web/src/features/reports/api-types.ts). */
  cockpit: { tile: (key: string) => `cockpit-tile-${key}` },
  /** CONFIRMED (web/src/features/golive/GoLivePage.tsx). */
  golive: {
    state: 'golive-state',
    runTieOuts: 'golive-run-tieouts',
    tieOut: (key: string) => `golive-tieout-${q(key)}`,
    submit: 'golive-submit',
  },
  /** CONFIRMED (web/src/features/approvals/TESTIDS.md). */
  approvals: {
    row: (requestId: string) => `approvals-row-${requestId}`,
    approve: (requestId: string) => `approvals-approve-${requestId}`,
  },
  /** CONFIRMED (commerce TESTIDS.md). Open items are keyed by their item key (the journey's OpenItemRef has no id). */
  order: {
    moneyJourney: 'order-money-journey',
    journal: (journalId: string) => `order-journal-${journalId}`,
    openItem: (itemKey: string) => `order-open-item-${q(itemKey)}`,
  },
  /** CONFIRMED (web/src/features/reports/ReportsPage.tsx, WaterfallPanel.tsx). */
  reports: { waterfall: 'reports-waterfall' },
  /** CONFIRMED (intake TESTIDS.md, screen 7). */
  imports: {
    uploadInput: 'imports-upload-input',
    row: (fileId: string) => `imports-row-${fileId}`,
    state: (fileId: string) => `imports-state-${fileId}`,
    oracle: (fileId: string) => `imports-oracle-${fileId}`,
    duplicateNotice: 'imports-duplicate-notice',
    openMapper: (fileId: string) => `imports-map-${fileId}`,
  },
  /** CONFIRMED (intake TESTIDS.md, screen 8). */
  mapper: {
    grid: 'mapper-grid',
    field: 'mapper-field',
    dateFormat: 'mapper-date-format',
    digitSet: 'mapper-digit-set',
    signConvention: 'mapper-sign-convention',
    summarySheet: 'mapper-summary-sheet',
    summaryCell: (key: string) => `mapper-summary-${q(key)}`,
    check: 'mapper-check',
    oracle: 'mapper-oracle',
    activate: 'mapper-activate',
  },
  /** CONFIRMED (intake TESTIDS.md, screen 9; fee keys are the settlement API's `fees` keys). */
  statement: {
    feeExpected: (awb: string, feeType: string) => `statement-fee-expected-${q(awb)}-${q(feeType)}`,
    feeCharged: (awb: string, feeType: string) => `statement-fee-charged-${q(awb)}-${q(feeType)}`,
    diff: 'statement-diff',
    diffRow: (awb: string) => `statement-diff-row-${q(awb)}`,
    diffRows: '[data-testid^="statement-diff-row-"]',
  },
  /** CONFIRMED (banking TESTIDS.md). */
  workbench: {
    line: (bankLineId: string) => `workbench-line-${bankLineId}`,
    ambiguous: (matchGroupId: string) => `workbench-ambiguous-${matchGroupId}`,
    candidate: (openItemKey: string) => `workbench-candidate-${q(openItemKey)}`,
    propose: 'workbench-propose',
    approve: 'workbench-approve',
    claimNext: 'workbench-claim-next',
    clearingJournal: 'workbench-clearing-journal',
  },
  /** CONFIRMED (web/src/features/disputes/ExceptionsPage.tsx). */
  exceptions: {
    select: (exceptionId: string) => `exceptions-select-${exceptionId}`,
    createClaim: 'exceptions-create-claim',
    state: (exceptionId: string) => `exceptions-state-${exceptionId}`,
  },
  /** CONFIRMED (web/src/features/disputes/ClaimPage.tsx, RecoveryDrawer.tsx). */
  claim: {
    state: 'claim-state',
    claimable: (exceptionId: string) => `claim-line-claimable-${exceptionId}`,
    decision: (exceptionId: string) => `claim-line-decision-${exceptionId}`,
    evidencePack: 'claim-evidence-pack',
    downloadCsv: 'claim-download-csv',
    submit: 'claim-submit',
    acknowledge: 'claim-acknowledge',
    acknowledgeReference: 'claim-acknowledge-reference',
    acknowledgeConfirm: 'claim-acknowledge-confirm',
    recordRecovery: 'claim-record-recovery',
    recoveryKind: 'claim-recovery-kind',
    recoveryNumber: 'claim-recovery-number',
    recoveryNet: 'claim-recovery-net',
    recoverySubmit: 'claim-recovery-submit',
    acceptRejection: (exceptionId: string) => `claim-accept-rejection-${exceptionId}`,
  },
  /** CONFIRMED (web/src/features/disputes/EvidencePackPage.tsx). */
  evidence: { page: 'evidence-pack' },
  /** CONFIRMED (exports TESTIDS.md). */
  exports: {
    target: 'exports-target',
    period: 'exports-period',
    run: 'exports-run',
    tieOut: (exportId: string) => `exports-tieout-${exportId}`,
  },
  /** CONFIRMED (ledger TESTIDS.md). */
  trialBalance: { totalDebit: 'trial-balance-total-debit', totalCredit: 'trial-balance-total-credit' },
  /** CONFIRMED (proof TESTIDS.md). */
  proof: {
    page: 'proof-page',
    invariant: (check: string) => `proof-invariant-${q(check)}`,
    rls: 'proof-rls-coverage',
    tests: (suite: string) => `proof-tests-${q(suite)}`,
  },
} as const
const S = SELECTORS

/** PRODUCT 11, R1 acceptance tour, verbatim (bold markers removed); tests/tour-steps.spec.ts checks them. */
const STEPS = R1_STEPS

// ---------------------------------------------------------------------------------------------------------------
// Story facts (SPEC 4.3 event keys, 6.1-6.3 seed; generator.md planted cases; settlement.md 10)

/** November 2026, the first month after cut-over: the waterfall and export period. */
const NOVEMBER = { code: SEED.periods.november, start: '2026-11-01', end: '2026-11-30' } as const

/** `{providerCode}:{statementRef}` (SPEC 4.3, intake.md 3). */
const STATEMENT_KEYS = { swiftOctober: 'SWIFT:SWF-2026-10', nileHard: 'NILE:NE-20261126' } as const

/** generator.md 3.3 / settlement.md 10: the planted cases of Nile's 26 Nov statement, by AWB. */
const NILE_PLANTED = {
  shortCollection: 'NE7204109141',
  overcharges: [
    { awb: 'NE7204109327', feeType: 'DELIVERY' },
    { awb: 'NE7204109167', feeType: 'COD_COLLECTION' },
  ],
} as const

/** generator.md: Swift October rev2 = rev1 + 1 AWB, 2 fee-only corrections and 1 amount change. */
const SWIFT_REV2 = { added: 1, removed: 0, changed: ['SW40320210', 'SW40320276', 'SW40319960'] } as const

/** swift-claim-response.csv: the courier's ticket is the reference recorded with the acknowledgement. */
const SWIFT_CLAIM = { ticket: 'SWC-2026-1187', rejectedReason: 'RTS-CONFIRMED', accepted: 2, rejected: 1 } as const

/** Number of the courier credit note recorded in step 11 (fictional). */
const CREDIT_NOTE_NUMBER = 'SWF-CN-2026-0042'

/** Statement states at or after posting (intake.md 4: POSTED, then BANKED and CLOSED as banking clears it). */
const STATEMENT_POSTED = ['POSTED', 'BANKED', 'CLOSED']

/** ASSUMED cockpit tile keys (reporting lane, web/src/features/reports/api-types.ts), shared with `cockpit-tile-<key>`. */
const TILE = {
  cashAtCouriers: 'cash-at-couriers',
  unexplainedGap: 'unexplained-cod-gap',
  recoveredThisMonth: 'recovered-this-month',
} as const

/** ASSUMED waterfall band keys (reporting lane, web/src/features/reports/api-types.ts). */
const BAND = { exchanges: 'exchanges', returnPickups: 'return-pickups', unexplained: 'unexplained' } as const

// API readers. Everything typed from web/src/api/schema.d.ts (support/contracts.ts); generated members are optional,
// so readers use present() where the tour needs a value.
// (cockpit, waterfall, cash-at-courier aging, exports), which are not in the OpenAPI document yet: ASSUMED.

function tileMinor(cockpit: Cockpit, key: string): number {
  const tile = present(cockpit.tiles, 'cockpit.tiles').find((candidate) => candidate.key === key)
  if (!tile || typeof tile.amountMinor !== 'number') {
    throw new Error(`Cockpit has no amount tile "${key}" (tiles: ${(cockpit.tiles ?? []).map((candidate) => candidate.key).join(', ')})`)
  }
  return tile.amountMinor
}

/** Every tile's figures, for comparing two cockpits. */
function tileFigures(cockpit: Cockpit): Record<string, { amountMinor: number | null; count: number | null }> {
  return Object.fromEntries((cockpit.tiles ?? []).map((tile) => [tile.key ?? '', { amountMinor: tile.amountMinor ?? null, count: tile.count ?? null }]))
}

function bandMinor(report: WaterfallReport, key: string): number {
  const band = present(report.bands, 'waterfall bands').find((candidate) => candidate.key === key)
  if (!band) throw new Error(`Waterfall has no band "${key}" (bands: ${(report.bands ?? []).map((candidate) => candidate.key).join(', ')})`)
  return present(band.amountMinor, `band ${key} amountMinor`)
}

/** ASSUMED: report API value behind the "Cash at couriers" tile, the aging report's total. */
async function reportCashAtCouriersMinor(mz: MizanApi): Promise<number> {
  return (await mz.get<{ totalMinor: number }>('/api/reports/cash-at-courier-aging')).totalMinor
}

/** ASSUMED: report API value behind the "Unexplained COD gap" tile, the to-date waterfall's unexplained band. */
async function reportUnexplainedGapMinor(mz: MizanApi): Promise<number> {
  return bandMinor(await mz.get<WaterfallReport>('/api/reports/waterfall'), BAND.unexplained)
}

/**
 * ASSUMED (step 14): from the start of step 8 to step 14 the gap falls by the bank credits matched (steps 8-9) plus
 * the amount recovered on the claim (step 11). The reporting lane owns the gap's definition; adjust only here.
 */
function expectedGapDropMinor(matchedMinor: number, recoveredMinor: number): number {
  return matchedMinor + recoveredMinor
}

// ---------------------------------------------------------------------------------------------------------------
// Tour helpers

/**
 * The normalized AWB (commerce.fn_normalize_awb, SPEC 4.3: event payloads and `SHIPMENT:{awb}` keys carry it):
 * upper case, letters and digits only.
 */
function normalizeAwb(awb: string | null | undefined): string {
  return (awb ?? '').toUpperCase().replace(/[^A-Z0-9]/g, '')
}

function awbOfKey(itemKey: string | null | undefined): string | undefined {
  return itemKey?.startsWith('SHIPMENT:') ? normalizeAwb(itemKey.slice('SHIPMENT:'.length)) : undefined
}

function countBy<T>(items: readonly T[], key: (item: T) => string): Record<string, number> {
  const counts: Record<string, number> = {}
  for (const item of items) counts[key(item)] = (counts[key(item)] ?? 0) + 1
  return counts
}

async function readDownload(download: Download): Promise<string> {
  return readFile(await download.path(), 'utf8')
}

/**
 * Key of a go-live tie-out check as the go-live screen derives it (web/src/features/golive/api.ts `checkKey`):
 * `checkId`, else kind plus money account or account code, else the index.
 */
function tieOutKey(check: TieOutCheck, index: number): string {
  return check.checkId ?? [check.kind ?? 'check', check.moneyAccountCode ?? check.accountCode ?? String(index)].join(':')
}

/**
 * Uploads a sample file through the import center and returns the API's answer (`POST /api/import-files`: 201 with
 * the new file, 200 with the existing file and `duplicateOf` for the same bytes).
 */
async function uploadThroughImports(
  page: Page,
  mz: MizanApi,
  fileName: string,
  expectStatus: readonly number[] = [200, 201],
): Promise<{ status: number; fileId: string; duplicateOf: string | undefined }> {
  if (page.url() === 'about:blank' || new URL(page.url()).pathname !== ROUTES.imports) await page.goto(ROUTES.imports)
  const file = await demoFile(mz, fileName)
  const { status, data } = await responseOf<ImportFileUpload>(
    page,
    'POST',
    '/api/import-files',
    () => uploadFile(page, S.imports.uploadInput, file),
    { expectStatus },
  )
  const fileId = present(data.file?.id, 'file.id of the upload')
  const duplicateOf = data.duplicateOf ?? undefined
  await expect(page.getByTestId(S.imports.row(duplicateOf ?? fileId))).toBeVisible()
  return { status, fileId, duplicateOf }
}

/** Import file states where the pipeline stops (intake.md 4). */
const IMPORT_STOPS = ['NEEDS_MAPPING', 'REJECTED', 'UNVERIFIED', 'PUBLISHED']

/**
 * `GET /api/import-files/{id}` until the file reaches one of `states` (or another stop, which fails the step).
 * `leaving` names a stop the file is known to be leaving (a template activation resumes a NEEDS_MAPPING file in a
 * background job), so it is waited out instead of failing the step.
 */
async function waitForImportFile(
  mz: MizanApi,
  id: string,
  states: readonly string[],
  leaving?: string,
): Promise<ImportFileDetail> {
  const detail = await eventually(
    () => mz.get<ImportFileDetail>(`/api/import-files/${id}`),
    (candidate) => {
      const state = candidate.file?.state ?? ''
      return states.includes(state) || (state !== leaving && IMPORT_STOPS.includes(state))
    },
    { message: `import file ${id} to reach ${states.join(' or ')}` },
  )
  const reason = detail.file?.rejectReason ? ` (${detail.file.rejectReason})` : ''
  expect(states, `state of import file ${detail.file?.fileName}${reason}`).toContain(detail.file?.state)
  return detail
}

/** The statement a published import file created (`ImportFileView.statementId`). */
async function statementOfFile(mz: MizanApi, detail: ImportFileDetail): Promise<Statement> {
  const statementId = present(detail.file?.statementId, `statementId of import file ${detail.file?.fileName}`)
  return present((await mz.get<StatementDetail>(`/api/statements/${statementId}`, { query: { limit: 1 } })).statement, 'statement')
}

/** `GET /api/statements/{id}` until the statement reaches one of `states` (DOES_NOT_FOOT stops the wait). */
async function waitForStatement(mz: MizanApi, id: string, states: readonly string[]): Promise<Statement> {
  const detail = await eventually(
    () => mz.get<StatementDetail>(`/api/statements/${id}`, { query: { limit: 1 } }),
    (candidate) => states.includes(candidate.statement?.state ?? '') || candidate.statement?.state === 'DOES_NOT_FOOT',
    { message: `statement ${id} to reach ${states.join(' or ')}` },
  )
  const statement = present(detail.statement, 'statement')
  expect(states, `state of statement ${statement.statementKey}`).toContain(statement.state)
  return statement
}

/** Every settlement line of a remittance (`GET /api/statements/{id}/settlement`, lines cursor-paged in `lines`). */
async function settlementLines(mz: MizanApi, statementId: string): Promise<SettlementLine[]> {
  const { items } = await listNested<StatementSettlement, SettlementLine>(
    mz,
    `/api/statements/${statementId}/settlement`,
    (body) => body.lines,
    { size: 500 },
  )
  return items
}

/**
 * The exceptions raised on one statement. `GET /api/exceptions` has no statement filter: the provider (and the type)
 * narrow the list, and the statement id is matched here.
 */
async function exceptionsOfStatement(mz: MizanApi, statement: Statement, type?: string): Promise<ExceptionItem[]> {
  const items = await listAll<ExceptionItem>(mz, '/api/exceptions', {
    providerPartyId: statement.counterpartyPartyId,
    type,
    limit: 200,
  })
  return items.filter((item) => item.statementId === statement.id && (!type || item.type === type))
}

/** One exception by id: `GET /api/exceptions` has no id filter and no detail endpoint, so the AWB narrows the list. */
async function exceptionById(mz: MizanApi, item: ExceptionItem): Promise<ExceptionItem | undefined> {
  return findFirst<ExceptionItem>(mz, '/api/exceptions', (candidate) => candidate.id === item.id, {
    providerPartyId: item.providerPartyId,
    type: item.type,
    awb: item.awb ?? undefined,
    limit: 200,
  })
}

/** The business event with this key once it has posted (event keys: SPEC 4.3; `q` matches the key's start). */
async function postedEvent(mz: MizanApi, eventKey: string): Promise<BusinessEvent & { journalId: string }> {
  const event = await eventually(
    () => findFirst<BusinessEvent>(mz, '/api/business-events', (candidate) => candidate.eventKey === eventKey, { q: eventKey, limit: 200 }),
    (candidate) => (candidate?.status === 'POSTED' && !!candidate.journalId) || candidate?.status === 'FAILED',
    { message: `business event ${eventKey} to post` },
  )
  expect(event?.status, `business event ${eventKey}${event?.lastError ? ` (${event.lastError})` : ''}`).toBe('POSTED')
  return event as BusinessEvent & { journalId: string }
}

/** A PENDING approval request of `subjectType` for `subjectId` (`GET /api/approval-requests?state&subjectType`). */
async function pendingApproval(mz: MizanApi, subjectType: string, subjectId: string): Promise<ApprovalRequest> {
  return eventuallyFind(
    () => listAll<ApprovalRequest>(mz, '/api/approval-requests', { state: 'PENDING', subjectType, size: 200 }),
    (request) => request.state === 'PENDING' && request.subjectType === subjectType && request.subjectId === subjectId,
    { message: `a pending ${subjectType} approval request for ${subjectId}` },
  )
}

async function providerByCode(mz: MizanApi, code: string): Promise<Provider> {
  const provider = (await listAll<Provider>(mz, '/api/providers', { size: 200 })).find((candidate) => candidate.code === code)
  expect(provider, `provider ${code}`).toBeDefined()
  return provider as Provider
}

async function accountCodes(mz: MizanApi, select: (account: Account) => boolean): Promise<Set<string>> {
  const accounts = await listAll<Account>(mz, '/api/accounts', { size: 1000 })
  return new Set(accounts.filter(select).map((account) => present(account.code, 'account code')))
}

async function bankLinesOf(mz: MizanApi, statementId: string): Promise<BankLine[]> {
  return (await listAll<BankLine>(mz, '/api/bank-lines', { statementId, limit: 200 }, 100)).filter((line) => line.statementId === statementId)
}

/**
 * A delivered forward COD shipment of the seed, picked up after cut-over, whose cash-at-courier item is still open:
 * `GET /api/shipments?kind=FORWARD&status=DELIVERED&referenceOnly=false&from=<cut-over>`, then its item from
 * `GET /api/open-items?accountKey=CASH_AT_COURIER&q=SHIPMENT:<awb>&state=OPEN`.
 */
async function seededDeliveredShipment(mz: MizanApi): Promise<{ shipment: Shipment; item: OpenItem }> {
  let looked = 0
  const query = { kind: 'FORWARD', status: 'DELIVERED', referenceOnly: false, from: SEED.cutOverDate, limit: 50 }
  for await (const shipments of listPages<Shipment>(mz, '/api/shipments', query, 5)) {
    for (const shipment of shipments) {
      if (shipment.referenceOnly || !shipment.awb) continue
      const itemKey = `SHIPMENT:${normalizeAwb(shipment.awb)}`
      const items = await listAll<OpenItem>(mz, '/api/open-items', { accountKey: 'CASH_AT_COURIER', q: itemKey, state: 'OPEN', limit: 20 }, 2)
      const item = items.find((candidate) => candidate.itemKey === itemKey && (candidate.balanceMinor ?? 0) > 0)
      if (item) return { shipment, item }
      looked += 1
      if (looked >= 25) throw new Error('None of the first 25 delivered forward shipments after cut-over has an open cash-at-courier item')
    }
  }
  throw new Error('No delivered forward COD shipment after cut-over')
}

/**
 * What the ledger booked to cash at courier for one event type in a period: debits minus credits on the
 * CASH_AT_COURIER accounts of the posted journals of those events.
 */
async function cashAtCourierNet(
  mz: MizanApi,
  eventType: string,
  period: { start: string; end: string },
  cashAccounts: ReadonlySet<string>,
): Promise<{ events: number; netMinor: number }> {
  const events = (await listAll<BusinessEvent>(mz, '/api/business-events', { eventType, status: 'POSTED', limit: 200 }, 200)).filter(
    (event) =>
      event.eventType === eventType && event.status === 'POSTED' && !!event.journalId &&
      !!event.documentDate && event.documentDate >= period.start && event.documentDate <= period.end,
  )
  const amounts: number[] = []
  for (const event of events) {
    const journal = await mz.get<Journal>(`/api/journals/${event.journalId}`)
    for (const line of journal.lines ?? []) {
      if (cashAccounts.has(line.accountCode ?? '')) amounts.push((line.debitMinor ?? 0) - (line.creditMinor ?? 0))
    }
  }
  return { events: events.length, netMinor: sumMinor(amounts) }
}

/** The AWB of a diff entry (the line after the change, or before it for a removal). */
function awbOfChange(change: LineChange): string {
  return normalizeAwb(change.after?.awb ?? change.before?.awb)
}

// ---------------------------------------------------------------------------------------------------------------

test('R1: COD order to cash', { tag: ['@tour', '@r1'] }, async ({ page }) => {
  // Fifteen steps with background jobs between them; each wait has its own, shorter limit.
  test.setTimeout(25 * 60_000)
  const mz = api(page)

  let seedTenantId!: string
  let seedCockpit!: Cockpit
  let analyst!: Me
  let financeManager!: Me
  let swiftOctober!: Statement
  let pcbStatement!: Statement
  let gapBeforeMatching!: number
  let leftover!: BankLine
  let claim!: Claim
  let recoveredOnClaimMinor!: number

  await test.step(STEPS[0], async () => {
    await page.goto(ROUTES.landing)
    await assertAiOff(page)

    const me = await openDemo(page, 'accountant')
    expect(me.tenant?.asOfDate, 'business date of a fresh sandbox').toBe(SEED.businessDate)
    expect((me.entities ?? []).map((entity) => entity.code)).toContain(SEED.entity.code)
    const badge = page.getByTestId(S.shell.tenantBadge)
    await expect(badge).toContainText('Simulated data')
    await expect(badge).toHaveAttribute(S.attr.kind, 'SANDBOX')
    await expect(page.getByTestId(S.shell.businessDate)).toHaveAttribute(S.attr.date, SEED.businessDate)
    await expectNoAiControls(page)

    seedTenantId = present(me.tenant?.id, 'tenant.id')
    seedCockpit = await mz.get<Cockpit>('/api/cockpit')
  })

  await test.step(STEPS[1], async () => {
    await page.goto(ROUTES.goLive)
    const seeded = await mz.get<GoLive>('/api/go-live')
    expect(seeded.state, 'go-live state of the seed').toBe('IMPORTED')
    await expectState(page.getByTestId(S.golive.state), 'IMPORTED')

    const run = await responseOf<TieOutRun>(page, 'POST', '/api/go-live/tie-outs', () => page.getByTestId(S.golive.runTieOuts).click())
    expect(run.data.state, 'go-live after the tie-outs').toBe('TIED_OUT')
    expect(run.data.report?.passed, 'tie-out report').toBe(true)
    const checks = run.data.report?.checks ?? []
    expect(checks.length, 'tie-outs per control and money account').toBeGreaterThan(0)
    for (const [index, check] of checks.entries()) {
      const key = tieOutKey(check, index)
      expect(check.passed, `tie-out ${key}: ${check.message ?? ''}`).toBe(true)
      if (typeof check.differenceMinor === 'number') expect(check.differenceMinor, `tie-out ${key} difference`).toBe(0)
      await expectState(page.getByTestId(S.golive.tieOut(key)), 'PASSED')
    }
    await expectState(page.getByTestId(S.golive.state), 'TIED_OUT')

    const submitted = await responseOf<GoLiveSubmission>(page, 'POST', '/api/go-live/submit', () => page.getByTestId(S.golive.submit).click())
    const requestId = present(submitted.data.approvalRequestId, 'approvalRequestId of the go-live submission')
    const request = await pendingApproval(mz, 'GO_LIVE', present(seeded.entityId, 'go-live entityId'))
    expect(request.id, 'the GO_LIVE request the submission opened').toBe(requestId)

    financeManager = await switchPersona(page, 'finance_manager')
    await page.goto(ROUTES.approvals)
    await expect(page.getByTestId(S.approvals.row(requestId))).toBeVisible()
    await axeCheck(page, 'approvals')
    const decided = await responseOf<ApprovalRequest>(page, 'POST', `/api/approval-requests/${requestId}/decisions`, () =>
      page.getByTestId(S.approvals.approve(requestId)).click(),
    )
    expect(decided.data.state, 'the go-live approval').toBe('APPROVED')

    const posted = await eventually(() => mz.get<GoLive>('/api/go-live'), (goLive) => goLive.state === 'POSTED', { message: 'the go-live to post' })
    const entityId = present(posted.entityId, 'go-live entityId')
    const opening = await postedEvent(mz, `GoLiveApproved:${entityId}`)
    expect(posted.openingJournalId, 'the go-live names its opening journal').toBe(opening.journalId)
    const openingJournal = await mz.get<Journal>(`/api/journals/${opening.journalId}`)
    expect(openingJournal.periodId, 'the opening journal posts into the opening period').toBe(posted.openingPeriod?.id)
    expect(posted.openingPeriod?.kind).toBe('OPENING')
    expect(posted.openingPeriod?.status, 'the opening period closes with the posting').toBe('CLOSED')
    await page.goto(ROUTES.goLive)
    await expectState(page.getByTestId(S.golive.state), 'POSTED')
    await shot(page, 'go-live')
  })

  await test.step(STEPS[2], async () => {
    analyst = await switchPersona(page, 'analyst')
    await page.goto(ROUTES.cockpit)
    const cockpit = await mz.get<Cockpit>('/api/cockpit')
    const cashAtCouriers = tileMinor(cockpit, TILE.cashAtCouriers)
    const gap = tileMinor(cockpit, TILE.unexplainedGap)
    expect(cashAtCouriers, 'cockpit cash at couriers = aging report total').toBe(await reportCashAtCouriersMinor(mz))
    expect(gap, 'cockpit unexplained COD gap = waterfall unexplained band').toBe(await reportUnexplainedGapMinor(mz))
    await expectMoney(page.getByTestId(S.cockpit.tile(TILE.cashAtCouriers)), cashAtCouriers)
    await expectMoney(page.getByTestId(S.cockpit.tile(TILE.unexplainedGap)), gap)
    await axeCheck(page, 'cockpit')
    await shot(page, 'cockpit')
    await shot(page, 'waterfall', 'cockpit-waterfall')
  })

  await test.step(STEPS[3], async () => {
    const { shipment, item } = await seededDeliveredShipment(mz)
    const shipmentId = present(shipment.id, 'shipment id')
    const itemKey = present(item.itemKey, 'open item key')
    const delivered = await postedEvent(mz, `OrderDelivered:${shipmentId}`)
    const journey = await mz.get<MoneyJourney>(`/api/shipments/${shipmentId}/money-journey`)
    expect((journey.journals ?? []).map((journal) => journal.id), 'money journey includes the delivery journal').toContain(delivered.journalId)
    const openItem = (journey.openItems ?? []).find((candidate) => candidate.itemKey === itemKey)
    expect(openItem?.balanceMinor, `open cash-at-courier item ${itemKey}`).toBe(item.balanceMinor)

    await page.goto(ROUTES.order(present(shipment.orderId, 'shipment orderId')))
    const panel = page.getByTestId(S.order.moneyJourney)
    await expect(panel.getByTestId(S.order.journal(delivered.journalId))).toBeVisible()
    await expectMoney(panel.getByTestId(S.order.openItem(itemKey)), present(item.balanceMinor, 'open item balance'))
    await shot(page, 'money-journey')

    const cashAccounts = await accountCodes(mz, (account) => account.systemKey === 'CASH_AT_COURIER')
    const exchanges = await cashAtCourierNet(mz, 'ExchangeDelivered', NOVEMBER, cashAccounts)
    const returnPickups = await cashAtCourierNet(mz, 'ReturnPickupRefundPaidByCourier', NOVEMBER, cashAccounts)
    expect(exchanges.events, 'exchanges delivered in November').toBeGreaterThan(0)
    expect(returnPickups.events, 'return pickups refunded in November').toBeGreaterThan(0)
    expect(returnPickups.netMinor, 'a return-pickup refund paid by the courier reduces cash at courier').toBeLessThan(0)

    const waterfall = await mz.get<WaterfallReport>('/api/reports/waterfall', { query: { period: NOVEMBER.code } })
    expect(sumMinor(present(waterfall.bands, 'waterfall bands').map((band) => present(band.amountMinor, 'band amountMinor'))), 'waterfall bands sum to the total').toBe(waterfall.totalMinor)
    expect(bandMinor(waterfall, BAND.exchanges), 'exchange band = ledger net').toBe(exchanges.netMinor)
    expect(bandMinor(waterfall, BAND.returnPickups), 'return-pickup band = ledger net').toBe(returnPickups.netMinor)

    await page.goto(ROUTES.reports)
    const figure = page.getByTestId(S.reports.waterfall).locator(S.kit.waterfall)
    await expect(figure).toHaveAttribute(S.attr.balanced, 'true')
    await expect(figure.locator(S.kit.waterfallBar(BAND.exchanges))).toBeVisible()
    await expect(figure.locator(S.kit.waterfallBar(BAND.returnPickups))).toBeVisible()
  })

  await test.step(STEPS[4], async () => {
    const upload = await uploadThroughImports(page, mz, SAMPLE_FILES.swiftOctober, [201])
    expect(upload.duplicateOf, 'a first upload is not a duplicate').toBeUndefined()
    const detail = await waitForImportFile(mz, upload.fileId, ['PUBLISHED'])
    const file = present(detail.file, 'import file')
    expect(file.templateId, 'the stored Swift template is auto-selected').toBeTruthy()
    expect(detail.template?.id ?? file.templateId).toBe(file.templateId)
    const oracle = present(detail.oracle, 'oracle report')
    expect(oracle.method, 'oracle of a remittance with declared totals').toBe('SUMMARY_TOTALS')
    expect((oracle.totals ?? []).length, 'declared totals checked').toBeGreaterThan(0)
    expect((oracle.totals ?? []).filter((total) => !total.matches), 'summary totals that do not match').toEqual([])
    await expect(page.getByTestId(S.imports.oracle(upload.fileId))).toContainText(present(oracle.badge, 'oracle badge'))

    swiftOctober = await statementOfFile(mz, detail)
    expect(swiftOctober.statementKey).toBe(STATEMENT_KEYS.swiftOctober)
    const swiftId = present(swiftOctober.id, 'statement id')
    swiftOctober = await waitForStatement(mz, swiftId, STATEMENT_POSTED)
    await postedEvent(mz, `RemittanceVerified:${swiftId}`)

    expect(await exceptionsOfStatement(mz, swiftOctober, 'UNKNOWN_SHIPMENT'), 'UNKNOWN_SHIPMENT exceptions').toEqual([])
    const lines = await settlementLines(mz, swiftId)
    const parcels = lines.filter((line) => line.role === 'PARCEL')
    expect(parcels.length).toBeGreaterThan(0)
    expect(parcels.filter((line) => !line.shipmentId).map((line) => line.awb), 'parcel lines without a known shipment').toEqual([])

    // Pre-go-live AWBs clear: none of the statement's AWBs keeps an open cash-at-courier item.
    const statementAwbs = new Set(parcels.map((line) => normalizeAwb(line.awb)))
    const stillOpen = (
      await listAll<OpenItem>(mz, '/api/open-items', { accountKey: 'CASH_AT_COURIER', keyPrefix: 'SHIPMENT', state: 'OPEN', limit: 200 }, 200)
    ).filter((item) => (item.balanceMinor ?? 0) !== 0 && statementAwbs.has(awbOfKey(item.itemKey) ?? ''))
    expect(stillOpen.map((item) => item.itemKey), 'cash-at-courier items left open by the statement').toEqual([])

    const again = await uploadThroughImports(page, mz, SAMPLE_FILES.swiftOctober, [200])
    expect(again.duplicateOf, 'a re-upload answers with the existing file').toBe(upload.fileId)
    await expect(page.getByTestId(S.imports.duplicateNotice)).toContainText(/already imported/i)
    const sameBytes = (await listAll<ImportFile>(mz, '/api/import-files', { size: 200 })).filter(
      (candidate) => candidate.sha256Hex === file.sha256Hex,
    )
    expect(sameBytes.map((candidate) => candidate.id), 'one import file per content hash').toEqual([upload.fileId])
  })

  await test.step(STEPS[5], async () => {
    const upload = await uploadThroughImports(page, mz, SAMPLE_FILES.nileHardLayout, [201])
    const fileId = upload.fileId
    const unmapped = await waitForImportFile(mz, fileId, ['NEEDS_MAPPING'])
    expect(unmapped.file?.templateId ?? null, 'no stored template fits the new layout').toBeNull()
    await expectState(page.getByTestId(S.imports.state(fileId)), 'NEEDS_MAPPING')
    await expect(page.getByTestId(S.imports.state(fileId)), 'the baseline failure shows in red').toHaveAttribute('data-tone', 'negative')

    await page.getByTestId(S.imports.openMapper(fileId)).click()
    await expect(page).toHaveURL(routePattern(ROUTES.mapper(fileId)))
    const grid = page.getByTestId(S.mapper.grid)
    await expect(grid).toBeVisible()
    await expectNoAiControls(page)
    await axeCheck(page, 'mapper')

    const mapping = await mapNileHardLayout(page, fileId)
    const preview = present(mapping.preview, 'mapping preview')
    const template = present(mapping.template, 'draft template')
    expect(template.state, 'the mapper saves a DRAFT').toBe('DRAFT')
    expect(preview.oracle?.method, 'oracle of the new layout').toBe('SUMMARY_TOTALS')
    expect((preview.oracle?.totals ?? []).filter((total) => !total.matches), 'summary totals that do not match').toEqual([])
    expect(preview.outcome, `oracle: ${preview.oracle?.badge ?? ''}`).toBe('VERIFIED')
    // The mapper's verdict chip (intake TESTIDS.md): PASSED when the API's outcome is VERIFIED.
    await expectState(page.getByTestId(S.mapper.oracle), 'PASSED')
    await shot(page, 'template-mapper')

    const activated = await responseOf<ImportTemplate>(page, 'POST', `/api/templates/${template.id}/activate`, () =>
      page.getByTestId(S.mapper.activate).click(),
    )
    expect(activated.data.state).toBe('ACTIVE')

    // Activation resumes the waiting file (intake.md 8.10): TEMPLATE_FOUND, then the pipeline publishes it.
    const parsed = await waitForImportFile(mz, fileId, ['PUBLISHED'], 'NEEDS_MAPPING')
    expect(parsed.file?.templateId).toBe(template.id)
    const nile = await statementOfFile(mz, parsed)
    expect(nile.statementKey).toBe(STATEMENT_KEYS.nileHard)
    const nileId = present(nile.id, 'statement id')
    await waitForStatement(mz, nileId, STATEMENT_POSTED)
    await postedEvent(mz, `RemittanceVerified:${nileId}`)

    // Exactly the planted cases: one short collection and two fee overcharges, nothing for the legitimate variants.
    const exceptions = await eventually(() => exceptionsOfStatement(mz, nile), (list) => list.length >= 3, {
      message: 'the detectors to raise the planted exceptions on the Nile statement',
    })
    expect(countBy(exceptions, (item) => item.type ?? '')).toEqual({ SHORT_COLLECTION: 1, FEE_OVERCHARGE: 2 })
    expect(normalizeAwb(exceptions.find((item) => item.type === 'SHORT_COLLECTION')?.awb)).toBe(NILE_PLANTED.shortCollection)
    expect(
      exceptions.filter((item) => item.type === 'FEE_OVERCHARGE').map((item) => normalizeAwb(item.awb)).sort(),
      'the two planted overcharges',
    ).toEqual(NILE_PLANTED.overcharges.map((overcharge) => overcharge.awb).sort())

    const lines = await settlementLines(mz, nileId)
    await page.goto(ROUTES.statement(nileId))
    for (const planted of NILE_PLANTED.overcharges) {
      const line = lines.find((candidate) => normalizeAwb(candidate.awb) === planted.awb)
      expect(line, `settlement line of ${planted.awb}`).toBeDefined()
      expect(line?.exceptionTypes ?? [], `exceptions on ${planted.awb}`).toContain('FEE_OVERCHARGE')
      const fee = present(line?.fees?.[planted.feeType], `${planted.feeType} fee of ${planted.awb}`)
      const expected = present(fee.expectedMinor, `expected ${planted.feeType} fee of ${planted.awb}`)
      const charged = present(fee.chargedMinor, `charged ${planted.feeType} fee of ${planted.awb}`)
      expect(charged, `${planted.awb} charged more than the contract`).toBeGreaterThan(expected)
      await expectMoney(page.getByTestId(S.statement.feeExpected(planted.awb, planted.feeType)), expected)
      await expectMoney(page.getByTestId(S.statement.feeCharged(planted.awb, planted.feeType)), charged)
    }
  })

  await test.step(STEPS[6], async () => {
    const upload = await uploadThroughImports(page, mz, SAMPLE_FILES.swiftOctoberRev2, [201])
    const detail = await waitForImportFile(mz, upload.fileId, ['PUBLISHED'])
    const revision = await statementOfFile(mz, detail)
    const revisionId = present(revision.id, 'statement id')
    expect(revision.statementKey, 'same business key as the October statement').toBe(STATEMENT_KEYS.swiftOctober)
    expect(revision.revision).toBe(2)
    expect(revision.supersedesStatementId).toBe(swiftOctober.id)
    await waitForStatement(mz, present(swiftOctober.id, 'statement id'), ['SUPERSEDED'])

    const { first: diff, items: changes } = await listNested<StatementDiff, LineChange>(
      mz,
      `/api/statements/${revisionId}/diff`,
      (body) => body.changes,
      { limit: 500 },
    )
    expect(diff.previous?.id, 'the diff compares with revision 1').toBe(swiftOctober.id)
    expect({ added: diff.summary?.added, removed: diff.summary?.removed, changed: diff.summary?.changed }).toEqual({
      added: SWIFT_REV2.added,
      removed: SWIFT_REV2.removed,
      changed: SWIFT_REV2.changed.length,
    })
    const changedAwbs = changes.map(awbOfChange)
    expect(changes.filter((change) => change.change === 'CHANGED').map(awbOfChange).sort(), 'changed AWBs').toEqual(
      [...SWIFT_REV2.changed].sort(),
    )

    await page.goto(ROUTES.statement(revisionId))
    const diffView = page.getByTestId(S.statement.diff)
    await expect(diffView).toBeVisible()
    for (const awb of changedAwbs) await expect(diffView.getByTestId(S.statement.diffRow(awb))).toBeVisible()
    await expect(diffView.locator(S.statement.diffRows)).toHaveCount(changedAwbs.length)

    // Only the difference posts: a StatementRevised journal touching only the diff's AWBs, no second full remittance.
    const revised = await postedEvent(mz, `StatementRevised:${revisionId}`)
    const fullRepost = await findFirst<BusinessEvent>(
      mz,
      '/api/business-events',
      (event) => event.eventKey === `RemittanceVerified:${revisionId}`,
      { q: `RemittanceVerified:${revisionId}`, limit: 200 },
    )
    expect(fullRepost, 'a revision does not post the whole statement again').toBeUndefined()
    const journal = await mz.get<Journal>(`/api/journals/${revised.journalId}`)
    const postedAwbs = (journal.lines ?? []).map((line) => awbOfKey(line.openItemKey)).filter((awb): awb is string => !!awb)
    const diffAwbs = new Set(changedAwbs)
    expect(postedAwbs.length, 'the revision journal moves the changed AWBs').toBeGreaterThan(0)
    expect(postedAwbs.filter((awb) => !diffAwbs.has(awb)), 'AWBs posted outside the diff').toEqual([])
  })

  await test.step(STEPS[7], async () => {
    gapBeforeMatching = tileMinor(await mz.get<Cockpit>('/api/cockpit'), TILE.unexplainedGap)
    await page.goto(ROUTES.imports)
    const stream = await openSse(page, [SSE.ingestion.topic, SSE.matching.topic])
    let detail: ImportFileDetail
    try {
      const upload = await uploadThroughImports(page, mz, SAMPLE_FILES.pcbNovember, [201])
      detail = await waitForImportFile(mz, upload.fileId, ['PUBLISHED'])
      await stream.waitFor((event) => event.event === SSE.ingestion.file && sseData(event).fileId === upload.fileId, {
        description: `ingestion progress for ${detail.file?.fileName}`,
      })
      // Auto-match runs after banking processes the statement; its progress streams until `done`.
      const done = await stream.waitFor(
        (event) => event.event === SSE.matching.autoMatchProgress && (sseData(event) as Partial<AutoMatchProgress>).done === true,
        { description: 'auto-match progress to finish on the matching topic', timeout: JOB_TIMEOUT_MS },
      )
      expect(stream.events.filter((event) => event.event === SSE.matching.autoMatchProgress).length).toBeGreaterThan(0)
      expect((sseData(done) as Partial<AutoMatchProgress>).remaining ?? 0, 'auto-match left nothing to process').toBe(0)
    } finally {
      await stream.close()
    }

    pcbStatement = await statementOfFile(mz, detail)
    const statementId = present(pcbStatement.id, 'statement id')
    const lines = await bankLinesOf(mz, statementId)
    expect(lines.length).toBeGreaterThan(0)

    const groupIds = [...new Set(lines.map((line) => line.matchGroup?.id).filter((id): id is string => !!id))]
    const groups = await Promise.all(groupIds.map((id) => mz.get<MatchGroup>(`/api/match-groups/${id}`)))
    const subsetSum = groups.filter((group) => group.strategy === 'SUBSET_SUM' && group.state !== 'REJECTED' && group.state !== 'REVERSED')
    expect(subsetSum, 'one subset-sum match').toHaveLength(1)
    const subset = subsetSum[0]
    expect(subset.bankLines ?? [], 'one credit').toHaveLength(1)
    expect(subset.allocations ?? [], 'three remittances').toHaveLength(3)
    expect((subset.allocations ?? []).every((allocation) => (allocation.openItemKey ?? '').startsWith('REMIT:')), 'remittance items').toBe(true)
    const ambiguous = groups.filter((group) => group.ambiguous && group.state === 'PROPOSED')
    expect(ambiguous, 'one ambiguous case waiting in review').toHaveLength(1)
    const unmatchedCredits = lines.filter((line) => line.state === 'UNMATCHED' && (line.amountMinor ?? 0) > 0)
    expect(unmatchedCredits.length, 'a leftover credit for step 9').toBeGreaterThan(0)
    leftover = unmatchedCredits[0]

    await page.goto(ROUTES.workbench)
    await axeCheck(page, 'workbench')
    const subsetBankLine = present(subset.bankLines?.[0]?.bankLineId, 'bank line of the subset-sum match')
    await page.getByTestId(S.workbench.line(subsetBankLine)).click()
    await expect(page.getByTestId(S.kit.connectorSvg).locator(S.kit.connection), 'connector lines to the remittances').toHaveCount(3)
    await shot(page, 'matching-workbench')
    await expect(page.getByTestId(S.workbench.ambiguous(present(ambiguous[0].id, 'match group id')))).toBeVisible()
  })

  await test.step(STEPS[8], async () => {
    const leftoverId = present(leftover.id, 'bank line id')
    await page.getByTestId(S.workbench.line(leftoverId)).click()
    const candidates = await mz.get<MatchCandidates>(`/api/bank-lines/${leftoverId}/candidates`)
    const candidate = (candidates.candidates ?? []).find((option) => option.amountDeltaMinor === 0)
    expect(candidate, 'a candidate for the leftover credit with the same amount').toBeDefined()
    await page.getByTestId(S.workbench.candidate(present(candidate?.openItemKey, 'candidate openItemKey'))).click()
    const proposed = await responseOf<MatchGroup>(page, 'POST', '/api/match-groups', () => page.getByTestId(S.workbench.propose).click(), {
      expectStatus: 201,
    })
    const group = proposed.data
    const groupId = present(group.id, 'match group id')
    expect(group.state).toBe('PROPOSED')
    expect(group.actorKind).toBe('HUMAN')
    expect(group.proposedBy).toBe(analyst.user?.id)
    await expect(page.getByTestId(S.workbench.approve), 'the proposer cannot approve').toBeDisabled()

    // Segregation of duties holds at the API too (platform.md 11, banking.md 11; r1-build-notes: 409 for both).
    const approval = await pendingApproval(mz, 'MATCH', groupId)
    const approvalId = present(approval.id, 'approval request id')
    if (group.approvalRequestId) expect(group.approvalRequestId).toBe(approvalId)
    expect(approval.makerId, 'the proposer is the maker').toBe(analyst.user?.id)
    expect(approval.decidableByMe, 'the maker may not decide').toBe(false)
    const decisions = `/api/approval-requests/${approvalId}/decisions`
    const noIfMatch = await problemOf(await mz.raw('POST', decisions, { body: { decision: 'APPROVE' } }))
    expect([noIfMatch.status, noIfMatch.problem.code], 'a decision without If-Match').toEqual([428, 'if_match_required'])
    const selfApproval = await problemOf(await mz.raw('POST', decisions, { body: { decision: 'APPROVE' }, ifMatch: present(approval.version, 'version') }))
    // platform.md 8: MZ004, code segregation_of_duties with rule maker_cannot_decide.
    expect([selfApproval.status, selfApproval.problem.code, selfApproval.problem.rule], 'a self-approval').toEqual([
      409,
      'segregation_of_duties',
      'maker_cannot_decide',
    ])
    const selfClaim = await problemOf(await mz.raw('POST', `/api/match-groups/${groupId}/claim`, { ifMatch: present(group.version, 'version') }))
    expect([selfClaim.status, selfClaim.problem.code], 'the proposer claiming their own match').toEqual([409, 'segregation_of_duties'])

    financeManager = await switchPersona(page, 'finance_manager')
    await page.goto(ROUTES.workbench)
    const claimed = await responseOf<MatchGroup>(page, 'POST', '/api/match-groups/claim-next', () =>
      page.getByTestId(S.workbench.claimNext).click(),
    )
    expect(claimed.data.id, 'the queue hands the manual match to the finance manager').toBe(groupId)
    expect(claimed.data.claimedBy).toBe(financeManager.user?.id)

    const current = await mz.getVersioned<ApprovalRequest>(`/api/approval-requests/${approvalId}`)
    const version = present(current.data.version, 'approval version')
    const stale = await problemOf(await mz.raw('POST', decisions, { body: { decision: 'APPROVE' }, ifMatch: version + 1 }))
    expect([stale.status, stale.problem.code], 'a decision on a stale version').toEqual([412, 'stale_version'])
    expect(Number(stale.problem.currentVersion), 'the 412 names the current version').toBe(version)

    await responseOf(page, 'POST', decisions, () => page.keyboard.press(S.keys.approve))

    const approved = await eventually(
      () => mz.get<MatchGroup>(`/api/match-groups/${groupId}`),
      (candidateGroup) => candidateGroup.state === 'APPROVED',
      { message: 'the manual match to be approved' },
    )
    expect(approved.approvedBy).toBe(financeManager.user?.id)
    await postedEvent(mz, `BankLineMatched:${groupId}`)
    await expect(page.getByTestId(S.workbench.clearingJournal)).toBeVisible()
  })

  await test.step(STEPS[9], async () => {
    analyst = await switchPersona(page, 'analyst')
    const swift = await providerByCode(mz, SEED.providers.swift)
    const swiftId = present(swift.id, 'provider id')
    const notRemitted = await eventually(
      async () =>
        (await listAll<ExceptionItem>(mz, '/api/exceptions', { type: 'DELIVERED_NOT_REMITTED', state: 'OPEN', providerPartyId: swiftId, limit: 200 }))
          .filter((item) => item.type === 'DELIVERED_NOT_REMITTED' && item.state === 'OPEN' && item.providerPartyId === swiftId),
      (list) => list.length >= 3,
      { message: "Swift's three delivered-not-remitted exceptions" },
    )
    expect(notRemitted).toHaveLength(3)

    await page.goto(ROUTES.exceptions)
    for (const item of notRemitted) await page.getByTestId(S.exceptions.select(present(item.id, 'exception id'))).check()
    const created = await responseOf<Claim>(page, 'POST', '/api/claims', () => page.getByTestId(S.exceptions.createClaim).click())
    claim = created.data
    const claimId = present(claim.id, 'claim id')
    expect(claim.state).toBe('DRAFT')
    await expect(page).toHaveURL(routePattern(ROUTES.claim(claimId)))

    // Swift's liability rule for delivered-not-remitted parcels (settlement v_contract_terms; DEFAULT otherwise).
    const contract = await mz.get<ProviderContract>(`/api/providers/${swiftId}/contract`)
    const liability = contract.terms?.liability?.DELIVERED_NOT_REMITTED ?? contract.terms?.liability?.DEFAULT
    expect(liability?.rule, 'Swift caps delivered-not-remitted claims at the declared value').toBe('DECLARED_VALUE_CAPPED')
    const cap = present(liability?.capMinor, 'liability cap')
    const lines: ClaimLine[] = (await mz.get<Claim>(`/api/claims/${claimId}`)).lines ?? []
    expect(lines).toHaveLength(3)
    for (const line of lines) {
      const exposure = present(line.exposureMinor, `exposure of ${line.awb}`)
      expect(line.liabilityCapMinor, `cap on ${line.awb}`).toBe(cap)
      expect(line.claimedMinor, `claimable of ${line.awb}`).toBe(Math.min(exposure, cap))
      expect(line.capped, `capped flag of ${line.awb}`).toBe(exposure > cap)
      await expectMoney(page.getByTestId(S.claim.claimable(present(line.exceptionId, 'exceptionId'))), present(line.claimedMinor, 'claimedMinor'))
    }
    expect(lines.filter((line) => line.capped).length, 'a parcel above the cap').toBeGreaterThan(0)

    await shot(page, 'claim')
    const evidence = await clickAndFollow(page, page.getByTestId(S.claim.evidencePack))
    await expect(evidence.getByTestId(S.evidence.page)).toBeVisible()
    await shot(evidence, 'evidence-pack')
    const printed = evidence.locator(S.kit.printRoot)
    await expect(printed).toHaveAttribute(S.attr.printLang, 'bilingual')
    await expect(printed.locator('[lang="ar"]').first()).toBeVisible()
    await expect(printed.locator('[lang="en"]').first()).toBeVisible()
    if (evidence !== page) await evidence.close()
    else await page.goto(ROUTES.claim(claimId))

    const [download] = await Promise.all([page.waitForEvent('download'), page.getByTestId(S.claim.downloadCsv).click()])
    expect(csvCellsSafe(await readDownload(download)), 'evidence CSV cells a spreadsheet would run').toEqual([])
    expect(csvCellsSafe((await mz.download(`/api/claims/${claimId}/evidence.csv`)).text()), 'evidence.csv from the API').toEqual([])

    await responseOf(page, 'POST', `/api/claims/${claimId}/submit`, () => page.getByTestId(S.claim.submit).click())
    await expectState(page.getByTestId(S.claim.state), 'SUBMITTED')
    const submitted = await mz.get<Claim>(`/api/claims/${claimId}`)
    expect(submitted.state).toBe('SUBMITTED')
    const email = await eventuallyFind(
      () => listAll<OutboxEmail>(mz, '/api/outbox', { size: 200 }),
      (message) => message.subjectType === 'claim' && message.subjectId === claimId,
      { message: `the claim e-mail for ${submitted.number} in the simulated outbox` },
    )
    expect(
      (email.attachments ?? []).some((attachment) => (attachment.fileName ?? '').toLowerCase().endsWith('.csv')),
      'evidence CSV attached',
    ).toBe(true)

    await page.getByTestId(S.claim.acknowledge).click()
    await page.getByTestId(S.claim.acknowledgeReference).fill(SWIFT_CLAIM.ticket)
    await responseOf(page, 'POST', `/api/claims/${claimId}/acknowledge`, () => page.getByTestId(S.claim.acknowledgeConfirm).click())
    const acknowledged = await mz.get<Claim>(`/api/claims/${claimId}`)
    expect(acknowledged.state).toBe('ACKNOWLEDGED')
    expect(acknowledged.providerReference).toBe(SWIFT_CLAIM.ticket)
    expect(acknowledged.acknowledgedOn).toBe(SEED.businessDate)
    await expectState(page.getByTestId(S.claim.state), 'ACKNOWLEDGED')
    claim = acknowledged
  })

  await test.step(STEPS[10], async () => {
    const claimId = present(claim.id, 'claim id')
    const recoveredBefore = tileMinor(await mz.get<Cockpit>('/api/cockpit'), TILE.recoveredThisMonth)
    const upload = await uploadThroughImports(page, mz, SAMPLE_FILES.swiftClaimResponse, [201])
    await waitForImportFile(mz, upload.fileId, ['PUBLISHED'])

    const responded = await eventually(() => mz.get<Claim>(`/api/claims/${claimId}`), (current) => current.state === 'RESPONDED', {
      message: 'the claim to record the courier response',
    })
    const lines = responded.lines ?? []
    expect(countBy(lines, (line) => line.decision ?? 'NONE')).toEqual({ ACCEPTED: SWIFT_CLAIM.accepted, REJECTED: SWIFT_CLAIM.rejected })
    const rejected = present(lines.find((line) => line.decision === 'REJECTED'), 'the rejected line')
    const rejectedId = present(rejected.exceptionId, 'exceptionId')
    expect(rejected.reasonCode).toBe(SWIFT_CLAIM.rejectedReason)
    const acceptedTotal = sumMinor(lines.filter((line) => line.decision === 'ACCEPTED').map((line) => line.acceptedMinor ?? 0))
    expect(acceptedTotal).toBeGreaterThan(0)
    expect(responded.acceptedMinor).toBe(acceptedTotal)

    await page.goto(ROUTES.claim(claimId))
    await expectState(page.getByTestId(S.claim.decision(rejectedId)), 'REJECTED')
    await page.getByTestId(S.claim.recordRecovery).click()
    await choose(page, S.claim.recoveryKind, { value: 'CREDIT_NOTE', label: /credit note/i })
    await page.getByTestId(S.claim.recoveryNumber).fill(CREDIT_NOTE_NUMBER)
    await page.getByTestId(S.claim.recoveryNet).fill(formatInputAmount(acceptedTotal))
    // The OpenAPI document answers the claim (200 ClaimDto); disputes.md 10.9 says 201 RecoveryDto: read it back below.
    await responseOf(page, 'POST', `/api/claims/${claimId}/recoveries`, () => page.getByTestId(S.claim.recoverySubmit).click(), {
      expectStatus: [200, 201],
    })

    const settled = await eventually(() => mz.get<Claim>(`/api/claims/${claimId}`), (current) => current.state === 'SETTLED', {
      message: 'the credit note to allocate and settle the claim',
    })
    const recovery = present(
      (settled.recoveries ?? []).find((candidate) => candidate.documentNumber === CREDIT_NOTE_NUMBER),
      `recovery ${CREDIT_NOTE_NUMBER}`,
    )
    expect(recovery.kind).toBe('CREDIT_NOTE')
    expect(recovery.amountMinor).toBe(acceptedTotal)
    expect(recovery.state, 'a credit note allocates without approval').toBe('ALLOCATED')
    expect(recovery.allocatedMinor, 'the credit note allocates in full').toBe(acceptedTotal)
    expect(settled.recoveredMinor).toBe(acceptedTotal)
    await postedEvent(mz, `ClaimRecovered:${present(recovery.id, 'recovery id')}`)

    financeManager = await switchPersona(page, 'finance_manager')
    await page.goto(ROUTES.claim(claimId))
    await responseOf(page, 'POST', `/api/claims/${claimId}/lines/${rejectedId}/accept-rejection`, () =>
      page.getByTestId(S.claim.acceptRejection(rejectedId)).click(),
    )
    const closed = await eventually(() => mz.get<Claim>(`/api/claims/${claimId}`), (current) => current.state === 'CLOSED', {
      message: 'the claim to close',
    })
    await expectState(page.getByTestId(S.claim.state), 'CLOSED')
    recoveredOnClaimMinor = present(closed.recoveredMinor, 'recoveredMinor')

    const cockpit = await eventually(
      () => mz.get<Cockpit>('/api/cockpit'),
      (current) => tileMinor(current, TILE.recoveredThisMonth) !== recoveredBefore,
      { message: '"Recovered this month" to update' },
    )
    const recoveredAfter = tileMinor(cockpit, TILE.recoveredThisMonth)
    expect(recoveredAfter - recoveredBefore, '"Recovered this month" rises by the recovered amount').toBe(recoveredOnClaimMinor)
    await page.goto(ROUTES.cockpit)
    await expectMoney(page.getByTestId(S.cockpit.tile(TILE.recoveredThisMonth)), recoveredAfter)
  })

  await test.step(STEPS[11], async () => {
    const before = await getClock(mz)
    expect(before.asOfDate).toBe(SEED.businessDate)
    const target = addBusinessDays(SEED.businessDate, SEED.tourAdvanceBusinessDays)
    const nile = await providerByCode(mz, SEED.providers.nile)
    // Disputes 6: an OPEN exception expires when its deadline falls before the business date.
    const expiring = (
      await listAll<ExceptionItem>(mz, '/api/exceptions', { expiringWithinBusinessDays: SEED.tourAdvanceBusinessDays, state: 'OPEN', limit: 200 })
    ).filter((item) => item.state === 'OPEN' && !!item.deadlineDate && item.deadlineDate < target)
    const planted = present(
      expiring.find((item) => item.type === 'FEE_OVERCHARGE' && item.providerPartyId === nile.id),
      'the planted Nile fee overcharge inside its last 10 business days',
    )

    await switchPersona(page, 'admin')
    await page.getByTestId(S.shell.advanceClock).click()
    await expect(page.getByTestId(S.shell.advanceClockDialog)).toBeVisible()
    await page.getByTestId(S.shell.advanceClockDays).fill(String(SEED.tourAdvanceBusinessDays))
    const advanced = await responseOf<ClockView>(page, 'POST', '/api/demo/clock/advance', () =>
      page.getByTestId(S.shell.advanceClockSubmit).click(),
    )
    expect(advanced.data.asOfDate, `${before.asOfDate} plus 10 business days on the EG calendar`).toBe(target)
    await expect(page.getByTestId(S.shell.businessDate)).toHaveAttribute(S.attr.date, target)

    await switchPersona(page, 'finance_manager')
    for (const item of expiring) {
      const itemId = present(item.id, 'exception id')
      const proposed = await eventually(() => exceptionById(mz, item), (current) => current?.state === 'WRITE_OFF_REQUESTED', {
        message: `exception ${item.type} ${item.awb ?? itemId} (deadline ${item.deadlineDate}) to expire and propose a write-off`,
      })
      expect(proposed?.expiredOn, `expiry date of ${item.awb ?? itemId}`).toBeTruthy()
      const writeOff = await pendingApproval(mz, 'WRITE_OFF', itemId)
      if (proposed?.writeOffApprovalId) expect(proposed.writeOffApprovalId).toBe(writeOff.id)
    }
    await page.goto(ROUTES.exceptions)
    await expectState(page.getByTestId(S.exceptions.state(present(planted.id, 'exception id'))), 'WRITE_OFF_REQUESTED')
  })

  await test.step(STEPS[12], async () => {
    await switchPersona(page, 'accountant')
    await page.goto(ROUTES.exports)
    await choose(page, S.exports.target, { value: 'GENERIC_CSV', label: /generic/i })
    await choose(page, S.exports.period, { value: NOVEMBER.code, label: /November 2026|2026-11/ })
    // ASSUMED: POST /api/exports and GET /api/exports/{id} (SPEC 5.8) are not in the OpenAPI document yet.
    const started = await responseOf<ExportJob>(page, 'POST', '/api/exports', () => page.getByTestId(S.exports.run).click())
    const job = await eventually(
      () => mz.get<ExportJob>(`/api/exports/${started.data.id}`),
      (current) => !!current.documentId && !!current.tieOut,
      { message: 'the export and its tie-out' },
    )
    expect(job.period).toBe(NOVEMBER.code)
    expect(job.tieOut?.rows?.length, 'tie-out rows').toBeGreaterThan(0)
    expect((job.tieOut?.rows ?? []).filter((row) => row.differenceMinor !== 0), 'tie-out differences').toEqual([])
    expect(job.tieOut?.matches).toBe(true)
    await expectState(page.getByTestId(S.exports.tieOut(present(job.id, 'export id'))), 'MATCHES')

    const csv = (await mz.download(`/api/documents/${job.documentId}/content`)).text()
    // Signed amounts in a journal export are numbers, not formulas; anything else must be escaped.
    expect(csvCellsSafe(csv, { allowPlainNumbers: true }), 'export cells a spreadsheet would run').toEqual([])
    const rows = csvRecords(csv)
    expect(rows.length).toBeGreaterThan(0)
    const headers = Object.keys(rows[0])
    const accountColumn = headers.find((header) => /account/i.test(header) && /code/i.test(header)) ?? headers.find((header) => /account/i.test(header))
    expect(accountColumn, `account column in ${headers.join(', ')}`).toBeDefined()

    // Bank-side journals stay out of a Finance-ops export: the money accounts' ledger accounts and the opening clearing.
    const moneyAccounts = await listAll<MoneyAccount>(mz, '/api/money-accounts', { size: 200 })
    const ledgerIds = new Set(moneyAccounts.map((account) => account.ledgerAccountId).filter((id): id is string => !!id))
    const bankAccounts = await accountCodes(mz, (account) => ledgerIds.has(account.id ?? ''))
    const clearingAccounts = await accountCodes(mz, (account) => account.systemKey === 'OPENING_BALANCE_CLEARING')
    expect(bankAccounts.size, 'ledger accounts of the money accounts').toBe(ledgerIds.size)
    expect(clearingAccounts.size, 'the opening balance clearing account').toBe(1)
    const excluded = new Set([...bankAccounts, ...clearingAccounts])
    const leaked = rows.filter((row) => excluded.has(row[accountColumn ?? ''] ?? ''))
    expect(leaked, 'bank-side and opening-clearing lines in a Finance-ops export').toEqual([])
  })

  await test.step(STEPS[13], async () => {
    await page.goto(ROUTES.trialBalance)
    const trialBalance = await mz.get<TrialBalance>('/api/ledger/trial-balance')
    expect(trialBalance.balanced, 'trial balance balanced').toBe(true)
    expect(trialBalance.totalDebitMinor, 'trial balance debits = credits').toBe(trialBalance.totalCreditMinor)
    const totalDebit = present(trialBalance.totalDebitMinor, 'totalDebitMinor')
    expect(totalDebit).toBeGreaterThan(0)
    await expectMoney(page.getByTestId(S.trialBalance.totalDebit), totalDebit)
    await expectMoney(page.getByTestId(S.trialBalance.totalCredit), present(trialBalance.totalCreditMinor, 'totalCreditMinor'))

    const invariants = await mz.get<InvariantCheck[]>('/api/invariants')
    expect(invariants.length).toBeGreaterThan(0)
    expect(invariants.filter((check) => check.violations !== 0), 'invariant violations').toEqual([])

    const matchedMinor = sumMinor(
      (await bankLinesOf(mz, present(pcbStatement.id, 'statement id')))
        .filter((line) => line.state === 'MATCHED' || line.state === 'RECONCILED')
        .map((line) => line.amountMinor ?? 0),
    )
    const gapNow = tileMinor(await mz.get<Cockpit>('/api/cockpit'), TILE.unexplainedGap)
    expect(gapBeforeMatching - gapNow, 'gap drop = matched + recovered').toBe(expectedGapDropMinor(matchedMinor, recoveredOnClaimMinor))

    const proofResponse = await page.request.get('/proof/proof.json')
    expect(proofResponse.status(), '/proof/proof.json').toBe(200)
    const proof = (await proofResponse.json()) as ProofJson
    expect(proof.stamp.generated, 'proof.json built by scripts/proof-artifacts.sh before the web image').toBe(true)
    expect(proof.rls?.uncovered, 'relations without RLS coverage').toEqual([])

    await page.goto(ROUTES.proof)
    await expect(page.getByTestId(S.proof.page)).toBeVisible()
    for (const check of invariants) {
      await expect(page.getByTestId(S.proof.invariant(present(check.check, 'invariant check')))).toHaveAttribute(S.attr.violations, '0')
    }
    await expect(page.getByTestId(S.proof.rls)).toHaveAttribute(S.attr.uncovered, '0')
    const suites = Object.entries(proof.tests ?? {})
    expect(suites.length, 'test suites on the Proof page').toBeGreaterThan(0)
    for (const [suite, counts] of suites) {
      const shown = page.getByTestId(S.proof.tests(suite))
      await expect(shown).toBeVisible()
      if (typeof counts.passed === 'number' && typeof counts.total === 'number') {
        await expect(shown).toContainText(String(counts.passed))
        await expect(shown).toContainText(String(counts.total))
      }
    }
    await shot(page, 'proof')
  })

  await test.step(STEPS[14], async () => {
    await page.goto(ROUTES.cockpit)
    const fresh = await resetDemo(page)
    expect(fresh.tenant?.id, 'a new sandbox').not.toBe(seedTenantId)
    expect(fresh.tenant?.asOfDate).toBe(SEED.businessDate)
    await expect(page.getByTestId(S.shell.businessDate)).toHaveAttribute(S.attr.date, SEED.businessDate)
    expect((await getClock(mz)).asOfDate).toBe(SEED.businessDate)
    expect((await mz.get<GoLive>('/api/go-live')).state, 'go-live back to the seed state').toBe('IMPORTED')

    const cockpit = await mz.get<Cockpit>('/api/cockpit')
    expect(tileFigures(cockpit), 'cockpit equals the seed cockpit').toEqual(tileFigures(seedCockpit))
    await page.goto(ROUTES.cockpit)
    await expectMoney(page.getByTestId(S.cockpit.tile(TILE.cashAtCouriers)), tileMinor(seedCockpit, TILE.cashAtCouriers))
  })
})
