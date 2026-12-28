import { useQuery } from '@tanstack/react-query'
import { Landmark } from 'lucide-react'
import { useId, useMemo } from 'react'
import { BidiText, BusinessDate, CodeId, DataTable, type DataTableColumn, EmptyState, KeyValue, Money, MoneyCell, Num, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { reconciliationStatusQuery } from '@/features/reports/api'
import { bucketLabel } from '@/features/reports/aging'
import type { ReconciliationStatus } from '@/features/reports/api-types'
import { testIdQualifier } from '@/features/reports/period'
import { matchRate, orderRows, type ReconRow as Row, strategyLabel } from '@/features/reports/recon'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

/** Reconciliation status by source and strategy (`GET /api/reports/reconciliation-status`), with k/n rates. */
export function ReconciliationStatusReport() {
  const headingId = useId()
  const query = useQuery(reconciliationStatusQuery)

  return (
    <section aria-labelledby={headingId} data-testid="reports-recon" className="space-y-3">
      <div className="space-y-0.5">
        <h2 id={headingId} className="text-sm font-semibold text-ink">
          {t('reports.recon.heading')}
        </h2>
        <p className="max-w-2xl text-[13px] text-pretty text-ink-3">{t('reports.recon.summary')}</p>
      </div>
      {query.isPending ? (
        <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
      ) : query.isError || !query.data ? (
        <ProblemAlert error={query.error} title={t('reports.recon.loadError')} onRetry={() => void query.refetch()} />
      ) : (
        <ReconBody report={query.data} />
      )}
    </section>
  )
}

function ReconBody({ report }: { report: ReconciliationStatus }) {
  const rows = useMemo(() => orderRows(report.rows), [report.rows])
  const columns = useMemo<DataTableColumn<Row>[]>(
    () => [
      {
        id: 'source',
        header: t('reports.recon.col.source'),
        minWidth: 180,
        cell: (row) =>
          row.level === 'total' ? (
            <span className="font-semibold">{t('reports.recon.allSources')}</span>
          ) : (
            <span className={cn('flex min-w-0 items-center gap-2', row.level === 'source' && 'font-semibold')}>
              <CodeId value={row.source ?? ''} />
              {row.sourceName ? <BidiText className="truncate text-ink-2">{row.sourceName}</BidiText> : null}
            </span>
          ),
      },
      {
        id: 'strategy',
        header: t('reports.recon.col.strategy'),
        width: 190,
        cell: (row) => (row.strategy ? strategyLabel(row.strategy) : <span className="font-semibold">{t('reports.recon.allStrategies')}</span>),
      },
      {
        id: 'matched',
        header: t('reports.recon.col.matched'),
        numeric: true,
        width: 120,
        cell: (row) => <span className={cn('block text-end tabular-nums', row.level !== 'strategy' && 'font-semibold')}>{matchRate(row).ratio}</span>,
      },
      {
        id: 'rate',
        header: t('reports.recon.col.rate'),
        numeric: true,
        width: 90,
        cell: (row) => <span className="block text-end tabular-nums">{matchRate(row).rate ?? t('reports.recon.noLines')}</span>,
      },
      {
        id: 'amount',
        header: t('reports.recon.col.amount'),
        numeric: true,
        width: 160,
        cell: (row) =>
          typeof row.matchedMinor === 'number' ? <MoneyCell minor={row.matchedMinor} currency={row.currency ?? report.currency} strong={row.level !== 'strategy'} /> : '—',
      },
    ],
    [report.currency],
  )

  if (rows.length === 0) return <EmptyState icon={Landmark} title={t('reports.recon.empty')} description={t('reports.recon.emptyDetail')} />

  const queue = report.reviewQueue
  return (
    <div className="space-y-3">
      <p className="text-[13px] text-ink-3">
        {t('reports.common.asOf')} <BusinessDate value={report.asOfDate} />
      </p>
      <DataTable
        label={t('reports.recon.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(row) => row.id}
        rowTestId={(row) => `reports-recon-row-${testIdQualifier(row.source ?? 'all')}-${testIdQualifier(row.strategy ?? 'all')}`}
      />
      <div className="grid gap-3 md:grid-cols-2">
        {queue ? (
          <div className="panel space-y-2 p-3" data-testid="reports-recon-queue">
            <h3 className="eyebrow">{t('reports.recon.queue')}</h3>
            <KeyValue
              items={[
                { label: t('reports.recon.queueWaiting'), value: <Num value={queue.waiting} />, numeric: true },
                ...(typeof queue.ambiguous === 'number' ? [{ label: t('reports.recon.queueAmbiguous'), value: <Num value={queue.ambiguous} />, numeric: true }] : []),
                ...(queue.oldestProposedOn ? [{ label: t('reports.recon.queueOldest'), value: <BusinessDate value={queue.oldestProposedOn} />, numeric: true }] : []),
              ]}
            />
          </div>
        ) : null}
        {report.leftovers && report.leftovers.length > 0 ? (
          <div className="panel space-y-2 p-3" data-testid="reports-recon-leftovers">
            <h3 className="eyebrow">{t('reports.recon.leftovers')}</h3>
            <KeyValue
              items={report.leftovers.map((bucket) => ({
                label: typeof bucket.count === 'number' ? t('reports.recon.leftoverLabel', { bucket: bucketLabel(bucket), count: bucket.count }) : bucketLabel(bucket),
                value: <Money minor={bucket.amountMinor} currency={report.currency} />,
                numeric: true,
              }))}
            />
          </div>
        ) : null}
      </div>
    </div>
  )
}
