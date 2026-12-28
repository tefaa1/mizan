import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query'
import { Check, Inbox, X } from 'lucide-react'
import { createElement, type KeyboardEvent, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { EmptyState } from '@/components/kit/EmptyState'
import { KbdHint } from '@/components/kit/KbdHint'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import { Spinner } from '@/components/ui/spinner'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import {
  type ApprovalRequest,
  approvalKeys,
  approvalListQuery,
  INBOX_VIEWS,
  type InboxView,
  inboxQueryParams,
  isInboxView,
  nextLevelOf,
  SUBJECT_TYPES,
  useDecideApproval,
} from '@/features/approvals/api'
import { ApprovalDetailDrawer } from '@/features/approvals/ApprovalDetailDrawer'
import { ReasonDialog } from '@/features/approvals/ReasonDialog'
import { StepUpDialog } from '@/features/auth/StepUpDialog'
import { isStepUpRequired } from '@/features/auth/stepUp'
import { APPROVAL_STATES, requestTitle, subjectIcon, subjectLabel, subjectLink } from '@/features/approvals/subjects'
import { useSession } from '@/features/auth/session'
import { useEventStream } from '@/hooks/useEventStream'
import { useIsMobile } from '@/hooks/use-mobile'
import { t } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { flattenPages, pagedTotal } from '@/lib/query'

const ALL_SUBJECTS = 'all'
/** "g a" is the shell's go-to-approvals sequence: an "a" right after "g" is not an approval. */
const SEQUENCE_GUARD_MS = 1500

const APPROVAL_EVENTS = ['approval.requested', 'approval.level_approved', 'approval.approved', 'approval.rejected', 'approval.cancelled'] as const

/** Why the signed-in person cannot decide a request (shown instead of the buttons). */
function whyNot(request: ApprovalRequest, userId: string): string {
  if (request.state !== 'PENDING') return t('approvals.why.closed')
  if (request.makerId === userId) return t('approvals.why.maker')
  if (request.decisions?.some((decision) => decision.decidedBy === userId)) return t('approvals.why.decided')
  return t('approvals.why.permission', { permission: request.nextLevel?.permission ?? '—' })
}

function levelText(request: ApprovalRequest): string {
  if (request.state !== 'PENDING') return request.requiredLevels ? t('approvals.level.of', { level: request.currentLevel ?? 0, required: request.requiredLevels }) : t('approvals.level.none')
  return t('approvals.level.of', { level: nextLevelOf(request), required: request.requiredLevels ?? nextLevelOf(request) })
}

function AmountCell({ request, className }: { request: ApprovalRequest; className?: string }) {
  const amount = request.amount
  if (amount?.minor === undefined || amount.minor === null || !amount.currency) return <span className="text-ink-3">{'—'}</span>
  return <Money minor={amount.minor} currency={amount.currency} className={className} />
}

function SubjectCell({ request }: { request: ApprovalRequest }) {
  const label = subjectLabel(request.subjectType)
  const href = subjectLink(request)
  const content = (
    <>
      {createElement(subjectIcon(request.subjectType), { 'aria-hidden': true, className: 'size-3.5 shrink-0 text-ink-3' })}
      <span className="truncate">{label}</span>
    </>
  )
  if (!href) return <span className="flex min-w-0 items-center gap-1.5">{content}</span>
  return (
    <Link
      to={href}
      className="flex min-w-0 items-center gap-1.5 rounded-sm text-ink underline-offset-2 outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring/40"
      aria-label={t('approvals.subject.open', { subject: label })}
      data-testid={`approvals-subject-${request.id}`}
    >
      {content}
    </Link>
  )
}

type DecisionButtonsProps = {
  request: ApprovalRequest
  userId: string
  pending: boolean
  busy: boolean
  onApprove: (request: ApprovalRequest) => void
  onReject: (request: ApprovalRequest) => void
  size?: 'xs' | 'lg'
}

function DecisionButtons({ request, userId, pending, busy, onApprove, onReject, size = 'xs' }: DecisionButtonsProps) {
  if (!request.decidableByMe || request.state !== 'PENDING') {
    return <span className="truncate text-xs text-ink-3">{whyNot(request, userId)}</span>
  }
  const title = requestTitle(request)
  return (
    <span className={size === 'lg' ? 'grid grid-cols-2 gap-2' : 'flex items-center justify-end gap-1.5'}>
      <Button
        type="button"
        size={size}
        disabled={busy}
        aria-busy={pending || undefined}
        aria-label={t('approvals.action.approveLabel', { summary: title })}
        data-testid={`approvals-approve-${request.id}`}
        onClick={() => onApprove(request)}
      >
        {pending ? <Spinner className="size-3" /> : <Check aria-hidden />}
        {t('approvals.action.approve')}
      </Button>
      <Button
        type="button"
        size={size}
        variant="outline"
        disabled={busy}
        aria-label={t('approvals.action.rejectLabel', { summary: title })}
        data-testid={`approvals-reject-${request.id}`}
        onClick={() => onReject(request)}
      >
        <X aria-hidden />
        {t('approvals.action.reject')}
      </Button>
    </span>
  )
}

/**
 * Screen 3: the approvals inbox. "Waiting for me" lists the PENDING requests the signed-in person may decide now
 * (`mine=true`); Approve is one click (If-Match = the row's version), Reject asks for a reason. The same screen works
 * on a phone as a list of cards, so the owner can decide on the go. Live: SSE topic `approvals` refreshes the list.
 */
export function ApprovalsPage() {
  const { me } = useSession()
  const userId = me.user.id
  const isMobile = useIsMobile()
  const queryClient = useQueryClient()
  const [params, setParams] = useSearchParams()
  const viewParam = params.get('view')
  const view: InboxView = isInboxView(viewParam) ? viewParam : 'mine'
  const subjectType = params.get('subject')
  const query = inboxQueryParams(view, subjectType)
  const list = useInfiniteQuery(approvalListQuery(query))
  const rows = flattenPages(list.data)
  const total = pagedTotal(list.data)

  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [rejecting, setRejecting] = useState<ApprovalRequest | null>(null)
  const [stepUpFor, setStepUpFor] = useState<ApprovalRequest | null>(null)
  const decide = useDecideApproval()
  const lastKey = useRef({ key: '', at: 0 })

  const refresh = () => void queryClient.invalidateQueries({ queryKey: approvalKeys.all })
  useEventStream(['approvals'], Object.fromEntries(APPROVAL_EVENTS.map((name) => [name, refresh])), {
    enabled: typeof EventSource !== 'undefined',
  })

  const setParam = (name: string, value: string | null) => {
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value) next.set(name, value)
        else next.delete(name)
        return next
      },
      { replace: true },
    )
  }

  const approve = (request: ApprovalRequest) => {
    if (!request.decidableByMe || decide.isPending) return
    decide.mutate(
      { request, decision: 'APPROVE' },
      {
        onSuccess: (updated) => {
          if (updated.state === 'PENDING') toast.success(t('approvals.toast.levelApproved', { level: updated.currentLevel ?? nextLevelOf(request) }))
          else toast.success(t('approvals.toast.approved', { summary: requestTitle(request) }))
        },
        onError: (error) => {
          if (isStepUpRequired(error)) {
            setStepUpFor(request)
            return
          }
          const problem = toProblemError(error)
          if (problem.isStale) toast.warning(t('approvals.toast.stale'))
          else toast.error(problem.title, { description: problem.detail })
        },
      },
    )
  }

  const reject = async (request: ApprovalRequest, reason: string) => {
    await decide.mutateAsync({ request, decision: 'REJECT', reason })
    toast.success(t('approvals.toast.rejected', { summary: requestTitle(request) }))
  }

  const openReject = (request: ApprovalRequest) => {
    if (request.decidableByMe && request.state === 'PENDING') setRejecting(request)
  }

  /** a / r on the focused row (DataTable rows are the focus targets; keys inside buttons belong to the buttons). */
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const previous = lastKey.current
    lastKey.current = { key: event.key, at: event.timeStamp }
    if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return
    if (event.key !== 'a' && event.key !== 'r') return
    if (previous.key === 'g' && event.timeStamp - previous.at < SEQUENCE_GUARD_MS) return
    const row = (event.target as HTMLElement).closest<HTMLElement>('tr[data-row-id]')
    if (!row || event.target !== row) return
    const request = rows.find((candidate) => candidate.id === row.dataset.rowId)
    if (!request) return
    event.preventDefault()
    if (event.key === 'a') approve(request)
    else openReject(request)
  }

  const busyId = decide.isPending ? decide.variables?.request.id : undefined
  const selected = rows.find((request) => request.id === selectedId) ?? null

  const columns: DataTableColumn<ApprovalRequest>[] = [
    { id: 'subject', header: t('approvals.col.subject'), width: 190, cell: (request) => <SubjectCell request={request} /> },
    {
      id: 'summary',
      header: t('approvals.col.summary'),
      minWidth: 220,
      cell: (request) => (
        <BidiText className="block truncate" title={request.summary}>
          {request.summary || subjectLabel(request.subjectType)}
        </BidiText>
      ),
    },
    { id: 'amount', header: t('approvals.col.amount'), numeric: true, width: 150, cell: (request) => <AmountCell request={request} /> },
    { id: 'level', header: t('approvals.col.level'), width: 110, cell: (request) => <span className="text-ink-2 tabular-nums">{levelText(request)}</span> },
    { id: 'maker', header: t('approvals.col.maker'), width: 160, cell: (request) => <BidiText className="block truncate">{request.makerName ?? '—'}</BidiText> },
    { id: 'requested', header: t('approvals.col.requested'), width: 110, cell: (request) => <TimeAgo value={request.createdAt} /> },
    { id: 'state', header: t('approvals.col.state'), width: 110, cell: (request) => <StatusChip {...statusChipProps(APPROVAL_STATES, request.state)} /> },
    {
      id: 'actions',
      header: t('approvals.col.actions'),
      width: 200,
      align: 'end',
      cell: (request) => (
        <DecisionButtons
          request={request}
          userId={userId}
          pending={busyId === request.id}
          busy={decide.isPending}
          onApprove={approve}
          onReject={openReject}
        />
      ),
    },
  ]

  const empty =
    view === 'mine'
      ? { icon: Inbox, title: t('approvals.empty.mineTitle'), description: t('approvals.empty.mineDescription') }
      : { icon: Inbox, title: t('approvals.empty.title'), description: t('approvals.empty.description') }

  return (
    <div>
      <PageHeader
        eyebrow={t('approvals.inbox.eyebrow')}
        title={t('approvals.inbox.title')}
        description={t('approvals.inbox.summary')}
        meta={total !== undefined ? <span data-testid="approvals-count">{t('approvals.inbox.count', { count: total })}</span> : null}
      />
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <ToggleGroup
          type="single"
          variant="outline"
          size="sm"
          spacing={0}
          value={view}
          onValueChange={(value) => value && setParam('view', value === 'mine' ? null : value)}
          aria-label={t('approvals.view.label')}
          className="flex-wrap"
        >
          {INBOX_VIEWS.map((option) => (
            <ToggleGroupItem key={option} value={option} className="px-2.5 text-xs" data-testid={`approvals-view-${option}`}>
              {t(`approvals.view.${option}`)}
            </ToggleGroupItem>
          ))}
        </ToggleGroup>
        <Select value={subjectType ?? ALL_SUBJECTS} onValueChange={(value) => setParam('subject', value === ALL_SUBJECTS ? null : value)}>
          <SelectTrigger size="sm" className="min-w-44 text-xs" aria-label={t('approvals.filter.subject')} data-testid="approvals-subject-filter">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem value={ALL_SUBJECTS}>{t('approvals.filter.allSubjects')}</SelectItem>
            {SUBJECT_TYPES.map((type) => (
              <SelectItem key={type} value={type}>
                {subjectLabel(type)}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        {isMobile ? null : (
          <p className="ms-auto flex items-center gap-1.5 text-xs text-ink-3">
            <KbdHint keys="a" />
            <KbdHint keys="r" />
            <KbdHint keys="enter" />
            <span>{t('approvals.inbox.keys')}</span>
          </p>
        )}
      </div>

      {isMobile ? (
        <MobileList
          rows={rows}
          userId={userId}
          loading={list.isPending}
          error={list.error}
          onRetry={() => void list.refetch()}
          hasMore={list.hasNextPage}
          loadingMore={list.isFetchingNextPage}
          onLoadMore={() => void list.fetchNextPage()}
          busyId={busyId}
          busy={decide.isPending}
          onApprove={approve}
          onReject={openReject}
          onOpen={(request) => setSelectedId(request.id ?? null)}
          empty={empty}
        />
      ) : (
        <div onKeyDown={onKeyDown}>
          <DataTable
            data-testid="approvals-table"
            label={t('approvals.inbox.tableLabel')}
            columns={columns}
            rows={rows}
            getRowId={(request) => request.id ?? ''}
            rowTestId={(request) => `approvals-row-${request.id}`}
            loading={list.isPending}
            error={list.error}
            onRetry={() => void list.refetch()}
            hasMore={list.hasNextPage}
            onLoadMore={() => void list.fetchNextPage()}
            loadingMore={list.isFetchingNextPage}
            totalCount={total}
            onRowActivate={(request) => setSelectedId(request.id ?? null)}
            selectedRowId={selectedId}
            empty={empty}
          />
        </div>
      )}

      <ApprovalDetailDrawer
        requestId={selectedId}
        fallback={selected}
        userId={userId}
        busy={decide.isPending}
        onClose={() => setSelectedId(null)}
        onApprove={approve}
        onReject={openReject}
      />
      <StepUpDialog
        open={stepUpFor !== null}
        onOpenChange={(open) => !open && setStepUpFor(null)}
        onVerified={() => {
          const request = stepUpFor
          setStepUpFor(null)
          if (request) approve(request)
        }}
      />
      <ReasonDialog
        open={rejecting !== null}
        onOpenChange={(open) => !open && setRejecting(null)}
        title={t('approvals.reject.title')}
        description={rejecting ? `${subjectLabel(rejecting.subjectType)}: ${requestTitle(rejecting)}. ${t('approvals.reject.description')}` : undefined}
        label={t('approvals.reject.reason')}
        hint={t('approvals.reject.reasonHint')}
        submitLabel={t('approvals.reject.submit')}
        maxLength={2000}
        testId="approvals-reject-dialog"
        onSubmit={async (reason) => {
          if (rejecting) await reject(rejecting, reason)
        }}
      />
    </div>
  )
}

type MobileListProps = {
  rows: ApprovalRequest[]
  userId: string
  loading: boolean
  error: unknown
  onRetry: () => void
  hasMore: boolean
  loadingMore: boolean
  onLoadMore: () => void
  busyId: string | undefined
  busy: boolean
  onApprove: (request: ApprovalRequest) => void
  onReject: (request: ApprovalRequest) => void
  onOpen: (request: ApprovalRequest) => void
  empty: { icon: typeof Inbox; title: string; description: string }
}

/** Phones: one card per request with large Approve / Reject buttons (the owner decides from anywhere). */
function MobileList({ rows, userId, loading, error, onRetry, hasMore, loadingMore, onLoadMore, busyId, busy, onApprove, onReject, onOpen, empty }: MobileListProps) {
  if (error && rows.length === 0) return <ProblemAlert error={error} onRetry={onRetry} />
  if (loading) {
    return (
      <p className="flex items-center gap-2 py-8 text-sm text-ink-3" role="status">
        <Spinner className="size-4" />
        {t('common.loading')}
      </p>
    )
  }
  if (rows.length === 0) return <EmptyState icon={empty.icon} title={empty.title} description={empty.description} />
  return (
    <div className="space-y-3">
      <ul className="space-y-2" aria-label={t('approvals.inbox.listLabel')} data-testid="approvals-cards">
        {rows.map((request) => (
          <li key={request.id} className="panel space-y-2.5 p-3.5" data-testid={`approvals-row-${request.id}`}>
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0 space-y-0.5">
                <div className="text-xs text-ink-3">
                  <SubjectCell request={request} />
                </div>
                <BidiText as="p" className="text-sm font-medium text-pretty text-ink">
                  {request.summary || subjectLabel(request.subjectType)}
                </BidiText>
              </div>
              <AmountCell request={request} className="shrink-0 text-sm font-semibold" />
            </div>
            <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-ink-3">
              <StatusChip {...statusChipProps(APPROVAL_STATES, request.state)} />
              <span className="tabular-nums">{levelText(request)}</span>
              <span aria-hidden>{'·'}</span>
              <BidiText>{request.makerName ?? '—'}</BidiText>
              <span aria-hidden>{'·'}</span>
              <TimeAgo value={request.createdAt} />
            </p>
            <DecisionButtons request={request} userId={userId} pending={busyId === request.id} busy={busy} onApprove={onApprove} onReject={onReject} size="lg" />
            <Button type="button" variant="link" size="sm" className="h-auto px-0" onClick={() => onOpen(request)}>
              {t('approvals.action.details')}
            </Button>
          </li>
        ))}
      </ul>
      {hasMore ? (
        <Button type="button" variant="outline" className="w-full" disabled={loadingMore} onClick={onLoadMore}>
          {loadingMore ? <Spinner className="size-3.5" /> : null}
          {t('approvals.inbox.loadMore')}
        </Button>
      ) : null}
    </div>
  )
}
