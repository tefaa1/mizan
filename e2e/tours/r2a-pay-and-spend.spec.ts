import { createHash } from 'node:crypto'
import { expect, test, type Page } from '@playwright/test'
import {
  api,
  approveInInbox,
  assertAiOff,
  axeCheck,
  completeStepUp,
  demoFile,
  eventually,
  expectMoney,
  expectState,
  field,
  LABEL_FILES,
  listAll,
  minor,
  num,
  openDemo,
  present,
  qualifier as q,
  R2A_STEPS,
  refusal,
  responseOf,
  rows,
  rowWhere,
  SEED,
  seedLabels,
  statementOfImport,
  str,
  shot,
  switchPersona,
  uploadFile,
  uploadImport,
  waitForPendingApproval,
  waitForPostedEvent,
  type ApprovalRequest,
  type Bill,
  type BillSummary,
  type Journal,
  type Json,
  type Me,
  type MizanApi,
  type MoneyAccount,
  type PartyDetail,
  type Payment,
  type PaymentRun,
  type PaymentRunSummary,
  type PaymentSummary,
  type PortalBills,
  type PortalPayments,
  type PortalRequestResult,
  type PortalSpend,
  type Problem,
  type ProviderReport,
  type Refund,
  type RoleGrant,
} from '../support/index'

// PRODUCT 11 "Acceptance tour: e2e/tours/r2a-pay-and-spend.spec.ts", detailed by docs/spec/r2a.md section 10. Fresh
// sandbox of the going-live scenario (business date 2026-12-02, demo auth mode). Expected values are r2a 10's exact
// story values; generated ones (the refund's order, the NILE tie-out difference) come from labels-r2a.json.
//
// Test ids: r2a 8's "Tour test ids" column. Ids that column leaves open are this lane's choice (marked LANE) and are
// for the web lanes' TESTIDS.md. Qualifiers follow the R1 convention: business
// keys and codes in kebab case (`DP-INV-2026-1187` -> `dp-inv-2026-1187`).
const S = {
  bills: {
    sync: 'bills-sync',
    row: (vendorInvoiceNumber: string) => `bill-row-${q(vendorInvoiceNumber)}`,
    state: 'bill-state',
    evidence: 'bill-evidence-status',
    lineAccount: (lineNo: number) => `bill-line-account-${lineNo}`,
    submit: 'bill-submit',
    approve: 'bill-approve',
    decisionProblem: 'bill-decision-problem',
  },
  users: {
    row: (persona: string) => `users-row-${persona}`,
    grantRole: 'users-grant-role',
    grantDialog: 'users-grant-dialog',
    grantSubmit: 'users-grant-submit',
    grantProblem: 'users-grant-problem', // LANE
  },
  vendors: {
    bankChangeRow: (partyCode: string) => `bankchange-row-${q(partyCode)}`,
    callback: 'bankchange-callback',
    callbackSubmit: 'bankchange-callback-submit', // LANE
    state: (partyCode: string) => `bankchange-state-${q(partyCode)}`,
  },
  runs: {
    propose: 'run-propose',
    account: 'run-form-account', // LANE: money account <select>, value = account code
    valueDate: 'run-form-value-date', // LANE
    horizon: 'run-form-horizon', // LANE
    proposeSubmit: 'run-form-submit', // LANE
    submit: 'run-submit',
    approve: 'run-approve',
    generateFile: 'run-generate-file',
    fileSha256: 'run-file-sha256',
    release: 'run-release',
    releaseProblem: 'run-release-problem',
    skipped: (partyCode: string) => `run-skipped-${q(partyCode)}`,
    payment: (partyCode: string) => `run-payment-${q(partyCode)}`,
  },
  spend: {
    advance: (number: string) => `spend-advance-${q(number)}`,
    payCash: 'spend-pay-cash',
    returnRemainder: 'spend-return-remainder',
    returnAmount: 'spend-return-amount', // LANE
    returnSubmit: 'spend-return-submit', // LANE
    countNew: 'cash-count-new',
    denomination: (value: number) => `cash-count-denomination-${value}`, // LANE
    countSubmit: 'cash-count-submit', // LANE
    countTotal: 'cash-count-total',
    countState: 'cash-count-state',
  },
  refunds: {
    row: (orderNumber: string) => `refund-row-${q(orderNumber)}`,
    method: 'refund-method',
    payeeName: 'refund-payee-name', // LANE
    payeeAccount: 'refund-payee-account', // LANE
    save: 'refund-save', // LANE
    submit: 'refund-submit',
    state: 'refund-state',
  },
  scorecards: {
    tab: (tab: string) => `scorecards-tab-${tab}`, // LANE: scorecard, leakage, balance-tieout
    scorecardRow: (providerCode: string) => `scorecard-row-${q(providerCode)}`,
    leakageRow: (providerCode: string) => `leakage-row-${q(providerCode)}`,
    tieoutRow: (providerCode: string) => `tieout-row-${q(providerCode)}`,
    tieoutFlagged: (providerCode: string) => `tieout-flagged-${q(providerCode)}`,
    printLeakage: 'scorecards-print-leakage', // LANE
  },
  portal: {
    home: 'portal-home',
    bankChange: 'portal-bank-change',
    bankChangeIban: 'portal-bank-change-iban', // LANE
    bankChangeBank: 'portal-bank-change-bank', // LANE
    bankChangeLetter: 'portal-bank-change-letter', // LANE: <input type=file>
    bankChangeSubmit: 'portal-bank-change-submit', // LANE
    bankState: 'portal-bank-state',
    advanceNew: 'portal-advance-new',
    advanceAmount: 'portal-advance-amount', // LANE
    advancePurpose: 'portal-advance-purpose', // LANE
    advanceSubmit: 'portal-advance-submit', // LANE
    claimNew: 'portal-claim-new',
    claimAdvance: 'portal-claim-advance', // LANE: <select> of open advances, value = payment number
    receiptUpload: 'portal-receipt-upload',
    claimLineAmount: (n: number) => `portal-claim-line-${n}-amount`, // LANE
    claimLineCategory: (n: number) => `portal-claim-line-${n}-category`, // LANE
    claimAddLine: 'portal-claim-add-line', // LANE
    claimSubmit: 'portal-claim-submit',
    approve: (number: string) => `portal-approve-${q(number)}`,
    task: (number: string) => `portal-task-${q(number)}`,
    billState: (vendorInvoiceNumber: string) => `portal-bill-state-${q(vendorInvoiceNumber)}`,
    payment: (number: string) => `portal-payment-${q(number)}`,
    adviceWht: 'portal-advice-wht',
    statementClosing: 'portal-statement-closing',
  },
  printRoot: '[data-print-lang]',
} as const

const STEPS = R2A_STEPS

/** r2a 9 and 10: the story's fixed values. */
const R2A = {
  deltaInvoice: 'DP-INV-2026-1187',
  deltaCreditNote: 'DP-CN-2026-0042',
  deltaCreditNoteRelated: 'DP-INV-2026-1102',
  agwInvoice: 'AGW-INV-5521',
  vendors: { delta: 'DELTA-PKG', alexGlass: 'ALEX-GLASS', cairoPrint: 'CAIRO-PRINT' },
  accounts: { packaging: '6410', inputVat: '1400', ap: '2110', salesReturns: '4150', outputVat: '2200', refundsPayable: '2130', inventory: '1300', cogs: '5100' },
  callBackNumber: '+20 2 2789 1122',
  bankLetter: 'cairo-print-bank-letter.pdf',
  newAccountLast4: '0562',
  coolingOffUntil: '2026-12-06',
  runs: { first: 'RUN-EG01-2026-000001', tour: 'RUN-EG01-2026-000002', refund: 'RUN-EG01-2026-000003' },
  dtbStatement: 'dtb-statement-2026-12-02.mt940',
  advance: { number: 'ADV-EG01-2026-000002', voucher: 'CPV-EG01-2026-000002', amount: '1,500.00', purpose: 'Influencer gifting samples - December' },
  receipts: [
    { file: 'ride-185.jpg', amount: '185.00', category: 'TRAVEL' },
    { file: 'giftwrap-940.jpg', amount: '940.00', category: 'MARKETING' },
  ],
  remainderVoucher: 'CRV-EG01-2026-000001',
  count: { number: 'CNT-EG01-2026-000001', denominations: { 200: 36, 100: 1, 50: 1, 5: 1 } as Record<number, number> },
  refundIban: 'EG070093002140000000000555123',
} as const

/** labels-r2a.json members this tour reads (lane GEN writes the file, r2a 9.5). */
const LABEL = {
  refundOrderNumber: 'tour.refund.orderNumber',
  nileTieoutDifferenceMinor: 'tour.balanceTieout.NILE.differenceMinor',
  bankChangeIban: 'tour.bankChange.iban',
} as const

// ---------------------------------------------------------------------------------------------------------------
// API readers

/** The refund as stored now: the list endpoint answers one refund for `?id=`. */
async function refundOf(mz: MizanApi, id: string): Promise<Refund> {
  const page = await mz.get<{ items?: Refund[] }>('/api/refunds', { query: { id } })
  return present(page.items?.[0], `refund ${id}`)
}

async function billByVendorNumber(mz: MizanApi, vendorInvoiceNumber: string): Promise<Bill> {
  const summary = await eventually(
    async () => (await listAll<BillSummary>(mz, '/api/bills', { q: vendorInvoiceNumber, size: 200 })).find((bill) => bill.vendorInvoiceNumber === vendorInvoiceNumber),
    (bill) => !!bill,
    { message: `bill ${vendorInvoiceNumber}` },
  )
  return mz.get<Bill>(`/api/bills/${present(summary?.id, 'bill id')}`)
}

async function billState(mz: MizanApi, vendorInvoiceNumber: string, state: string): Promise<Bill> {
  const first = await billByVendorNumber(mz, vendorInvoiceNumber)
  return eventually(() => mz.get<Bill>(`/api/bills/${first.id}`), (bill) => bill.state === state, { message: `bill ${vendorInvoiceNumber} to be ${state}` })
}

async function partyByCode(mz: MizanApi, code: string): Promise<PartyDetail> {
  const parties = await listAll<PartyDetail>(mz, '/api/parties', { include: 'bankAccounts', size: 200 })
  return present(parties.find((party) => party.code === code), `party ${code}`)
}

async function runByNumber(mz: MizanApi, number: string): Promise<PaymentRun> {
  const runs = await listAll<PaymentRunSummary>(mz, '/api/payment-runs', { size: 200 })
  return mz.get<PaymentRun>(`/api/payment-runs/${present(runs.find((run) => run.number === number)?.id, `payment run ${number}`)}`)
}

async function cashBoxBalanceMinor(mz: MizanApi): Promise<number> {
  const box = present((await listAll<MoneyAccount>(mz, '/api/money-accounts', { size: 200 })).find((account) => account.kind === 'CASH_BOX'), 'the cash box')
  return num(box, 'cashBalanceMinor')
}

/** Sum of a journal's debit minus credit on an account code (functional amounts). */
function netOn(journal: Journal, accountCode: string): number {
  return (journal.lines ?? []).filter((line) => line.accountCode === accountCode).reduce((sum, line) => sum + (line.debitMinor ?? 0) - (line.creditMinor ?? 0), 0)
}

function label(labels: Json, path: string): unknown {
  const value = field(labels, path)
  if (value === undefined || value === null) throw new Error(`labels-r2a.json has no ${path}`)
  return value
}

/** Opens a bill's drawer from the bill list. */
async function openBill(page: Page, vendorInvoiceNumber: string): Promise<void> {
  await page.goto('/app/bills') // a fresh load also closes a drawer left open
  await page.getByTestId(S.bills.row(vendorInvoiceNumber)).click()
  await expect(page.getByTestId(S.bills.state)).toBeVisible()
}

/** Proposes a run through the run form (B7 create) and returns the run the PUT answered. */
async function proposeRun(page: Page, accountCode: string): Promise<PaymentRun> {
  await page.goto('/app/payment-runs')
  await page.getByTestId(S.runs.propose).click()
  await page.getByTestId(S.runs.account).selectOption(accountCode)
  await page.getByTestId(S.runs.valueDate).fill(SEED.businessDate)
  await page.getByTestId(S.runs.horizon).fill('5')
  const created = await responseOf<PaymentRun>(page, 'PUT', /^\/api\/payment-runs\/[^/]+$/, () => page.getByTestId(S.runs.proposeSubmit).click())
  expect(created.data.state, 'a proposed run starts as DRAFT').toBe('DRAFT')
  return created.data
}

/** Submits, approves (finance manager), generates the file and releases with step-up (treasurer): r2a 10 steps 5 and 8. */
async function runToRelease(page: Page, mz: MizanApi, run: PaymentRun, beforeRelease?: (run: PaymentRun) => Promise<void>): Promise<PaymentRun> {
  const runId = present(run.id, 'run id')
  await page.goto(`/app/payment-runs/${runId}`)
  const submitted = await responseOf<PaymentRun>(page, 'POST', `/api/payment-runs/${runId}/transitions`, () => page.getByTestId(S.runs.submit).click())
  expect(submitted.data.state).toBe('PROPOSED')
  const approval = await waitForPendingApproval(mz, 'PAYMENT_RUN', runId)

  await switchPersona(page, 'finance_manager')
  await page.goto(`/app/payment-runs/${runId}`)
  await responseOf<ApprovalRequest>(page, 'POST', `/api/approval-requests/${approval.id}/decisions`, () => page.getByTestId(S.runs.approve).click())
  await eventually(() => mz.get<PaymentRun>(`/api/payment-runs/${runId}`), (current) => current.state === 'APPROVED', { message: 'the run to be approved' })

  await switchPersona(page, 'treasurer')
  await page.goto(`/app/payment-runs/${runId}`)
  const generated = await responseOf<PaymentRun>(page, 'POST', `/api/payment-runs/${runId}/transitions`, () => page.getByTestId(S.runs.generateFile).click())
  expect(generated.data.state).toBe('FILE_GENERATED')
  const withFile = await mz.get<PaymentRun>(`/api/payment-runs/${runId}`)
  if (beforeRelease) await beforeRelease(withFile)

  await switchPersona(page, 'treasurer')
  await page.goto(`/app/payment-runs/${runId}`)
  const transitions = `/api/payment-runs/${runId}/transitions`
  const retried = page.waitForResponse((response) => response.request().method() === 'POST' && new URL(response.url()).pathname === transitions && response.status() < 300)
  const refused = await responseOf<Problem>(page, 'POST', transitions, () => page.getByTestId(S.runs.release).click(), { expectStatus: 403 })
  expect(refused.data.code, 'a release without step-up').toBe('step_up_required')
  await completeStepUp(page)
  const released = (await (await retried).json()) as PaymentRun
  expect(released.state).toBe('RELEASED')
  return released
}

// ---------------------------------------------------------------------------------------------------------------

test('R2a: pay and spend', { tag: ['@tour', '@r2', '@r2a'] }, async ({ page }) => {
  test.setTimeout(25 * 60_000)
  const mz = api(page)
  let labels!: Json
  let accountant!: Me
  let deltaInvoice!: Bill
  let deltaCreditNote!: Bill
  let tourRun!: PaymentRun

  await test.step(STEPS[0], async () => {
    await page.goto('/')
    await assertAiOff(page)
    accountant = await openDemo(page, 'accountant')
    expect(accountant.tenant?.asOfDate, 'business date of the going-live scenario').toBe(SEED.businessDate)
    expect((accountant.entities ?? []).find((entity) => entity.code === SEED.entity.code)?.mode, 'EG01 runs in Books mode from R2').toBe('BOOKS')
    labels = await seedLabels(mz, LABEL_FILES.r2a)

    await page.goto('/app/bills')
    const sync = await responseOf<Json>(page, 'POST', '/api/e-invoices', () => page.getByTestId(S.bills.sync).click(), { expectStatus: 202 })
    expect(field(sync.data, 'jobId'), 'the sync answers with its job').toBeTruthy()

    deltaInvoice = await billByVendorNumber(mz, R2A.deltaInvoice)
    expect([deltaInvoice.kind, deltaInvoice.state, deltaInvoice.evidenceStatus, deltaInvoice.source]).toEqual(['INVOICE', 'DRAFT', 'VALID', 'ETA'])
    const vendor = await partyByCode(mz, R2A.vendors.delta)
    expect(deltaInvoice.partyId, 'vendor DELTA-PKG').toBe(vendor.id)
    const lines = deltaInvoice.lines ?? []
    expect(lines.map((line) => [line.quantity, line.unitPriceMinor, line.netMinor, line.taxCode])).toEqual([
      [2000, 950, minor('19,000.00'), 'EG-VAT-14'],
      [5000, 120, minor('6,000.00'), 'EG-VAT-14'],
      [4000, 85, minor('3,400.00'), 'EG-VAT-14'],
    ])
    expect([deltaInvoice.netMinor, deltaInvoice.vatMinor, deltaInvoice.totalMinor]).toEqual([minor('28,400.00'), minor('3,976.00'), minor('32,376.00')])
    for (const line of lines) expect(line.suggestionSource, `line ${line.lineNo} suggestion source`).toBe('REMEMBERED')

    deltaCreditNote = await billByVendorNumber(mz, R2A.deltaCreditNote)
    const related = await billByVendorNumber(mz, R2A.deltaCreditNoteRelated)
    expect([deltaCreditNote.kind, deltaCreditNote.state, deltaCreditNote.relatedBillId]).toEqual(['CREDIT_NOTE', 'DRAFT', related.id])
    expect([deltaCreditNote.netMinor, deltaCreditNote.vatMinor, deltaCreditNote.totalMinor]).toEqual([minor('1,900.00'), minor('266.00'), minor('2,166.00')])

    await expect(page.getByTestId(S.bills.row(R2A.deltaCreditNote))).toBeVisible()
    await openBill(page, R2A.deltaInvoice)
    await expectState(page.getByTestId(S.bills.state), 'DRAFT')
    await expectState(page.getByTestId(S.bills.evidence), 'VALID')
    for (const line of lines) await expect(page.getByTestId(S.bills.lineAccount(present(line.lineNo, 'lineNo')))).toContainText(R2A.accounts.packaging)
    await axeCheck(page, 'bills')
  })

  await test.step(STEPS[1], async () => {
    const approvals: Record<string, string> = {}
    for (const bill of [deltaInvoice, deltaCreditNote]) {
      await openBill(page, present(bill.vendorInvoiceNumber, 'vendorInvoiceNumber'))
      const submitted = await responseOf<Bill>(page, 'POST', `/api/bills/${bill.id}/transitions`, () => page.getByTestId(S.bills.submit).click())
      expect(submitted.data.state, `${bill.vendorInvoiceNumber} after submit`).toBe('SUBMITTED')
      approvals[present(bill.id, 'bill id')] = present((await waitForPendingApproval(mz, 'BILL', present(bill.id, 'bill id'))).id, 'approval id')
    }

    // The maker cannot decide: the button is disabled, and the API refuses with the R1 rule.
    await openBill(page, R2A.deltaInvoice)
    await expect(page.getByTestId(S.bills.approve)).toBeDisabled()
    const invoiceApproval = approvals[present(deltaInvoice.id, 'bill id')]
    const current = await mz.get<ApprovalRequest>(`/api/approval-requests/${invoiceApproval}`)
    const self = await refusal(mz, 'POST', `/api/approval-requests/${invoiceApproval}/decisions`, { body: { decision: 'APPROVE' }, ifMatch: present(current.version, 'version') })
    expect([self.status, self.code, self.problem.rule], 'the accountant deciding her own bill').toEqual([409, 'segregation_of_duties', 'maker_cannot_decide'])

    await switchPersona(page, 'finance_manager')
    for (const bill of [deltaInvoice, deltaCreditNote]) {
      await openBill(page, present(bill.vendorInvoiceNumber, 'vendorInvoiceNumber'))
      await responseOf<ApprovalRequest>(page, 'POST', `/api/approval-requests/${approvals[present(bill.id, 'id')]}/decisions`, () => page.getByTestId(S.bills.approve).click())
    }
    deltaInvoice = await billState(mz, R2A.deltaInvoice, 'APPROVED')
    deltaCreditNote = await billState(mz, R2A.deltaCreditNote, 'APPROVED')
    const billJournal = await mz.get<Journal>(`/api/journals/${(await waitForPostedEvent(mz, `BillApproved:${deltaInvoice.id}`)).journalId}`)
    expect(netOn(billJournal, R2A.accounts.packaging)).toBe(minor('28,400.00'))
    expect(netOn(billJournal, R2A.accounts.inputVat)).toBe(minor('3,976.00'))
    expect(netOn(billJournal, R2A.accounts.ap)).toBe(-minor('32,376.00'))
    expect((billJournal.lines ?? []).find((line) => line.accountCode === R2A.accounts.ap)?.openItemKey).toBe(`BILL:${deltaInvoice.id}`)
    await waitForPostedEvent(mz, `CreditNoteApproved:${deltaCreditNote.id}`)

    // AGW-INV-5521 (153,900.00) needs the owner at level 2.
    const agw = await billByVendorNumber(mz, R2A.agwInvoice)
    expect(agw.totalMinor).toBe(minor('153,900.00'))
    const agwApproval = await waitForPendingApproval(mz, 'BILL', present(agw.id, 'bill id'))
    if (agwApproval.decidableByMe) await approveInInbox(page, present(agwApproval.id, 'id'))
    await switchPersona(page, 'owner')
    await approveInInbox(page, present(agwApproval.id, 'id'))
    await billState(mz, R2A.agwInvoice, 'APPROVED')
    await axeCheck(page, 'approvals-r2a')
  })

  await test.step(STEPS[2], async () => {
    const admin = await switchPersona(page, 'admin')
    await page.goto('/app/users')
    await page.getByTestId(S.users.row('admin')).click()
    await page.getByTestId(S.users.grantRole).click()
    await page.getByTestId(S.users.grantDialog).locator('select').first().selectOption('finance_manager')
    const selfGrant = await responseOf<Problem>(page, 'POST', '/api/role-grants', () => page.getByTestId(S.users.grantSubmit).click(), { expectStatus: 409 })
    expect([selfGrant.data.code, selfGrant.data.rule], 'the admin granting herself finance_manager').toEqual(['segregation_of_duties', 'no_self_grant'])
    expect(selfGrant.data.type, 'a segregation-of-duties problem type').toMatch(/segregation-of-duties$/)
    await expect(page.getByTestId(S.users.grantProblem)).toBeVisible()
    await page.keyboard.press('Escape')

    await page.goto('/app/users')
    await page.getByTestId(S.users.row('accountant')).click()
    await page.getByTestId(S.users.grantRole).click()
    await page.getByTestId(S.users.grantDialog).locator('select').first().selectOption('finance_manager')
    const grant = await responseOf<RoleGrant>(page, 'POST', '/api/role-grants', () => page.getByTestId(S.users.grantSubmit).click())
    expect([grant.data.state, grant.data.userId]).toEqual(['PENDING', accountant.user?.id])

    // The admin holds no approval permission, not even to read the queue: the owner looks.
    await switchPersona(page, 'owner')
    const approval = await waitForPendingApproval(mz, 'ROLE_GRANT', present(grant.data.id, 'grant id'))
    expect(approval.makerId).toBe(admin.user?.id)
    await page.goto('/app/approvals')
    await expect(page.getByTestId(`approvals-row-${approval.id}`), "the grant waits in the owner's queue").toBeVisible()
  })

  await test.step(STEPS[3], async () => {
    const cairoPrint = await partyByCode(mz, R2A.vendors.cairoPrint)
    // Demo files come from a back-office route, which a portal session may not call.
    const bankLetter = await demoFile(mz, R2A.bankLetter)

    await switchPersona(page, 'supplier2')
    await page.goto('/portal/profile')
    await page.getByTestId(S.portal.bankChange).click()
    await page.getByTestId(S.portal.bankChangeIban).fill(String(label(labels, LABEL.bankChangeIban)))
    await page.getByTestId(S.portal.bankChangeBank).fill('PCB')
    await uploadFile(page, S.portal.bankChangeLetter, bankLetter)
    const requested = await responseOf<PortalRequestResult>(page, 'POST', '/api/portal/requests', () => page.getByTestId(S.portal.bankChangeSubmit).click())
    expect([requested.data.kind, requested.data.state]).toEqual(['BANK_ACCOUNT', 'REQUESTED'])
    const approvalId = present(requested.data.approvalRequestId, 'BANK_ACCOUNT approval id')
    await axeCheck(page, 'portal-profile')

    await switchPersona(page, 'accountant')
    await page.goto('/app/vendors/bank-changes')
    await page.getByTestId(S.vendors.bankChangeRow(R2A.vendors.cairoPrint)).click()
    await page.getByTestId(S.vendors.callback).click()
    const verified = await responseOf<ApprovalRequest>(page, 'POST', `/api/approval-requests/${approvalId}/decisions`, () =>
      page.getByTestId(S.vendors.callbackSubmit).click(),
    )
    const evidence = (verified.data.decisions ?? []).at(-1)
    expect(field(evidence, 'evidence.callBackNumber'), 'the call-back number is the vendor master number').toBe(R2A.callBackNumber)
    await expectState(page.getByTestId(S.vendors.state(R2A.vendors.cairoPrint)), 'VERIFIED')

    await switchPersona(page, 'owner')
    await approveInInbox(page, approvalId, { stepUp: true })
    const account = await eventually(
      async () => (await partyByCode(mz, R2A.vendors.cairoPrint)).bankAccounts?.find((candidate) => candidate.ibanLast4 === R2A.newAccountLast4),
      (candidate) => candidate?.state === 'COOLING_OFF',
      { message: 'the new Cairo Print account to cool off' },
    )
    expect(account?.coolingOffUntil).toBe(R2A.coolingOffUntil)
    expect(cairoPrint.id).toBeTruthy()
    await page.goto('/app/vendors/bank-changes')
    await expectState(page.getByTestId(S.vendors.state(R2A.vendors.cairoPrint)), 'COOLING_OFF')

    await switchPersona(page, 'supplier2')
    await page.goto('/portal/profile')
    const portalState = page.getByTestId(S.portal.bankState)
    await expectState(portalState, 'COOLING_OFF')
    await expect(portalState).toContainText(R2A.newAccountLast4)
  })

  await test.step(STEPS[4], async () => {
    await switchPersona(page, 'accountant')
    const draft = await proposeRun(page, 'DTB-EGP')
    tourRun = await mz.get<PaymentRun>(`/api/payment-runs/${draft.id}`)
    expect(tourRun.number).toBe(R2A.runs.tour)
    const parties = Object.fromEntries(
      await Promise.all(Object.values(R2A.vendors).map(async (code) => [code, present((await partyByCode(mz, code)).id, code)] as const)),
    )
    const byParty = (code: string) => present((tourRun.payments ?? []).find((payment) => payment.partyId === parties[code]), `the run's payment to ${code}`)
    const delta = await mz.get<Payment>(`/api/payments/${byParty(R2A.vendors.delta).id}`)
    expect([delta.method, delta.amountMinor, delta.whtMinor]).toEqual(['TRANSFER', minor('29,945.00'), minor('265.00')])
    expect((delta.allocations ?? []).map((allocation) => allocation.amountMinor).sort((a, b) => (b ?? 0) - (a ?? 0))).toEqual([minor('32,376.00'), -minor('2,166.00')])
    const alex = byParty(R2A.vendors.alexGlass)
    const alexDetail = await mz.get<Payment>(`/api/payments/${alex.id}`)
    expect([alexDetail.method, alexDetail.amountMinor, alexDetail.whtMinor, alexDetail.chequeDate]).toEqual(['CHEQUE', minor('152,550.00'), minor('1,350.00'), '2026-12-08'])
    expect((tourRun.payments ?? []).some((payment) => payment.partyId === parties[R2A.vendors.cairoPrint]), 'CAIRO-PRINT is not paid').toBe(false)
    expect(field(rowWhere(rows(tourRun.proposal, 'skipped'), 'partyCode', R2A.vendors.cairoPrint), 'reason')).toBe('PENDING_BANK_CHANGE')
    expect(tourRun.totalMinor).toBe(minor('182,495.00'))
    await page.goto(`/app/payment-runs/${draft.id}`)
    await expect(page.getByTestId(S.runs.skipped(R2A.vendors.cairoPrint))).toContainText('PENDING_BANK_CHANGE')
    await expect(page.getByTestId(S.runs.payment(R2A.vendors.delta))).toBeVisible()
    await axeCheck(page, 'payment-run')
    await shot(page, 'payment-run')

    tourRun = await runToRelease(page, mz, tourRun, async (run) => {
      // The file: hash shown = hash of the downloaded bytes; pain.001 structure (the XSD check runs in PaymentFileIT).
      const sha = present(run.currentFileSha256, 'currentFileSha256')
      expect(sha).toMatch(/^[0-9a-f]{64}$/)
      await expect(page.getByTestId(S.runs.fileSha256)).toContainText(sha)
      const file = await mz.download(`/api/documents/${present(run.currentFileDocumentId, 'currentFileDocumentId')}/content`)
      expect(createHash('sha256').update(file.buffer).digest('hex'), 'SHA-256 of the downloaded pain.001').toBe(sha)
      const xml = file.text()
      expect(xml).toMatch(/<Document xmlns="urn:iso:std:iso:20022:tech:xsd:pain\.001\.001\.\d\d"/)
      expect(xml).toContain('<NbOfTxs>1</NbOfTxs>')
      expect(xml).toContain('<CtrlSum>29945.00</CtrlSum>')

      // r2a 5.7: the cheque takes its number when the file is generated.
      expect((await mz.get<Payment>(`/api/payments/${alex.id}`)).chequeNumber).toBe('100241')

      // The approver and the preparer (who holds the delegated treasurer grant) cannot release.
      const runId = present(run.id, 'run id')
      await switchPersona(page, 'finance_manager')
      const approver = await refusal(mz, 'POST', `/api/payment-runs/${runId}/transitions`, { body: { to: 'RELEASED', fileSha256: sha }, ifMatch: present(run.version, 'version') })
      expect([approver.status, approver.code, approver.problem.rule]).toEqual([409, 'segregation_of_duties', 'releaser_approved_run'])
      await switchPersona(page, 'accountant')
      const preparer = await refusal(mz, 'POST', `/api/payment-runs/${runId}/transitions`, { body: { to: 'RELEASED', fileSha256: sha }, ifMatch: present(run.version, 'version') })
      expect([preparer.status, preparer.code, preparer.problem.rule]).toEqual([409, 'segregation_of_duties', 'releaser_prepared_run'])
    })
    const released = await mz.get<PaymentRun>(`/api/payment-runs/${tourRun.id}`)
    expect((released.payments ?? []).map((payment) => payment.state)).toEqual(['SENT', 'SENT'])
  })

  await test.step(STEPS[5], async () => {
    await switchPersona(page, 'accountant')
    const fileId = await uploadImport(page, mz, R2A.dtbStatement)
    await statementOfImport(mz, fileId, ['POSTED', 'MATCHED', 'BANKED', 'CLOSED'])

    const firstRun = await eventually(() => runByNumber(mz, R2A.runs.first), (run) => run.state === 'CONFIRMED', { message: `${R2A.runs.first} to be CONFIRMED` })
    const transfers = [...(firstRun.payments ?? []), ...((await mz.get<PaymentRun>(`/api/payment-runs/${tourRun.id}`)).payments ?? [])].filter((payment) => payment.method === 'TRANSFER')
    expect(transfers.length, 'transfer payments of the two runs').toBe(6)
    for (const payment of transfers) {
      await eventually(() => mz.get<Payment>(`/api/payments/${payment.id}`), (current) => current.state === 'CLEARED', { message: `payment ${payment.number} to clear` })
    }
    await billState(mz, R2A.deltaInvoice, 'PAID')
    await billState(mz, R2A.deltaCreditNote, 'PAID')
    expect((await billByVendorNumber(mz, R2A.agwInvoice)).state, 'the cheque-paid bill waits for its cheque').toBe('SCHEDULED')
    expect((await runByNumber(mz, R2A.runs.tour)).state).toBe('RELEASED')

    await switchPersona(page, 'supplier')
    await page.goto('/portal/bills')
    await expect(page.getByTestId(S.portal.billState(R2A.deltaInvoice))).toContainText('Paid')
    const portalPayments = await mz.get<PortalPayments>('/api/portal/payments')
    // payment runs are closed to portal users, so the supplier finds the payment by its net amount, not its run
    const deltaPayment = rowWhere(rows(portalPayments.payments), 'amountMinor', minor('29,945.00'))
    const paymentNumber = str(deltaPayment, 'number')
    await page.goto('/portal/payments')
    await page.getByTestId(S.portal.payment(paymentNumber)).click()
    await expect(page.getByTestId(S.portal.adviceWht)).toContainText('EG-WHT-1')
    await expectMoney(page.getByTestId(S.portal.adviceWht), minor('265.00'))
    expect(field(deltaPayment, 'state'), 'the payment the supplier sees').toBe('CLEARED')
    const statement = await mz.get<PortalBills>('/api/portal/bills', { query: { view: 'statement' } })
    expect(num(rows(statement.statement).at(-1), 'balanceMinor'), 'statement of account closing').toBe(0)
    await page.goto('/portal/statement')
    await expectMoney(page.getByTestId(S.portal.statementClosing), 0)
    await axeCheck(page, 'portal-payments')
  })

  await test.step(STEPS[6], async () => {
    // Salma asks for an advance; Youssef (her line manager) approves in the portal; Tarek at level 2.
    await switchPersona(page, 'employee2')
    await page.goto('/portal/spend')
    await page.getByTestId(S.portal.advanceNew).click()
    await page.getByTestId(S.portal.advanceAmount).fill(R2A.advance.amount)
    await page.getByTestId(S.portal.advancePurpose).fill(R2A.advance.purpose)
    const advance = await responseOf<PortalRequestResult>(page, 'POST', '/api/portal/requests', () => page.getByTestId(S.portal.advanceSubmit).click())
    expect([advance.data.kind, advance.data.number, advance.data.state]).toEqual(['ADVANCE', R2A.advance.number, 'REQUESTED'])
    const advanceId = present(advance.data.id, 'advance id')
    const advanceApproval = present(advance.data.approvalRequestId, 'advance approval')
    await axeCheck(page, 'portal-spend')

    await switchPersona(page, 'employee')
    await page.goto('/portal/spend')
    await responseOf(page, 'POST', `/api/approval-requests/${advanceApproval}/decisions`, () => page.getByTestId(S.portal.approve(R2A.advance.number)).click())
    await switchPersona(page, 'finance_manager')
    await approveInInbox(page, advanceApproval)
    await eventually(() => mz.get<Payment>(`/api/payments/${advanceId}`), (payment) => payment.state === 'APPROVED', { message: 'the advance to be approved' })

    await switchPersona(page, 'treasurer')
    await page.goto('/app/spend?tab=advances')
    await page.getByTestId(S.spend.advance(R2A.advance.number)).click()
    const paid = await responseOf<Payment>(page, 'POST', `/api/payments/${advanceId}/events`, () => page.getByTestId(S.spend.payCash).click())
    expect(paid.data.state).toBe('CLEARED')
    expect(await cashBoxBalanceMinor(mz), 'cash box after paying the advance').toBe(minor('6,980.00'))
    await axeCheck(page, 'spend')
    const receipts = await Promise.all(R2A.receipts.map((receipt) => demoFile(mz, receipt.file)))

    // The claim with two receipts, then the same request again with the same Idempotency-Key.
    await switchPersona(page, 'employee2')
    await page.goto('/portal/spend')
    await page.getByTestId(S.portal.claimNew).click()
    await page.getByTestId(S.portal.claimAdvance).selectOption(R2A.advance.number)
    await uploadFile(page, S.portal.receiptUpload, receipts)
    for (const [index, receipt] of R2A.receipts.entries()) {
      if (index > 0) await page.getByTestId(S.portal.claimAddLine).click()
      await page.getByTestId(S.portal.claimLineAmount(index + 1)).fill(receipt.amount)
      await page.getByTestId(S.portal.claimLineCategory(index + 1)).selectOption(receipt.category)
    }
    // Playwright cannot read a multipart body with files back, so the page itself keeps the request to send it again
    await page.evaluate(() => {
      const send = window.fetch.bind(window)
      const kept: { __sent?: [RequestInfo | URL, RequestInit | undefined][] } = window as never
      kept.__sent = []
      window.fetch = (input, init) => {
        if (init?.method === 'POST') kept.__sent?.push([input, init])
        return send(input, init)
      }
    })
    const claim = await responseOf<PortalRequestResult>(page, 'POST', '/api/portal/requests', () => page.getByTestId(S.portal.claimSubmit).click())
    expect([claim.data.kind, claim.data.state]).toEqual(['CLAIM', 'SUBMITTED'])
    const request = claim.response.request()
    expect(request.headers()['idempotency-key'], 'the claim is sent with an Idempotency-Key').toBeTruthy()
    const replay = await page.evaluate(async () => {
      const kept: { __sent?: [RequestInfo | URL, RequestInit | undefined][] } = window as never
      const [input, init] = kept.__sent!.find(([url]) => String(url).includes('/api/portal/requests'))!
      const headers = new Headers(init?.headers)
      // Background reads rotate the CSRF cookie: read it right before the send, and again when a read won the race
      let answer!: Response
      for (let attempt = 0; attempt < 5; attempt += 1) {
        const csrf = /(?:^|; )XSRF-TOKEN=([^;]+)/.exec(document.cookie)
        if (csrf) headers.set('X-XSRF-TOKEN', decodeURIComponent(csrf[1]!))
        answer = await fetch(input, { ...init, headers, signal: null })
        if (answer.status !== 403) break
      }
      return { status: answer.status, replayed: answer.headers.get('idempotent-replayed'), body: (await answer.json()) as { id?: string } }
    })
    expect(replay.replayed, `the replay (${replay.status}) is answered from the first request`).toBe('true')
    expect(replay.body.id, 'the replay names the same claim').toBe(claim.data.id)
    const spend = await mz.get<PortalSpend>('/api/portal/spend')
    expect(rows(spend.claims).filter((row) => field(row, 'id') === claim.data.id), 'one claim after the replay').toHaveLength(1)

    const claimApproval = present(claim.data.approvalRequestId, 'claim approval')
    await switchPersona(page, 'employee')
    await page.goto('/portal/spend')
    await responseOf(page, 'POST', `/api/approval-requests/${claimApproval}/decisions`, () => page.getByTestId(S.portal.approve(present(claim.data.number, 'claim number'))).click())
    await switchPersona(page, 'finance_manager')
    const claimBill = await mz.get<Bill>(`/api/bills/${present(claim.data.id, 'claim id')}`)
    for (const receiptId of (claimBill.lines ?? []).map((line) => present(line.receiptDocumentId, 'receiptDocumentId'))) {
      const stored = await mz.download(`/api/documents/${receiptId}/content`)
      expect(stored.buffer.includes(Buffer.from('Exif')), 'stored receipts carry no Exif').toBe(false)
    }
    await approveInInbox(page, claimApproval)
    await eventually(() => mz.get<Bill>(`/api/bills/${claim.data.id}`), (bill) => bill.state === 'PAID', { message: 'the claim to be paid by the advance' })
    const claimJournal = await mz.get<Journal>(`/api/journals/${(await waitForPostedEvent(mz, `BillApproved:${claim.data.id}`)).journalId}`)
    expect(netOn(claimJournal, '1250'), 'the claim credits EMPLOYEE_ADVANCES').toBe(-minor('1,125.00'))

    // The remainder comes back to the box, and the box is counted.
    await switchPersona(page, 'treasurer')
    await page.goto('/app/spend?tab=advances')
    await page.getByTestId(S.spend.advance(R2A.advance.number)).click()
    await page.getByTestId(S.spend.returnRemainder).click()
    await page.getByTestId(S.spend.returnAmount).fill('375.00')
    const returned = await responseOf<Payment>(page, 'POST', `/api/payments/${advanceId}/events`, () => page.getByTestId(S.spend.returnSubmit).click())
    expect(returned.data.advanceOpenMinor, 'the advance is settled').toBe(0)
    await waitForPostedEvent(mz, `AdvanceReturned:${advanceId}:${R2A.remainderVoucher}`)
    expect(await cashBoxBalanceMinor(mz), 'cash box after the remainder').toBe(minor('7,355.00'))

    await page.goto('/app/spend?tab=cash')
    await page.getByTestId(S.spend.countNew).click()
    for (const [value, count] of Object.entries(R2A.count.denominations)) await page.getByTestId(S.spend.denomination(Number(value))).fill(String(count))
    await expectMoney(page.getByTestId(S.spend.countTotal), minor('7,355.00'))
    await responseOf(page, 'POST', '/api/import-files', () => page.getByTestId(S.spend.countSubmit).click(), { expectStatus: [200, 201] })
    await expectState(page.getByTestId(S.spend.countState), 'BALANCED')
  })

  await test.step(STEPS[7], async () => {
    const orderNumber = String(label(labels, LABEL.refundOrderNumber))
    await switchPersona(page, 'accountant')
    await page.goto('/app/refunds')
    await page.getByTestId(S.refunds.row(orderNumber)).click()
    await page.getByTestId(S.refunds.method).selectOption('TRANSFER')
    await page.getByTestId(S.refunds.payeeName).fill('Customer refund')
    await page.getByTestId(S.refunds.payeeAccount).fill(R2A.refundIban)
    const saved = await responseOf<Refund>(page, 'PUT', /^\/api\/refunds\/[^/]+$/, () => page.getByTestId(S.refunds.save).click())
    const refundId = present(saved.data.id, 'refund id')
    expect(saved.data.payeeLast4).toBe(R2A.refundIban.slice(-4))
    expect(saved.data.totalMinor ?? 0, 'within the one-level refund limit').toBeLessThanOrEqual(minor('3,000.00'))
    await responseOf<Refund>(page, 'POST', `/api/refunds/${refundId}/transitions`, () => page.getByTestId(S.refunds.submit).click())
    const approval = await waitForPendingApproval(mz, 'REFUND', refundId)
    expect(approval.requiredLevels, 'one level').toBe(1)

    await switchPersona(page, 'finance_manager')
    await approveInInbox(page, present(approval.id, 'id'))
    const refund = await eventually(() => refundOf(mz, refundId), (current) => current.state === 'APPROVED', { message: 'the refund to be approved' })
    const journal = await mz.get<Journal>(`/api/journals/${(await waitForPostedEvent(mz, `RefundApproved:${refundId}`)).journalId}`)
    const lineNet = (refund.lines ?? []).reduce((sum, line) => sum + (line.netMinor ?? 0), 0)
    const lineVat = (refund.lines ?? []).reduce((sum, line) => sum + (line.vatMinor ?? 0), 0)
    expect(netOn(journal, R2A.accounts.salesReturns), 'Dr Sales returns').toBe(lineNet)
    expect(netOn(journal, R2A.accounts.outputVat), 'Dr Output VAT').toBe(lineVat)
    expect(netOn(journal, R2A.accounts.refundsPayable), 'Cr Refunds payable').toBeLessThan(0)
    expect((journal.lines ?? []).find((line) => line.accountCode === R2A.accounts.refundsPayable)?.openItemKey).toBe(`REFUND:${refund.orderId}`)
    if ((refund.lines ?? []).some((line) => line.restock)) {
      expect(netOn(journal, R2A.accounts.inventory), 'Dr Inventory (restocked cost)').toBeGreaterThan(0)
      expect(netOn(journal, R2A.accounts.cogs), 'Cr COGS').toBe(-netOn(journal, R2A.accounts.inventory))
    }

    await switchPersona(page, 'accountant')
    const draft = await proposeRun(page, SEED.moneyAccounts.pcb)
    expect(draft.number).toBe(R2A.runs.refund)
    expect((draft.payments ?? []).some((payment: PaymentSummary) => payment.kind === 'REFUND'), 'the run pays the refund').toBe(true)
    await runToRelease(page, mz, draft)
    await eventually(() => refundOf(mz, refundId), (current) => current.state === 'PAID', { message: 'the refund to be paid' })
    await switchPersona(page, 'accountant')
    await page.goto(`/app/refunds?refund=${refundId}`)
    await expectState(page.getByTestId(S.refunds.state), 'PAID')
  })

  await test.step(STEPS[8], async () => {
    await switchPersona(page, 'finance_manager')
    // The providers with parcels of their own; Lotus and Canal carry for ShipHub, whose row holds their parcels
    const providers = [SEED.providers.swift, SEED.providers.nile, SEED.providers.shipHub]
    await page.goto('/app/scorecards')
    await page.getByTestId(S.scorecards.tab('scorecard')).click()
    const scorecard = await mz.get<ProviderReport>('/api/reports/providers', { query: { view: 'SCORECARD' } })
    for (const code of providers) {
      const row = rowWhere(rows(scorecard.rows), 'providerCode', code)
      expect(field(row, 'p50LagBusinessDays'), `${code} P50 lag`).not.toBeUndefined()
      expect(field(row, 'p90LagBusinessDays'), `${code} P90 lag`).not.toBeUndefined()
      await expect(page.getByTestId(S.scorecards.scorecardRow(code)).first()).toContainText('/')
    }
    await axeCheck(page, 'scorecards')

    await page.getByTestId(S.scorecards.tab('leakage')).click()
    const leakage = await mz.get<ProviderReport>('/api/reports/providers', { query: { view: 'LEAKAGE' } })
    for (const row of rows(leakage.rows)) await expect(page.getByTestId(S.scorecards.leakageRow(str(row, 'providerCode')))).toBeVisible()

    await page.getByTestId(S.scorecards.tab('balance-tieout')).click()
    const tieout = await mz.get<ProviderReport>('/api/reports/providers', { query: { view: 'BALANCE_TIEOUT' } })
    const nile = rowWhere(rows(tieout.rows), 'providerCode', SEED.providers.nile)
    expect(field(nile, 'flagged'), 'NILE tie-out flagged').toBe(true)
    expect(num(nile, 'differenceMinor'), 'NILE difference = labels').toBe(Number(label(labels, LABEL.nileTieoutDifferenceMinor)))
    const kinds = rows(nile, 'differences').map((difference) => field(difference, 'kind'))
    expect(kinds).toEqual(expect.arrayContaining(['MISSING_IN_REPORT', 'AMOUNT']))
    expect(rows(nile, 'differences').some((difference) => field(difference, 'kind') === 'AMOUNT' && String(field(difference, 'orderNumber') ?? field(difference, 'awb')).includes('SB8196'))).toBe(true)
    await expect(page.getByTestId(S.scorecards.tieoutFlagged(SEED.providers.nile))).toBeVisible()
    await expect(page.getByTestId(S.scorecards.tieoutRow(SEED.providers.nile))).toBeVisible()

    await page.goto('/app/print/reports/leakage')
    await expect(page.locator(S.printRoot)).toBeVisible()
  })
})
