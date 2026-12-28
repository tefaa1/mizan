import { useQuery } from '@tanstack/react-query'
import { Hourglass } from 'lucide-react'
import { type ReactNode, useId, useMemo } from 'react'
import { useNavigate } from 'react-router'
import { BidiText, BusinessDate, CodeId, DataTable, type DataTableColumn, EmptyState, Money, MoneyCell, Num, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { bucketLabel } from '@/features/reports/aging'
import { agingQuery } from '@/features/reports/api'
import type { AgingBucket, AgingProviderRow, CashAtCourierAging } from '@/features/reports/api-types'
import { reportHref } from '@/features/reports/links'
import { testIdQualifier } from '@/features/reports/period'
import { t } from '@/i18n'

function bucketOf(row: AgingProviderRow, key: string): AgingBucket | undefined {
  return row.buckets.find((bucket) => bucket.key === key)
}

/**
 * Cash at couriers by age in business days (`GET /api/reports/cash-at-courier-aging`). The total is the cockpit's
 * "Cash at couriers" tile; a courier row opens its statement of account.
 */
export function AgingReport() {
  const headingId = useId()
  const navigate = useNavigate()
  const query = useQuery(agingQuery)
  const report = query.data

  return (
    <section aria-labelledby={headingId} data-testid="reports-aging" className="space-y-3">
      <div className="space-y-0.5">
        <h2 id={headingId} className="text-sm font-semibold text-ink">
          {t('reports.aging.heading')}
        </h2>
        <p className="max-w-2xl text-[13px] text-pretty text-ink-3">{t('reports.aging.summary')}</p>
      </div>
      {query.isPending ? (
        <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
      ) : query.isError || !report ? (
        <ProblemAlert error={query.error} title={t('reports.aging.loadError')} onRetry={() => void query.refetch()} />
      ) : (
        <AgingBody report={report} onOpenProvider={(partyId) => void navigate(reportHref('soa', { partyId }))} />
      )}
    </section>
  )
}

function AgingBody({ report, onOpenProvider }: { report: CashAtCourierAging; onOpenProvider: (partyId: string) => void }) {
  const providers = useMemo(() => report.providers ?? [], [report.providers])
  const columns = useMemo<DataTableColumn<AgingProviderRow>[]>(
    () => [
      {
        id: 'provider',
        header: t('reports.aging.col.provider'),
        minWidth: 180,
        cell: (row) => (
          <span className="flex min-w-0 items-center gap-2">
            {row.providerCode ? <CodeId value={row.providerCode} /> : null}
            {row.providerName ? <BidiText className="truncate text-ink-2">{row.providerName}</BidiText> : null}
          </span>
        ),
      },
      ...report.buckets.map<DataTableColumn<AgingProviderRow>>((bucket) => ({
        id: `bucket-${bucket.key}`,
        header: bucketLabel(bucket),
        numeric: true,
        width: 140,
        cell: (row) => {
          const cell = bucketOf(row, bucket.key)
          return cell ? <MoneyCell minor={cell.amountMinor} currency={report.currency} /> : '—'
        },
      })),
      {
        id: 'total',
        header: t('reports.aging.col.total'),
        numeric: true,
        width: 150,
        cell: (row) => <MoneyCell minor={row.totalMinor} currency={report.currency} strong />,
      },
      { id: 'items', header: t('reports.aging.col.items'), numeric: true, width: 90, cell: (row) => <Num value={row.count} className="block text-end" /> },
    ],
    [report.buckets, report.currency],
  )

  if (report.totalMinor === 0 && providers.length === 0) {
    return <EmptyState icon={Hourglass} title={t('reports.aging.empty')} description={t('reports.aging.emptyDetail')} />
  }

  const totals: Record<string, ReactNode> = {
    provider: t('reports.aging.allProviders'),
    total: <MoneyCell minor={report.totalMinor} currency={report.currency} strong data-testid="reports-aging-total-cell" />,
  }
  for (const bucket of report.buckets) totals[`bucket-${bucket.key}`] = <MoneyCell minor={bucket.amountMinor} currency={report.currency} />

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-baseline justify-between gap-2 text-[13px] text-ink-3">
        <span>
          {t('reports.common.asOf')} <BusinessDate value={report.asOfDate} />
        </span>
      </div>
      <dl className="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-5">
        <div className="panel space-y-1 p-3">
          <dt className="eyebrow">{t('reports.aging.total')}</dt>
          <dd className="text-lg font-semibold">
            <Money minor={report.totalMinor} currency={report.currency} data-testid="reports-aging-total" />
          </dd>
        </div>
        {report.buckets.map((bucket) => (
          <div key={bucket.key} className="panel space-y-1 p-3" data-testid={`reports-aging-bucket-${testIdQualifier(bucket.key)}`}>
            <dt className="eyebrow">{bucketLabel(bucket)}</dt>
            <dd className="space-y-0.5">
              <Money minor={bucket.amountMinor} currency={report.currency} className="block text-base font-semibold" />
              {typeof bucket.count === 'number' ? <span className="text-xs text-ink-3">{t('reports.common.count', { count: bucket.count })}</span> : null}
            </dd>
          </div>
        ))}
      </dl>
      {providers.length > 0 ? (
        <>
          <p className="text-xs text-ink-3">{t('reports.aging.rowHint')}</p>
          <DataTable
            label={t('reports.aging.tableLabel')}
            columns={columns}
            rows={providers}
            getRowId={(row) => row.providerPartyId}
            onRowActivate={(row) => onOpenProvider(row.providerPartyId)}
            rowTestId={(row) => `reports-aging-row-${testIdQualifier(row.providerCode ?? row.providerPartyId)}`}
            totals={totals}
          />
        </>
      ) : null}
    </div>
  )
}
