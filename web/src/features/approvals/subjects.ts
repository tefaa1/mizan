import { ArrowLeftRight, ClipboardCheck, Eraser, FileDiff, FileSearch, type LucideIcon, Split, Stamp, UserCog } from 'lucide-react'
import { defineStatuses } from '@/components/kit/status'
import type { ApprovalRequest, SubjectType } from '@/features/approvals/api'
import { isSubjectType } from '@/features/approvals/api'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'

export const APPROVAL_STATES = defineStatuses({
  PENDING: { tone: 'progress', label: 'approvals.state.PENDING' },
  APPROVED: { tone: 'positive', label: 'approvals.state.APPROVED' },
  REJECTED: { tone: 'negative', label: 'approvals.state.REJECTED' },
  CANCELLED: { tone: 'neutral', label: 'approvals.state.CANCELLED' },
})

export const DECISIONS = defineStatuses({
  APPROVE: { tone: 'positive', label: 'approvals.decision.APPROVE' },
  REJECT: { tone: 'negative', label: 'approvals.decision.REJECT' },
})

const SUBJECT_ICONS: Record<SubjectType, LucideIcon> = {
  GO_LIVE: ClipboardCheck,
  MATCH: ArrowLeftRight,
  WRITE_OFF: Eraser,
  SPOT_CHECK: FileSearch,
  STATEMENT_REVISION: FileDiff,
  ROLE_GRANT: UserCog,
  LUMP_SUM_ALLOCATION: Split,
}

export function subjectLabel(type: string | undefined): string {
  if (isSubjectType(type)) return t(`approvals.subject.${type}`)
  return type ? humanize(type) : '—'
}

export function subjectIcon(type: string | undefined): LucideIcon {
  return isSubjectType(type) ? SUBJECT_ICONS[type] : Stamp
}

function payloadText(request: ApprovalRequest, member: string): string | null {
  const payload = request.payload
  if (!payload || typeof payload !== 'object') return null
  const value = (payload as Record<string, unknown>)[member]
  return typeof value === 'string' && value ? value : null
}

/**
 * Where the subject of a request lives in the app (SPEC 7 routes). MATCH and WRITE_OFF land on their work queues;
 * SPOT_CHECK on the mapper of the file; LUMP_SUM_ALLOCATION on the claim when the payload names it.
 */
export function subjectLink(request: ApprovalRequest): string | null {
  const id = request.subjectId
  switch (request.subjectType) {
    case 'GO_LIVE':
      return '/app/go-live'
    case 'MATCH':
      return '/app/workbench'
    case 'WRITE_OFF':
      return '/app/exceptions'
    case 'STATEMENT_REVISION':
      return id ? `/app/statements/${encodeURIComponent(id)}` : '/app/imports'
    case 'SPOT_CHECK': {
      const fileId = payloadText(request, 'importFileId')
      return fileId ? `/app/imports/${encodeURIComponent(fileId)}/map` : '/app/imports'
    }
    case 'ROLE_GRANT':
      return '/app/users'
    case 'LUMP_SUM_ALLOCATION': {
      const claimId = payloadText(request, 'claimId')
      return claimId ? `/app/claims/${encodeURIComponent(claimId)}` : '/app/exceptions'
    }
    default:
      return null
  }
}

/** A one-line description for toasts and accessible names: the server's summary, else the subject type. */
export function requestTitle(request: ApprovalRequest): string {
  return request.summary?.trim() || subjectLabel(request.subjectType)
}
