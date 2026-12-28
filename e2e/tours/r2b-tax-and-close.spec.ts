import { expect, test, type Page } from '@playwright/test'
import {
  closeOverlays,
  api,
  approveInInbox,
  assertAiOff,
  axeCheck,
  eventually,
  expectNoSqlText,
  expectState,
  field,
  LABEL_FILES,
  listAll,
  num,
  openDemo,
  present,
  qualifier as q,
  R2B_STEPS,
  refusal,
  responseOf,
  rows,
  rowWhere,
  SCENARIOS,
  SEED,
  seedLabels,
  str,
  shot,
  switchPersona,
  waitForPendingApproval,
  waitForPostedEvent,
  type CloseChecklist,
  type CloseTask,
  type FinancialStatement,
  type FiscalPeriod,
  type Journal,
  type Json,
  type MatchCandidates,
  type MizanApi,
  type OpenItem,
  type PeriodTransition,
  type Problem,
  type ProcedureResult,
  type TaxEvidence,
  type VatReturn,
} from '../support/index'

// PRODUCT 11 "Acceptance tour: e2e/tours/r2b-tax-and-close.spec.ts", detailed by docs/spec/r2b.md section 10. Fresh
// sandbox of the month-end scenario (business date 2026-12-07, November OPEN). Generated amounts come from
// labels-r2b.json or the API; fixed story values from r2b 9 and 10.
//
// Test ids: r2b 8's "Tour test ids" column; ids it leaves open are this lane's (LANE), for the web lanes' TESTIDS.md.
// Qualifiers follow the R1 convention (kebab case): `close-check-status-fee_vat_pending` is
// `close-check-status-fee-vat-pending`, `tieout-status-SWIFT` is `tieout-status-swift`.
const S = {
  tieout: {
    status: (providerCode: string) => `tieout-status-${q(providerCode)}`,
    confirm: (providerCode: string) => `tieout-confirm-${q(providerCode)}`,
  },
  coverage: {
    finding: (type: string, ref: string) => `coverage-finding-${q(type)}-${q(ref)}`,
    resolve: (type: string, ref: string) => `coverage-resolve-${q(type)}-${q(ref)}`,
    resolution: 'coverage-resolve-resolution', // LANE: <select> LINKED / EXPLAINED
    reason: 'coverage-resolve-reason', // LANE: <select> reason code
    note: 'coverage-resolve-note', // LANE
    submit: 'coverage-resolve-submit', // LANE
    comparison: 'coverage-comparison',
    unresolved: 'coverage-unresolved-count',
  },
  vat: {
    period: 'vat-returns-period-select',
    build: 'vat-returns-build',
    state: 'vat-return-state',
    box: (box: string) => `vat-return-box-${q(box)}`,
    boxTaxCode: (box: string, taxCode: string) => `vat-return-box-${q(box)}-${q(taxCode)}`,
    lines: 'vat-return-lines',
    lineSource: (postingId: string) => `vat-return-line-source-${postingId}`,
    review: 'vat-return-review',
    lock: 'vat-return-lock',
    file: 'vat-return-file',
    filingReference: 'vat-return-filing-reference',
    fileSubmit: 'vat-return-file-submit', // LANE
    snapshotHash: 'vat-return-snapshot-hash',
    tiesOut: 'vat-return-ties-out',
    settlementJournal: 'vat-return-settlement-journal',
    taxPayment: 'vat-return-tax-payment',
  },
  close: {
    status: 'close-period-status',
    runChecks: 'close-run-checks',
    checkStatus: (checkKey: string) => `close-check-status-${q(checkKey)}`,
    checkEvidence: (checkKey: string) => `close-check-evidence-${q(checkKey)}`,
    evidenceDrawer: 'close-evidence-drawer',
    accruals: 'close-procedure-accruals',
    fx: 'close-procedure-fx-revaluation',
    trueUp: 'close-procedure-inventory-true-up',
    softClose: 'close-soft-close',
    close: 'close-close',
    reopen: 'close-reopen',
    reopenReason: 'close-reopen-reason', // LANE: the ConfirmDialog's reason field
    confirm: 'close-confirm', // LANE: the ConfirmDialog's confirm button
    balancesRecomputed: 'close-balances-recomputed',
    latePostings: 'close-late-postings',
    latePosting: (journalId: string) => `close-late-posting-${journalId}`,
  },
  workbench: {
    line: (bankLineId: string) => `workbench-line-${bankLineId}`,
    candidate: (openItemKey: string) => `workbench-candidate-${q(openItemKey)}`,
    propose: 'workbench-propose',
    claimNext: 'workbench-claim-next',
    approve: 'workbench-approve',
  },
  integrations: { replay: (inboxId: string) => `integrations-replay-${inboxId}` },
  journals: {
    new: 'journals-new',
    date: 'journal-form-date',
    description: 'journal-form-description',
    account: (n: number) => `journal-form-line-${n}-account`,
    debit: (n: number) => `journal-form-line-${n}-debit`,
    credit: (n: number) => `journal-form-line-${n}-credit`,
    submit: 'journal-form-submit',
    problem: 'journal-form-problem',
  },
  statements: { printTitle: 'statements-print-title', balanced: 'statements-balanced', tab: (tab: string) => `statements-tab-${tab}` },
  exports: { target: 'exports-target', scope: 'exports-scope', period: 'exports-period', run: 'exports-run', checksum: 'exports-checksum', reused: 'exports-reused' },
  audit: { verify: 'audit-chain-verify', intact: 'audit-chain-intact', verifiedThrough: 'audit-chain-verified-through', lag: 'audit-chain-lag' },
  printRoot: '[data-print-lang]',
} as const

const STEPS = R2B_STEPS

/** r2b 9 and 10: fixed story values. */
const R2B = {
  businessDate: '2026-12-07',
  november: '2026-11',
  swiftFeeInvoiceKey: 'FEEINV:SWIFT:2026-11',
  coverage: [
    { type: 'DELIVERED_WITHOUT_DOCUMENT', ref: 'SB8240', reasonCode: 'ISSUED_LATE' },
    { type: 'RETURN_WITHOUT_CREDIT_DOCUMENT', ref: 'SB7555', reasonCode: 'CREDIT_PENDING' },
  ],
  thirdReasonCode: 'TEST_DOCUMENT',
  rcBox: 'RC2',
  rcTaxCode: 'EG-RC-14',
  rcAmountMinor: 672_000,
  orbitBill: 'ORB-2026-11-0063',
  filingReference: 'ETA-ACK-2026-11-000123',
  lateOrder: 'SB8447',
  manualJournal: { date: '2026-11-20', debit: '6220', credit: '2410', amount: '100.00' },
  fxAccount: '2410',
  fxLineMinor: -7_500,
} as const

/** labels-r2b.json members this tour reads (lane GEN writes the file, r2b 9.4). */
const LABEL = {
  inventoryVarianceMinor: 'tour.inventoryTrueUp.varianceMinor',
} as const

async function periodByCode(mz: MizanApi, code: string): Promise<FiscalPeriod> {
  return present((await listAll<FiscalPeriod>(mz, '/api/periods', { size: 200 })).find((period) => period.code === code), `period ${code}`)
}

async function checklist(mz: MizanApi, periodId: string): Promise<CloseChecklist> {
  return mz.get<CloseChecklist>(`/api/periods/${periodId}/checklist`)
}

function taskOf(list: CloseChecklist, key: { checkKey?: string; procedure?: string }): CloseTask {
  return present(
    (list.tasks ?? []).find((task) => (key.checkKey ? task.checkKey === key.checkKey : task.procedure === key.procedure)),
    `close task ${key.checkKey ?? key.procedure}`,
  )
}

function label(labels: Json, path: string): unknown {
  const value = field(labels, path)
  if (value === undefined || value === null) throw new Error(`labels-r2b.json has no ${path}`)
  return value
}

/** Runs a close procedure from its button and returns the result. */
async function runProcedure(page: Page, periodId: string, testId: string, procedure: string): Promise<ProcedureResult> {
  const result = await responseOf<ProcedureResult>(page, 'POST', `/api/periods/${periodId}/procedures/${procedure}`, () => page.getByTestId(testId).click(), { timeout: 60_000 })
  expect(result.data.procedure).toBe(procedure)
  return result.data
}

/** Picks the account whose option starts with the code ("6220 ..."). */
async function selectAccount(page: Page, testId: string, code: string): Promise<void> {
  const option = page.getByTestId(testId).locator('option').filter({ hasText: new RegExp(`^\\s*${code}\\b`) })
  await page.getByTestId(testId).selectOption(present(await option.first().getAttribute('value'), `account ${code}`))
}

/** A period transition from the close page (C4, with its ConfirmDialog). */
async function transition(page: Page, periodId: string, testId: string, reason?: string, expectStatus: number | number[] = [200, 202]): Promise<PeriodTransition> {
  await page.getByTestId(testId).click()
  if (reason) await page.getByTestId(S.close.reopenReason).fill(reason)
  const answer = await responseOf<PeriodTransition>(page, 'POST', `/api/periods/${periodId}/transitions`, () => page.getByTestId(S.close.confirm).click(), { expectStatus })
  return answer.data
}

// ---------------------------------------------------------------------------------------------------------------

test('R2b: tax and close', { tag: ['@tour', '@r2', '@r2b'] }, async ({ page }) => {
  test.setTimeout(25 * 60_000)
  const mz = api(page)
  let labels!: Json
  let november!: FiscalPeriod
  let novemberId!: string

  await test.step(STEPS[0], async () => {
    await page.goto('/')
    await assertAiOff(page)
    const me = await openDemo(page, 'accountant', { scenario: SCENARIOS.monthEnd })
    expect(me.tenant?.asOfDate, 'business date of the month-end scenario').toBe(R2B.businessDate)
    labels = await seedLabels(mz, LABEL_FILES.r2b)
    november = await periodByCode(mz, R2B.november)
    novemberId = present(november.id, 'November id')
    expect(november.status, 'November is open').toBe('OPEN')

    await page.goto('/app/e-invoices/tie-out')
    const before = await mz.get<TaxEvidence>('/api/tax-evidence', { query: { view: 'FEE_INVOICES', keyMonth: R2B.november } })
    expect(field(rowWhere(rows(before.feeInvoices), 'providerCode', SEED.providers.swift), 'status')).toBe('CANDIDATE')
    const confirmed = await responseOf<Json>(page, 'POST', '/api/tax-evidence/resolutions', () => page.getByTestId(S.tieout.confirm(SEED.providers.swift)).click())
    expect(field(rows(field(confirmed.data, 'feeInvoices'))[0] ?? {}, 'status')).toBe('MATCHED')
    await expectState(page.getByTestId(S.tieout.status(SEED.providers.swift)), 'MATCHED')
    await waitForPostedEvent(mz, `FeeInvoiceEvidenced:${SEED.entity.code}:${R2B.swiftFeeInvoiceKey}`)
    const item = await eventually(
      async () => (await listAll<OpenItem>(mz, '/api/open-items', { itemKey: R2B.swiftFeeInvoiceKey, state: 'ALL' })).find((candidate) => candidate.itemKey === R2B.swiftFeeInvoiceKey),
      (candidate) => candidate?.balanceMinor === 0,
      { message: `${R2B.swiftFeeInvoiceKey} to balance to zero` },
    )
    expect(item?.balanceMinor).toBe(0)
    await axeCheck(page, 'fee-invoice-tieout')

    await page.goto('/app/close')
    await expect(page).toHaveURL(new RegExp(`/app/close/${novemberId}`))
    const checks = await runProcedure(page, novemberId, S.close.runChecks, 'CHECKS')
    const feeVat = rowWhere(rows(checks.checks), 'checkKey', 'fee_vat_pending')
    expect(field(feeVat, 'status')).toBe('WARN')
    const evidence = rows(feeVat, 'evidence')
    for (const provider of [SEED.providers.nile, SEED.providers.shipHub]) expect(evidence.some((row) => JSON.stringify(row).includes(provider)), `${provider} is evidence of the check`).toBe(true)
    const tieOut = rows((await mz.get<TaxEvidence>('/api/tax-evidence', { query: { view: 'FEE_INVOICES', keyMonth: R2B.november } })).feeInvoices)
    expect(field(rowWhere(tieOut, 'providerCode', SEED.providers.nile), 'status')).toBe('MISSING')
    const shipHub = rowWhere(tieOut, 'providerCode', SEED.providers.shipHub)
    expect(field(shipHub, 'status')).toBe('MISMATCH')
    expect(field(shipHub, 'exceptionId'), 'the SHIPHUB mismatch links its exception').toBeTruthy()
    await expectState(page.getByTestId(S.close.checkStatus('fee_vat_pending')), 'WARN')
    await page.getByTestId(S.close.checkEvidence('fee_vat_pending')).click()
    await expect(page.getByTestId(S.close.evidenceDrawer)).toContainText(SEED.providers.nile)
    await axeCheck(page, 'close')
    await page.keyboard.press('Escape')
  })

  await test.step(STEPS[1], async () => {
    await page.goto('/app/e-invoices/coverage')
    const view = await mz.get<TaxEvidence>('/api/tax-evidence', { query: { view: 'OUTPUT_COVERAGE', periodId: novemberId } })
    const findings = rows(view.findings).filter((finding) => !field(finding, 'resolution'))
    expect(findings.length, 'three unresolved findings').toBe(3)
    for (const planted of R2B.coverage) {
      const finding = findings.find((candidate) => field(candidate, 'type') === planted.type && String(field(candidate, 'orderNumber')).includes(planted.ref))
      expect(finding, `${planted.type} ${planted.ref}`).toBeDefined()
      await expect(page.getByTestId(S.coverage.finding(planted.type, planted.ref))).toBeVisible()
    }
    for (const finding of findings) {
      const type = str(finding, 'type')
      const ref = String(field(finding, 'orderNumber') ?? field(finding, 'documentRef') ?? field(finding, 'findingKey'))
      const reasonCode = R2B.coverage.find((planted) => planted.type === type && ref.includes(planted.ref))?.reasonCode ?? R2B.thirdReasonCode
      const qualifierRef = ref.replace(/^#/, '')
      await page.getByTestId(S.coverage.resolve(type, qualifierRef)).click()
      await page.getByTestId(S.coverage.resolution).selectOption('EXPLAINED')
      await page.getByTestId(S.coverage.reason).selectOption(reasonCode)
      await page.getByTestId(S.coverage.note).fill(`Tour: ${reasonCode}`)
      const resolved = await responseOf<Json>(page, 'POST', '/api/tax-evidence/resolutions', () => page.getByTestId(S.coverage.submit).click())
      expect(field(rows(field(resolved.data, 'findings'))[0] ?? {}, 'resolution')).toBe('EXPLAINED')
    }
    await expect(page.getByTestId(S.coverage.comparison)).toBeVisible()
    await expect(page.getByTestId(S.coverage.unresolved)).toHaveText('0')
    await axeCheck(page, 'coverage')
  })

  await test.step(STEPS[2], async () => {
    await switchPersona(page, 'finance_manager')
    await page.goto('/app/vat-returns')
    await page.getByTestId(S.vat.period).selectOption(novemberId)
    const built = await responseOf<VatReturn>(page, 'POST', '/api/vat-returns', () => page.getByTestId(S.vat.build).click(), { expectStatus: [200, 201] })
    const returnId = present(built.data.id, 'VAT return id')
    expect([built.data.state, built.data.periodCode]).toEqual(['DRAFT', R2B.november])

    await page.goto(`/app/vat-returns/${returnId}`)
    const rc = rowWhere(rows(built.data.boxes), 'box', R2B.rcBox)
    expect(num(rc, 'amountMinor'), 'RC2 = the Orbit reverse charge').toBe(R2B.rcAmountMinor)
    await page.getByTestId(S.vat.box(R2B.rcBox)).click()
    await page.getByTestId(S.vat.boxTaxCode(R2B.rcBox, R2B.rcTaxCode)).click()
    const drill = await mz.get<VatReturn>(`/api/vat-returns/${returnId}`, { query: { box: R2B.rcBox, taxCode: R2B.rcTaxCode } })
    const line = present(rows(drill.lines)[0], 'a line under RC2 / EG-RC-14')
    await expect(page.getByTestId(S.vat.lines)).toBeVisible()
    await expect(page.getByTestId(S.vat.lineSource(str(line, 'postingId')))).toContainText(R2B.orbitBill)
    await axeCheck(page, 'vat-return')
    await closeOverlays(page)

    const reviewed = await responseOf<VatReturn>(page, 'POST', `/api/vat-returns/${returnId}/transitions`, () => page.getByTestId(S.vat.review).click())
    expect(reviewed.data.state).toBe('REVIEWED')
    const locked = await responseOf<VatReturn>(page, 'POST', `/api/vat-returns/${returnId}/transitions`, () => page.getByTestId(S.vat.lock).click())
    expect(locked.data.state).toBe('LOCKED')
    expect([field(locked.data, 'ledgerTiesOut'), field(locked.data, 'snapshotVerified')], 'the locked return ties out to the ledger').toEqual([true, true])
    const hash = String(field(locked.data, 'snapshotSha256Hex'))
    expect(hash).toMatch(/^[0-9a-f]{64}$/)
    await expect(page.getByTestId(S.vat.snapshotHash)).toContainText(hash)
    await expectState(page.getByTestId(S.vat.tiesOut), 'true')
    await waitForPostedEvent(mz, `VatReturnLocked:${SEED.entity.code}:${R2B.november}`)
    await expect(page.getByTestId(S.vat.settlementJournal)).toBeVisible()
    await expectState(page.getByTestId(S.vat.taxPayment), 'REQUESTED')

    await page.getByTestId(S.vat.file).click()
    await page.getByTestId(S.vat.filingReference).fill(R2B.filingReference)
    const filed = await responseOf<VatReturn>(page, 'POST', `/api/vat-returns/${returnId}/transitions`, () => page.getByTestId(S.vat.fileSubmit).click())
    expect([filed.data.state, filed.data.filingReference]).toEqual(['FILED', R2B.filingReference])
    await expectState(page.getByTestId(S.vat.state), 'FILED')
    await shot(page, 'vat-return')
  })

  await test.step(STEPS[3], async () => {
    await switchPersona(page, 'accountant')
    await page.goto(`/app/close/${novemberId}`)
    const first = await runProcedure(page, novemberId, S.close.runChecks, 'CHECKS')
    const bank = rowWhere(rows(first.checks), 'checkKey', 'bank_reconciled')
    expect([field(bank, 'status'), field(bank, 'violations')]).toEqual(['FAIL', 1])
    await expectState(page.getByTestId(S.close.checkStatus('bank_reconciled')), 'FAIL')

    // The analyst proposes the manual match of the line the check names (PCB line 9); the finance manager approves it.
    const bankLineId = str(present(rows(bank, 'evidence')[0], 'bank_reconciled evidence'), 'id')
    await switchPersona(page, 'analyst')
    const candidates = await mz.get<MatchCandidates>(`/api/bank-lines/${bankLineId}/candidates`)
    const candidate = present((candidates.candidates ?? []).find((option) => option.amountDeltaMinor === 0), 'an exact-amount candidate')
    await page.goto('/app/workbench')
    await page.getByTestId(S.workbench.line(bankLineId)).click()
    await page.getByTestId(S.workbench.candidate(present(candidate.openItemKey, 'openItemKey'))).click()
    const proposed = await responseOf<Json>(page, 'POST', '/api/match-groups', () => page.getByTestId(S.workbench.propose).click(), { expectStatus: 201 })
    const groupId = str(proposed.data, 'id')
    await switchPersona(page, 'finance_manager')
    await page.goto('/app/workbench')
    await responseOf(page, 'POST', '/api/match-groups/claim-next', () => page.getByTestId(S.workbench.claimNext).click())
    const approval = await waitForPendingApproval(mz, 'MATCH', groupId)
    await responseOf(page, 'POST', `/api/approval-requests/${approval.id}/decisions`, () => page.getByTestId(S.workbench.approve).click())
    await waitForPostedEvent(mz, `BankLineMatched:${groupId}`)

    await switchPersona(page, 'accountant')
    await page.goto(`/app/close/${novemberId}`)
    const second = await runProcedure(page, novemberId, S.close.runChecks, 'CHECKS')
    const list = await checklist(mz, novemberId)
    for (const task of (list.tasks ?? []).filter((candidate) => candidate.kind === 'CHECK' && candidate.severity === 'BLOCKING')) {
      const expected = task.checkKey === 'inventory_true_up' ? 'PENDING' : 'PASS'
      expect(field(rowWhere(rows(second.checks), 'checkKey', task.checkKey), 'status'), `check ${task.checkKey}`).toBe(expected)
    }

    const accruals = await runProcedure(page, novemberId, S.close.accruals, 'ACCRUALS')
    expect(['IN_PROGRESS', 'DONE'], 'posting is asynchronous').toContain(accruals.taskState)
    const accrualsTask = await eventually(
      async () => taskOf(await checklist(mz, novemberId), { procedure: 'ACCRUALS' }),
      (task) => task.state === 'DONE',
      { message: 'the accruals to be posted and the task to finish by rule' },
    )
    const accrualKeys = (field(accrualsTask.data, 'eventKeys') ?? []) as string[]
    expect(accrualKeys.length, 'three recurring keys and one fee accrual per provider with unremitted parcels').toBeGreaterThanOrEqual(4)
    expect(accrualKeys.some((key) => key.startsWith('ExpectedFeesAccrued:'))).toBe(true)
    const fx = await runProcedure(page, novemberId, S.close.fx, 'FX_REVALUATION')
    const fxJournalId = await waitForPostedEvent(mz, present(fx.eventKeys?.[0], 'FX revaluation event key'))
    const fxJournal = await mz.get<Journal>(`/api/journals/${fxJournalId.journalId}`)
    const fxLine = (fxJournal.lines ?? []).filter((candidate) => candidate.accountCode === R2B.fxAccount).reduce((sum, candidate) => sum + (candidate.debitMinor ?? 0) - (candidate.creditMinor ?? 0), 0)
    expect(fxLine, 'FX revaluation of 2410').toBe(R2B.fxLineMinor)
    const trueUp = await runProcedure(page, novemberId, S.close.trueUp, 'INVENTORY_TRUE_UP')
    expect(num(trueUp.summary, 'varianceMinor'), 'true-up variance = labels').toBe(Number(label(labels, LABEL.inventoryVarianceMinor)))
    const trueUpApproval = present(trueUp.approvalRequestId, 'INVENTORY_TRUE_UP approval')

    await switchPersona(page, 'finance_manager')
    await approveInInbox(page, trueUpApproval)
    await eventually(
      async () => taskOf(await checklist(mz, novemberId), { checkKey: 'inventory_true_up' }),
      (task) => field(task.lastCheck, 'status') === 'PASS',
      { message: 'the inventory true-up check to pass after approval' },
    )
    await page.goto(`/app/close/${novemberId}`)
    const soft = await transition(page, novemberId, S.close.softClose)
    expect(soft.status).toBe('SOFT_CLOSED')
    await expectState(page.getByTestId(S.close.status), 'SOFT_CLOSED')
    const closed = await transition(page, novemberId, S.close.close)
    expect([closed.status, closed.closeCount]).toEqual(['CLOSED', 1])
    await expectState(page.getByTestId(S.close.status), 'CLOSED')
    await shot(page, 'period-close')
  })

  await test.step(STEPS[4], async () => {
    await switchPersona(page, 'admin')
    const inbox = await listAll<Json>(mz, '/api/webhook-inbox', { status: 'FAILED', size: 200 })
    const delivery = present(inbox.find((entry) => JSON.stringify(field(entry, 'payload') ?? '').includes(R2B.lateOrder)), `the FAILED #${R2B.lateOrder} delivery`)
    const inboxId = str(delivery, 'id')
    await page.goto('/app/integrations?status=FAILED')
    await responseOf(page, 'POST', `/api/webhook-inbox/${inboxId}/replay`, () => page.getByTestId(S.integrations.replay(inboxId)).click())

    await switchPersona(page, 'finance_manager')
    const late = await eventually(
      async () => {
        const lateOnes = await listAll<Journal>(mz, '/api/journals', { late: true, originalPeriodId: novemberId, size: 200 })
        const details = await Promise.all(lateOnes.map((summary) => mz.get<Journal>(`/api/journals/${present(summary.id, 'journal id')}`)))
        return details.find((detail) => (detail.businessEventKey ?? '').startsWith('OrderDelivered:'))
      },
      (journal) => !!journal,
      { message: 'the late OrderDelivered journal' },
    )
    const journal = await mz.get<Journal>(`/api/journals/${present(late?.id, 'journal id')}`)
    expect([journal.late, journal.periodCode, journal.originalPeriodCode, journal.documentDate]).toEqual([true, '2026-12', R2B.november, '2026-11-30'])
    await page.goto(`/app/close/${novemberId}/late-postings`)
    await expect(page.getByTestId(S.close.latePostings)).toBeVisible()
    await expect(page.getByTestId(S.close.latePosting(present(journal.id, 'id')))).toBeVisible()
  })

  await test.step(STEPS[5], async () => {
    await switchPersona(page, 'accountant')
    await page.goto('/app/journals')
    await page.getByTestId(S.journals.new).click()
    await page.getByTestId(S.journals.date).fill(R2B.manualJournal.date)
    await page.getByTestId(S.journals.description).fill('Tour: posting into a closed period')
    await selectAccount(page, S.journals.account(1), R2B.manualJournal.debit)
    await page.getByTestId(S.journals.debit(1)).fill(R2B.manualJournal.amount)
    await selectAccount(page, S.journals.account(2), R2B.manualJournal.credit)
    await page.getByTestId(S.journals.credit(2)).fill(R2B.manualJournal.amount)
    const refused = await responseOf<Problem>(page, 'POST', '/api/journals', () => page.getByTestId(S.journals.submit).click(), { expectStatus: 409 })
    expect(refused.data.type, 'problem type').toMatch(/\/problems\/period-closed$/)
    expect(refused.data.periodId, 'the problem names the closed period').toBe(novemberId)
    expectNoSqlText(refused.data)
    await expect(page.getByTestId(S.journals.problem)).toContainText(R2B.november)
  })

  await test.step(STEPS[6], async () => {
    await switchPersona(page, 'finance_manager')
    const opening = await periodByCode(mz, SEED.periods.opening)
    const older = await refusal(mz, 'POST', `/api/periods/${opening.id}/transitions`, { body: { to: 'REOPENED', reason: 'Tour: older period' }, ifMatch: present(opening.version, 'version') })
    expect([older.status, older.code, older.problem.rule]).toEqual([409, 'period_transition_refused', 'not_latest_closed'])

    await page.goto(`/app/close/${novemberId}`)
    const requested = await transition(page, novemberId, S.close.reopen, 'Tour: correct a November accrual', 202)
    const reopenApproval = present(requested.approvalRequestId, 'PERIOD_REOPEN approval')
    await switchPersona(page, 'owner')
    await approveInInbox(page, reopenApproval, { stepUp: true })
    await eventually(() => periodByCode(mz, R2B.november), (period) => period.status === 'REOPENED', { message: 'November to reopen' })

    await switchPersona(page, 'finance_manager')
    await page.goto(`/app/close/${novemberId}`)
    const reclosed = await transition(page, novemberId, S.close.close)
    expect([reclosed.status, reclosed.closeCount, field(reclosed.balances, 'recomputed')]).toEqual(['CLOSED', 2, true])
    await expect(page.getByTestId(S.close.balancesRecomputed)).toBeVisible()
  })

  await test.step(STEPS[7], async () => {
    for (const statement of ['PL', 'BS'] as const) {
      const report = await mz.get<FinancialStatement>('/api/reports/financial-statements', {
        query: statement === 'PL' ? { statement, fromPeriodId: novemberId, toPeriodId: novemberId } : { statement, periodId: novemberId },
      })
      expect(report.statement).toBe(statement)
      for (const lang of ['en', 'ar'] as const) {
        const query = statement === 'PL' ? `fromPeriodId=${novemberId}&toPeriodId=${novemberId}` : `periodId=${novemberId}`
        await page.goto(`/app/print/financial-statements/${statement}?${query}&lang=${lang}`)
        await expect(page.getByTestId(S.statements.printTitle)).toBeVisible()
        await expect(page.locator(S.printRoot)).toHaveAttribute('data-print-lang', lang)
        if (lang === 'ar') await expect(page.locator('[dir="rtl"]').first()).toBeVisible()
      }
    }
    await page.goto('/app/financial-statements?tab=bs')
    await expect(page.getByTestId(S.statements.balanced)).toHaveAttribute('data-balanced', 'true')

    await page.goto('/app/exports')
    const runExport = async () => {
      await page.getByTestId(S.exports.target).selectOption('ZOHO_BOOKS_JOURNAL_CSV')
      await page.getByTestId(S.exports.scope).selectOption('FULL')
      await page.getByTestId(S.exports.period).selectOption(R2B.november)
      return (await responseOf<Json>(page, 'POST', '/api/exports', () => page.getByTestId(S.exports.run).click(), { expectStatus: [200, 201, 202] })).data
    }
    const first = await runExport()
    const firstId = str(first, 'id')
    const ready = await eventually(() => mz.get<Json>(`/api/exports/${firstId}`), (job) => field(job, 'state') === 'READY', { message: 'the Zoho export' })
    const checksum = str(ready, 'checksumSha256')
    await expect(page.getByTestId(S.exports.checksum)).toContainText(checksum)
    const second = await runExport()
    expect([field(second, 'reused'), field(second, 'checksumSha256') ?? checksum, field(second, 'id')]).toEqual([true, checksum, firstId])
    await expect(page.getByTestId(S.exports.reused)).toBeVisible()
  })

  await test.step(STEPS[8], async () => {
    await switchPersona(page, 'auditor')
    await page.goto('/app/audit')
    await responseOf(page, 'GET', '/api/audit-events', () => page.getByTestId(S.audit.verify).click())
    await expectState(page.getByTestId(S.audit.intact), 'true')
    const chain = await eventually(
      async () => field(await mz.get<Json>('/api/audit-events', { query: { size: 1 } }), 'chain') as Json,
      (current) => typeof field(current, 'lagSeconds') === 'number' && (field(current, 'lagSeconds') as number) <= 10,
      { message: 'the audit chainer to catch up (lag <= 10 s)' },
    )
    expect(field(chain, 'intact')).toBe(true)
    expect(num(chain, 'verifiedThroughSeq'), 'verified through a chained prefix').toBeGreaterThan(0)
    await expect(page.getByTestId(S.audit.verifiedThrough)).not.toHaveText('0')
    await expect(page.getByTestId(S.audit.lag)).toBeVisible()
  })
})
