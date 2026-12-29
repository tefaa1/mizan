import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { toast } from 'sonner'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { EmptyState } from '@/components/kit/EmptyState'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n'
import { humanize } from '@/lib/format'
import { toProblemError } from '@/lib/api'
import { periodsQuery, returnsQuery, taxApi, taxKeys } from './api'
import { TaxStatus } from './shared'

/** Screen 33: VAT and WHT returns, with "build for a period". */
export function VatReturnsPage() {
  const client = useQueryClient()
  const navigate = useNavigate()
  const list = useQuery(returnsQuery)
  const periods = useQuery(periodsQuery)
  const [periodId, setPeriodId] = useState('')
  const build = useMutation({
    mutationFn: () => taxApi.build(periodId),
    onSuccess: (r) => {
      void client.invalidateQueries({ queryKey: taxKeys.returns })
      if (r.id) void navigate(`/app/vat-returns/${r.id}`)
    },
    onError: (e) => toast.error(toProblemError(e).title),
  })
  const items = list.data?.items ?? []
  return (
    <div>
      <PageHeader
        title={t('tax.returns.title')}
        description={t('tax.returns.summary')}
        actions={
          <div className="flex gap-2">
            <select
              aria-label={t('tax.returns.period')}
              data-testid="vat-returns-period-select"
              className="rounded border border-line px-2 text-[13px]"
              value={periodId}
              onChange={(e) => setPeriodId(e.target.value)}
            >
              <option value="">{t('tax.returns.period')}</option>
              {(periods.data ?? []).map((p) => (
                <option key={p.id} value={p.id}>
                  {p.code}
                </option>
              ))}
            </select>
            <Button data-testid="vat-returns-build" disabled={periodId === '' || build.isPending} onClick={() => build.mutate()}>
              {t('tax.returns.build')}
            </Button>
          </div>
        }
      />
      {list.error ? <ProblemAlert error={list.error} onRetry={() => void list.refetch()} /> : null}
      {!list.isLoading && items.length === 0 ? <EmptyState title={t('tax.returns.empty')} /> : null}
      {items.length > 0 ? (
        <table className="w-full text-[13px]">
          <thead>
            <tr className="text-ink-3">
              <th className="text-start">{t('tax.col.period')}</th>
              <th className="text-start">{t('tax.col.kind')}</th>
              <th className="text-start">{t('tax.col.status')}</th>
              <th className="text-start">{t('tax.col.due')}</th>
              <th className="text-end">{t('tax.col.net')}</th>
            </tr>
          </thead>
          <tbody>
            {items.map((r) => (
              <tr key={r.id} data-testid={`vat-returns-row-${r.kind}-${r.periodCode}`}>
                <td>
                  <Link to={`/app/vat-returns/${r.id}`}>{r.periodCode}</Link>
                </td>
                <td>{humanize(r.kind ?? '')}</td>
                <td><TaxStatus state={r.state} /></td>
                <td><BusinessDate value={r.dueOn ?? ''} /></td>
                <td><MoneyCell minor={r.netMinor ?? 0} currency={r.currency ?? 'EGP'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : null}
    </div>
  )
}
