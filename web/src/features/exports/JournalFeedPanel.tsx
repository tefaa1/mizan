import { useInfiniteQuery } from '@tanstack/react-query'
import { Rss } from 'lucide-react'
import { useId, useMemo, useState } from 'react'
import { Link } from 'react-router'
import { BidiText, BusinessDate, CodeId, DataTable, type DataTableColumn, MoneyCell } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { journalFeedQuery } from '@/features/exports/api'
import type { JournalFeedEntry } from '@/features/reports/api-types'
import { t } from '@/i18n'
import { buildUrl } from '@/lib/api'

/**
 * The cursor journal feed (`GET /api/journal-feed`): the pull API a system of record uses instead of webhooks. The
 * demo loads the first page on request, shows the cursor the next call sends, and follows it page by page.
 */
export function JournalFeedPanel() {
  const headingId = useId()
  const [started, setStarted] = useState(false)
  const feed = useInfiniteQuery({ ...journalFeedQuery, enabled: started })
  const pages = feed.data?.pages ?? []
  const rows = pages.flatMap((page) => page.items)
  const nextCursor = pages.at(-1)?.nextCursor ?? null

  const columns = useMemo<DataTableColumn<JournalFeedEntry>[]>(
    () => [
      {
        id: 'number',
        header: t('exports.feed.col.number'),
        width: 150,
        cell: (row) => (
          <Link to={`/app/journals/${row.journalId}`} className="underline-offset-2 hover:underline">
            <CodeId value={row.number ?? row.journalId.slice(0, 8)} />
          </Link>
        ),
      },
      { id: 'date', header: t('exports.feed.col.date'), width: 110, cell: (row) => <BusinessDate value={row.documentDate} /> },
      { id: 'source', header: t('exports.feed.col.source'), width: 190, cell: (row) => (row.sourceType ? <CodeId value={row.sourceType} /> : '—') },
      { id: 'description', header: t('exports.feed.col.description'), minWidth: 200, cell: (row) => <BidiText className="truncate">{row.description ?? ''}</BidiText> },
      {
        id: 'amount',
        header: t('exports.feed.col.amount'),
        numeric: true,
        width: 150,
        cell: (row) => (typeof row.amountMinor === 'number' && row.currency ? <MoneyCell minor={row.amountMinor} currency={row.currency} /> : '—'),
      },
    ],
    [],
  )

  return (
    <section aria-labelledby={headingId} className="space-y-2" data-testid="exports-feed">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="space-y-0.5">
          <h2 id={headingId} className="text-sm font-semibold text-ink">
            {t('exports.feed.heading')}
          </h2>
          <p className="max-w-2xl text-[13px] text-pretty text-ink-3">{t('exports.feed.summary')}</p>
        </div>
        {!started ? (
          <Button size="sm" variant="outline" onClick={() => setStarted(true)} data-testid="exports-feed-start">
            <Rss aria-hidden />
            {t('exports.feed.start')}
          </Button>
        ) : null}
      </div>
      {started ? (
        <>
          <dl className="panel grid gap-2 p-3 text-[13px] sm:grid-cols-[auto_1fr]">
            <dt className="text-ink-3">{t('exports.feed.request')}</dt>
            <dd className="code-id min-w-0 break-all text-ink" data-testid="exports-feed-request">
              {`GET ${buildUrl('/api/journal-feed', { limit: 20, cursor: nextCursor ?? undefined })}`}
            </dd>
            <dt className="text-ink-3">{t('exports.feed.nextCursor')}</dt>
            <dd className="min-w-0 break-all" data-testid="exports-feed-next-cursor" data-cursor={nextCursor ?? ''}>
              {nextCursor ? <CodeId value={nextCursor} /> : <span className="text-ink-3">{feed.isPending ? t('exports.feed.loading') : t('exports.feed.end')}</span>}
            </dd>
            <dt className="text-ink-3">{t('exports.feed.pages')}</dt>
            <dd className="tabular-nums">{t('exports.feed.pagesValue', { pages: pages.length, count: rows.length })}</dd>
          </dl>
          <DataTable
            label={t('exports.feed.label')}
            columns={columns}
            rows={rows}
            getRowId={(row) => row.journalId}
            loading={feed.isPending}
            error={feed.error}
            onRetry={() => void feed.refetch()}
            hasMore={feed.hasNextPage}
            onLoadMore={() => void feed.fetchNextPage()}
            loadingMore={feed.isFetchingNextPage}
            rowTestId={(row) => `exports-feed-row-${row.journalId}`}
            maxHeight="min(50vh, 420px)"
            empty={{ title: t('exports.feed.empty'), description: t('exports.feed.emptyDetail') }}
          />
        </>
      ) : null}
    </section>
  )
}
