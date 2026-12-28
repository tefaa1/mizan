import { infiniteQueryOptions, type InfiniteData, type QueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGet, apiPost, asPage, type PageResponse, type QueryParams } from '@/lib/api'
import { apiQuery, pagedQuery } from '@/lib/query'

/**
 * Statement intake API (docs/spec/intake.md section 8). Every payload type comes from the generated OpenAPI types
 * (`src/api/schema.d.ts`); this file only names them and builds the TanStack Query options and the commands.
 */
type Schemas = components['schemas']

export type ImportFile = Schemas['ImportFileView']
export type ImportFileDetail = Schemas['ImportFileDetail']
export type ImportFileGrid = Schemas['ImportFileGrid']
export type GridRow = Schemas['GridRowView']
export type GridCell = Schemas['GridCellView']
export type UploadResponse = Schemas['ImportFileUploadResponse']
export type ImportTemplate = Schemas['ImportTemplateView']
export type TemplateRef = Schemas['TemplateRefView']
export type TemplatePreview = Schemas['TemplatePreviewView']
export type OracleReport = Schemas['OracleReportView']
export type TotalCheck = Schemas['TotalCheckView']
export type RowError = Schemas['RowErrorView']
export type TemplateDsl = Schemas['TemplateDsl']
export type TemplateMappingRequest = Schemas['TemplateMappingRequest']
export type TemplateMappingResponse = Schemas['TemplateMappingResponse']
export type SpotCheck = Schemas['SpotCheckView']
export type Statement = Schemas['StatementView']
export type StatementDetail = Schemas['StatementDetail']
export type StatementLine = Schemas['StatementLineView']
export type RemittanceLine = Schemas['RemittanceLine']
export type StatementDiff = Schemas['StatementDiffView']
export type LineChange = Schemas['LineChangeView']
export type StatementSettlement = Schemas['StatementSettlementResponse']
export type SettlementLine = Schemas['SettlementLineView']
export type FeeCheck = Schemas['FeeCheck']
export type Party = Schemas['PartyDetail']

/** R3 feature A (r3.md 4.6). */
export type AiDraft = Schemas['AiDraftView']
export type MappingBinding = Schemas['TemplateBindingView']
export type MappingPreview = TemplatePreview
export type FileDetail = ImportFileDetail
export type AiTemplate = ImportTemplate
export type DraftAccepted = Schemas['TemplateDraftAccepted']

export type ImportFileState = NonNullable<ImportFile['state']>
export type StatementKind = NonNullable<ImportFile['kind']>
export type FileFormat = NonNullable<ImportFile['format']>
export type OracleMethod = NonNullable<ImportFile['oracleMethod']>
export type RejectReason = NonNullable<ImportFile['rejectReason']>
export type StatementState = NonNullable<Statement['state']>
export type TemplateState = NonNullable<ImportTemplate['state']>
export type CanonicalField = NonNullable<Schemas['TemplateColumnBinding']['field']>
export type DeclaredTotal = NonNullable<TotalCheck['total']>
export type ChangeType = NonNullable<LineChange['change']>
export type CellType = NonNullable<GridCell['type']>

/** Pipeline states that end the automatic run (the file waits for a person or is done). */
export const SETTLED_FILE_STATES: readonly ImportFileState[] = ['NEEDS_MAPPING', 'VERIFIED', 'UNVERIFIED', 'REJECTED', 'PUBLISHED']

export function isFileInFlight(state: ImportFileState | undefined): boolean {
  return !!state && !SETTLED_FILE_STATES.includes(state)
}

/** Kinds the R1 pipeline reads (StatementKind.supportedInR1); the others are rejected with KIND_NOT_SUPPORTED. */
export const R1_KINDS: readonly StatementKind[] = ['REMITTANCE', 'BANK', 'COURIER_RESPONSE', 'OPENING_TB', 'OPENING_ITEMS']

/** Every kind the R2 pipeline reads (StatementKind.supported): the upload kind picker and the list filter. */
export const UPLOAD_KINDS: readonly StatementKind[] = [
  'REMITTANCE', 'BANK', 'COURIER_RESPONSE', 'OPENING_TB', 'OPENING_ITEMS', 'CASH_COUNT', 'CARD', 'WALLET', 'PAYOUT',
  'MARKETPLACE', 'PAYROLL', 'STOCK_SNAPSHOT', 'ISSUED_DOCUMENTS', 'AD_SPEND', 'BALANCE_REPORT',
]

export const intakeKeys = {
  all: ['intake'] as const,
  files: (query: QueryParams) => ['intake', 'files', query] as const,
  filesAll: ['intake', 'files'] as const,
  file: (id: string) => ['intake', 'file', id] as const,
  grid: (id: string, sheet: string | null) => ['intake', 'grid', id, sheet ?? ''] as const,
  templates: (query: QueryParams) => ['intake', 'templates', query] as const,
  statements: (query: QueryParams) => ['intake', 'statements', query] as const,
  statement: (id: string) => ['intake', 'statement', id] as const,
  diff: (id: string, against: string | null) => ['intake', 'diff', id, against ?? ''] as const,
  settlement: (id: string, onlyExceptions: boolean) => ['intake', 'settlement', id, onlyExceptions] as const,
  parties: (kind: string) => ['intake', 'parties', kind] as const,
}

/** GET /api/import-files: newest first (`uploaded_at desc`), 50 a page. */
export function importFilesQuery(query: QueryParams) {
  return pagedQuery<ImportFile>(intakeKeys.files(query), '/api/import-files', { query, size: 50 })
}

/** GET /api/import-files/{id}: the file, its oracle report, row errors, template, drafts, spot check, last preview. */
export function importFileQuery(id: string) {
  return apiQuery<FileDetail>(intakeKeys.file(id), `/api/import-files/${id}`)
}

/** GET /api/import-files/{id}/grid: up to 200 raw rows (from row 1) of one sheet, blank cells omitted. */
export function gridQuery(id: string, sheet: string | null) {
  return { ...apiQuery<ImportFileGrid>(intakeKeys.grid(id, sheet), `/api/import-files/${id}/grid`, { query: { sheet: sheet ?? undefined } }), staleTime: Infinity }
}

/** GET /api/templates (one page of up to 200: ACTIVE first, then name and version). */
export function templatesQuery(query: QueryParams) {
  return {
    queryKey: intakeKeys.templates(query),
    queryFn: async ({ signal }: { signal: AbortSignal }) =>
      asPage(await apiGet<PageResponse<ImportTemplate>>('/api/templates', { query: { ...query, size: 200 }, signal })).items,
    staleTime: 30_000,
  }
}

/** GET /api/statements, 50 a page ("Load more"). */
export function statementsQuery(query: QueryParams) {
  return pagedQuery<Statement>(intakeKeys.statements(query), '/api/statements', { query, size: 50 })
}

/** GET /api/statements/{id}: the statement with its totals; its lines page by cursor. */
export function statementQuery(id: string) {
  return infiniteQueryOptions({
    queryKey: intakeKeys.statement(id),
    initialPageParam: null as string | null,
    queryFn: ({ pageParam, signal }) => apiGet<StatementDetail>(`/api/statements/${id}`, { query: { cursor: pageParam ?? undefined, limit: 200 }, signal }),
    getNextPageParam: (last: StatementDetail) => last.lines?.nextCursor || undefined,
  })
}

/** GET /api/statements/{id}/diff (against the previous revision unless `against` names another one). */
export function statementDiffQuery(id: string, against: string | null) {
  return infiniteQueryOptions({
    queryKey: intakeKeys.diff(id, against),
    initialPageParam: null as string | null,
    queryFn: ({ pageParam, signal }) =>
      apiGet<StatementDiff>(`/api/statements/${id}/diff`, { query: { against: against ?? undefined, cursor: pageParam ?? undefined, limit: 500 }, signal }),
    getNextPageParam: (last: StatementDiff) => last.changes?.nextCursor || undefined,
  })
}

/** GET /api/statements/{id}/settlement: the settlement result of every line (settlement lane), by cursor. */
export function settlementQuery(id: string, onlyExceptions: boolean) {
  return infiniteQueryOptions({
    queryKey: intakeKeys.settlement(id, onlyExceptions),
    initialPageParam: null as string | null,
    queryFn: ({ pageParam, signal }) =>
      apiGet<StatementSettlement>(`/api/statements/${id}/settlement`, {
        query: { cursor: pageParam ?? undefined, size: 200, onlyExceptions: onlyExceptions || undefined },
        signal,
      }),
    getNextPageParam: (last: StatementSettlement) => last.lines?.nextCursor || undefined,
  })
}

/** GET /api/parties?kind=...: providers (couriers, gateways) or banks, for names and pickers. */
export function partiesQuery(kind: 'PROVIDER' | 'BANK') {
  return {
    queryKey: intakeKeys.parties(kind),
    queryFn: async ({ signal }: { signal: AbortSignal }) => asPage(await apiGet<PageResponse<Party>>('/api/parties', { query: { kind }, signal })).items,
    staleTime: 5 * 60_000,
  }
}

/** POST /api/import-files (multipart `file`), with the Idempotency-Key of this attempt and optional hints. */
export function uploadImportFile(file: File, options: { idempotencyKey: string; kind?: StatementKind | null; counterpartyPartyId?: string | null }) {
  const form = new FormData()
  form.append('file', file, file.name)
  return apiPost<UploadResponse>('/api/import-files', form, {
    idempotencyKey: options.idempotencyKey,
    query: { kind: options.kind ?? undefined, counterpartyPartyId: options.counterpartyPartyId ?? undefined },
  })
}

/** POST /api/import-files/{id}/mapping: saves the mapping as a DRAFT template and previews it on the file. */
export function saveMapping(fileId: string, request: TemplateMappingRequest) {
  return apiPost<TemplateMappingResponse>(`/api/import-files/${fileId}/mapping`, request)
}

/** POST /api/import-files/{id}/template-draft: queues an AI draft; 404 when the installation has no AI. */
export function draftTemplate(fileId: string) {
  return apiPost<DraftAccepted>(`/api/import-files/${fileId}/template-draft`, undefined, { idempotencyKey: crypto.randomUUID() })
}

/** POST /api/templates/{id}/activate with If-Match: the DRAFT becomes ACTIVE and waiting files run again. */
export function activateTemplate(templateId: string, version: number | string) {
  return apiPost<ImportTemplate>(`/api/templates/${templateId}/activate`, undefined, { ifMatch: version })
}

/** POST /api/import-files/{id}/spot-check: opens (or returns) the 5-row spot check of an UNVERIFIED preview. */
export function requestSpotCheck(fileId: string, templateId: string) {
  return apiPost<SpotCheck>(`/api/import-files/${fileId}/spot-check`, { templateId })
}

/** POST /api/import-files/{id}/spot-check without a body: case A, an UNVERIFIED file with a PENDING statement. */
export function requestFileSpotCheck(fileId: string) {
  return apiPost<SpotCheck>(`/api/import-files/${fileId}/spot-check`)
}

/** SSE topic `ingestion`, event `file` (intake.md 8.14): after each pipeline step commits. */
export type IngestionProgress = { fileId: string; state: ImportFileState; step?: string; progress?: number }

export const INGESTION_STEPS = ['UPLOAD', 'SCAN', 'TEMPLATE_LOOKUP', 'PARSE', 'ORACLE', 'PUBLISH'] as const

/**
 * Puts a file that was just uploaded at the top of the cached import-file lists (until the refetch brings it), so its
 * row shows at once. A file already listed is left where it is.
 */
export function rememberUploadedFile(queryClient: QueryClient, file: ImportFile): void {
  queryClient.setQueriesData<InfiniteData<PageResponse<ImportFile>, number>>({ queryKey: intakeKeys.filesAll }, (data) => {
    if (!data || data.pages.length === 0) return data
    if (data.pages.some((page) => page.items.some((item) => item.id === file.id))) return data
    const [first, ...rest] = data.pages
    return { ...data, pages: [{ ...first, items: [file, ...first.items], total: first.total + 1 }, ...rest] }
  })
}

/** Changes the state of a listed file from an SSE progress event, without waiting for the refetch. */
export function applyFileProgress(queryClient: QueryClient, fileId: string, state: ImportFileState): void {
  queryClient.setQueriesData<InfiniteData<PageResponse<ImportFile>, number>>({ queryKey: intakeKeys.filesAll }, (data) => {
    if (!data) return data
    let changed = false
    const pages = data.pages.map((page) => ({
      ...page,
      items: page.items.map((item) => {
        if (item.id !== fileId || item.state === state) return item
        changed = true
        return { ...item, state }
      }),
    }))
    return changed ? { ...data, pages } : data
  })
}
