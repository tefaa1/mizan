import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useParams } from 'react-router'
import { MoneyCell, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { useStepUp } from '@/lib/api'
import { approvalOfQuery, approve, nextRunStep, partiesQuery, payablesKeys, qualify, rowsOf, runQuery, runStepPermission, transitionRun, type RunTarget } from './api'
import { PayablesTabs } from './PayablesTabs'

const STEP_TEST_ID: Record<RunTarget, string> = {
  SUBMITTED: 'run-submit',
  FILE_GENERATED: 'run-generate-file',
  RELEASED: 'run-release',
  CANCELLED: 'run-cancel',
}

type Skipped = { partyCode?: string; partyName?: string; reason?: string }

/** B6 a payment run: its payments, skipped payees, the current file's hash and the next step. */
export function PaymentRunPage() {
  const { id = '' } = useParams()
  const session = useSession()
  const client = useQueryClient()
  const stepUp = useStepUp()
  const query = useQuery(runQuery(id))
  const parties = useQuery(partiesQuery)
  const run = query.data
  const step = nextRunStep(run?.state)
  const approval = useQuery(approvalOfQuery(run?.state === 'PROPOSED' ? run.approvalRequestId : undefined))
  const codeOf = new Map(rowsOf(parties.data).map((p) => [p.id, p.code]))
  const refresh = (updated?: typeof run) => {
    if (updated) client.setQueryData(payablesKeys.run(id), updated)
    else void client.invalidateQueries({ queryKey: payablesKeys.run(id) })
    void client.invalidateQueries({ queryKey: payablesKeys.runs })
    void client.invalidateQueries({ queryKey: ['payables', 'approval'] })
  }
  const move = useMutation({
    mutationFn: () => (step === 'RELEASED' ? stepUp(() => transitionRun(run!, step)) : transitionRun(run!, step!)),
    onSuccess: (updated) => refresh(updated),
  })
  const decide = useMutation({ mutationFn: () => approve(approval.data!), onSuccess: () => refresh() })
  if (query.isPending) return <Skeleton className="h-40 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
  const proposal = (run?.proposal ?? {}) as { skipped?: Skipped[] }
  const skipped = Array.isArray(proposal.skipped) ? proposal.skipped : []
  return (
    <div>
      <PageHeader
        eyebrow={t('payables.eyebrow')}
        title={run?.number ?? ''}
        meta={<StatusChip data-testid="run-state" state={run?.state} tone="neutral" label={run?.state ?? ''} />}
        actions={
          <div className="flex gap-2">
            {step && session.can(runStepPermission(step)) ? (
              <button type="button" data-testid={STEP_TEST_ID[step]} className="btn btn-primary" disabled={move.isPending} onClick={() => move.mutate()}>
                {t(`payables.run.action.${step}`)}
              </button>
            ) : null}
            {run?.state === 'PROPOSED' && session.can('runs:approve') ? (
              <button
                type="button"
                data-testid="run-approve"
                className="btn btn-primary"
                disabled={approval.data?.state !== 'PENDING' || !approval.data?.decidableByMe || decide.isPending}
                onClick={() => decide.mutate()}
              >
                {t('payables.bill.approve')}
              </button>
            ) : null}
          </div>
        }
      />
      <PayablesTabs />
      {move.isError ? (
        <div data-testid="run-release-problem">
          <ProblemAlert error={move.error} />
        </div>
      ) : null}
      {decide.isError ? <ProblemAlert error={decide.error} /> : null}
      {run?.currentFileSha256 ? (
        <p data-testid="run-file-sha256" className="mb-3 font-mono text-xs text-ink-3">
          {t('payables.run.sha', { sha: run.currentFileSha256 })}
        </p>
      ) : null}
      <div className="panel overflow-x-auto">
        <table data-testid="run-payments" className="w-full text-[13px]">
          <thead className="text-xs text-ink-3">
            <tr>
              <th className="px-3 py-2 text-start font-medium">{t('payables.run.col.payment')}</th>
              <th className="px-3 py-2 text-start font-medium">{t('payables.run.col.payee')}</th>
              <th className="px-3 py-2 text-start font-medium">{t('payables.run.col.method')}</th>
              <th className="px-3 py-2 text-end font-medium">{t('payables.run.col.wht')}</th>
              <th className="px-3 py-2 text-end font-medium">{t('payables.run.col.amount')}</th>
            </tr>
          </thead>
          <tbody>
            {(run?.payments ?? []).map((p) => (
              <tr key={p.id} data-testid={`run-payment-${qualify(codeOf.get(p.partyId ?? '') ?? p.number ?? '')}`} className="border-t border-line">
                <td className="px-3 py-2 font-medium" data-testid={`run-payment-${p.number}`}>
                  {p.number}
                </td>
                <td className="px-3 py-2">{p.partyName ?? '—'}</td>
                <td className="px-3 py-2 text-ink-2">{p.chequeNumber ? `${p.method} ${p.chequeNumber}` : p.method}</td>
                <td className="px-3 py-2">
                  <MoneyCell minor={p.whtMinor ?? 0} currency={p.currency ?? 'EGP'} />
                </td>
                <td className="px-3 py-2">
                  <MoneyCell minor={p.amountMinor ?? 0} currency={p.currency ?? 'EGP'} />
                </td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr className="border-t border-line font-medium">
              <td className="px-3 py-2" colSpan={4}>
                {t('payables.run.total')}
              </td>
              <td className="px-3 py-2">
                <MoneyCell data-testid="run-total" minor={run?.totalMinor ?? 0} currency={run?.currency ?? 'EGP'} strong />
              </td>
            </tr>
          </tfoot>
        </table>
      </div>
      {skipped.length > 0 ? (
        <div className="panel mt-3 p-3 text-[13px]">
          <h2 className="mb-2 text-xs font-medium text-ink-3">{t('payables.run.skipped')}</h2>
          <ul>
            {skipped.map((s, i) => (
              <li key={`${s.partyCode}-${i}`} data-testid={`run-skipped-${qualify(s.partyCode ?? String(i))}`}>
                {s.partyName ?? s.partyCode}: {s.reason}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  )
}
