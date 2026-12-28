import type { CashPosition, Forecast, ForecastWeek } from './api-types'

export const NILE = '00000000-0000-0000-0005-000000000101'
export const SWIFT = '00000000-0000-0000-0005-000000000102'
export const RUN = '01a2c000-0000-7000-8000-000000000001'
export const BACKTEST = '01a2c000-0000-7000-8000-000000000002'

function week(n: number, nile: number, swift: number, outflows: { category: string; amountMinor: number }[] = []): ForecastWeek {
  const start = new Date(Date.UTC(2026, 11, n === 1 ? 2 : 6 + (n - 2) * 7))
  const end = new Date(Date.UTC(2026, 11, 5 + (n - 1) * 7))
  const total = nile + swift
  const out = outflows.reduce((s, o) => s + o.amountMinor, 0)
  return {
    week: n,
    start: start.toISOString().slice(0, 10),
    end: end.toISOString().slice(0, 10),
    inflows: {
      p10Minor: total - 1000,
      p50Minor: total,
      p90Minor: total + 1000,
      meanMinor: total,
      byProvider: [
        { providerPartyId: NILE, providerCode: 'NILE', category: 'COURIER_REMITTANCE', p10Minor: nile, p50Minor: nile, p90Minor: nile, meanMinor: nile },
        { providerPartyId: SWIFT, providerCode: 'SWIFT', category: 'COURIER_REMITTANCE', p10Minor: swift, p50Minor: swift, p90Minor: swift, meanMinor: swift },
      ],
    },
    outflows: { totalMinor: out, byCategory: outflows.map((o) => ({ ...o, count: 1 })) },
    net: { p10Minor: total - out - 1000, p50Minor: total - out, p90Minor: total - out + 1000 },
    closing: { p10Minor: 100_000_000 - 1000 * n, p50Minor: 100_000_000, p90Minor: 100_000_000 + 1000 * n },
  }
}

export function weeks(shift = false): ForecastWeek[] {
  return Array.from({ length: 13 }, (_, i) => {
    const n = i + 1
    const nile = shift ? (n === 2 ? 100_000 : n === 3 ? 900_000 : 0) : n === 2 ? 800_000 : n === 3 ? 200_000 : 0
    const outflows = n === 1 ? [{ category: 'PAYROLL', amountMinor: 500_000 }] : n === 5 ? [{ category: 'VAT', amountMinor: 120_000 }] : []
    return week(n, nile, n === 2 ? 300_000 : 0, outflows)
  })
}

export function forecast(overrides: Partial<Forecast> = {}): Forecast {
  const w = weeks()
  return {
    runId: RUN,
    kind: 'SNAPSHOT',
    asOf: '2026-12-02',
    currency: 'EGP',
    state: 'COMPLETED',
    weeks: w,
    items: [
      { source: 'OPEN_ITEM', key: 'SHIPMENT:NE300112345', category: 'COURIER_REMITTANCE', providerPartyId: NILE, providerCode: 'NILE', amountMinor: 80_000, ageBd: 1, p10Date: '2026-12-06', p50Date: '2026-12-08', p90Date: '2026-12-10', p50Week: 2, overdue: false, reference: null },
      { source: 'OPEN_ITEM', key: 'SHIPMENT:NE300100001', category: 'COURIER_REMITTANCE', providerPartyId: NILE, providerCode: 'NILE', amountMinor: 5_000, ageBd: 30, p10Date: null, p50Date: null, p90Date: null, p50Week: null, overdue: true, reference: null },
    ],
    accuracy: null,
    scenario: null,
    run: {
      id: RUN,
      kind: 'SNAPSHOT',
      asOf: '2026-12-02',
      state: 'COMPLETED',
      currency: 'EGP',
      completedAt: '2026-12-02T08:00:00Z',
      snapshotSha256: 'a'.repeat(64),
      inputs: { overdue: { count: 1, amountMinor: 5_000 } },
      weeks: w,
      items: [],
      itemsTruncated: false,
      accuracy: {
        scoredThrough: '2026-11-21',
        weeks: [{ runWeekStart: '2026-11-15', week: 1, actualMinor: 1000, p10Minor: 800, p50Minor: 900, p90Minor: 1100, absErrorMinor: 100, withinBand: true }],
        wapeBp: 1000,
        coverageBp: 10000,
        weeksScored: 1,
        label: 'SIMULATED_HISTORY',
      },
    },
    runs: [
      { id: RUN, kind: 'SNAPSHOT', asOf: '2026-12-02', state: 'COMPLETED', inflowP50TotalMinor: 1_300_000, outflowTotalMinor: 620_000, closingP50Week13Minor: 100_000_000, overdueMinor: 5_000, wapeBp: null, coverageBp: null, weeksScored: 0, label: null },
      { id: BACKTEST, kind: 'BACKTEST', asOf: '2026-11-15', state: 'COMPLETED', inflowP50TotalMinor: 900, outflowTotalMinor: 0, closingP50Week13Minor: 0, overdueMinor: 0, wapeBp: 1000, coverageBp: 10000, weeksScored: 1, label: 'SIMULATED_HISTORY' },
    ],
    ...overrides,
  }
}

export const cashPosition: CashPosition = {
  asOf: '2026-12-02',
  entityId: '00000000-0000-0000-0004-000000000001',
  entityCode: 'EG01',
  currency: 'EGP',
  totalMinor: 100_120_000,
  totalBookMinor: 100_120_000,
  accounts: [
    { moneyAccountId: 'm1', code: 'PCB-EGP', name: 'PCB current', kind: 'BANK', bankName: 'PCB', ledgerAccountCode: '1110', currency: 'EGP', bookMinor: 100_120_000, bankClosingMinor: 100_000_000, bankStatementEnd: '2026-11-30', unmatchedCount: 2, unmatchedMinor: 120_000, differenceMinor: 120_000 },
  ],
  group: {
    currency: 'EGP',
    totalMinor: 113_162_500,
    eliminations: 'NONE',
    entities: [
      { entityId: 'e1', code: 'EG01', name: 'Sahra EG', currency: 'EGP', cashMinor: 100_120_000, rate: 1, rateDate: '2026-12-02', rateSource: 'SAME_CURRENCY', convertedMinor: 100_120_000, primary: true },
      { entityId: 'e2', code: 'SA01', name: 'Sahra KSA', currency: 'SAR', cashMinor: 1_000_000, rate: 13.0425, rateDate: '2026-12-02', rateSource: 'FX_MOCK', convertedMinor: 13_042_500, primary: false },
    ],
    missingRates: [],
  },
}
