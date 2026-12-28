import { expect, test, type Page } from '@playwright/test'
import {
  api,
  assertAiOff,
  axeCheck,
  demoFile,
  entityIdOf,
  eventually,
  expectMoney,
  expectNoAiControls,
  expectState,
  field,
  listAll,
  minor,
  num,
  openDemo,
  present,
  qualifier as q,
  R2C_STEPS,
  responseOf,
  rows,
  rowWhere,
  SEED,
  statementOfImport,
  str,
  switchEntity,
  shot,
  switchPersona,
  uploadFile,
  uploadImport,
  waitForPendingApproval,
  withEntity,
  type Bill,
  type BillSummary,
  type CashPosition,
  type EvidenceResult,
  type ExceptionItem,
  type Forecast,
  type InvariantCheck,
  type Json,
  type MarginReport,
  type Me,
  type MizanApi,
  type OpenItem,
  type Order,
  type OrderMargin,
  type Product,

  type StatementSettlement,
  type TrialBalance,
} from '../support/index'

// PRODUCT 11 "Acceptance tour: e2e/tours/r2c-cash-and-margin.spec.ts", detailed by docs/spec/r2c.md section 10. Fresh
// sandbox of the going-live scenario (EG01 and SA01). Fixed story values from r2c 9.4 and 9.6 (labels R2C-01..14).
//
// Test ids: r2c 8's key test ids; ids it leaves open are this lane's (LANE), for the web lanes' TESTIDS.md. Qualifiers
// follow the R1 convention (kebab case), except categories and components, which are API codes and stay as they are
// (`treasury-outflow-PAYROLL-week-2`, `profitability-order-component-REVENUE`), as r2c 8 writes them.
const S = {
  commerce: {
    filterChannel: 'commerce-filter-channel',
    orderRow: (orderId: string) => `orders-row-${orderId}`,
    hop: (kind: string) => `commerce-journey-hop-${q(kind)}`,
    hopState: (kind: string) => `commerce-journey-hop-${q(kind)}-state`,
  },
  ksa: {
    upload: 'tax-ksa-upload',
    status: 'tax-ksa-status',
    check: (code: string) => `tax-ksa-check-${code}`,
    qrBill: 'tax-ksa-qr-bill',
    qrText: 'tax-ksa-qr-text',
    qrSubmit: 'tax-ksa-qr-submit',
    list: 'tax-ksa-list',
  },
  exceptions: { type: (type: string) => `disputes-exception-type-${type}` },
  bills: { row: (vendorInvoiceNumber: string) => `bill-row-${q(vendorInvoiceNumber)}`, submit: 'bill-submit', approve: 'bill-approve', state: 'bill-state' },
  landed: { table: 'profitability-landed-table', row: (sku: string) => `profitability-landed-row-${q(sku)}` },
  treasury: {
    chart: 'treasury-forecast-chart',
    week: (n: number) => `treasury-week-${n}`,
    outflow: (category: string, n: number) => `treasury-outflow-${category}-week-${n}`,
    scenarioProvider: 'treasury-scenario-provider',
    scenarioDays: 'treasury-scenario-days',
    scenarioCompare: 'treasury-scenario-compare',
    scenarioBase: (n: number) => `treasury-scenario-week-${n}-base`,
    scenarioVaried: (n: number) => `treasury-scenario-week-${n}-varied`,
    groupTile: 'treasury-group-tile',
    groupEntity: (code: string) => `treasury-group-entity-${q(code)}`,
    groupRateSource: (code: string) => `treasury-group-rate-source-${q(code)}`,
    groupTotal: 'treasury-group-total',
  },
  profitability: {
    table: 'profitability-table',
    presetCourierMethod: 'profitability-preset-courier-method',
    drawer: 'profitability-order-drawer',
    component: (component: string) => `profitability-order-component-${component}`,
    provenance: (component: string) => `profitability-order-provenance-${component}`,
  },
  trialBalance: { balanced: 'trial-balance-balanced' },
} as const

const STEPS = R2C_STEPS

/** r2c 9.4 and 9.6: the story's fixed values. */
const R2C = {
  ksa: 'SA01',
  orderA: { number: 'SA-10482', hops: [['DELIVERY', '2026-11-24'], ['WALLET_CREDIT', '2026-11-26'], ['PAYOUT', '2026-11-29'], ['BANK', '2026-11-30']] as const, payoutRef: 'SAL-PO-20261129' },
  orderB: { number: 'SA-10517' },
  sallaWallet: 'salla-wallet-2026-12-02.csv',
  ubl: { file: 'rsf-inv-2026-1187.xml', invoice: 'RSF-INV-2026-1187', consignment: 'CN-SA-2026-007', netMinor: minor('5,450.00'), vatMinor: minor('817.50') },
  qrValid: { bill: 'JCC-5521', file: 'jcc-5521-qr.txt' },
  qrMismatch: { bill: 'NP-88213', file: 'np-88213-qr.txt' },
  kemetPayout: 'kemetpay-payout-2026-12-01.csv',
  alxStatement: 'alx-statement-2026-12-01.csv',
  payoutKey: 'PAYOUT:KEMETPAY:KP-PO-20261201',
  chargeback: { key: 'CHARGEBACK:KEMETPAY:CB-2026-0457', exposureMinor: minor('1,070.00') },
  feeMismatch: { key: 'GWFEE:KEMETPAY:KP-TX-91040001', exposureMinor: minor('17.78') },
  souqly: { file: 'souqly-statement-2026-11-22.xlsx', apKey: 'PROVIDER_AP:SOUQLY:SQ-20261115', apMinor: 231_840, payoutKey: 'PAYOUT:SOUQLY:SQ-20261122', netMinor: 690_415, reserveKey: 'RESERVE:SOUQLY:SQ-20261101' },
  landed: {
    before: { 'SB-SRM-001': 3701, 'SB-SRM-002': 3203, 'SB-MST-002': 2845, 'SB-SUN-001': 3075 } as Record<string, number>,
    after: { 'SB-SRM-001': 4372, 'SB-SRM-002': 3873, 'SB-MST-002': 3526, 'SB-SUN-001': 3740 } as Record<string, number>,
    effectiveFrom: '2026-12-02',
  },
  forecast: { week1: ['2026-12-02', '2026-12-05'], week2: ['2026-12-06', '2026-12-12'], week3: ['2026-12-13', '2026-12-19'], week13End: '2027-02-27' },
  drillOrder: 'SB9104',
  group: { rate: 13.0425, source: 'FX_MOCK', rateDate: '2026-12-02' },
} as const

// ---------------------------------------------------------------------------------------------------------------

async function orderByNumber(mz: MizanApi, number: string): Promise<Order> {
  const orders = await listAll<Order>(mz, '/api/orders', { q: number, size: 200 }, 5)
  return present(orders.find((order) => order.orderNumber.replace(/^#/, '') === number), `order ${number}`)
}

/** The R2c hops of a shipment's money journey (r2c 7.6; `hops` is additive to R1's MoneyJourney). */
async function hopsOf(mz: MizanApi, shipmentId: string): Promise<Json[]> {
  return rows(await mz.get<Json>(`/api/shipments/${shipmentId}/money-journey`), 'hops')
}

async function billByVendorNumber(mz: MizanApi, vendorInvoiceNumber: string): Promise<Bill> {
  const summary = await eventually(
    async () => (await listAll<BillSummary>(mz, '/api/bills', { q: vendorInvoiceNumber, size: 200 })).find((bill) => bill.vendorInvoiceNumber === vendorInvoiceNumber),
    (bill) => !!bill,
    { message: `bill ${vendorInvoiceNumber}` },
  )
  return mz.get<Bill>(`/api/bills/${present(summary?.id, 'bill id')}`)
}

async function openItem(mz: MizanApi, itemKey: string): Promise<OpenItem | undefined> {
  return (await listAll<OpenItem>(mz, '/api/open-items', { itemKey, state: 'ALL' })).find((item) => item.itemKey === itemKey)
}

async function landedCosts(mz: MizanApi): Promise<Record<string, Product>> {
  const products = await listAll<Product>(mz, '/api/products', { include: 'costs', costSource: 'LANDED', size: 200 })
  return Object.fromEntries(products.map((product) => [product.sku, product]))
}

/** Uploads a KSA evidence form and returns the E5 answer. */
async function qrCheck(page: Page, mz: MizanApi, bill: Bill, file: string): Promise<EvidenceResult> {
  await page.getByTestId(S.ksa.qrBill).selectOption(present(bill.id, 'bill id'))
  await page.getByTestId(S.ksa.qrText).fill((await demoFile(mz, file)).buffer.toString('utf8').trim())
  return (await responseOf<EvidenceResult>(page, 'POST', '/api/e-invoices', () => page.getByTestId(S.ksa.qrSubmit).click(), { expectStatus: [200, 201] })).data
}

function checkStatus(result: EvidenceResult, code: string): unknown {
  return field(rowWhere(rows(result.checks), 'code', code), 'outcome')
}

// ---------------------------------------------------------------------------------------------------------------

test('R2c: cash and margin', { tag: ['@tour', '@r2', '@r2c'] }, async ({ page }) => {
  test.setTimeout(25 * 60_000)
  const mz = api(page)
  let me!: Me
  let eg01!: string
  let sa01!: string
  let ksa!: MizanApi
  let egypt!: MizanApi

  await test.step(STEPS[0], async () => {
    await page.goto('/')
    await assertAiOff(page)
    me = await openDemo(page, 'analyst')
    expect(me.tenant?.asOfDate).toBe(SEED.businessDate)
    eg01 = entityIdOf(me, SEED.entity.code)
    sa01 = entityIdOf(me, R2C.ksa)
    ksa = withEntity(mz, sa01)
    egypt = withEntity(mz, eg01)
    await switchEntity(page, R2C.ksa)

    const orderA = await orderByNumber(ksa, R2C.orderA.number)
    expect(orderA.channel).toBe('SALLA')
    await page.goto('/app/orders')
    await page.getByTestId(S.commerce.filterChannel).selectOption('SALLA')
    await page.getByTestId(S.commerce.orderRow(orderA.id)).click()
    const hopsA = await hopsOf(ksa, present(orderA.forwardShipment?.id, 'shipment of order A'))
    for (const [kind, on] of R2C.orderA.hops) {
      const hop = rowWhere(hopsA, 'kind', kind)
      expect([field(hop, 'state'), field(hop, 'on')], `order A hop ${kind}`).toEqual(['DONE', on])
      await expectState(page.getByTestId(S.commerce.hopState(kind)), 'DONE')
    }
    expect(String(field(rowWhere(hopsA, 'kind', 'PAYOUT'), 'reference'))).toContain(R2C.orderA.payoutRef)
    await expect(page.getByTestId(S.commerce.hop('PAYOUT'))).toContainText(R2C.orderA.payoutRef)
    await axeCheck(page, 'money-journey-ksa')

    const fileId = await uploadImport(page, mz, R2C.sallaWallet)
    const wallet = await statementOfImport(ksa, fileId, ['POSTED', 'BANKED', 'CLOSED'])
    expect([wallet.kind, wallet.statementDate]).toEqual(['WALLET', '2026-12-02'])

    const orderB = await orderByNumber(ksa, R2C.orderB.number)
    const hopsB = await eventually(
      () => hopsOf(ksa, present(orderB.forwardShipment?.id, 'shipment of order B')),
      (hops) => field(hops.find((hop) => field(hop, 'kind') === 'PAYOUT'), 'state') === 'DONE',
      { message: 'order B payout hop' },
    )
    expect(['WALLET_CREDIT', 'PAYOUT', 'BANK'].map((kind) => field(rowWhere(hopsB, 'kind', kind), 'state'))).toEqual(['DONE', 'DONE', 'PENDING'])
  })

  await test.step(STEPS[1], async () => {
    await switchPersona(page, 'accountant')
    await switchEntity(page, R2C.ksa)
    await page.goto('/app/e-invoices/ksa')
    await expectNoAiControls(page)
    const ubl = await responseOf<EvidenceResult>(page, 'POST', '/api/e-invoices', async () => uploadFile(page, S.ksa.upload, await demoFile(ksa, R2C.ubl.file)), { expectStatus: 201 })
    expect(ubl.data.evidenceStatus).toBe('VALID')
    for (const check of rows(ubl.data.checks)) expect(['PASS', 'NOT_APPLICABLE'], `UBL check ${field(check, 'code')}`).toContain(field(check, 'outcome'))
    await expectState(page.getByTestId(S.ksa.status), 'VALID')
    const draft = await billByVendorNumber(ksa, R2C.ubl.invoice)
    expect([draft.state, draft.netMinor, draft.vatMinor, draft.consignmentRef]).toEqual(['DRAFT', R2C.ubl.netMinor, R2C.ubl.vatMinor, R2C.ubl.consignment])
    // the draft is written by a job after the upload's answer; the stored document then carries its bill
    await eventually(() => listAll<Json>(ksa, '/api/e-invoices', { countryPack: 'KSA', size: 200 }), (list) => list.some((item) => field(item, 'billId') === draft.id), { message: 'the UBL document to link its draft bill' })
    await axeCheck(page, 'ksa-evidence')

    const valid = await qrCheck(page, mz, await billByVendorNumber(ksa, R2C.qrValid.bill), R2C.qrValid.file)
    expect(valid.evidenceStatus).toBe('VALID')
    const mismatch = await qrCheck(page, mz, await billByVendorNumber(ksa, R2C.qrMismatch.bill), R2C.qrMismatch.file)
    expect(mismatch.evidenceStatus).toBe('MISMATCH')
    for (const code of ['QR_TOTAL_MATCHES_BILL', 'QR_VAT_MATCHES_BILL']) {
      expect(checkStatus(mismatch, code), code).toBe('FAIL')
      await expectState(page.getByTestId(S.ksa.check(code)), 'FAIL')
    }
  })

  await test.step(STEPS[2], async () => {
    await switchPersona(page, 'analyst')
    await switchEntity(page, SEED.entity.code)
    const payoutFile = await uploadImport(page, mz, R2C.kemetPayout)
    const payout = await statementOfImport(egypt, payoutFile, ['POSTED', 'BANKED', 'CLOSED'])
    const settlement = await egypt.get<StatementSettlement>(`/api/statements/${payout.id}/settlement`)
    const captures = rows(field(settlement, 'lines.items') ?? field(settlement, 'lines')).filter((line) => field(line, 'lineKind') === 'CAPTURE')
    expect(captures.length, 'capture lines').toBeGreaterThan(0)
    for (const line of captures) expect(String(field(line, 'orderNumber')), 'every capture names its order').toMatch(/SB9\d{3}/)

    const bankFile = await uploadImport(page, mz, R2C.alxStatement)
    await statementOfImport(egypt, bankFile, ['POSTED', 'MATCHED', 'BANKED', 'CLOSED'])
    await eventually(() => openItem(egypt, R2C.payoutKey), (item) => item?.balanceMinor === 0, { message: `${R2C.payoutKey} matched to the ALX credit` })
    await eventually(() => egypt.get<Json>(`/api/statements/${payout.id}`, { query: { limit: 1 } }), (detail) => field(detail, 'statement.state') === 'BANKED', { message: 'the payout to be BANKED' })
    for (const prefix of ['DEPOSIT:', 'PSPTX:']) {
      const items = (await listAll<OpenItem>(egypt, '/api/open-items', { keyPrefix: prefix.slice(0, -1), q: 'SB9087' })).filter((item) => (item.itemKey ?? '').includes(prefix))
      for (const item of items) expect(item.balanceMinor, `${item.itemKey} closed`).toBe(0)
    }

    await page.goto('/app/exceptions')
    const exceptions = await listAll<ExceptionItem>(egypt, '/api/exceptions', { size: 200 })
    const chargeback = present(exceptions.find((item) => item.type === 'CHARGEBACK' && item.evidenceKey === R2C.chargeback.key), R2C.chargeback.key)
    expect(chargeback.exposureMinor).toBe(R2C.chargeback.exposureMinor)
    const feeMismatch = present(exceptions.find((item) => item.type === 'GATEWAY_FEE_MISMATCH' && item.evidenceKey === R2C.feeMismatch.key), R2C.feeMismatch.key)
    expect(feeMismatch.exposureMinor).toBe(R2C.feeMismatch.exposureMinor)
    await expect(page.getByTestId(S.exceptions.type('CHARGEBACK')).first()).toBeVisible()
    await expect(page.getByTestId(S.exceptions.type('GATEWAY_FEE_MISMATCH')).first()).toBeVisible()
  })

  await test.step(STEPS[3], async () => {
    const before = present(await openItem(egypt, R2C.souqly.apKey), R2C.souqly.apKey)
    expect([before.side, -(before.balanceMinor ?? 0)]).toEqual(['CREDIT', R2C.souqly.apMinor])
    const fileId = await uploadImport(page, mz, R2C.souqly.file)
    const week = await statementOfImport(egypt, fileId, ['POSTED', 'BANKED', 'CLOSED'])
    expect(week.kind).toBe('MARKETPLACE')
    await page.goto(`/app/statements/${week.id}`)
    await eventually(() => openItem(egypt, R2C.souqly.apKey), (item) => item?.balanceMinor === 0, { message: `${R2C.souqly.apKey} to close` })
    const statements = await listAll<Json>(egypt, '/api/statements', { size: 200 })
    expect(field(statements.find((statement) => String(field(statement, 'statementKey')).endsWith('SQ-20261115')), 'state')).toBe('CLOSED')
    expect((await openItem(egypt, R2C.souqly.payoutKey))?.balanceMinor, `${R2C.souqly.payoutKey} = the week's net`).toBe(R2C.souqly.netMinor)
    expect((await openItem(egypt, R2C.souqly.reserveKey))?.balanceMinor, 'the reserve is released').toBe(0)
  })

  await test.step(STEPS[4], async () => {
    await switchPersona(page, 'accountant')
    await switchEntity(page, R2C.ksa)
    const before = await landedCosts(ksa)
    for (const [sku, cost] of Object.entries(R2C.landed.before)) expect(before[sku]?.unitCostMinor, `${sku} before the freight bill`).toBe(cost)

    const bill = await billByVendorNumber(ksa, R2C.ubl.invoice)
    await page.goto('/app/bills')
    await page.getByTestId(S.bills.row(R2C.ubl.invoice)).click()
    await responseOf(page, 'POST', `/api/bills/${bill.id}/transitions`, () => page.getByTestId(S.bills.submit).click())
    const approval = await waitForPendingApproval(ksa, 'BILL', present(bill.id, 'bill id'))
    await switchPersona(page, 'finance_manager')
    await switchEntity(page, R2C.ksa)
    await page.goto('/app/bills')
    await page.getByTestId(S.bills.row(R2C.ubl.invoice)).click()
    await responseOf(page, 'POST', `/api/approval-requests/${approval.id}/decisions`, () => page.getByTestId(S.bills.approve).click())

    const after = await eventually(
      () => landedCosts(ksa),
      (costs) => Object.entries(R2C.landed.after).every(([sku, cost]) => costs[sku]?.unitCostMinor === cost),
      { message: 'the LANDED rows after the freight bill' },
    )
    for (const sku of Object.keys(R2C.landed.after)) expect(after[sku]?.costEffectiveFrom).toBe(R2C.landed.effectiveFrom)
    await page.goto('/app/profitability/landed-costs')
    await expect(page.getByTestId(S.landed.table)).toBeVisible()
    for (const sku of Object.keys(R2C.landed.after)) await expect(page.getByTestId(S.landed.row(sku))).toBeVisible()
  })

  await test.step(STEPS[5], async () => {
    await switchPersona(page, 'treasurer')
    await switchEntity(page, SEED.entity.code)
    const forecast = await egypt.get<Forecast>('/api/treasury/forecast')
    const weeks = rows(forecast.weeks)
    expect([forecast.kind, forecast.asOf, weeks.length]).toEqual(['SNAPSHOT', SEED.businessDate, 13])
    expect([field(weeks[0], 'start'), field(weeks[0], 'end')]).toEqual([...R2C.forecast.week1])
    expect([field(weeks[1], 'start'), field(weeks[1], 'end')]).toEqual([...R2C.forecast.week2])
    expect([field(weeks[2], 'start'), field(weeks[2], 'end')]).toEqual([...R2C.forecast.week3])
    expect(field(weeks[12], 'end')).toBe(R2C.forecast.week13End)
    for (const week of weeks) {
      const [p10, p50, p90] = ['p10Minor', 'p50Minor', 'p90Minor'].map((band) => num(week, `inflows.${band}`))
      expect(p10 <= p50 && p50 <= p90, `week ${field(week, 'week')} bands ordered`).toBe(true)
    }
    const categories = new Set(weeks.flatMap((week) => rows(week, 'outflows.byCategory').map((row) => field(row, 'category'))))
    expect([...categories]).toEqual(expect.arrayContaining(['PAYROLL', 'VAT']))

    await page.goto('/app/treasury/forecast')
    await expect(page.getByTestId(S.treasury.chart)).toBeVisible()
    for (let n = 1; n <= 13; n += 1) await expect(page.getByTestId(S.treasury.week(n))).toBeVisible()
    const payrollWeek = present(weeks.find((week) => rows(week, 'outflows.byCategory').some((row) => field(row, 'category') === 'PAYROLL')), 'a payroll week')
    const vatWeek = present(weeks.find((week) => rows(week, 'outflows.byCategory').some((row) => field(row, 'category') === 'VAT')), 'a VAT week')
    await expect(page.getByTestId(S.treasury.outflow('PAYROLL', num(payrollWeek, 'week')))).toBeVisible()
    await expect(page.getByTestId(S.treasury.outflow('VAT', num(vatWeek, 'week')))).toBeVisible()
    await axeCheck(page, 'treasury-forecast')
    await shot(page, 'treasury-forecast')

    const nile = present((await listAll<Json>(egypt, '/api/providers', { size: 200 })).find((provider) => field(provider, 'code') === SEED.providers.nile), 'NILE')
    await page.getByTestId(S.treasury.scenarioProvider).selectOption(str(nile, 'id'))
    await page.getByTestId(S.treasury.scenarioDays).fill('5')
    const compared = await responseOf<Forecast>(page, 'GET', '/api/treasury/forecast', () => page.getByTestId(S.treasury.scenarioCompare).click())
    const nileP50 = (side: 'base' | 'varied', week: number) =>
      num(rowWhere(rows(rowWhere(rows(compared.data.scenario, `${side}.weeks`), 'week', week), 'inflows.byProvider'), 'providerCode', SEED.providers.nile), 'p50Minor')
    expect(nileP50('varied', 2), 'week 2 NILE P50 falls').toBeLessThan(nileP50('base', 2))
    expect(nileP50('varied', 3), 'week 3 NILE P50 rises').toBeGreaterThan(nileP50('base', 3))
    for (const n of [2, 3]) {
      await expect(page.getByTestId(S.treasury.scenarioBase(n))).toBeVisible()
      await expect(page.getByTestId(S.treasury.scenarioVaried(n))).toBeVisible()
    }
  })

  await test.step(STEPS[6], async () => {
    await switchPersona(page, 'owner')
    await switchEntity(page, SEED.entity.code)
    await page.goto('/app/profitability')
    const cube = await responseOf<MarginReport>(page, 'GET', '/api/profitability/margins', () => page.getByTestId(S.profitability.presetCourierMethod).click())
    const detailRows = (cube.data.rows ?? []).filter((row) => !Object.values((field(row, 'grouping') as Record<string, boolean>) ?? {}).some(Boolean))
    // Orders that never shipped (cancelled or pending) have no courier: they form one row without a provider key
    const shipped = detailRows.filter((row) => field(row, 'keys.provider'))
    expect(shipped.length, 'rows per provider x payment method').toBeGreaterThanOrEqual(3)
    for (const row of detailRows) {
      expect(field(row, 'keys.paymentMethod'), 'row keyed by payment method').toBeTruthy()
      expect(field(row, 'contributionMinor'), 'margin is computed').not.toBeNull()
    }
    await expect(page.getByTestId(S.profitability.table)).toBeVisible()
    await axeCheck(page, 'profitability')
    await shot(page, 'profitability')

    const order = await orderByNumber(egypt, R2C.drillOrder)
    const orderKey = `ORDER:${order.id}`
    await page.goto(`/app/profitability/orders/${encodeURIComponent(orderKey)}`)
    await expect(page.getByTestId(S.profitability.drawer)).toBeVisible()
    const margin = await egypt.get<OrderMargin>(`/api/profitability/orders/${encodeURIComponent(orderKey)}`)
    const components = rows(margin.lines).flatMap((line) => rows(line, 'components'))
    const provenance = (component: string) => field(components.find((entry) => field(entry, 'component') === component) ?? {}, 'provenance')
    for (const component of ['REVENUE', 'COGS', 'PAYMENT_FEE']) {
      expect(provenance(component), component).toBe('ACTUAL')
      await expectState(page.getByTestId(S.profitability.provenance(component)), 'ACTUAL')
    }
    expect(provenance('SHIPPING_FEE')).toBe('ESTIMATED')
    await expectState(page.getByTestId(S.profitability.provenance('SHIPPING_FEE')), 'ESTIMATED')

    const position = await egypt.get<CashPosition>('/api/treasury/cash-position')
    const ksa = rowWhere(rows(field(position, 'group.entities')), 'code', R2C.ksa)
    expect([field(ksa, 'rate'), field(ksa, 'rateSource'), field(ksa, 'rateDate')]).toEqual([R2C.group.rate, R2C.group.source, R2C.group.rateDate])
    expect(field(position, 'group.eliminations')).toBe('NONE')
    await page.goto('/app')
    const tile = page.getByTestId(S.treasury.groupTile)
    await expect(page.getByTestId(S.treasury.groupRateSource(R2C.ksa))).toContainText(R2C.group.source)
    await expect(page.getByTestId(S.treasury.groupRateSource(R2C.ksa))).toContainText('2 Dec 2026')
    await expectMoney(page.getByTestId(S.treasury.groupEntity(R2C.ksa)).locator('[data-currency="EGP"]'), num(ksa, 'convertedMinor'))
    await expect(tile).toContainText('No eliminations')

    // r2c 10 step 8: closing checks per entity (auditor).
    await switchPersona(page, 'auditor')
    for (const [code, entity] of [[SEED.entity.code, eg01], [R2C.ksa, sa01]] as const) {
      const invariants = await mz.get<InvariantCheck[]>('/api/invariants', { entity })
      for (const check of invariants) expect(check.violations, `${code} invariant ${check.check}`).toBe(0)
      const trialBalance = await mz.get<TrialBalance>('/api/ledger/trial-balance', { entity })
      expect(trialBalance.totalDebitMinor, `${code} trial balance`).toBe(trialBalance.totalCreditMinor)
      await switchEntity(page, code)
      await page.goto('/app/trial-balance')
      await expectState(page.getByTestId(S.trialBalance.balanced), 'BALANCED')
    }
  })
})
