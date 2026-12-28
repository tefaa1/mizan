import { useQuery } from '@tanstack/react-query'
import { Fragment, useState } from 'react'
import { EmptyState, Money, PageHeader, ProblemAlert, StatusChip } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t } from '@/i18n'
import { isProblemError } from '@/lib/api'
import { forecastQuery, percent, shortDate } from './api'
import type { ForecastRunSummary } from './api-types'
import { TreasuryTabs } from './TreasuryTabs'

function Drill({ run, currency }: { run: ForecastRunSummary; currency: string }) {
  const query = useQuery(forecastQuery(run.id))
  if (query.isPending) return <Skeleton className="h-10 w-full" />
  if (query.isError) return <ProblemAlert error={query.error} />
  const weeks = query.data.run.accuracy?.weeks ?? []
  return (
    <table data-testid={`treasury-accuracy-drill-${run.asOf}`} className="w-full text-[12px]">
      <caption className="pb-1 text-start text-xs text-ink-3">{t('treasury.accuracy.drill')}</caption>
      <tbody>
        {weeks.map((w) => (
          <tr key={w.week} className="border-t border-line">
            <td className="py-1">{`W${w.week} · ${shortDate(w.runWeekStart)}`}</td>
            <td className="py-1 text-end">
              {t('treasury.accuracy.actual')} <Money minor={w.actualMinor} currency={currency} showCurrency={false} />
            </td>
            <td className="py-1 text-end">
              {t('treasury.accuracy.p50')} <Money minor={w.p50Minor} currency={currency} showCurrency={false} />
            </td>
            <td className="py-1 text-end text-ink-3">{t(w.withinBand ? 'treasury.accuracy.withinBand' : 'treasury.accuracy.outsideBand')}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** Screen 37, Accuracy (r2c 8.2): snapshots and backtests with WAPE and band coverage, labelled when simulated. */
export function AccuracyPage() {
  const query = useQuery(forecastQuery(null))
  const [open, setOpen] = useState<string | null>(null)
  const notFound = query.isError && isProblemError(query.error) && query.error.status === 404
  const runs = query.data?.runs ?? []
  return (
    <div>
      <PageHeader eyebrow={t('treasury.eyebrow')} title={t('treasury.accuracy.title')} description={t('treasury.accuracy.summary')} meta={query.data ? <span data-testid="treasury-currency">{query.data.currency}</span> : null} />
      <TreasuryTabs />
      {query.isPending ? (
        <Skeleton className="h-40 w-full" />
      ) : notFound || (query.data && runs.length === 0) ? (
        <EmptyState title={t('treasury.accuracy.empty')} />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : (
        <div className="panel overflow-x-auto">
          <table data-testid="treasury-accuracy-table" className="w-full text-[13px]">
            <thead className="text-xs text-ink-3">
              <tr>
                <th className="px-3 py-2 text-start font-medium">{t('treasury.accuracy.col.asOf')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('treasury.accuracy.col.kind')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('treasury.accuracy.col.weeks')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('treasury.accuracy.col.wape')}</th>
                <th className="px-3 py-2 text-end font-medium">{t('treasury.accuracy.col.coverage')}</th>
                <th className="px-3 py-2 text-start font-medium">{t('treasury.accuracy.col.label')}</th>
              </tr>
            </thead>
            <tbody>
              {runs.map((r) => (
                <Fragment key={r.id}>
                  <tr data-testid={`treasury-accuracy-row-${r.asOf}`} className="cursor-pointer border-t border-line hover:bg-surface-2" onClick={() => setOpen(open === r.id ? null : r.id)}>
                    <td className="px-3 py-2">{shortDate(r.asOf)}</td>
                    <td className="px-3 py-2">{t(r.kind === 'BACKTEST' ? 'treasury.kind.BACKTEST' : 'treasury.kind.SNAPSHOT')}</td>
                    <td className="px-3 py-2 text-end tabular-nums">{r.weeksScored ?? 0}</td>
                    <td className="px-3 py-2 text-end tabular-nums">{percent(r.wapeBp)}</td>
                    <td className="px-3 py-2 text-end tabular-nums">{percent(r.coverageBp)}</td>
                    <td className="px-3 py-2">
                      {r.label === 'SIMULATED_HISTORY' ? <StatusChip data-testid="treasury-simulated-history" tone="info" label={t('treasury.accuracy.simulated')} /> : '—'}
                    </td>
                  </tr>
                  {open === r.id ? (
                    <tr>
                      <td colSpan={6} className="px-3 pb-3">
                        <Drill run={r} currency={query.data?.currency ?? ''} />
                      </td>
                    </tr>
                  ) : null}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}
