import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { ConfirmDialog } from '@/components/kit/ConfirmDialog'
import { Drawer } from '@/components/kit/Drawer'
import { Money } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { useSession } from '@/features/auth/session'
import {
  type Checklist,
  type ChecklistPeriod,
  checklistQuery,
  closeApi,
  closeKeys,
  type CloseTask,
  evidenceHref,
  type PeriodTransitionResult,
  type ProcedureName,
  periodsQuery,
} from '@/features/close/api'
import { type PeriodAction, periodActions } from '@/features/close/close-model'
import { CHECK_STATUS, PERIOD_STATUS, TASK_STATE } from '@/features/close/statuses'
import { testIdQualifier } from '@/features/reports/period'
import { t } from '@/i18n'

const GROUPS = ['CHECK', 'PROCEDURE', 'MANUAL'] as const
const PROCEDURES: { name: Exclude<ProcedureName, 'CHECKS'>; testId: string }[] = [
  { name: 'ACCRUALS', testId: 'close-procedure-accruals' },
  { name: 'FX_REVALUATION', testId: 'close-procedure-fx-revaluation' },
  { name: 'INVENTORY_TRUE_UP', testId: 'close-procedure-inventory-true-up' },
]


/** Screen 35: the close checklist of one period, its procedures and the period transitions. */
export function ClosePeriodPage() {
  const { periodId = '' } = useParams()
  const navigate = useNavigate()
  const session = useSession()
  const queryClient = useQueryClient()
  const checklist = useQuery(checklistQuery(periodId))
  const periods = useQuery(periodsQuery())
  const [evidenceOf, setEvidenceOf] = useState<CloseTask | null>(null)
  const [pending, setPending] = useState<PeriodAction | null>(null)
  const [taskAction, setTaskAction] = useState<{ task: CloseTask; to: 'WAIVED' | 'BLOCKED' } | null>(null)
  const [reason, setReason] = useState('')
  const [last, setLast] = useState<PeriodTransitionResult | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const refresh = () => queryClient.invalidateQueries({ queryKey: closeKeys.all })
  const canPrepare = session.can('close:prepare')

  const procedure = useMutation({
    mutationFn: (name: ProcedureName) => closeApi.runProcedure(periodId, name),
    onSuccess: (result) => {
      setNotice(t('close.procedure.done', { procedure: result.procedure ?? '', state: result.taskState ?? '' }))
      return refresh()
    },
  })
  const moveTask = useMutation({
    mutationFn: ({ task, to, why }: { task: CloseTask; to: string; why?: string }) => closeApi.moveTask(task, to, why),
    onSuccess: (result) => {
      if (result && 'approvalRequestId' in result && !('taskKey' in result)) setNotice(t('close.requested'))
      return refresh()
    },
  })

  const data: Checklist | undefined = checklist.data
  if (checklist.error) return <ProblemAlert error={checklist.error} onRetry={() => void checklist.refetch()} />
  if (!data) return <PageHeader eyebrow={t('close.eyebrow')} title={t('close.nav.close')} />
  const period: ChecklistPeriod = data.period
  const actions = periodActions(period.status, period.isLatestClosed, session.can)
  const regular = (periods.data?.items ?? []).filter((p) => p.kind === 'REGULAR')
  const error = procedure.error ?? moveTask.error

  return (
    <div>
      <PageHeader
        eyebrow={t('close.eyebrow')}
        title={t('close.checklist.title', { code: period.code })}
        description={t('close.checklist.summary')}
        meta={
          <span className="flex flex-wrap items-center gap-3 text-[13px] text-ink-2">
            <StatusChip size="md" {...statusChipProps(PERIOD_STATUS, period.status)} data-testid="close-period-status" />
            <span>
              <BusinessDate value={period.start} /> – <BusinessDate value={period.end} />
            </span>
            <span data-testid="close-period-version">{t('close.checklist.version', { version: period.version })}</span>
            <span data-testid="close-count">{t('close.checklist.closeCount', { count: period.closeCount })}</span>
            <Link className="underline" to={`/app/close/${period.id}/late-postings`} data-testid="close-late-postings-link">
              {t('close.late.link', { count: data.latePostings?.count ?? 0 })}
            </Link>
          </span>
        }
        actions={
          <span className="flex flex-wrap gap-2">
            {canPrepare && period.status !== 'CLOSED' ? (
              <Button variant="outline" onClick={() => procedure.mutate('CHECKS')} disabled={procedure.isPending} data-testid="close-run-checks">
                {t('close.runChecks')}
              </Button>
            ) : null}
            {actions.map((action) => (
              <Button key={action.to} variant={action.to === 'CLOSED' ? 'default' : 'outline'} onClick={() => { setReason(''); setPending(action) }} data-testid={action.testId}>
                {action.label}
              </Button>
            ))}
          </span>
        }
      />
      <div className="mb-3 flex flex-wrap items-center gap-3 text-xs">
        <label className="flex items-center gap-1.5 text-ink-2">
          {t('close.checklist.period')}
          <select
            className="rounded border border-line-strong bg-surface px-2 py-1"
            value={period.id}
            onChange={(event) => void navigate(`/app/close/${event.target.value}`)}
            data-testid="close-period-picker"
          >
            {(regular.length ? regular : [{ id: period.id, code: period.code }]).map((p) => (
              <option key={p.id} value={p.id}>
                {p.code}
              </option>
            ))}
          </select>
        </label>
        <Readiness label={t('close.readiness.softClose')} gate={data.readiness.softClose} testId="close-readiness-soft-close" />
        <Readiness label={t('close.readiness.close')} gate={data.readiness.close} testId="close-readiness-close" />
        {notice ? <span role="status" data-testid="close-notice">{notice}</span> : null}
        {last?.balances ? (
          <span data-testid="close-balances-recomputed" data-recomputed={String(last.balances.recomputed)}>
            {last.balances.recomputed ? t('close.balances.recomputed') : t('close.balances.frozen')}
          </span>
        ) : null}
      </div>
      {error ? <ProblemAlert error={error} className="mb-3" /> : null}
      {GROUPS.map((group) => (
        <section key={group} className="mb-5" aria-labelledby={`close-group-${group}`}>
          <h2 id={`close-group-${group}`} className="mb-2 text-sm font-semibold">
            {t(`close.group.${group}`)}
          </h2>
          <div tabIndex={0} role="region" aria-label={t(`close.group.${group}`)} className="overflow-x-auto">
          <table className="w-full text-[13px]">
            <thead>
              <tr className="text-start text-ink-3">
                <th className="text-start">{t('close.col.task')}</th>
                <th className="text-start">{t('close.col.due')}</th>
                <th className="text-start">{t('close.col.owner')}</th>
                <th className="text-start">{t('close.col.state')}</th>
                <th className="text-start">{t('close.col.check')}</th>
                <th className="text-start">{t('close.col.actions')}</th>
              </tr>
            </thead>
            <tbody>
              {data.tasks
                .filter((task) => task.kind === group)
                .map((task) => (
                  <TaskRow
                    key={task.id}
                    task={task}
                    closed={period.status === 'CLOSED'}
                    canPrepare={canPrepare}
                    onEvidence={() => setEvidenceOf(task)}
                    onProcedure={(name) => procedure.mutate(name)}
                    onMove={(to) => (to === 'WAIVED' || to === 'BLOCKED' ? (setReason(''), setTaskAction({ task, to })) : moveTask.mutate({ task, to }))}
                  />
                ))}
            </tbody>
          </table>
          </div>
        </section>
      ))}
      <Drawer open={!!evidenceOf} onOpenChange={(open) => !open && setEvidenceOf(null)} title={t('close.evidence.title', { task: evidenceOf?.nameEn ?? '' })} data-testid="close-evidence-drawer">
        <ul className="space-y-1 text-[13px]">
          {(evidenceOf?.lastCheck?.evidence ?? []).map((row) => {
            const href = evidenceHref(row)
            return (
              <li key={`${row.kind}-${row.id}`} data-testid={`close-evidence-row-${row.id}`}>
                <span className="text-ink-3">{row.kind}</span> {href ? <Link to={href}>{row.label ?? row.id}</Link> : (row.label ?? row.id)}
                {row.amountMinor != null ? <Money className="ms-2" minor={row.amountMinor} currency="EGP" /> : null}
              </li>
            )
          })}
          {(evidenceOf?.lastCheck?.evidence ?? []).length === 0 ? <li>{t('close.evidence.none')}</li> : null}
        </ul>
      </Drawer>
      <ConfirmDialog
        open={!!pending}
        onOpenChange={(open) => !open && setPending(null)}
        title={pending?.label ?? ''}
        description={pending?.description}
        confirmLabel={pending?.label ?? ''}
        tone={pending?.tone}
        confirmTestId="close-confirm"
        onConfirm={async () => {
          if (!pending) return
          const result = await closeApi.movePeriod(period, pending.to, reason || pending.label)
          setLast(result)
          if (result.approvalRequestId) setNotice(t('close.requested'))
          await refresh()
        }}
      >
        <ReasonField value={reason} onChange={setReason} testId={pending?.to === 'REOPENED' ? 'close-reopen-reason' : 'close-reason'} />
      </ConfirmDialog>
      <ConfirmDialog
        open={!!taskAction}
        onOpenChange={(open) => !open && setTaskAction(null)}
        title={taskAction ? t(taskAction.to === 'WAIVED' ? 'close.action.waiveTitle' : 'close.action.blockTitle', { task: taskAction.task.nameEn ?? '' }) : ''}
        description={taskAction?.to === 'WAIVED' ? t('close.action.waiveDescription') : undefined}
        confirmLabel={taskAction?.to === 'WAIVED' ? t('close.action.waive') : t('close.action.block')}
        confirmTestId="close-task-confirm"
        onConfirm={async () => {
          if (!taskAction) return
          await moveTask.mutateAsync({ task: taskAction.task, to: taskAction.to, why: reason })
        }}
      >
        <ReasonField value={reason} onChange={setReason} />
      </ConfirmDialog>
    </div>
  )
}

function ReasonField({ value, onChange, testId = 'close-reason' }: { value: string; onChange: (value: string) => void; testId?: string }) {
  return (
    <label className="mt-2 flex flex-col gap-1 text-xs">
      {t('close.action.reason')}
      <textarea className="rounded border border-line-strong bg-surface p-2 text-[13px]" value={value} onChange={(event) => onChange(event.target.value)} data-testid={testId} />
    </label>
  )
}

function Readiness({ label, gate, testId }: { label: string; gate: { ready: boolean; blockers: { taskKey: string }[] }; testId: string }) {
  return (
    <span data-testid={testId} data-ready={String(gate.ready)} title={gate.blockers.map((b) => b.taskKey).join(', ')}>
      {label}: {gate.ready ? t('close.readiness.ready') : t('close.readiness.blocked', { count: gate.blockers.length })}
    </span>
  )
}

function TaskRow({
  task,
  closed,
  canPrepare,
  onEvidence,
  onProcedure,
  onMove,
}: {
  task: CloseTask
  closed: boolean
  canPrepare: boolean
  onEvidence: () => void
  onProcedure: (name: ProcedureName) => void
  onMove: (to: string) => void
}) {
  const key = testIdQualifier(task.checkKey ?? task.taskKey ?? '')
  const finished = task.state === 'DONE' || task.state === 'WAIVED'
  const procedure = PROCEDURES.find((p) => p.name === task.procedure)
  return (
    <tr className="border-t border-line" data-testid={`close-task-${task.taskKey}`}>
      <td>
        <span>{task.nameEn}</span>
        {task.nameAr ? (
          <span lang="ar" dir="auto" className="mx-2 font-arabic text-ink-3">
            {task.nameAr}
          </span>
        ) : null}
        {task.severity === 'INFO' ? <span className="ms-2 text-ink-3">INFO</span> : null}
      </td>
      <td>{task.dueOn ? <BusinessDate value={task.dueOn} /> : null}</td>
      <td className="text-ink-2">{task.ownerRole}</td>
      <td>
        <StatusChip {...statusChipProps(TASK_STATE, task.state)} data-testid={`close-task-state-${task.taskKey}`} />
        {task.waiver && task.state !== 'WAIVED' ? <span className="ms-2 text-ink-3">{t('close.waiver.pending')}</span> : null}
      </td>
      <td data-testid={task.checkKey ? `close-check-${key}` : undefined}>
        {task.lastCheck ? (
          <span className="flex items-center gap-2">
            <StatusChip {...statusChipProps(CHECK_STATUS, task.lastCheck.status)} data-testid={`close-check-status-${key}`} />
            {task.lastCheck.violations ? <span data-testid={`close-check-violations-${key}`}>{t('close.violations', { count: task.lastCheck.violations })}</span> : null}
            <Button size="xs" variant="ghost" onClick={onEvidence} data-testid={`close-check-evidence-${key}`}>
              {t('close.evidence')}
            </Button>
          </span>
        ) : null}
      </td>
      <td>
        {!closed && canPrepare ? (
          <span className="flex flex-wrap gap-1">
            {procedure && !finished ? (
              <Button size="xs" variant="outline" onClick={() => onProcedure(procedure.name)} data-testid={procedure.testId}>
                {t(`close.procedure.${procedure.name}`)}
              </Button>
            ) : null}
            {task.kind !== 'CHECK' && task.state === 'NOT_STARTED' ? (
              <Button size="xs" variant="ghost" onClick={() => onMove('IN_PROGRESS')} data-testid={`close-task-start-${task.taskKey}`}>
                {t('close.action.start')}
              </Button>
            ) : null}
            {task.kind === 'MANUAL' && !finished ? (
              <Button size="xs" variant="ghost" onClick={() => onMove('DONE')} data-testid={`close-task-done-${task.taskKey}`}>
                {t('close.action.done')}
              </Button>
            ) : null}
            {!finished && task.severity === 'BLOCKING' && !task.waiver ? (
              <Button size="xs" variant="ghost" onClick={() => onMove('WAIVED')} data-testid={`close-task-waive-${task.taskKey}`}>
                {t('close.action.waive')}
              </Button>
            ) : null}
          </span>
        ) : null}
      </td>
    </tr>
  )
}
