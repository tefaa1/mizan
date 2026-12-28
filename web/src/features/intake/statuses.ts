import { defineStatuses } from '@/components/kit/status'
import type { ImportFileState, OracleMethod, StatementState, TemplatePreview, TemplateState } from '@/features/intake/api'
import { t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'

/**
 * Status vocabularies of the intake screens. Every chip carries the API code as `data-state`; the tone follows the
 * kit's rules. NEEDS_MAPPING is negative on purpose: the baseline could not read the file, and the import center
 * shows that failure in red until someone maps the layout (tour step 6).
 */
export const FILE_STATE = defineStatuses<ImportFileState>({
  UPLOADED: { tone: 'progress', label: 'intake.fileState.UPLOADED' },
  SCANNED: { tone: 'progress', label: 'intake.fileState.SCANNED' },
  TEMPLATE_FOUND: { tone: 'progress', label: 'intake.fileState.TEMPLATE_FOUND' },
  NEEDS_MAPPING: { tone: 'negative', label: 'intake.fileState.NEEDS_MAPPING' },
  PARSED: { tone: 'progress', label: 'intake.fileState.PARSED' },
  VERIFIED: { tone: 'positive', label: 'intake.fileState.VERIFIED' },
  UNVERIFIED: { tone: 'caution', label: 'intake.fileState.UNVERIFIED' },
  REJECTED: { tone: 'negative', label: 'intake.fileState.REJECTED' },
  PUBLISHED: { tone: 'positive', label: 'intake.fileState.PUBLISHED' },
})

export const STATEMENT_STATE = defineStatuses<StatementState>({
  PENDING: { tone: 'progress', label: 'intake.statementState.PENDING' },
  PUBLISHED: { tone: 'info', label: 'intake.statementState.PUBLISHED' },
  MATCHED: { tone: 'progress', label: 'intake.statementState.MATCHED' },
  POSTED: { tone: 'positive', label: 'intake.statementState.POSTED' },
  BANKED: { tone: 'positive', label: 'intake.statementState.BANKED' },
  CLOSED: { tone: 'neutral', label: 'intake.statementState.CLOSED' },
  DOES_NOT_FOOT: { tone: 'negative', label: 'intake.statementState.DOES_NOT_FOOT' },
  SUPERSEDED: { tone: 'neutral', label: 'intake.statementState.SUPERSEDED' },
  REJECTED: { tone: 'negative', label: 'intake.statementState.REJECTED' },
})

export const TEMPLATE_STATE = defineStatuses<TemplateState>({
  DRAFT: { tone: 'neutral', label: 'intake.templateState.DRAFT' },
  ACTIVE: { tone: 'positive', label: 'intake.templateState.ACTIVE' },
  SUSPENDED: { tone: 'caution', label: 'intake.templateState.SUSPENDED' },
  RETIRED: { tone: 'neutral', label: 'intake.templateState.RETIRED' },
})

export const SETTLEMENT_STATUS = defineStatuses({
  PENDING: { tone: 'progress', label: 'intake.settlementState.PENDING' },
  HELD: { tone: 'caution', label: 'intake.settlementState.HELD' },
  POSTED: { tone: 'positive', label: 'intake.settlementState.POSTED' },
  SUPERSEDED: { tone: 'neutral', label: 'intake.settlementState.SUPERSEDED' },
})

export const CHANGE_TYPE = defineStatuses({
  ADDED: { tone: 'info', label: 'intake.change.ADDED' },
  REMOVED: { tone: 'caution', label: 'intake.change.REMOVED' },
  CHANGED: { tone: 'progress', label: 'intake.change.CHANGED' },
})

/** The mapper's verdict on a preview, derived from its outcome (the tour reads it from `data-state`). */
export type OracleVerdict = 'PASSED' | 'SPOT_CHECK_REQUIRED' | 'FAILED' | 'NOT_RUN'

export const ORACLE_VERDICT = defineStatuses<OracleVerdict>({
  PASSED: { tone: 'positive', label: 'intake.verdict.PASSED' },
  SPOT_CHECK_REQUIRED: { tone: 'caution', label: 'intake.verdict.SPOT_CHECK_REQUIRED' },
  FAILED: { tone: 'negative', label: 'intake.verdict.FAILED' },
  NOT_RUN: { tone: 'neutral', label: 'intake.verdict.NOT_RUN' },
})

export function verdictOf(preview: TemplatePreview | null | undefined): OracleVerdict {
  switch (preview?.outcome) {
    case 'VERIFIED':
    case 'PUBLISHED':
      return 'PASSED'
    case 'UNVERIFIED':
      return 'SPOT_CHECK_REQUIRED'
    case 'REJECTED':
      return 'FAILED'
    default:
      return 'NOT_RUN'
  }
}

/** Words for codes shown outside chips (kinds, oracle methods, reject reasons, fields), from the catalog when known. */
export function codeLabel(group: string, code: string | null | undefined): string {
  if (!code) return '—'
  return tOr(`intake.${group}.${code}`, humanize(code))
}

/**
 * The oracle badge of a file in the list, from its state and oracle method ("Summary totals match"). The list has no
 * oracle report, so the badge says what passed; the detail drawer shows every tier.
 */
export function oracleBadge(state: ImportFileState | undefined, method: OracleMethod | undefined, rejectReason?: string): { tone: 'positive' | 'caution' | 'negative'; label: string } | null {
  if (!method) return null
  if (state === 'VERIFIED' || state === 'PUBLISHED') return { tone: 'positive', label: codeLabel('oracleBadge', method) }
  if (state === 'UNVERIFIED') return { tone: 'caution', label: t('intake.oracle.spotCheckNeeded') }
  if (state === 'REJECTED' && rejectReason === 'ORACLE_FAILED') return { tone: 'negative', label: t('intake.oracle.failed', { method: codeLabel('oracleMethod', method) }) }
  return null
}
