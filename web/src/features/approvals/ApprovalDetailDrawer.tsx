import { useQuery } from '@tanstack/react-query'
import { Check, ExternalLink, X } from 'lucide-react'
import { Link } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { Drawer } from '@/components/kit/Drawer'
import { KeyValue, type KeyValueItem } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { type ApprovalRequest, approvalQuery, nextLevelOf } from '@/features/approvals/api'
import { APPROVAL_STATES, DECISIONS, requestTitle, subjectLabel, subjectLink } from '@/features/approvals/subjects'
import { formatDateTime, t } from '@/i18n'

type ApprovalDetailDrawerProps = {
  requestId: string | null
  /** The list row, shown while the request loads. */
  fallback: ApprovalRequest | null
  userId: string
  busy: boolean
  onClose: () => void
  onApprove: (request: ApprovalRequest) => void
  onReject: (request: ApprovalRequest) => void
}

/** One request in full: levels, the next decision's permission and cap, every decision with its reason, the payload. */
export function ApprovalDetailDrawer({ requestId, fallback, busy, onClose, onApprove, onReject }: ApprovalDetailDrawerProps) {
  const detail = useQuery({ ...approvalQuery(requestId ?? ''), enabled: requestId !== null })
  const request = detail.data ?? fallback
  const open = requestId !== null
  const decidable = !!request?.decidableByMe && request.state === 'PENDING'

  return (
    <Drawer
      open={open}
      onOpenChange={(next) => !next && onClose()}
      eyebrow={t('approvals.detail.eyebrow')}
      title={request ? subjectLabel(request.subjectType) : ''}
      description={request ? <BidiText>{requestTitle(request)}</BidiText> : undefined}
      data-testid="approvals-detail"
      footer={
        request && decidable ? (
          <>
            <Button type="button" variant="outline" disabled={busy} onClick={() => onReject(request)} data-testid="approvals-detail-reject">
              <X aria-hidden />
              {t('approvals.action.reject')}
            </Button>
            <Button type="button" disabled={busy} onClick={() => onApprove(request)} data-testid="approvals-detail-approve">
              <Check aria-hidden />
              {t('approvals.action.approve')}
            </Button>
          </>
        ) : undefined
      }
    >
      {detail.error && !request ? <ProblemAlert error={detail.error} onRetry={() => void detail.refetch()} /> : null}
      {request ? <RequestFacts request={request} /> : null}
    </Drawer>
  )
}

function RequestFacts({ request }: { request: ApprovalRequest }) {
  const href = subjectLink(request)
  const items: KeyValueItem[] = [
    { label: t('approvals.detail.state'), value: <StatusChip {...statusChipProps(APPROVAL_STATES, request.state)} /> },
    {
      label: t('approvals.detail.amount'),
      value: request.amount?.minor !== undefined && request.amount.currency ? <Money minor={request.amount.minor} currency={request.amount.currency} /> : '—',
      numeric: true,
    },
    { label: t('approvals.detail.maker'), value: <BidiText>{request.makerName ?? '—'}</BidiText> },
    { label: t('approvals.detail.requested'), value: formatDateTime(request.createdAt), numeric: true },
    { label: t('approvals.detail.levels'), value: t('approvals.detail.levelsValue', { done: request.currentLevel ?? 0, required: request.requiredLevels ?? 0 }) },
  ]
  if (request.state === 'PENDING' && request.nextLevel) {
    const cap = request.nextLevel.maxAmountMinor
    items.push({
      label: t('approvals.detail.next'),
      value: (
        <span className="space-x-1">
          <span>{t('approvals.level.of', { level: nextLevelOf(request), required: request.requiredLevels ?? nextLevelOf(request) })}</span>
          <span className="code-id text-ink-2">{request.nextLevel.permission}</span>
          {cap !== undefined && cap !== null && request.amount?.currency ? (
            <span className="text-ink-3">
              {t('approvals.level.cap')} <Money minor={cap} currency={request.amount.currency} />
            </span>
          ) : null}
        </span>
      ),
    })
  }
  if (request.decidedAt) items.push({ label: t('approvals.detail.decided'), value: formatDateTime(request.decidedAt), numeric: true })
  if (request.policyVersion !== undefined) items.push({ label: t('approvals.detail.policy'), value: `v${request.policyVersion}`, numeric: true })

  const decisions = request.decisions ?? []
  const payload = request.payload
  return (
    <div className="space-y-5">
      <KeyValue layout="inline" items={items} />
      {href ? (
        <Button asChild variant="outline" size="sm">
          <Link to={href}>
            <ExternalLink aria-hidden />
            {t('approvals.subject.open', { subject: subjectLabel(request.subjectType) })}
          </Link>
        </Button>
      ) : null}
      <section className="space-y-2" aria-labelledby="approval-decisions">
        <h3 id="approval-decisions" className="eyebrow">
          {t('approvals.detail.decisions')}
        </h3>
        {decisions.length === 0 ? (
          <p className="text-[13px] text-ink-3">{t('approvals.detail.noDecisions')}</p>
        ) : (
          <ol className="space-y-2">
            {decisions.map((decision) => (
              <li key={`${decision.level}-${decision.decidedBy}`} className="rounded-md border border-line p-2.5 text-[13px]">
                <div className="flex flex-wrap items-center gap-2">
                  <StatusChip {...statusChipProps(DECISIONS, decision.decision)} />
                  <span className="text-ink-2">{t('approvals.level.of', { level: decision.level ?? 0, required: request.requiredLevels ?? 0 })}</span>
                  <BidiText className="text-ink">{decision.decidedByName ?? '—'}</BidiText>
                  <span className="ms-auto text-xs text-ink-3 tabular-nums">{formatDateTime(decision.decidedAt)}</span>
                </div>
                {decision.reason ? (
                  <BidiText as="p" className="mt-1.5 text-pretty text-ink-2">
                    {decision.reason}
                  </BidiText>
                ) : null}
              </li>
            ))}
          </ol>
        )}
      </section>
      {payload && typeof payload === 'object' && Object.keys(payload).length > 0 ? (
        <section className="space-y-1.5" aria-labelledby="approval-payload">
          <h3 id="approval-payload" className="eyebrow">
            {t('approvals.detail.payload')}
          </h3>
          <pre className="max-h-80 overflow-auto rounded-md border border-line bg-subtle p-3 font-mono text-[11px] leading-relaxed text-ink-2" dir="ltr">
            {JSON.stringify(payload, null, 2)}
          </pre>
        </section>
      ) : null}
    </div>
  )
}
