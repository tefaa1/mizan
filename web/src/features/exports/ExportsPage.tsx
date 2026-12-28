import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Download, FileOutput, Play } from 'lucide-react'
import { type FormEvent, useMemo, useState } from 'react'
import { useSearchParams } from 'react-router'
import { CodeId, DataTable, type DataTableColumn, PageHeader, ProblemAlert, StatusChip, statusChipProps, TimeAgo } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { useSession } from '@/features/auth/session'
import { EXPORT_SCOPES, EXPORT_STATES, EXPORT_TARGETS, type ExportRunResult, type ExportScope, documentContentHref, exportKeys, exportsListQuery, isExportSettled, runExport, TIE_OUT_STATES, tieOutState } from '@/features/exports/api'
import { ExportDetail } from '@/features/exports/ExportDetail'
import { JournalFeedPanel } from '@/features/exports/JournalFeedPanel'
import { shortChecksum, targetLabel } from '@/features/exports/model'
import { currentEntityQuery } from '@/features/reports/api'
import type { ExportJob } from '@/features/reports/api-types'
import { NativeSelect } from '@/features/reports/NativeSelect'
import { monthLabel } from '@/features/reports/period'
import { usePeriodOptions } from '@/features/reports/usePeriods'
import { t } from '@/i18n'
import { flattenPages } from '@/lib/query'

/**
 * Screen 22: exports and the journal feed. Run the generic summarized-journal CSV for a period, list the exports with
 * their checksum and download, show the selected export's tie-out (exported control totals vs Mizan's balances, with
 * a clear "ties out" result and the journals left out in Finance-ops mode), and demo the cursor journal feed.
 */
export function ExportsPage() {
  const queryClient = useQueryClient()
  const { can } = useSession()
  const [params, setParams] = useSearchParams()
  const selectedId = params.get('export')
  const { options } = usePeriodOptions(can('ledger:read'))
  const periods = options.filter((option) => option.kind !== 'OPENING')
  const [target, setTarget] = useState<(typeof EXPORT_TARGETS)[number]>(EXPORT_TARGETS[0])
  const [scope, setScope] = useState<ExportScope>('SUBLEDGER')
  const [last, setLast] = useState<ExportRunResult | null>(null)
  const [period, setPeriod] = useState<string>('')
  const chosenPeriod = period || periods.find((option) => option.status !== 'OPEN')?.code || periods.at(-1)?.code || ''
  const entity = useQuery(currentEntityQuery)
  const mode = entity.data?.entity?.mode

  const list = useInfiniteQuery({
    ...exportsListQuery,
    refetchInterval: (query) => {
      const rows = query.state.data ? query.state.data.pages.flatMap((page) => page.items) : []
      return rows.some((row) => !isExportSettled(row)) ? 2_000 : false
    },
  })
  const rows = flattenPages(list.data)
  // the POST may answer before the file is built: the polled list carries the checksum then
  const lastChecksum = last?.checksumSha256 ?? rows.find((row) => row.id === last?.id)?.checksumSha256 ?? ''

  function select(id: string | null) {
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (id) next.set('export', id)
        else next.delete('export')
        return next
      },
      { replace: true },
    )
  }

  const run = useMutation({
    mutationFn: runExport,
    onSuccess: (job) => {
      setLast(job)
      queryClient.setQueryData(exportKeys.detail(job.id), job)
      void queryClient.invalidateQueries({ queryKey: exportKeys.list })
      select(job.id)
    },
  })

  function submit(event: FormEvent) {
    event.preventDefault()
    if (!chosenPeriod || run.isPending) return
    run.mutate({ target, period: chosenPeriod, scope })
  }

  const columns = useMemo<DataTableColumn<ExportJob>[]>(
    () => [
      { id: 'period', header: t('exports.col.period'), width: 140, cell: (row) => monthLabel(row.period) },
      { id: 'target', header: t('exports.col.target'), width: 190, cell: (row) => targetLabel(row.target) },
      { id: 'state', header: t('exports.col.state'), width: 130, cell: (row) => <StatusChip {...statusChipProps(EXPORT_STATES, row.state)} /> },
      {
        id: 'tieOut',
        header: t('exports.col.tieOut'),
        width: 160,
        cell: (row) => <StatusChip {...statusChipProps(TIE_OUT_STATES, tieOutState(row))} data-testid={`exports-row-tieout-${row.id}`} />,
      },
      { id: 'lines', header: t('exports.col.lines'), numeric: true, width: 80, cell: (row) => <span className="block text-end tabular-nums">{row.lineCount ?? '—'}</span> },
      {
        id: 'checksum',
        header: t('exports.col.checksum'),
        width: 150,
        cell: (row) => (row.checksumSha256 ? <CodeId value={shortChecksum(row.checksumSha256)} title={row.checksumSha256} /> : '—'),
      },
      { id: 'created', header: t('exports.col.created'), width: 120, cell: (row) => (row.createdAt ? <TimeAgo value={row.createdAt} /> : '—') },
      {
        id: 'download',
        header: t('exports.col.file'),
        width: 120,
        cell: (row) =>
          row.documentId ? (
            <a
              href={documentContentHref(row.documentId)}
              download={row.fileName ?? true}
              data-testid={`exports-download-${row.id}`}
              onClick={(event) => event.stopPropagation()}
              className="inline-flex items-center gap-1 text-[13px] text-ink underline-offset-2 hover:underline"
            >
              <Download aria-hidden className="size-3.5" />
              {t('exports.download')}
            </a>
          ) : (
            '—'
          ),
      },
    ],
    [],
  )

  return (
    <div className="space-y-6" data-testid="exports-page">
      <PageHeader title={t('exports.exports.title')} description={t('exports.exports.summary')} className="mb-3" />

      <form onSubmit={submit} className="panel flex flex-wrap items-end gap-3 p-4" aria-label={t('exports.run.label')}>
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('exports.run.target')}
          <NativeSelect data-testid="exports-target" value={target} onChange={(event) => setTarget(event.target.value as (typeof EXPORT_TARGETS)[number])} wrapperClassName="w-64">
            {EXPORT_TARGETS.map((value) => (
              <option key={value} value={value}>
                {targetLabel(value)}
              </option>
            ))}
          </NativeSelect>
        </label>
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('exports.run.period')}
          <NativeSelect data-testid="exports-period" value={chosenPeriod} onChange={(event) => setPeriod(event.target.value)} wrapperClassName="w-52">
            {chosenPeriod === '' ? <option value="">{t('exports.run.noPeriods')}</option> : null}
            {periods.map((option) => (
              <option key={option.code} value={option.code}>
                {option.label}
              </option>
            ))}
          </NativeSelect>
        </label>
        <label className="flex flex-col gap-1 text-[13px] text-ink-2">
          {t('exports.run.scope')}
          <NativeSelect data-testid="exports-scope" value={scope} onChange={(event) => setScope(event.target.value as ExportScope)} wrapperClassName="w-48">
            {EXPORT_SCOPES.map((value) => (
              <option key={value} value={value}>
                {t(`exports.scope.${value}`)}
              </option>
            ))}
          </NativeSelect>
        </label>
        <Button type="submit" size="sm" className="h-8" disabled={!chosenPeriod || run.isPending} data-testid="exports-run">
          {run.isPending ? <Spinner aria-hidden /> : <Play aria-hidden />}
          {t('exports.run.submit')}
        </Button>
        <p className="basis-full text-xs text-ink-3">
          {mode === 'FINANCE_OPS' ? t('exports.run.financeOpsNote') : t('exports.run.note')}
        </p>
        {target === 'ZOHO_BOOKS_JOURNAL_CSV' ? <p className="basis-full text-xs text-ink-3">{t('exports.run.zohoNote')}</p> : null}
        {last && !run.isError ? (
          <p className="basis-full flex flex-wrap items-center gap-2 text-[13px] text-ink-2" data-testid="exports-result">
            {t('exports.run.checksum')} <CodeId value={lastChecksum} data-testid="exports-checksum" data-checksum={lastChecksum} />
            {last.reused ? (
              <span className="text-ink-3" data-testid="exports-reused" data-reused="true">
                {t('exports.run.reused')}
              </span>
            ) : null}
          </p>
        ) : null}
        {run.isError ? (
          <div className="basis-full">
            <ProblemAlert error={run.error} title={t('exports.run.error')} />
          </div>
        ) : null}
      </form>

      {selectedId ? <ExportDetail id={selectedId} mode={mode} onClose={() => select(null)} /> : null}

      <section className="space-y-2" aria-labelledby="exports-list-heading">
        <h2 id="exports-list-heading" className="text-sm font-semibold text-ink">
          {t('exports.list.heading')}
        </h2>
        <DataTable
          label={t('exports.list.label')}
          columns={columns}
          rows={rows}
          getRowId={(row) => row.id}
          loading={list.isPending}
          error={list.error}
          onRetry={() => void list.refetch()}
          hasMore={list.hasNextPage}
          onLoadMore={() => void list.fetchNextPage()}
          loadingMore={list.isFetchingNextPage}
          selectedRowId={selectedId}
          onRowActivate={(row) => select(row.id)}
          rowTestId={(row) => `exports-row-${row.id}`}
          maxHeight="min(50vh, 420px)"
          empty={{ icon: FileOutput, title: t('exports.list.empty'), description: t('exports.list.emptyDetail') }}
        />
      </section>

      <JournalFeedPanel />
    </div>
  )
}
