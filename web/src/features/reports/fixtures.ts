/**
 * Realistic payloads of the reporting endpoints for the lane's tests (shapes of ./api-types.ts; story values from SPEC
 * 6.1: EG01 "Sahra Botanicals Egypt (fictional)", EGP, business date 2026-12-02, Swift / Nile / ShipHub). Test-only.
 */
import type {
  CashAtCourierAging,
  Cockpit,
  ExportJob,
  ReconciliationStatus,
  StatementOfAccount,
  WaterfallReport,
} from '@/features/reports/api-types'

export const SWIFT_ID = '00000000-0000-0000-0005-000000000011'
export const NILE_ID = '00000000-0000-0000-0005-000000000012'
export const SHIPHUB_ID = '00000000-0000-0000-0005-000000000013'

export const COCKPIT: Cockpit = {
  asOfDate: '2026-12-02',
  currency: 'EGP',
  tiles: [
    { key: 'recovered-this-month', amountMinor: 0 },
    { key: 'cash-at-banks', amountMinor: 184_250_075 },
    { key: 'cash-at-couriers', amountMinor: 41_873_520 },
    { key: 'in-transit', amountMinor: 9_640_210 },
    { key: 'unexplained-cod-gap', amountMinor: 3_231_950 },
    { key: 'claims-expiring', count: 1, amountMinor: 18_240, hint: 'Nile FEE_OVERCHARGE closes within 5 business days' },
    { key: 'pending-approvals', count: 2 },
  ],
}

/** Bands sum to the total: 6,123,450 + 12,500,000 + 61,000,000 + 15,000,000 + 1,250,000 − 340,000 + 3,231,950. */
export const WATERFALL_NOVEMBER: WaterfallReport = {
  period: '2026-11',
  from: '2026-11-01',
  to: '2026-11-30',
  currency: 'EGP',
  totalMinor: 98_765_400,
  bands: [
    { key: 'fees', amountMinor: 6_123_450 },
    { key: 'in-transit', amountMinor: 12_500_000 },
    { key: 'banked', amountMinor: 61_000_000 },
    { key: 'at-courier', amountMinor: 15_000_000 },
    { key: 'exchanges', amountMinor: 1_250_000 },
    { key: 'return-pickups', amountMinor: -340_000 },
    { key: 'unexplained', amountMinor: 3_231_950 },
  ],
}

export const WATERFALL_TO_DATE: WaterfallReport = { ...WATERFALL_NOVEMBER, period: null, from: '2026-11-01', to: '2026-12-02' }

export const AGING: CashAtCourierAging = {
  asOfDate: '2026-12-02',
  currency: 'EGP',
  totalMinor: 41_873_520,
  buckets: [
    { key: '0-7', fromBd: 0, toBd: 7, amountMinor: 20_000_000 },
    { key: '8-14', fromBd: 8, toBd: 14, amountMinor: 12_000_000 },
    { key: '15-30', fromBd: 15, toBd: 30, amountMinor: 8_641_570 },
    { key: '31+', fromBd: 31, toBd: null, amountMinor: 1_231_950 },
  ],
  providers: [
    {
      providerPartyId: SWIFT_ID,
      providerCode: 'SWIFT',
      providerName: 'Swift Courier (fictional)',
      totalMinor: 25_873_520,
      count: 300,
      buckets: [
        { key: '0-7', amountMinor: 12_000_000 },
        { key: '8-14', amountMinor: 7_000_000 },
        { key: '15-30', amountMinor: 5_641_570 },
        { key: '31+', amountMinor: 1_231_950 },
      ],
    },
    {
      providerPartyId: NILE_ID,
      providerCode: 'NILE',
      providerName: 'نايل إكسبريس',
      totalMinor: 16_000_000,
      count: 212,
      buckets: [
        { key: '0-7', amountMinor: 8_000_000 },
        { key: '8-14', amountMinor: 5_000_000 },
        { key: '15-30', amountMinor: 3_000_000 },
        { key: '31+', amountMinor: 0 },
      ],
    },
  ],
}

export const SOA_SWIFT: StatementOfAccount = {
  partyId: SWIFT_ID,
  partyCode: 'SWIFT',
  partyNameEn: 'Swift Courier (fictional)',
  partyNameAr: 'سويفت كورير',
  from: '2026-11-01',
  to: '2026-11-30',
  currency: 'EGP',
  openingBalanceMinor: 30_412_300,
  closingBalanceMinor: 25_873_520,
  lines: [
    {
      date: '2026-11-02',
      documentType: 'BANK_RECEIPT',
      documentRef: 'SWF-2026-09',
      description: 'تحويل سويفت كورير SWF-2026-09',
      journalId: '7a000000-0000-4000-8000-000000000001',
      debitMinor: 0,
      creditMinor: 9_538_780,
      balanceMinor: 20_873_520,
    },
    {
      date: '2026-11-15',
      documentType: 'DELIVERY',
      documentRef: 'SW40320058',
      description: '=HYPERLINK("http://example.invalid")',
      debitMinor: 5_000_000,
      creditMinor: 0,
      balanceMinor: 25_873_520,
    },
  ],
  aging: [{ key: '31+', fromBd: 31, toBd: null, amountMinor: 1_231_950 }],
}

export const RECON: ReconciliationStatus = {
  asOfDate: '2026-12-02',
  currency: 'EGP',
  rows: [
    { source: null, strategy: null, matchedCount: 9, lineCount: 14, matchedMinor: 40_000_000 },
    { source: 'DTB-EGP', sourceName: 'Delta Trust Bank (fictional)', strategy: 'EXACT_REFERENCE', matchedCount: 4, lineCount: 4, matchedMinor: 22_000_000 },
    { source: 'DTB-EGP', strategy: null, matchedCount: 4, lineCount: 5, matchedMinor: 22_000_000 },
    { source: 'PCB-EGP', sourceName: 'Pyramid Commercial Bank (fictional)', strategy: 'SUBSET_SUM', matchedCount: 1, lineCount: 1, matchedMinor: 3_000_000 },
    { source: 'PCB-EGP', strategy: 'EXACT_REFERENCE', matchedCount: 4, lineCount: 8, matchedMinor: 15_000_000 },
    { source: 'PCB-EGP', strategy: null, matchedCount: 5, lineCount: 9, matchedMinor: 18_000_000 },
  ],
  reviewQueue: { waiting: 1, ambiguous: 1, oldestProposedOn: '2026-12-02' },
  leftovers: [{ key: '0-7', fromBd: 0, toBd: 7, amountMinor: 2_150_000 }],
}

export const EXPORT_ID = '5e000000-0000-4000-8000-000000000001'
export const DOCUMENT_ID = '5d000000-0000-4000-8000-000000000001'

export const EXPORT_READY: ExportJob = {
  id: EXPORT_ID,
  target: 'GENERIC_CSV',
  period: '2026-11',
  state: 'READY',
  documentId: DOCUMENT_ID,
  fileName: 'mizan-EG01-2026-11-v1.csv',
  checksumSha256: '9f2c4e0d7b1a6c3e8f5d2a9b0c7e4f1a3d6b8c0e2f4a6b8d0c2e4f6a8b0d2c4e',
  lineCount: 184,
  createdAt: '2026-12-12T10:15:00Z',
  createdBy: '01a27e1a-0000-7000-8000-000000000001',
  mode: 'FINANCE_OPS',
  tieOut: {
    matches: true,
    currency: 'EGP',
    rows: [
      { accountCode: '1150', accountName: 'Cash at courier', exportedMinor: 41_873_520, ledgerMinor: 41_873_520, differenceMinor: 0 },
      { accountCode: '1160', accountName: 'Remittance in transit', exportedMinor: 9_640_210, ledgerMinor: 9_640_210, differenceMinor: 0 },
    ],
    excluded: null,
  },
}
