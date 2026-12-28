import { queryOptions } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet, apiGetWithVersion, apiPost, asPage, type CursorPage, newIdempotencyKey, type PageResponse } from '@/lib/api'

/**
 * Tax API (docs/spec/r2a.md T1-T2, r2b.md 6.3 T1-T6, r2c.md E5). Types are the generated OpenAPI schemas; members the
 * lane added after the last generation (see docs/spec/r2-tax-notes.md) are declared as local extensions until the
 * integrator regenerates `src/api/schema.d.ts`.
 */

type Schemas = components['schemas']

export type EInvoice = Schemas['EInvoiceDto'] & {
  receiverName?: string
  orderReference?: string
  typeCode?: string
  invoiceSubtype?: string
  qrFields?: Record<string, unknown>
}
export type VatReturnSummary = Schemas['VatReturnSummary']
export type VatReturnBox = {
  box: string
  labelEn?: string
  labelAr?: string
  amountMinor: number
  postingCount?: number
  byTaxCode?: { taxCode: string; amountMinor: number; postingCount?: number }[]
}
export type VatReturnLine = {
  postingId: string
  journalNumber?: string
  documentDate?: string
  accountCode?: string
  taxCode?: string
  amountMinor: number
  source?: { module?: string; type?: string; id?: string; label?: string }
}
export type VatReturn = Omit<Schemas['VatReturnDetail'], 'boxes' | 'lines'> & {
  boxes?: VatReturnBox[]
  lines?: VatReturnLine[]
  snapshotSha256Hex?: string
  snapshotVerified?: boolean
  ledgerTiesOut?: boolean
  settlementJournalId?: string
  paymentOpenItemKey?: string
}
export type FeeInvoiceRow = {
  providerCode: string
  providerName?: string
  keyMonth: string
  feeinvKey: string
  statementsNetMinor: number
  statementsVatMinor: number
  pendingVatMinor?: number
  ageBd?: number
  document?: { id: string; internalId?: string; netMinor?: number; vatMinor?: number } | null
  differenceNetMinor?: number
  differenceVatMinor?: number
  status: 'MATCHED' | 'CANDIDATE' | 'MISMATCH' | 'MISSING'
  exceptionId?: string | null
}
export type CoverageFinding = {
  findingKey: string
  type: string
  orderNumber?: string | null
  expectedVatMinor?: number
  documentVatMinor?: number
  documentRef?: string | null
  resolution?: string | null
  reasonCode?: string | null
  resolutionNote?: string | null
}
export type Coverage = {
  findings: CoverageFinding[]
  counts: { total: number; unresolved: number; byType?: Record<string, number> }
  comparison?: Record<string, number | string | null>
}
export type EvidenceResult = Schemas['EvidenceResult'] & { document?: EInvoice; draftBillRequested?: boolean }
type Period = { id: string; code: string; kind: string; endDate: string }

export const taxKeys = {
  all: ['tax'] as const,
  einvoices: (query: Record<string, string>) => ['tax', 'einvoices', query] as const,
  returns: ['tax', 'returns'] as const,
  vatReturn: (id: string) => ['tax', 'return', id] as const,
  lines: (id: string, box: string, taxCode?: string) => ['tax', 'return', id, 'lines', box, taxCode ?? ''] as const,
  evidence: (view: string, arg: string) => ['tax', 'evidence', view, arg] as const,
  periods: ['tax', 'periods'] as const,
}

export function einvoicesQuery(query: Record<string, string>) {
  return queryOptions({
    queryKey: taxKeys.einvoices(query),
    queryFn: ({ signal }) => apiGet<CursorPage<EInvoice>>('/api/e-invoices', { query: { ...query, limit: 100 }, signal }),
  })
}

export const returnsQuery = queryOptions({
  queryKey: taxKeys.returns,
  queryFn: ({ signal }) => apiGet<PageResponse<VatReturnSummary>>('/api/vat-returns', { query: { size: 100 }, signal }),
})

export const periodsQuery = queryOptions({
  queryKey: taxKeys.periods,
  queryFn: async ({ signal }) =>
    asPage(await apiGet<PageResponse<Period> | Period[]>('/api/periods', { query: { size: 60 }, signal })).items.filter(
      (p) => p.kind === 'REGULAR',
    ),
  staleTime: 60_000,
})

export function vatReturnQuery(id: string) {
  return queryOptions({
    queryKey: taxKeys.vatReturn(id),
    queryFn: async ({ signal }) => (await apiGetWithVersion<VatReturn>(`/api/vat-returns/${encodeURIComponent(id)}`, { signal })).data,
    // jobs post the settlement and request the tax payment after the lock; gives up after a minute
    refetchInterval: ({ state: { data, dataUpdateCount } }) =>
      data?.paymentOpenItemKey && !(data.taxPayment && data.settlementJournalId) && dataUpdateCount < 40 ? 1_500 : false,
  })
}

export function linesQuery(id: string, box: string, taxCode?: string) {
  return queryOptions({
    queryKey: taxKeys.lines(id, box, taxCode),
    queryFn: ({ signal }) =>
      apiGet<VatReturn>(`/api/vat-returns/${encodeURIComponent(id)}`, { query: { box, taxCode, limit: 200 }, signal }),
  })
}

export function feeInvoicesQuery(keyMonth: string) {
  return queryOptions({
    queryKey: taxKeys.evidence('FEE_INVOICES', keyMonth),
    queryFn: ({ signal }) =>
      apiGet<{ keyMonth: string; feeInvoices: FeeInvoiceRow[] }>('/api/tax-evidence', {
        query: { view: 'FEE_INVOICES', keyMonth: keyMonth || undefined },
        signal,
      }),
  })
}

export function coverageQuery(periodId: string) {
  return queryOptions({
    queryKey: taxKeys.evidence('OUTPUT_COVERAGE', periodId),
    queryFn: ({ signal }) =>
      apiGet<{ coverage: Coverage }>('/api/tax-evidence', { query: { view: 'OUTPUT_COVERAGE', periodId }, signal }),
    enabled: periodId !== '',
  })
}

/** The bills a QR text can be checked against (the entity's supplier bills, newest first). */
export const ksaBillsQuery = queryOptions({
  queryKey: ['tax', 'ksa-bills'],
  queryFn: async ({ signal }) =>
    asPage(
      await apiGet<PageResponse<{ id: string; vendorInvoiceNumber?: string; partyName?: string }>>('/api/bills', { query: { size: 200 }, signal }),
    ).items,
})

/** Reason codes of an EXPLAINED coverage finding (r2b 6.3 T6). */
export const COVERAGE_REASONS = ['ISSUED_LATE', 'CREDIT_PENDING', 'TEST_DOCUMENT', 'NOT_REQUIRED', 'OTHER'] as const

export const taxApi = {
  sync: (direction: string) => apiPost<{ status: string }>('/api/e-invoices', { action: 'SYNC', direction }),
  build: (periodId: string, kind: 'VAT' | 'WHT' = 'VAT') => apiPost<VatReturn>('/api/vat-returns', { kind, periodId }),
  transition: (id: string, version: number, to: string, filingReference?: string, filedOn?: string) =>
    apiPost<VatReturn>(`/api/vat-returns/${encodeURIComponent(id)}/transitions`, { to, filingReference, filedOn }, { ifMatch: version }),
  confirmFeeInvoice: (feeinvKey: string, documentId: string) =>
    apiPost('/api/tax-evidence/resolutions', { kind: 'FEE_INVOICE_CONFIRM', feeinvKey, documentId }, { idempotencyKey: newIdempotencyKey() }),
  resolveFinding: (body: { periodId: string; findingKey: string; resolution: string; documentRef?: string; reasonCode?: string; note: string }) =>
    apiPost('/api/tax-evidence/resolutions', { kind: 'COVERAGE_RESOLUTION', ...body }, { idempotencyKey: newIdempotencyKey() }),
  uploadUbl: (file: File) => {
    const form = new FormData()
    form.append('file', file)
    return apiPost<EvidenceResult>('/api/e-invoices', form, { idempotencyKey: newIdempotencyKey() })
  },
  checkQr: (billId: string, qrText: string) => {
    const form = new FormData()
    form.append('billId', billId)
    form.append('qrText', qrText)
    return apiPost<EvidenceResult>('/api/e-invoices', form, { idempotencyKey: newIdempotencyKey() })
  },
}

/** Stable test-id suffix of a coverage finding: its order number, else the document UUID, else the key. */
export function findingId(f: CoverageFinding): string {
  return f.orderNumber ?? f.documentRef ?? f.findingKey
}
