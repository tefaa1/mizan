import { useInfiniteQuery } from '@tanstack/react-query'
import { BookOpen, Filter, Plus, X } from 'lucide-react'
import { type FormEvent, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { statusChipProps } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import {
  JOURNAL_FILTER_KEYS,
  JOURNAL_KINDS,
  type JournalFilterKey,
  type JournalSummary,
  journalsQuery,
  moduleLabel,
  periodsQuery,
  SOURCE_MODULES,
} from '@/features/ledger/api'
import { useSession } from '@/features/auth/session'
import { DateInput, NativeSelect, ToolbarField } from '@/features/ledger/controls'
import { NewJournalDrawer } from '@/features/ledger/NewJournalDrawer'
import { JournalNumber, LateChip } from '@/features/ledger/parts'
import { JOURNAL_KIND_STATUS } from '@/features/ledger/statuses'
import { t } from '@/i18n'
import type { QueryParams } from '@/lib/api'
import { shortId } from '@/lib/format'
import { flattenPages } from '@/lib/query'

const columns: DataTableColumn<JournalSummary>[] = [
  { id: 'number', header: t('ledger.journals.col.number'), width: 150, cell: (row) => <JournalNumber number={row.number} id={row.id} /> },
  { id: 'date', header: t('ledger.journals.col.date'), width: 110, cell: (row) => (row.documentDate ? <BusinessDate value={row.documentDate} format="short" /> : null) },
  { id: 'period', header: t('ledger.journals.col.period'), width: 120, cell: (row) => <span className="code-id text-ink-2">{row.periodCode}</span> },
  {
    id: 'description',
    header: t('ledger.journals.col.description'),
    minWidth: 220,
    cell: (row) => (
      <span className="flex min-w-0 items-center gap-1.5">
        <BidiText className="truncate">{row.description}</BidiText>
        {row.late ? <LateChip /> : null}
        {row.reversedByJournalId ? <StatusChip tone="neutral" label={t('ledger.journals.reversed')} state="REVERSED" /> : null}
      </span>
    ),
  },
  {
    id: 'source',
    header: t('ledger.journals.col.source'),
    width: 180,
    cell: (row) => (
      <span className="block truncate text-ink-2" title={`${row.sourceModule ?? ''} ${row.sourceType ?? ''} ${row.sourceId ?? ''}`}>
        {moduleLabel(row.sourceModule)} <span className="text-ink-3">· {row.sourceType}</span>
      </span>
    ),
  },
  { id: 'kind', header: t('ledger.journals.col.kind'), width: 110, cell: (row) => <StatusChip {...statusChipProps(JOURNAL_KIND_STATUS, row.kind)} /> },
  { id: 'lines', header: t('ledger.journals.col.lines'), numeric: true, width: 70, cell: (row) => row.lineCount ?? '—' },
  {
    id: 'amount',
    header: t('ledger.journals.col.amount'),
    numeric: true,
    width: 160,
    cell: (row) => <MoneyCell minor={row.totalDebitMinor ?? 0} currency={row.currency ?? 'EGP'} />,
  },
]

/** Screen 18: every posted journal, newest first, with filters in the URL and keyset ("Load more") paging. */
export function JournalsPage() {
  const { can } = useSession()
  const [creating, setCreating] = useState(false)
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const filters: QueryParams = Object.fromEntries(JOURNAL_FILTER_KEYS.map((key) => [key, params.get(key) ?? undefined]))
  const hasFilters = JOURNAL_FILTER_KEYS.some((key) => params.get(key))
  const journals = useInfiniteQuery(journalsQuery(filters))
  const periods = useInfiniteQuery(periodsQuery)
  const rows = flattenPages(journals.data)
  const [search, setSearch] = useState(params.get('q') ?? '')

  const setFilters = (next: Partial<Record<JournalFilterKey, string | null>>) =>
    setParams(
      (current) => {
        const updated = new URLSearchParams(current)
        for (const [key, value] of Object.entries(next)) {
          if (value) updated.set(key, value)
          else updated.delete(key)
        }
        return updated
      },
      { replace: true },
    )

  const submitSearch = (event: FormEvent) => {
    event.preventDefault()
    setFilters({ q: search.trim() || null })
  }

  const eventId = params.get('businessEventId')

  return (
    <div>
      <PageHeader
        eyebrow={t('ledger.eyebrow')}
        title={t('ledger.journals.title')}
        description={t('ledger.journals.summary')}
        actions={
          can('journals:create') ? (
            <Button onClick={() => setCreating(true)} data-testid="journals-new">
              <Plus aria-hidden /> {t('ledger.journals.new')}
            </Button>
          ) : null
        }
      />
      {creating ? <NewJournalDrawer open={creating} onOpenChange={setCreating} /> : null}
      <div className="mb-3 flex flex-wrap items-center gap-x-3 gap-y-2" data-testid="journals-filters">
        <form onSubmit={submitSearch} role="search">
          <Input
            type="search"
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            onBlur={() => setFilters({ q: search.trim() || null })}
            placeholder={t('ledger.journals.filter.searchPlaceholder')}
            aria-label={t('ledger.journals.filter.search')}
            className="h-7 w-56 text-xs"
            data-testid="journals-search"
          />
        </form>
        <ToolbarField label={t('ledger.journals.filter.period')}>
          <NativeSelect value={params.get('periodId') ?? ''} onChange={(event) => setFilters({ periodId: event.target.value || null })} data-testid="journals-period">
            <option value="">{t('ledger.journals.filter.allPeriods')}</option>
            {flattenPages(periods.data).map((period) => (
              <option key={period.id} value={period.id}>
                {period.code}
              </option>
            ))}
          </NativeSelect>
        </ToolbarField>
        <ToolbarField label={t('ledger.journals.filter.kind')}>
          <NativeSelect value={params.get('kind') ?? ''} onChange={(event) => setFilters({ kind: event.target.value || null })} data-testid="journals-kind">
            <option value="">{t('ledger.journals.filter.allKinds')}</option>
            {JOURNAL_KINDS.map((kind) => (
              <option key={kind} value={kind}>
                {t(`ledger.kind.${kind}`)}
              </option>
            ))}
          </NativeSelect>
        </ToolbarField>
        <ToolbarField label={t('ledger.journals.filter.module')}>
          <NativeSelect value={params.get('sourceModule') ?? ''} onChange={(event) => setFilters({ sourceModule: event.target.value || null })} data-testid="journals-module">
            <option value="">{t('ledger.journals.filter.allModules')}</option>
            {SOURCE_MODULES.map((module) => (
              <option key={module} value={module}>
                {moduleLabel(module)}
              </option>
            ))}
          </NativeSelect>
        </ToolbarField>
        <ToolbarField label={t('ledger.journals.filter.from')}>
          <DateInput value={params.get('from') ?? ''} onChange={(event) => setFilters({ from: event.target.value || null })} data-testid="journals-from" />
        </ToolbarField>
        <ToolbarField label={t('ledger.journals.filter.to')}>
          <DateInput value={params.get('to') ?? ''} onChange={(event) => setFilters({ to: event.target.value || null })} data-testid="journals-to" />
        </ToolbarField>
        <label className="flex items-center gap-1.5 text-xs text-ink-2">
          <input
            type="checkbox"
            className="size-3.5 accent-[var(--color-money)]"
            checked={params.get('late') === 'true'}
            onChange={(event) => setFilters({ late: event.target.checked ? 'true' : null })}
            data-testid="journals-late"
          />
          {t('ledger.journals.filter.late')}
        </label>
        {eventId ? (
          <span className="inline-flex h-7 items-center gap-1 rounded-md border border-line-strong bg-surface ps-2 pe-0.5 text-xs text-ink-2">
            <Filter aria-hidden className="size-3.5" />
            {t('ledger.journals.filter.event', { id: shortId(eventId) })}
            <Button variant="ghost" size="icon-xs" aria-label={t('ledger.journals.filter.clear')} onClick={() => setFilters({ businessEventId: null })}>
              <X aria-hidden />
            </Button>
          </span>
        ) : null}
        {hasFilters ? (
          <Button
            variant="ghost"
            size="sm"
            onClick={() => {
              setSearch('')
              setFilters(Object.fromEntries(JOURNAL_FILTER_KEYS.map((key) => [key, null])))
            }}
          >
            {t('ledger.journals.filter.clear')}
          </Button>
        ) : null}
      </div>
      <DataTable
        data-testid="journals-table"
        label={t('ledger.journals.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(row) => row.id ?? ''}
        rowTestId={(row) => `journals-row-${row.id}`}
        loading={journals.isPending}
        error={journals.error}
        onRetry={() => void journals.refetch()}
        hasMore={journals.hasNextPage}
        onLoadMore={() => void journals.fetchNextPage()}
        loadingMore={journals.isFetchingNextPage}
        onRowActivate={(row) => row.id && void navigate(`/app/journals/${encodeURIComponent(row.id)}`)}
        empty={{
          icon: BookOpen,
          title: hasFilters ? t('ledger.journals.empty.filteredTitle') : t('ledger.journals.empty.title'),
          description: hasFilters ? t('ledger.journals.empty.filteredDescription') : t('ledger.journals.empty.description'),
        }}
      />
    </div>
  )
}
