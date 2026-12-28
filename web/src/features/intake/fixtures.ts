import type { ImportFile, ImportFileDetail, ImportFileGrid, ImportTemplate, Party, Statement, StatementDetail, StatementDiff, StatementSettlement, TemplateMappingResponse } from '@/features/intake/api'

/**
 * Realistic payloads for the intake tests, after docs/spec/generator.md (3.1 Swift CSV, 3.3 Nile XLSX new layout) and
 * SPEC 6 (seed parties). Amounts are minor units; dates are the demo's November 2026.
 */
export const NILE_PARTY: Party = { id: '00000000-0000-0000-0005-000000000002', kind: 'PROVIDER', code: 'NILE', nameEn: 'Nile Express (fictional)', nameAr: 'نايل إكسبريس' }
export const SWIFT_PARTY: Party = { id: '00000000-0000-0000-0005-000000000001', kind: 'PROVIDER', code: 'SWIFT', nameEn: 'Swift Courier (fictional)', nameAr: 'سويفت' }
export const PCB_PARTY: Party = { id: '00000000-0000-0000-0005-000000000010', kind: 'BANK', code: 'PCB', nameEn: 'Pyramid Commercial Bank (fictional)' }

export const SWIFT_FILE: ImportFile = {
  id: 'a1f0c000-0000-4000-8000-000000000001',
  entityId: '00000000-0000-0000-0004-000000000001',
  fileName: 'swift-statement-2026-10.csv',
  format: 'CSV',
  kind: 'REMITTANCE',
  counterpartyPartyId: SWIFT_PARTY.id,
  state: 'PUBLISHED',
  oracleMethod: 'SUMMARY_TOTALS',
  rowCount: 172,
  errorCount: 0,
  sizeBytes: 23_410,
  sha256Hex: '5f1d2c3b4a59687766554433221100ffeeddccbbaa99887766554433221100aa',
  statementId: 'b2f0c000-0000-4000-8000-000000000001',
  templateId: 'c3f0c000-0000-4000-8000-000000000001',
  templateVersion: 1,
  uploadedAt: '2026-12-02T09:00:00Z',
  stateChangedAt: '2026-12-02T09:00:04Z',
}

export const NILE_FILE: ImportFile = {
  id: 'a1f0c000-0000-4000-8000-000000000002',
  entityId: '00000000-0000-0000-0004-000000000001',
  fileName: 'nile-statement-2026-11-26.xlsx',
  format: 'XLSX',
  state: 'NEEDS_MAPPING',
  rowCount: 0,
  errorCount: 0,
  sizeBytes: 9_812,
  sha256Hex: '0011223344556677889900aabbccddeeff00112233445566778899aabbccddee',
  uploadedAt: '2026-12-02T09:05:00Z',
}

const DATA_SHEET = 'تفاصيل الشحنات'
const SUMMARY_SHEET = 'ملخص'

const cell = (column: string, value: string, type: 'TEXT' | 'NUMBER' = 'TEXT') => ({ column, value, canonical: value, type })

/** Nile V2 data sheet: two merged header rows, Arabic-Indic text amounts, negatives in parentheses. */
export const NILE_DATA_GRID: ImportFileGrid = {
  importFileId: NILE_FILE.id,
  format: 'XLSX',
  sheet: DATA_SHEET,
  sheets: [
    { name: DATA_SHEET, position: 0, hidden: false },
    { name: SUMMARY_SHEET, position: 1, hidden: false },
  ],
  mergedRegions: ['A1:A2', 'B1:E1', 'F1:F2', 'G1:J1', 'K1:L1'],
  rowCount: 4,
  truncated: false,
  rows: [
    { row: 1, cells: [cell('A', 'م'), cell('B', 'بيانات الشحنة'), cell('F', 'مبلغ التحصيل'), cell('G', 'الرسوم'), cell('K', 'الإجمالي')] },
    {
      row: 2,
      cells: [cell('B', 'رقم البوليصة'), cell('C', 'رقم الطلب'), cell('D', 'تاريخ التسليم'), cell('E', 'الحالة'), cell('G', 'الشحن'), cell('H', 'التحصيل'), cell('I', 'المرتجع'), cell('J', 'رفض الاستلام'), cell('K', 'الضريبة'), cell('L', 'الصافي')],
    },
    {
      row: 3,
      cells: [cell('A', '١'), cell('B', 'NE26112601'), cell('C', '٨١٩٦'), cell('D', '26/11/2026'), cell('E', 'تم التسليم'), cell('F', '١٬٢٥٠٫٠٠'), cell('G', '٥٥٫٠٠'), cell('H', '٩٫٣٨'), cell('I', '٠٫٠٠'), cell('J', '٠٫٠٠'), cell('K', '٩٫٠١'), cell('L', '١٬١٧٦٫٦١')],
    },
    {
      row: 4,
      cells: [cell('A', '٢'), cell('B', 'NE26112602'), cell('C', '٨٢٠١'), cell('D', '27/11/2026'), cell('E', 'رفض الاستلام'), cell('F', '٠٫٠٠'), cell('G', '٥٥٫٠٠'), cell('H', '٠٫٠٠'), cell('I', '٠٫٠٠'), cell('J', '٢٠٫٠٠'), cell('K', '١٠٫٥٠'), cell('L', '(٨٥٫٥٠)')],
    },
  ],
}

/** Nile V2 summary sheet: labels in A, values in B. */
export const NILE_SUMMARY_GRID: ImportFileGrid = {
  importFileId: NILE_FILE.id,
  format: 'XLSX',
  sheet: SUMMARY_SHEET,
  sheets: NILE_DATA_GRID.sheets,
  mergedRegions: [],
  rowCount: 8,
  truncated: false,
  rows: [
    { row: 1, cells: [cell('A', 'رقم الكشف'), cell('B', 'NE-20261126')] },
    { row: 2, cells: [cell('A', 'الفترة من'), cell('B', '26/11/2026')] },
    { row: 3, cells: [cell('A', 'الفترة إلى'), cell('B', '30/11/2026')] },
    { row: 4, cells: [cell('A', 'عدد الشحنات'), cell('B', '٢')] },
    { row: 5, cells: [cell('A', 'إجمالي التحصيل'), cell('B', '١٬٢٥٠٫٠٠')] },
    { row: 6, cells: [cell('A', 'إجمالي الرسوم'), cell('B', '١٣٩٫٣٨')] },
    { row: 7, cells: [cell('A', 'إجمالي الضريبة'), cell('B', '١٩٫٥١')] },
    { row: 8, cells: [cell('A', 'صافي المستحق'), cell('B', '١٬٠٩١٫١١')] },
  ],
}

export const NILE_DETAIL: ImportFileDetail = { file: NILE_FILE, drafts: [], errors: [{ row: 1, column: 'A', message: 'No stored template or baseline layout fits this file' }] }

/** The ACTIVE old-layout Nile template, whose value map the mapper reuses for the Arabic status texts. */
export const NILE_V1_TEMPLATE: ImportTemplate = {
  id: 'c3f0c000-0000-4000-8000-000000000002',
  familyId: 'c3f0c000-0000-4000-8000-0000000000f2',
  name: 'Nile Express XLSX (old layout)',
  kind: 'REMITTANCE',
  counterpartyPartyId: NILE_PARTY.id,
  format: 'XLSX',
  state: 'ACTIVE',
  source: 'SEED',
  templateVersion: 1,
  version: 3,
  dsl: {
    dslVersion: 1,
    format: 'XLSX',
    valueMaps: { STATUS: { 'تم التسليم': 'DELIVERED', 'رفض الاستلام': 'RETURNED_REFUSED', 'تسليم جزئي': 'PARTIALLY_DELIVERED' } },
  },
}

export function mappingResponse(outcome: 'VERIFIED' | 'UNVERIFIED' | 'REJECTED', templateVersion = 1): TemplateMappingResponse {
  return {
    template: {
      id: 'c3f0c000-0000-4000-8000-000000000099',
      familyId: 'c3f0c000-0000-4000-8000-0000000000f9',
      name: 'nile-statement-2026-11-26',
      kind: 'REMITTANCE',
      counterpartyPartyId: NILE_PARTY.id,
      format: 'XLSX',
      state: 'DRAFT',
      source: 'MAPPER',
      templateVersion,
      version: templateVersion,
      previewImportFileId: NILE_FILE.id,
      previewOutcome: outcome,
      spotCheckPassed: false,
    },
    preview: {
      importFileId: NILE_FILE.id,
      outcome,
      rowCount: 2,
      errorCount: 0,
      errors: [],
      header: { statementKey: 'NILE:NE-20261126', statementRef: 'NE-20261126', periodStart: '2026-11-26', periodEnd: '2026-11-30', currency: 'EGP', lineCount: 2, declaredNetMinor: 109_111, computedNetMinor: 109_111 },
      oracle: {
        method: 'SUMMARY_TOTALS',
        outcome,
        badge: 'Summary totals match',
        tiers: [{ method: 'SUMMARY_TOTALS', applicable: true, passed: outcome === 'VERIFIED' }],
        totals: [
          { total: 'LINE_COUNT', declared: 2, computed: 2, matches: true },
          { total: 'COD_TOTAL', declared: 125_000, computed: 125_000, matches: true },
          { total: 'NET_TOTAL', declared: 109_111, computed: outcome === 'VERIFIED' ? 109_111 : 108_000, matches: outcome === 'VERIFIED' },
        ],
      },
      sampleLines: [
        { lineNo: 1, sourceRow: 3, lineType: 'PARCEL', awb: 'NE26112601', txnDate: '2026-11-26', amountMinor: 117_661, currency: 'EGP', lineKey: 'NE26112601' },
        { lineNo: 2, sourceRow: 4, lineType: 'PARCEL', awb: 'NE26112602', txnDate: '2026-11-27', amountMinor: -8_550, currency: 'EGP', lineKey: 'NE26112602' },
      ],
      warnings: [],
    },
  }
}

export const NILE_STATEMENT: Statement = {
  id: 'b2f0c000-0000-4000-8000-000000000002',
  entityId: '00000000-0000-0000-0004-000000000001',
  importFileId: NILE_FILE.id,
  kind: 'REMITTANCE',
  counterpartyPartyId: NILE_PARTY.id,
  statementKey: 'NILE:NE-20261126',
  statementRef: 'NE-20261126',
  statementDate: '2026-11-30',
  periodStart: '2026-11-26',
  periodEnd: '2026-11-30',
  revision: 1,
  state: 'POSTED',
  currency: 'EGP',
  lineCount: 2,
  declaredNetMinor: 109_111,
  computedNetMinor: 109_111,
  oracleMethod: 'SUMMARY_TOTALS',
}

export const NILE_STATEMENT_DETAIL: StatementDetail = {
  statement: NILE_STATEMENT,
  declaredTotals: { LINE_COUNT: 2, NET_TOTAL: 109_111 },
  computedTotals: { LINE_COUNT: 2, NET_TOTAL: 109_111 },
  lines: { items: NILE_DATA_GRID.rows!.slice(2).map((_, index) => ({ id: `d0000000-0000-4000-8000-00000000000${index + 1}`, lineNo: index + 1, sourceRow: index + 3, lineType: 'PARCEL', awb: `NE2611260${index + 1}`, amountMinor: index === 0 ? 117_661 : -8_550, currency: 'EGP', txnDate: '2026-11-26' })) },
}

/** Settlement of the Nile statement: the planted delivery-fee overcharge on NE26112601 (55.00 charged, 40.00 expected). */
export const NILE_SETTLEMENT: StatementSettlement = {
  statementId: NILE_STATEMENT.id,
  statementKey: NILE_STATEMENT.statementKey,
  providerCode: 'NILE',
  currency: 'EGP',
  status: 'POSTED',
  footing: { foots: true, declaredNetMinor: 109_111, computedNetMinor: 109_111, differenceMinor: 0 },
  totals: { lineCount: 2, matchedCount: 2, unmatchedCount: 0, exceptionLineCount: 1 },
  lines: {
    items: [
      {
        id: 'e0000000-0000-4000-8000-000000000001',
        lineNo: 1,
        awb: 'NE26112601',
        orderNumber: 'SB8196',
        role: 'PARCEL',
        matchMethod: 'EXACT_AWB',
        shipmentId: 'f0000000-0000-4000-8000-000000000001',
        status: 'POSTED',
        currency: 'EGP',
        expectedCodMinor: 125_000,
        codCollectedMinor: 125_000,
        netMinor: 117_661,
        varianceMinor: 0,
        exceptionTypes: ['FEE_OVERCHARGE'],
        fees: { DELIVERY: { chargedMinor: 5_500, expectedMinor: 4_000, chargedVatMinor: 770, expectedVatMinor: 560 }, COD_COLLECTION: { chargedMinor: 938, expectedMinor: 938 } },
      },
    ],
  },
}

export const SWIFT_REV2: Statement = {
  ...NILE_STATEMENT,
  id: 'b2f0c000-0000-4000-8000-000000000003',
  counterpartyPartyId: SWIFT_PARTY.id,
  statementKey: 'SWIFT:SWF-2026-10',
  statementRef: 'SWF-2026-10',
  revision: 2,
  supersedesStatementId: 'b2f0c000-0000-4000-8000-000000000001',
  lineCount: 173,
  computedNetMinor: 7_590_097,
}

export const SWIFT_DIFF: StatementDiff = {
  statement: SWIFT_REV2,
  previous: { ...SWIFT_REV2, id: 'b2f0c000-0000-4000-8000-000000000001', revision: 1, state: 'SUPERSEDED' },
  summary: { added: 1, removed: 0, changed: 3, unchanged: 169, currency: 'EGP', netDeltaMinor: 10_000 },
  changes: {
    items: [
      { change: 'ADDED', lineKey: 'SW40320999', after: { awb: 'SW40320999', amountMinor: 8_000, currency: 'EGP' }, fields: [] },
      { change: 'CHANGED', lineKey: 'SW40320011', before: { awb: 'SW40320011', amountMinor: 50_000 }, after: { awb: 'SW40320011', amountMinor: 51_000 }, fields: [{ path: '/fees/DELIVERY', before: '45.00', after: '35.00' }] },
      { change: 'CHANGED', lineKey: 'SW40320012', before: { awb: 'SW40320012', amountMinor: 60_000 }, after: { awb: 'SW40320012', amountMinor: 60_500 }, fields: [] },
      { change: 'CHANGED', lineKey: 'SW40320013', before: { awb: 'SW40320013', amountMinor: 70_000 }, after: { awb: 'SW40320013', amountMinor: 70_500 }, fields: [] },
    ],
  },
}
