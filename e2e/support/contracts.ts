/**
 * The API shapes the tests read. Four kinds, marked on each block:
 *
 * - GENERATED: aliases of `web/src/api/schema.d.ts`, which openapi-typescript writes from the backend's springdoc
 *   document (`cd web && npm run gen:api`, see web/src/api/README.md). When the document changes, `npx tsc --noEmit`
 *   in e2e/ flags every reader that no longer fits. openapi-typescript marks every member optional (the backend records
 *   do not mark them required) and Jackson writes absent values as `null`, so readers default with `??` or assert the
 *   member they need with `present(...)`.
 * - MIRRORED: where the document types a member loosely (`JsonNode`, a plain `string`, Spring's `ProblemDetail`), the
 *   wire shape copied from the backend source named in the comment.
 * - SPEC: endpoints SPEC fixes that have no controller in the document yet (`/api/meta/ai`, `/proof/proof.json`).
 * - Reporting (cockpit, waterfall, cash-at-courier aging, exports) is generated since the R1 build integration; no
 *   ASSUMED shapes remain.
 *
 * Amounts are integer minor units (`...Minor`) next to an ISO `currency`; business dates are `YYYY-MM-DD` strings.
 */
import type { components } from '../../web/src/api/schema'

type Schemas = components['schemas']
type Uuid = string

/** `value` when the API sent it (neither null nor absent); otherwise the step fails naming the member. */
export function present<T>(value: T | null | undefined, what: string): NonNullable<T> {
  if (value === null || value === undefined) throw new Error(`The API answer has no ${what}`)
  return value as NonNullable<T>
}

// ---------------------------------------------------------------------------------------------------------------
// Lists and errors (SPEC 2.5, 2.8)

/**
 * GENERATED shape, generic: openapi-typescript emits one copy per item type (`PageResponseApprovalRequestDto`, ...),
 * all `{items, page, size, total}` with `page` counted from 0.
 */
export type PageResponse<T> = { items?: T[]; page?: number; size?: number; total?: number }

/** GENERATED shape, generic (`CursorPageBankLineDto`, ...): `nextCursor` is null or absent on the last page. */
export type CursorPage<T> = { items?: T[]; nextCursor?: string | null }

/**
 * MIRRORED (platform `web.Problems`, `web.ProblemDetailsAdvice`): problem+json (RFC 9457). The document has no
 * `ProblemDetail` schema; on the wire the extra members are top-level: `code` always, `errors` on validation,
 * and per problem e.g. `currentVersion` (412 `stale_version`), `rule` and `requestId` (409 `segregation_of_duties`).
 */
export type Problem = {
  type?: string
  title?: string
  status?: number
  detail?: string
  instance?: string
  code?: string
  errors?: { field?: string; message?: string }[]
  [member: string]: unknown
}

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: platform (session, clock, demo, approvals, outbox)

export type Me = Schemas['MeResponse']
export type ClockView = Schemas['ClockView']
export type DemoFile = Schemas['DemoFile']
export type ApprovalRequest = Schemas['ApprovalRequestDto']
/** Body of `POST /api/approval-requests/{id}/decisions` (If-Match: the request version). */
export type ApprovalDecisionRequest = Schemas['ApprovalDecisionRequest']

/**
 * MIRRORED (`app.mizan.platform.approvals.ApprovalSubjectTypes`; the document types `subjectType` as a string): the
 * approval subject types of R1.
 */
export const APPROVAL_SUBJECT_TYPES = [
  'MATCH',
  'WRITE_OFF',
  'GO_LIVE',
  'SPOT_CHECK',
  'STATEMENT_REVISION',
  'ROLE_GRANT',
  'LUMP_SUM_ALLOCATION',
] as const
export type ApprovalSubjectType = (typeof APPROVAL_SUBJECT_TYPES)[number]

/** MIRRORED (`app.mizan.platform.outbox.EmailOutbox`; the document says `JsonNode`): one attachment of an e-mail. */
export type OutboxAttachment = { documentId?: Uuid; fileName?: string; contentType?: string; sizeBytes?: number }

/** `GET /api/outbox` item, with the attachments typed as above. */
export type OutboxEmail = Omit<Schemas['OutboxEmail'], 'attachments'> & { attachments?: OutboxAttachment[] }

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: ledger

export type Account = Schemas['LedgerAccountDto']
export type FiscalPeriod = Schemas['FiscalPeriodDto']
export type Journal = Schemas['JournalDto']
export type JournalLine = Schemas['JournalLineDto']
export type OpenItem = Schemas['LedgerOpenItemDto']
export type BusinessEvent = Schemas['BusinessEventDto']
export type InvariantCheck = Schemas['InvariantCheckDto']
export type TrialBalance = Schemas['TrialBalanceDto']
export type GoLive = Schemas['GoLiveDto']
export type TieOutCheck = Schemas['TieOutCheckDto']
export type TieOutRun = Schemas['TieOutRunDto']
export type GoLiveSubmission = Schemas['GoLiveSubmissionDto']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: commerce

export type Shipment = Schemas['ShipmentSummary']
export type MoneyJourney = Schemas['MoneyJourney']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: intake

export type ImportFile = Schemas['ImportFileView']
export type ImportFileDetail = Schemas['ImportFileDetail']
/** `POST /api/import-files`: 201 with the new file, or 200 with the existing file and `duplicateOf`. */
export type ImportFileUpload = Schemas['ImportFileUploadResponse']
export type OracleReport = Schemas['OracleReportView']
export type ImportTemplate = Schemas['ImportTemplateView']
export type TemplateDsl = Schemas['TemplateDsl']
/** A canonical field of the template DSL (`TemplateColumnBinding.field`). */
export type TemplateField = NonNullable<Schemas['TemplateColumnBinding']['field']>
/** `POST /api/import-files/{id}/mapping` body, as the mapper sends it. */
export type TemplateMappingRequest = Schemas['TemplateMappingRequest']
/** `POST /api/import-files/{id}/mapping`: the DRAFT template and its preview (parse plus oracle, nothing stored). */
export type TemplateMapping = Schemas['TemplateMappingResponse']

/**
 * MIRRORED (`app.mizan.intake.internal.template.ValueSource`): a statement value or declared total of the DSL as sent
 * on the wire. The document's discriminator has no mapping, so schema.d.ts types `source` as the schema name
 * (`"ValueSourceCell"`); Jackson reads the names below.
 */
export type ValueSourceWire = {
  source: 'CELL' | 'LABELED_VALUE' | 'DATA_COLUMN' | 'DATE_RANGE_CELL' | 'FILE_NAME' | 'CONSTANT' | 'ENTITY_OPENING_DATE'
  sheet?: string | null
  cell?: string
  label?: string
  labelColumn?: string
  valueColumn?: string
  [member: string]: unknown
}

/** MIRRORED (`app.mizan.intake.web.IngestionProgress`): SSE topic `ingestion`, event `ingestion.file` (intake D33). */
export type IngestionProgress = { fileId: Uuid; state: string; step: string; progress: number }

/** MIRRORED (`app.mizan.banking.MatchingTopic.AutoMatchProgress`): SSE topic `matching`, event `auto-match.progress`. */
export type AutoMatchProgress = {
  moneyAccountId: Uuid
  processed: number
  autoApproved: number
  proposed: number
  ambiguous: number
  categorized: number
  unmatched: number
  remaining: number
  done: boolean
}

/** MIRRORED SSE topics and event names (`IngestionProgress`, `MatchingTopic`; events are not in the document). */
export const SSE = {
  ingestion: { topic: 'ingestion', file: 'ingestion.file' },
  matching: {
    topic: 'matching',
    autoMatchProgress: 'auto-match.progress',
    queueChanged: 'match-queue.changed',
    linesChanged: 'bank-lines.changed',
  },
} as const
export type Statement = Schemas['StatementView']
export type StatementDetail = Schemas['StatementDetail']
export type StatementLine = Schemas['StatementLineView']
export type StatementDiff = Schemas['StatementDiffView']
export type LineChange = Schemas['LineChangeView']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: settlement

export type Provider = Schemas['ProviderSummary']
export type ProviderContract = Schemas['ProviderContractResponse']
export type StatementSettlement = Schemas['StatementSettlementResponse']
export type SettlementLine = Schemas['SettlementLineView']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: banking

export type MoneyAccount = Schemas['MoneyAccountDto']
export type BankLine = Schemas['BankLineDto']
export type MatchGroup = Schemas['MatchGroupDto']
export type MatchCandidates = Schemas['MatchCandidatesResponse']
export type MatchCandidate = Schemas['MatchCandidateDto']
export type ProposeMatchRequest = Schemas['ProposeMatchRequest']

// ---------------------------------------------------------------------------------------------------------------
// GENERATED: disputes

export type ExceptionItem = Schemas['ExceptionDto']
export type Claim = Schemas['ClaimDto']
export type ClaimLine = Schemas['ClaimLineDto']
export type Recovery = Schemas['RecoveryDto']
export type RecordRecoveryRequest = Schemas['RecordRecoveryRequest']

// ---------------------------------------------------------------------------------------------------------------
// SPEC: fixed by SPEC, not in the OpenAPI document yet

/** `GET /api/meta/ai` (SPEC 2.6a, ADR-014; public): exactly `{"mode":"off"}` while the AI switch is off. */
export type AiStatus = { mode: 'off' } | { mode: 'auto' | 'live' | 'mock'; model?: string; [member: string]: unknown }

/** `/proof/proof.json` (SPEC 8.1), built by scripts/proof-artifacts.sh before the web image. */
export type ProofJson = {
  stamp: { generated: boolean; commit?: string; date?: string; [member: string]: unknown }
  invariants?: { source: string; checks: { id: string; label: string; violations: number }[] }
  rls?: {
    source: string
    readable: Record<string, number>
    covered: number
    exceptions: { relation: string; reason: string }[]
    uncovered: string[]
  }
  /** Counts can be null when an artifact was missing when proof.json was built. */
  tests?: Record<string, { passed: number | null; total: number | null; [member: string]: unknown }>
  spikes?: { id: string; name: string; target: string; measured: number; unit: string; pass: boolean; artifact: string }[]
}

// ---------------------------------------------------------------------------------------------------------------
// Reporting (SPEC 5.8): generated from the OpenAPI document since the R1 build integration.

/** `GET /api/cockpit`: tiles keyed in kebab-case, the same key the UI uses in `cockpit-tile-<key>`. */
export type Cockpit = Schemas['Cockpit']

/** `GET /api/reports/waterfall?period=`: bands that sum to the total (SPEC 5.8). */
export type WaterfallReport = Schemas['WaterfallReport']

/** `GET /api/reports/cash-at-courier-aging`: open cash-at-courier items by age bucket, with their total. */
export type CashAtCourierAging = Schemas['CashAtCourierAging']

/** `POST /api/exports` / `GET /api/exports/{id}` (SPEC 5.8): a document with its tie-out. */
export type ExportJob = Schemas['ExportJob']
