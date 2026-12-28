import { useQuery } from '@tanstack/react-query'
import { Check, ClipboardCheck, ExternalLink, FileSpreadsheet, Play, Send, X } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { toast } from 'sonner'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { EmptyState } from '@/components/kit/EmptyState'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { defineStatuses, statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { TimeAgo } from '@/components/kit/TimeAgo'
import { Button } from '@/components/ui/button'
import { Label } from '@/components/ui/label'
import { Skeleton } from '@/components/ui/skeleton'
import { Spinner } from '@/components/ui/spinner'
import { Textarea } from '@/components/ui/textarea'
import { type ApprovalRequest, approvalQuery, useDecideApproval } from '@/features/approvals/api'
import { ReasonDialog } from '@/features/approvals/ReasonDialog'
import { useSession } from '@/features/auth/session'
import {
  checkKey,
  checkResult,
  GO_LIVE_STATES,
  currentEntityQuery,
  type GoLive,
  type GoLiveFile,
  type GoLiveState,
  goLiveQuery,
  importFileQuery,
  type TieOutCheck,
  type TieOutGroup,
  testIdKey,
  tieOutGroup,
  useRunTieOuts,
  useSubmitGoLive,
} from '@/features/golive/api'
import { formatNumber, t, tOr } from '@/i18n'
import { toProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'

const GO_LIVE_STATUS = defineStatuses({
  NOT_STARTED: { tone: 'neutral', label: 'golive.state.NOT_STARTED' },
  IMPORTED: { tone: 'info', label: 'golive.state.IMPORTED' },
  TIED_OUT: { tone: 'progress', label: 'golive.state.TIED_OUT' },
  APPROVED: { tone: 'progress', label: 'golive.state.APPROVED' },
  POSTED: { tone: 'positive', label: 'golive.state.POSTED' },
})

const CHECK_RESULTS = defineStatuses({
  PASSED: { tone: 'positive', label: 'golive.tieouts.result.PASSED' },
  FAILED: { tone: 'negative', label: 'golive.tieouts.result.FAILED' },
  WARNING: { tone: 'caution', label: 'golive.tieouts.result.WARNING' },
})

const FILE_STATES = defineStatuses({
  VERIFIED: { tone: 'positive', label: 'golive.oracle.VERIFIED' },
  PUBLISHED: { tone: 'positive', label: 'golive.oracle.PUBLISHED' },
  UNVERIFIED: { tone: 'caution', label: 'golive.oracle.UNVERIFIED' },
  REJECTED: { tone: 'negative', label: 'golive.oracle.REJECTED' },
})

/**
 * Screen 4: the go-live. The accountant imports the opening trial balance and open items, runs the tie-outs (every
 * control account against its items, every money account against its bank balance) and submits; the finance manager
 * approves (here or in the inbox); the opening journal then posts and the opening period closes.
 */
export function GoLivePage() {
  const goLive = useQuery(goLiveQuery)
  const data = goLive.data

  return (
    <div className="space-y-5">
      <PageHeader
        eyebrow={t('golive.golive.eyebrow')}
        title={t('golive.golive.title')}
        description={t('golive.golive.summary')}
        meta={
          data ? (
            <>
              <StatusChip size="md" data-testid="golive-state" {...statusChipProps(GO_LIVE_STATUS, data.state)} />
              {data.cutOverDate ? (
                <span>
                  {t('golive.golive.cutOver')} <BusinessDate value={data.cutOverDate} data-testid="golive-cutover" />
                </span>
              ) : null}
              {data.openingPeriod?.code ? <span>{t('golive.golive.openingPeriod', { code: data.openingPeriod.code })}</span> : null}
            </>
          ) : null
        }
      />
      {goLive.isPending ? (
        <div className="space-y-3" aria-busy="true">
          <Skeleton className="h-16 w-full" />
          <Skeleton className="h-40 w-full" />
        </div>
      ) : goLive.error ? (
        <ProblemAlert error={goLive.error} onRetry={() => void goLive.refetch()} />
      ) : data ? (
        <>
          <BooksModeCallout />
          <GoLiveContent goLive={data} />
        </>
      ) : null}
    </div>
  )
}

/** r2b section 12 row 36: Books mode expects a full trial balance; nothing blocks. */
function BooksModeCallout() {
  const entity = useQuery(currentEntityQuery)
  if (entity.data?.mode !== 'BOOKS') return null
  return (
    <div role="note" className="panel border-s-4 border-s-sky-500 p-3 text-sm" data-testid="golive-books-full-tb">
      {t('golive.books.fullTb')}
    </div>
  )
}

function GoLiveContent({ goLive }: { goLive: GoLive }) {
  const state = goLive.state ?? 'NOT_STARTED'
  return (
    <>
      <Stepper state={state} />
      <NextStep goLive={goLive} state={state} />
      <FilesSection files={goLive.files ?? []} />
      <TotalsSection goLive={goLive} />
      <TieOutsSection goLive={goLive} />
    </>
  )
}

function Stepper({ state }: { state: GoLiveState }) {
  const current = GO_LIVE_STATES.indexOf(state)
  return (
    <ol aria-label={t('golive.stepper.label')} className="panel grid grid-cols-1 gap-2 p-3 sm:grid-cols-5" data-testid="golive-stepper">
      {GO_LIVE_STATES.map((step, index) => {
        const done = index < current || (index === current && step === 'POSTED')
        const active = index === current
        return (
          <li
            key={step}
            aria-current={active ? 'step' : undefined}
            className={cn(
              'flex items-center gap-2 rounded-md px-2 py-1.5 text-[13px]',
              active ? 'bg-money-subtle font-semibold text-money' : done ? 'text-ink' : 'text-ink-3',
            )}
          >
            <span
              aria-hidden
              className={cn(
                'grid size-5 shrink-0 place-items-center rounded-full border text-[11px] tabular-nums',
                done ? 'border-money bg-money text-white' : active ? 'border-money text-money' : 'border-line-strong',
              )}
            >
              {done ? <Check className="size-3" strokeWidth={3} /> : index + 1}
            </span>
            <span>{t(`golive.stepper.${step}`)}</span>
            <span className="sr-only">{`(${done ? t('golive.stepper.done') : active ? t('golive.stepper.current') : t('golive.stepper.next')})`}</span>
          </li>
        )
      })}
    </ol>
  )
}

function NextStep({ goLive, state }: { goLive: GoLive; state: GoLiveState }) {
  const { can } = useSession()
  const approval = goLive.approval
  const requestId = approval?.requestId
  const request = useQuery({ ...approvalQuery(requestId ?? ''), enabled: !!requestId && can('approvals:read') })
  const pending = approval?.state === 'PENDING'
  const rejectedReason =
    approval?.state === 'REJECTED' ? request.data?.decisions?.find((decision) => decision.decision === 'REJECT')?.reason : undefined

  return (
    <section className="panel space-y-3 p-4" aria-labelledby="golive-next-step">
      <h2 id="golive-next-step" className="text-sm font-semibold text-ink">
        {t('golive.actions.title')}
      </h2>
      {state === 'NOT_STARTED' ? (
        <div className="space-y-3">
          <p className="max-w-3xl text-[13px] text-ink-2">{t('golive.actions.notStarted')}</p>
          <Button asChild variant="outline" size="sm">
            <Link to="/app/imports">{t('golive.actions.openImports')}</Link>
          </Button>
        </div>
      ) : null}
      {state === 'IMPORTED' || state === 'TIED_OUT' ? <PrepareActions goLive={goLive} state={state} pending={pending} /> : null}
      {pending ? (
        <div className="space-y-3">
          <p className="flex flex-wrap items-center gap-2 text-[13px] text-ink-2" data-testid="golive-approval-pending">
            <StatusChip tone="progress" label={t('golive.state.TIED_OUT')} state="PENDING_APPROVAL" />
            <span>{t('golive.actions.pending')}</span>
            {approval?.submittedAt ? (
              <span className="text-ink-3">
                {t('golive.actions.submittedAt')} <TimeAgo value={approval.submittedAt} />
              </span>
            ) : null}
          </p>
          {can('golive:approve') && request.data ? <DecisionPanel request={request.data} /> : null}
          <Button asChild variant="link" size="sm" className="h-auto px-0">
            <Link to="/app/approvals?subject=GO_LIVE">{t('golive.actions.openInbox')}</Link>
          </Button>
        </div>
      ) : null}
      {approval?.state === 'REJECTED' && (state === 'TIED_OUT' || state === 'IMPORTED') ? (
        <div className="rounded-md border border-caution-line bg-caution-subtle px-3 py-2 text-[13px] text-ink" role="status" data-testid="golive-rejected">
          <p>{t('golive.actions.rejected')}</p>
          {rejectedReason ? <BidiText as="p" className="mt-1 text-ink-2">{t('golive.actions.rejectedReason', { reason: rejectedReason })}</BidiText> : null}
        </div>
      ) : null}
      {state === 'APPROVED' ? (
        <p className="flex items-center gap-2 text-[13px] text-ink-2" role="status">
          <Spinner className="size-3.5" />
          {t('golive.actions.approved')}
        </p>
      ) : null}
      {state === 'POSTED' ? (
        <div className="flex flex-wrap items-center gap-3">
          <p className="text-[13px] text-ink-2">{t('golive.actions.posted')}</p>
          {goLive.openingJournalId ? (
            <Button asChild variant="outline" size="sm">
              <Link to={`/app/journals/${encodeURIComponent(goLive.openingJournalId)}`} data-testid="golive-opening-journal">
                <ExternalLink aria-hidden />
                {t('golive.actions.openingJournal')}
              </Link>
            </Button>
          ) : null}
        </div>
      ) : null}
    </section>
  )
}

/** Run tie-outs and Submit (golive:prepare). Both fire at once: the tour clicks them and waits for the POST. */
function PrepareActions({ goLive, state, pending }: { goLive: GoLive; state: 'IMPORTED' | 'TIED_OUT'; pending: boolean }) {
  const { can } = useSession()
  const run = useRunTieOuts()
  const submit = useSubmitGoLive()
  const [note, setNote] = useState('')
  if (!can('golive:prepare')) {
    return pending ? null : <p className="text-[13px] text-ink-3">{t('golive.actions.readOnly')}</p>
  }
  const failed = goLive.tieOuts?.passed === false
  const canSubmit = state === 'TIED_OUT' && !failed && !pending
  const hint = pending ? null : state !== 'TIED_OUT' ? t('golive.actions.submitDisabledState') : failed ? t('golive.actions.submitDisabledFailed') : null

  return (
    <div className="space-y-3">
      {pending ? null : <p className="max-w-3xl text-[13px] text-ink-2">{state === 'TIED_OUT' && !failed ? t('golive.actions.tiedOut') : t('golive.actions.imported')}</p>}
      {pending ? null : (
        <div className="max-w-xl space-y-1.5">
          <Label htmlFor="golive-note" className="text-[13px] text-ink-2">
            {t('golive.actions.note')}
          </Label>
          <Textarea
            id="golive-note"
            dir="auto"
            rows={2}
            maxLength={500}
            value={note}
            placeholder={t('golive.actions.notePlaceholder')}
            onChange={(event) => setNote(event.target.value)}
            data-testid="golive-submit-note"
          />
        </div>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Button
          type="button"
          variant={state === 'IMPORTED' ? 'default' : 'outline'}
          disabled={run.isPending || submit.isPending}
          aria-busy={run.isPending || undefined}
          data-testid="golive-run-tieouts"
          onClick={() =>
            run.mutate(undefined, {
              onSuccess: (result) =>
                toast.success(t('golive.actions.ranTieOuts', { result: result.report?.passed ? t('golive.tieouts.passed') : tOr(`golive.state.${result.state ?? ''}`, result.state ?? '') })),
            })
          }
        >
          {run.isPending ? <Spinner className="size-3.5" /> : <Play aria-hidden />}
          {t('golive.actions.runTieOuts')}
        </Button>
        {pending ? null : (
          <Button
            type="button"
            variant={state === 'TIED_OUT' ? 'default' : 'outline'}
            disabled={!canSubmit || submit.isPending || run.isPending}
            aria-busy={submit.isPending || undefined}
            aria-describedby={hint ? 'golive-submit-hint' : undefined}
            data-testid="golive-submit"
            onClick={() => submit.mutate(note, { onSuccess: () => toast.success(t('golive.actions.submitted')) })}
          >
            {submit.isPending ? <Spinner className="size-3.5" /> : <Send aria-hidden />}
            {t('golive.actions.submit')}
          </Button>
        )}
        {hint ? (
          <span id="golive-submit-hint" className="text-xs text-ink-3">
            {hint}
          </span>
        ) : null}
      </div>
    </div>
  )
}

/** The finance manager decides here too (same endpoint as the inbox; the maker never can). */
function DecisionPanel({ request }: { request: ApprovalRequest }) {
  const decide = useDecideApproval()
  const [rejecting, setRejecting] = useState(false)
  const { me } = useSession()
  if (request.makerId === me.user.id) return <p className="text-[13px] text-ink-3">{t('golive.decision.maker')}</p>
  if (!request.decidableByMe) return null
  return (
    <div className="rounded-md border border-line bg-subtle p-3" data-testid="golive-decision">
      <p className="text-[13px] font-semibold text-ink">{t('golive.decision.title')}</p>
      <p className="mb-2.5 text-xs text-ink-3">{t('golive.decision.description')}</p>
      <div className="flex flex-wrap gap-2">
        <Button
          type="button"
          disabled={decide.isPending}
          data-testid="golive-approve"
          onClick={() =>
            decide.mutate(
              { request, decision: 'APPROVE' },
              {
                onSuccess: () => toast.success(t('golive.decision.approved')),
                onError: (error) => {
                  const problem = toProblemError(error)
                  toast.error(problem.title, { description: problem.detail })
                },
              },
            )
          }
        >
          {decide.isPending ? <Spinner className="size-3.5" /> : <Check aria-hidden />}
          {t('golive.decision.approve')}
        </Button>
        <Button type="button" variant="outline" disabled={decide.isPending} data-testid="golive-reject" onClick={() => setRejecting(true)}>
          <X aria-hidden />
          {t('golive.decision.reject')}
        </Button>
      </div>
      <ReasonDialog
        open={rejecting}
        onOpenChange={setRejecting}
        title={t('golive.decision.rejectTitle')}
        description={t('golive.decision.rejectDescription')}
        label={t('approvals.reject.reason')}
        hint={t('approvals.reject.reasonHint')}
        submitLabel={t('approvals.reject.submit')}
        maxLength={2000}
        testId="golive-reject-dialog"
        onSubmit={async (reason) => {
          await decide.mutateAsync({ request, decision: 'REJECT', reason })
          toast.success(t('golive.decision.rejected'))
        }}
      />
    </div>
  )
}

function FileCheckCell({ file }: { file: GoLiveFile }) {
  const { can } = useSession()
  const detail = useQuery({ ...importFileQuery(file.importFileId ?? ''), enabled: !!file.importFileId && can('intake:read'), staleTime: 60_000 })
  if (!file.importFileId) return <span className="text-ink-3">{'—'}</span>
  if (detail.isPending && detail.fetchStatus !== 'idle') return <StatusChip tone="neutral" label={t('golive.oracle.pending')} />
  const state = detail.data?.oracle?.outcome ?? detail.data?.file?.state
  if (!state) return <span className="text-ink-3">{'—'}</span>
  const badge = detail.data?.oracle?.badge
  return (
    <span className="flex min-w-0 items-center gap-1.5" title={badge}>
      <StatusChip {...statusChipProps(FILE_STATES, state)} data-testid={`golive-file-check-${file.importFileId}`} />
      {badge ? <span className="truncate text-xs text-ink-3">{badge}</span> : null}
    </span>
  )
}

function FilesSection({ files }: { files: GoLiveFile[] }) {
  const columns: DataTableColumn<GoLiveFile>[] = [
    { id: 'kind', header: t('golive.files.kind'), width: 170, cell: (file) => tOr(`golive.files.kind.${file.kind ?? ''}`, file.kind ?? '—') },
    {
      id: 'name',
      header: t('golive.files.name'),
      minWidth: 220,
      cell: (file) =>
        file.statementId ? (
          <Link
            to={`/app/statements/${encodeURIComponent(file.statementId)}`}
            className="flex min-w-0 items-center gap-1.5 text-ink underline-offset-2 hover:underline"
            aria-label={t('golive.files.openStatement', { name: file.fileName ?? '' })}
          >
            <FileSpreadsheet aria-hidden className="size-3.5 shrink-0 text-ink-3" />
            <BidiText className="truncate">{file.fileName ?? '—'}</BidiText>
          </Link>
        ) : (
          <BidiText className="truncate">{file.fileName ?? '—'}</BidiText>
        ),
    },
    { id: 'reference', header: t('golive.files.reference'), width: 170, cell: (file) => (file.statementRef ? <CodeId value={file.statementRef} /> : '—') },
    { id: 'revision', header: t('golive.files.revision'), width: 90, numeric: true, cell: (file) => (file.revision === undefined ? '—' : formatNumber(file.revision)) },
    { id: 'lines', header: t('golive.files.lines'), width: 80, numeric: true, cell: (file) => (file.lineCount === undefined ? '—' : formatNumber(file.lineCount)) },
    { id: 'uploaded', header: t('golive.files.uploaded'), width: 120, cell: (file) => <TimeAgo value={file.uploadedAt} /> },
    { id: 'oracle', header: t('golive.files.oracle'), width: 220, cell: (file) => <FileCheckCell file={file} /> },
  ]
  return (
    <section className="space-y-2" aria-labelledby="golive-files">
      <h2 id="golive-files" className="text-sm font-semibold text-ink">
        {t('golive.files.title')}
      </h2>
      <DataTable
        data-testid="golive-files"
        label={t('golive.files.tableLabel')}
        columns={columns}
        rows={files}
        getRowId={(file) => file.statementId ?? file.importFileId ?? file.fileName ?? ''}
        rowTestId={(file) => `golive-file-${file.statementId ?? file.importFileId}`}
        empty={{ icon: FileSpreadsheet, title: t('golive.files.emptyTitle'), description: t('golive.files.emptyDescription') }}
      />
    </section>
  )
}

function TotalsSection({ goLive }: { goLive: GoLive }) {
  const totals = goLive.totals
  if (!totals) return null
  const currency = totals.currency ?? 'EGP'
  const money = (minor: number | undefined, testId: string) =>
    minor === undefined ? '—' : <Money minor={minor} currency={currency} data-testid={testId} />
  return (
    <section className="panel space-y-3 p-4" aria-labelledby="golive-totals">
      <h2 id="golive-totals" className="text-sm font-semibold text-ink">
        {t('golive.totals.title')}
      </h2>
      <KeyValue
        columns={3}
        items={[
          { label: t('golive.totals.debit'), value: money(totals.trialBalanceDebitMinor, 'golive-total-debit'), numeric: true },
          { label: t('golive.totals.credit'), value: money(totals.trialBalanceCreditMinor, 'golive-total-credit'), numeric: true },
          {
            label: t('golive.totals.items'),
            value: totals.openItemCount === undefined ? '—' : t('golive.totals.itemsValue', { count: totals.openItemCount }),
            numeric: true,
            hint: totals.openItemTotalMinor === undefined ? undefined : money(totals.openItemTotalMinor, 'golive-total-items'),
          },
        ]}
      />
    </section>
  )
}

function checkLabel(check: TieOutCheck): string {
  const vars = { code: check.accountCode ?? '—', moneyAccount: check.moneyAccountCode ?? '—' }
  return tOr(`golive.tieouts.kind.${check.kind ?? ''}`, check.kind ?? check.checkId ?? '—', vars)
}

type KeyedCheck = { key: string; check: TieOutCheck }

const GROUPS: readonly TieOutGroup[] = ['control', 'money', 'file']

function TieOutsSection({ goLive }: { goLive: GoLive }) {
  const report = goLive.tieOuts
  const checks: KeyedCheck[] = (report?.checks ?? []).map((check, index) => ({ key: checkKey(check, index), check }))
  const failed = checks.filter(({ check }) => checkResult(check) === 'FAILED').length
  return (
    <section className="space-y-3" aria-labelledby="golive-tieouts">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <div className="space-y-0.5">
          <h2 id="golive-tieouts" className="text-sm font-semibold text-ink">
            {t('golive.tieouts.title')}
          </h2>
          <p className="max-w-3xl text-xs text-ink-3">{t('golive.tieouts.description')}</p>
        </div>
        {checks.length > 0 ? (
          <span className="flex items-center gap-2 text-xs text-ink-3">
            <StatusChip
              data-testid="golive-tieouts-result"
              tone={failed === 0 ? 'positive' : 'negative'}
              label={failed === 0 ? t('golive.tieouts.passed') : t('golive.tieouts.failed', { count: failed })}
              state={failed === 0 ? 'PASSED' : 'FAILED'}
            />
            {report?.ranAt ? (
              <span>
                {t('golive.tieouts.ranAt')} <TimeAgo value={report.ranAt} />
              </span>
            ) : null}
          </span>
        ) : null}
      </div>
      {checks.length === 0 ? (
        <EmptyState icon={ClipboardCheck} title={t('golive.tieouts.none')} />
      ) : (
        GROUPS.map((group) => {
          const rows = checks.filter(({ check }) => tieOutGroup(check) === group)
          return rows.length === 0 ? null : <TieOutTable key={group} group={group} rows={rows} fallbackCurrency={goLive.totals?.currency ?? 'EGP'} />
        })
      )}
    </section>
  )
}

function TieOutTable({ group, rows, fallbackCurrency }: { group: TieOutGroup; rows: KeyedCheck[]; fallbackCurrency: string }) {
  const amount = (check: TieOutCheck, minor: number | undefined) =>
    minor === undefined || minor === null ? <span className="text-ink-3">{'—'}</span> : <Money minor={minor} currency={check.currency ?? fallbackCurrency} showCurrency={false} />
  const groupLabel = t(`golive.tieouts.group.${group}`)
  const columns: DataTableColumn<KeyedCheck>[] = [
    {
      id: 'check',
      header: t('golive.tieouts.col.check'),
      minWidth: 260,
      cell: ({ check }) => (
        <span className="block min-w-0 truncate" title={check.message}>
          {checkLabel(check)}
          {check.blocking === false ? <span className="ms-1.5 text-xs text-ink-3">{`(${t('golive.tieouts.nonBlocking')})`}</span> : null}
        </span>
      ),
    },
    { id: 'expected', header: t('golive.tieouts.col.expected'), numeric: true, width: 140, cell: ({ check }) => amount(check, check.expectedMinor) },
    { id: 'actual', header: t('golive.tieouts.col.actual'), numeric: true, width: 140, cell: ({ check }) => amount(check, check.actualMinor) },
    { id: 'difference', header: t('golive.tieouts.col.difference'), numeric: true, width: 130, cell: ({ check }) => amount(check, check.differenceMinor) },
    {
      id: 'result',
      header: t('golive.tieouts.col.result'),
      width: 110,
      cell: ({ key, check }) => <StatusChip data-testid={`golive-tieout-${testIdKey(key)}`} {...statusChipProps(CHECK_RESULTS, checkResult(check))} />,
    },
    {
      id: 'message',
      header: t('golive.tieouts.col.message'),
      minWidth: 200,
      cell: ({ check }) => (check.message ? <BidiText className="block truncate text-ink-3" title={check.message}>{check.message}</BidiText> : null),
    },
  ]
  return (
    <div className="space-y-1.5">
      <h3 className="eyebrow">{groupLabel}</h3>
      <DataTable
        data-testid={`golive-tieouts-${group}`}
        label={t('golive.tieouts.tableLabel', { group: groupLabel })}
        columns={columns}
        rows={rows}
        getRowId={({ key }) => key}
        rowTestId={({ key }) => `golive-tieout-row-${testIdKey(key)}`}
      />
    </div>
  )
}
