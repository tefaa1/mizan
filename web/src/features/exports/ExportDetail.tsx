import { useQuery } from '@tanstack/react-query'
import { Ban, Download, X } from 'lucide-react'
import { useId, useMemo } from 'react'
import { BidiText, CodeId, CopyButton, DataTable, type DataTableColumn, KeyValue, MoneyCell, ProblemAlert, StatusChip, statusChipProps } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { documentContentHref, EXPORT_STATES, exportQuery, isExportSettled, TIE_OUT_STATES, tieOutState } from '@/features/exports/api'
import { exclusionLabel, exclusionsOf } from '@/features/exports/model'
import type { ExportJob, ExportTieOutRow } from '@/features/reports/api-types'
import { monthLabel, testIdQualifier } from '@/features/reports/period'
import { formatDateTime, formatNumber, t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'
import { sumMinor } from '@/lib/money'

type ExportDetailProps = { id: string; mode: string | null | undefined; onClose: () => void }

/** The selected export: file facts, the tie-out (exported vs Mizan per control account) and what was left out. */
export function ExportDetail({ id, mode, onClose }: ExportDetailProps) {
  const headingId = useId()
  const query = useQuery({
    ...exportQuery(id),
    refetchInterval: (current) => (current.state.data && isExportSettled(current.state.data) ? false : 1_500),
  })
  const job = query.data

  return (
    <section aria-labelledby={headingId} className="panel space-y-4 p-4" data-testid={`exports-detail-${id}`}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h2 id={headingId} className="text-sm font-semibold text-ink">
            {job ? t('exports.detail.title', { period: monthLabel(job.period) }) : t('exports.detail.loading')}
          </h2>
          {job ? (
            <div className="flex flex-wrap items-center gap-2">
              <StatusChip {...statusChipProps(EXPORT_STATES, job.state)} data-testid={`exports-state-${job.id}`} />
              <StatusChip {...statusChipProps(TIE_OUT_STATES, tieOutState(job))} size="md" data-testid={`exports-tieout-${job.id}`} />
            </div>
          ) : null}
        </div>
        <div className="flex flex-wrap gap-2">
          {job?.documentId ? (
            <Button size="sm" variant="outline" asChild>
              <a href={documentContentHref(job.documentId)} download={job.fileName ?? true} data-testid="exports-detail-download">
                <Download aria-hidden />
                {t('exports.detail.download')}
              </a>
            </Button>
          ) : null}
          <Button size="sm" variant="ghost" onClick={onClose} aria-label={t('exports.detail.close')}>
            <X aria-hidden />
          </Button>
        </div>
      </div>

      {query.isPending ? (
        <Skeleton className="h-40 w-full bg-subtle" aria-hidden />
      ) : query.isError || !job ? (
        <ProblemAlert error={query.error} title={t('exports.detail.loadError')} onRetry={() => void query.refetch()} />
      ) : (
        <ExportBody job={job} mode={mode} />
      )}
    </section>
  )
}

function ExportBody({ job, mode }: { job: ExportJob; mode: string | null | undefined }) {
  const currency = job.tieOut?.currency ?? 'EGP'
  const tieRows = job.tieOut?.rows ?? []
  const exclusions = exclusionsOf(job, mode)
  const columns = useMemo<DataTableColumn<ExportTieOutRow>[]>(
    () => [
      {
        id: 'account',
        header: t('exports.tieOut.col.account'),
        minWidth: 220,
        cell: (row) => (
          <span className="flex min-w-0 items-center gap-2">
            <CodeId value={row.accountCode} />
            {row.accountName ? <BidiText className="truncate text-ink-2">{row.accountName}</BidiText> : null}
          </span>
        ),
      },
      { id: 'exported', header: t('exports.tieOut.col.exported'), numeric: true, width: 160, cell: (row) => <MoneyCell minor={row.exportedMinor} currency={currency} /> },
      { id: 'ledger', header: t('exports.tieOut.col.ledger'), numeric: true, width: 160, cell: (row) => <MoneyCell minor={row.ledgerMinor} currency={currency} /> },
      {
        id: 'difference',
        header: t('exports.tieOut.col.difference'),
        numeric: true,
        width: 140,
        cell: (row) => <MoneyCell minor={row.differenceMinor} currency={currency} strong={row.differenceMinor !== 0} />,
      },
      {
        id: 'result',
        header: t('exports.tieOut.col.result'),
        width: 150,
        cell: (row) => <StatusChip {...statusChipProps(TIE_OUT_STATES, row.differenceMinor === 0 ? 'MATCHES' : 'DIFFERS')} />,
      },
    ],
    [currency],
  )

  const facts = [
    { label: t('exports.detail.target'), value: tOr(`exports.target.${job.target}`, humanize(job.target)) },
    { label: t('exports.detail.period'), value: monthLabel(job.period) },
    ...(job.fileName ? [{ label: t('exports.detail.file'), value: job.fileName, mono: true }] : []),
    ...(typeof job.lineCount === 'number' ? [{ label: t('exports.detail.lines'), value: formatNumber(job.lineCount), numeric: true }] : []),
    ...(job.createdAt ? [{ label: t('exports.detail.created'), value: formatDateTime(job.createdAt) }] : []),
  ]

  return (
    <div className="space-y-4">
      <KeyValue columns={3} items={facts} />
      {job.checksumSha256 ? (
        <div className="space-y-1" data-testid="exports-detail-checksum">
          <p className="eyebrow">{t('exports.detail.checksum')}</p>
          <p className="flex min-w-0 items-center gap-1">
            <span className="code-id truncate text-[12px] text-ink" translate="no">
              {job.checksumSha256}
            </span>
            <CopyButton value={job.checksumSha256} label={t('exports.detail.copyChecksum')} />
          </p>
        </div>
      ) : null}

      <div className="space-y-2">
        <h3 className="text-sm font-semibold text-ink">{t('exports.tieOut.heading')}</h3>
        {job.tieOut ? (
          <>
            <p className="text-[13px] text-ink-2" data-testid="exports-tieout-result" data-state={tieOutState(job)}>
              {job.tieOut.matches ? t('exports.tieOut.matchesDetail', { count: tieRows.length }) : t('exports.tieOut.differsDetail', { count: tieRows.filter((row) => row.differenceMinor !== 0).length })}
            </p>
            <DataTable
              label={t('exports.tieOut.label')}
              columns={columns}
              rows={tieRows}
              getRowId={(row) => row.accountCode}
              rowTestId={(row) => `exports-tieout-row-${testIdQualifier(row.accountCode)}`}
              totals={{
                account: t('exports.tieOut.total'),
                exported: <MoneyCell minor={sumMinor(tieRows.map((row) => row.exportedMinor))} currency={currency} strong />,
                ledger: <MoneyCell minor={sumMinor(tieRows.map((row) => row.ledgerMinor))} currency={currency} strong />,
                difference: <MoneyCell minor={sumMinor(tieRows.map((row) => row.differenceMinor))} currency={currency} strong />,
              }}
              empty={{ title: t('exports.tieOut.empty') }}
            />
          </>
        ) : job.state === 'FAILED' ? (
          <p className="text-[13px] text-negative">{t('exports.tieOut.failed')}</p>
        ) : (
          <p className="text-[13px] text-ink-3">{t('exports.tieOut.running')}</p>
        )}
      </div>

      {exclusions.length > 0 ? (
        <div className="space-y-1.5" data-testid="exports-excluded">
          <h3 className="text-sm font-semibold text-ink">{t('exports.excluded.heading')}</h3>
          <p className="text-[13px] text-ink-3">{t('exports.excluded.summary')}</p>
          <ul className="flex flex-wrap gap-1.5">
            {exclusions.map((exclusion) => (
              <li key={exclusion.kind} data-testid={`exports-excluded-${testIdQualifier(exclusion.kind)}`} title={exclusion.reason ?? undefined}>
                <StatusChip tone="neutral" icon={Ban} label={exclusionLabel(exclusion)} state="EXCLUDED" />
                {typeof exclusion.journalCount === 'number' ? (
                  <span className="ms-1 text-xs text-ink-3">{t('exports.excluded.journals', { count: exclusion.journalCount })}</span>
                ) : null}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  )
}
