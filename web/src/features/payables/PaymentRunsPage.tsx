import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { BusinessDate, EmptyState, MoneyCell, PageHeader, ProblemAlert, StateChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { moneyAccountsQuery, payablesKeys, proposeRun, rowsOf, runsQuery } from './api'
import { PayablesTabs } from './PayablesTabs'

/** B5 payment runs; "Propose run" opens the run form (B7: money account, value date, horizon). */
export function PaymentRunsPage() {
  const session = useSession()
  const navigate = useNavigate()
  const client = useQueryClient()
  const query = useQuery(runsQuery)
  const [form, setForm] = useState(false)
  const accounts = useQuery({ ...moneyAccountsQuery, enabled: form })
  const [accountCode, setAccountCode] = useState('')
  const [valueDate, setValueDate] = useState('')
  const [horizon, setHorizon] = useState('5')
  const payable = rowsOf(accounts.data).filter((a) => a.kind === 'BANK')
  const propose = useMutation({
    mutationFn: () => {
      const account = payable.find((a) => a.code === accountCode) ?? payable[0]
      return proposeRun({ moneyAccountId: account?.id, valueDate: valueDate || undefined, horizonBusinessDays: Number(horizon) || 5 })
    },
    onSuccess: (run) => {
      void client.invalidateQueries({ queryKey: payablesKeys.runs })
      void navigate(`/app/payment-runs/${run.id}`)
    },
  })
  const items = query.data?.items ?? []
  return (
    <div>
      <PageHeader
        eyebrow={t('payables.eyebrow')}
        title={t('payables.runs.title')}
        description={t('payables.runs.summary')}
        actions={
          session.can('runs:prepare') ? (
            <button type="button" data-testid="run-propose" className="btn btn-primary" onClick={() => setForm(true)}>
              {t('payables.runs.propose')}
            </button>
          ) : null
        }
      />
      <PayablesTabs />
      {form ? (
        <form
          className="panel mb-3 flex flex-wrap items-end gap-3 p-3 text-[13px]"
          onSubmit={(event) => {
            event.preventDefault()
            propose.mutate()
          }}
        >
          <label className="flex flex-col gap-1">
            {t('payables.runs.form.account')}
            <select data-testid="run-form-account" className="rounded border border-line-strong bg-surface px-2 py-1" value={accountCode} onChange={(e) => setAccountCode(e.target.value)}>
              <option value="">—</option>
              {payable.map((a) => (
                <option key={a.id} value={a.code}>
                  {a.code}
                </option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1">
            {t('payables.runs.form.valueDate')}
            <input data-testid="run-form-value-date" type="date" className="rounded border border-line-strong bg-surface px-2 py-1" value={valueDate} onChange={(e) => setValueDate(e.target.value)} />
          </label>
          <label className="flex flex-col gap-1">
            {t('payables.runs.form.horizon')}
            <input data-testid="run-form-horizon" type="number" min={0} className="w-24 rounded border border-line-strong bg-surface px-2 py-1" value={horizon} onChange={(e) => setHorizon(e.target.value)} />
          </label>
          <button type="submit" data-testid="run-form-submit" className="btn btn-primary" disabled={propose.isPending}>
            {t('payables.runs.propose')}
          </button>
        </form>
      ) : null}
      {propose.isError ? <ProblemAlert error={propose.error} /> : null}
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : items.length === 0 ? (
        <EmptyState title={t('payables.runs.empty')} />
      ) : (
        <div className="panel overflow-x-auto">
          <table data-testid="runs-table" className="w-full text-[13px]">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="px-3 py-2 text-start font-medium">{t('payables.runs.col.number')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.runs.col.valueDate')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('payables.runs.col.payments')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('payables.runs.col.total')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('payables.runs.col.state')}</th>
              </tr>
            </thead>
            <tbody>
              {items.map((r) => (
                <tr key={r.id} data-testid={`runs-row-${r.number}`} className="border-t border-line">
                  <td className="px-3 py-2 font-medium">
                    <Link to={`/app/payment-runs/${r.id}`}>{r.number}</Link>
                  </td>
                  <td className="px-3 py-2 text-ink-2">{r.valueDate ? <BusinessDate value={r.valueDate} /> : '—'}</td>
                  <td className="px-3 py-2 text-end">{r.paymentCount}</td>
                  <td className="px-3 py-2">
                    <MoneyCell minor={r.totalMinor ?? 0} currency={r.currency ?? 'EGP'} />
                  </td>
                  <td className="px-3 py-2">
                    <StateChip state={r.state} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}
