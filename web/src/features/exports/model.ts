import type { ExportExclusion, ExportJob } from '@/features/reports/api-types'
import { tOr } from '@/i18n'
import { humanize } from '@/lib/format'

export function targetLabel(target: string): string {
  return tOr(`exports.target.${target}`, humanize(target))
}

/** Short checksum for tables: the first 12 hex digits (the full value is in the detail and copyable). */
export function shortChecksum(checksum: string | null | undefined): string {
  return checksum ? checksum.slice(0, 12) : ''
}

/** Journals a Finance-ops export leaves out (SPEC 5.8), named even when the API does not list them. */
export const FINANCE_OPS_EXCLUSIONS: readonly ExportExclusion[] = [
  { kind: 'BankLineMatched' },
  { kind: 'BankLineCategorized' },
  { kind: 'OPENING_BALANCE_CLEARING' },
]

export function exclusionLabel(exclusion: ExportExclusion): string {
  return exclusion.label || tOr(`exports.excluded.kind.${exclusion.kind}`, humanize(exclusion.kind))
}

/** What the screen lists as excluded: the API's list, else (Finance-ops mode) the rule's three kinds. */
export function exclusionsOf(job: Pick<ExportJob, 'tieOut' | 'mode'>, entityMode: string | null | undefined): readonly ExportExclusion[] {
  if (job.tieOut?.excluded && job.tieOut.excluded.length > 0) return job.tieOut.excluded
  return (job.mode ?? entityMode) === 'FINANCE_OPS' ? FINANCE_OPS_EXCLUSIONS : []
}
