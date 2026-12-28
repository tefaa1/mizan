import { useInfiniteQuery } from '@tanstack/react-query'
import { ArrowLeft, BookOpen, X } from 'lucide-react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { BidiText } from '@/components/kit/BidiText'
import { BusinessDate } from '@/components/kit/BusinessDate'
import { CodeId } from '@/components/kit/CodeId'
import { type DataTableColumn, DataTable } from '@/components/kit/DataTable'
import { KeyValue } from '@/components/kit/KeyValue'
import { Money, MoneyCell } from '@/components/kit/Money'
import { PageHeader } from '@/components/kit/PageHeader'
import { Button } from '@/components/ui/button'
import { accountsQuery, type GlDetailLine, glDetailQuery } from '@/features/ledger/api'
import { DateInput, ToolbarField } from '@/features/ledger/controls'
import { JournalNumber, LateChip } from '@/features/ledger/parts'
import { t } from '@/i18n'
import { flattenPages } from '@/lib/query'

/** Signed functional amount of a line (+ debit, − credit): the API's, else debit minus credit. */
function signedAmount(line: GlDetailLine): number {
  return line.functionalAmountMinor ?? (line.debitMinor ?? 0) - (line.creditMinor ?? 0)
}

/**
 * Screen 19 (drill-down): the GL detail of one account between two dates, in posting order, with the running balance
 * the API carries across pages. Optional open-item filter (`?openItemKey=SHIPMENT:...`) from a journal line.
 */
export function GlDetailPage() {
  const navigate = useNavigate()
  const { accountId = '' } = useParams()
  const [params, setParams] = useSearchParams()
  const from = params.get('from') ?? ''
  const to = params.get('to') ?? ''
  const openItemKey = params.get('openItemKey') ?? ''
  const detail = useInfiniteQuery({ ...glDetailQuery({ accountId, from, to, openItemKey }), enabled: accountId !== '' })
  const accounts = useInfiniteQuery(accountsQuery)
  const account = flattenPages(accounts.data).find((candidate) => candidate.id === accountId)
  const rows = flattenPages(detail.data)
  const first = rows[0]
  const last = rows.at(-1)
  const currency = first?.currency ?? account?.currency ?? 'EGP'
  const opening = first ? (first.runningBalanceMinor ?? 0) - signedAmount(first) : undefined

  const setParam = (key: string, value: string | null) =>
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )

  const columns: DataTableColumn<GlDetailLine>[] = [
    { id: 'date', header: t('ledger.gl.col.date'), width: 110, cell: (line) => (line.documentDate ? <BusinessDate value={line.documentDate} format="short" /> : null) },
    { id: 'journal', header: t('ledger.gl.col.journal'), width: 150, cell: (line) => <JournalNumber number={line.journalNumber} /> },
    {
      id: 'description',
      header: t('ledger.gl.col.description'),
      minWidth: 220,
      cell: (line) => (
        <span className="flex min-w-0 items-center gap-1.5">
          <BidiText className="truncate">{line.description}</BidiText>
          {line.late ? <LateChip /> : null}
        </span>
      ),
    },
    {
      id: 'openItem',
      header: t('ledger.gl.col.openItem'),
      width: 230,
      cell: (line) =>
        line.openItemKey ? (
          <button type="button" className="block max-w-full truncate text-start underline-offset-2 hover:underline" onClick={() => setParam('openItemKey', line.openItemKey ?? null)} aria-label={t('ledger.gl.openItemFilter', { key: line.openItemKey })}>
            <CodeId value={line.openItemKey} />
          </button>
        ) : null,
    },
    { id: 'debit', header: t('ledger.gl.col.debit'), numeric: true, width: 140, cell: (line) => (line.debitMinor ? <MoneyCell minor={line.debitMinor} currency={currency} showCurrency={false} /> : null) },
    { id: 'credit', header: t('ledger.gl.col.credit'), numeric: true, width: 140, cell: (line) => (line.creditMinor ? <MoneyCell minor={line.creditMinor} currency={currency} showCurrency={false} /> : null) },
    {
      id: 'balance',
      header: t('ledger.gl.col.balance'),
      numeric: true,
      width: 160,
      cell: (line) => <MoneyCell minor={line.runningBalanceMinor ?? 0} currency={currency} showCurrency={false} data-testid={`gl-balance-${line.postingId}`} />,
    },
  ]

  const code = account?.code ?? ''
  return (
    <div>
      <Button asChild variant="ghost" size="sm" className="-ms-2 mb-1">
        <Link to={to ? `/app/trial-balance?asOf=${encodeURIComponent(to)}` : '/app/trial-balance'}>
          <ArrowLeft aria-hidden className="rtl:rotate-180" />
          {t('ledger.gl.back')}
        </Link>
      </Button>
      <PageHeader
        eyebrow={t('ledger.eyebrow')}
        title={code ? t('ledger.gl.titleAccount', { code }) : t('ledger.gl.title')}
        description={
          account ? (
            <span className="flex flex-wrap items-baseline gap-2">
              <BidiText>{account.nameEn}</BidiText>
              {account.nameAr ? (
                <span lang="ar" dir="auto" className="font-arabic text-ink-3">
                  {account.nameAr}
                </span>
              ) : null}
            </span>
          ) : (
            t('ledger.gl.summary')
          )
        }
      />
      <div className="mb-3 flex flex-wrap items-center gap-3">
        <ToolbarField label={t('ledger.gl.from')}>
          <DateInput value={from} onChange={(event) => setParam('from', event.target.value || null)} data-testid="gl-from" />
        </ToolbarField>
        <ToolbarField label={t('ledger.gl.to')}>
          <DateInput value={to} onChange={(event) => setParam('to', event.target.value || null)} data-testid="gl-to" />
        </ToolbarField>
        {openItemKey ? (
          <span className="inline-flex h-7 items-center gap-1 rounded-md border border-line-strong bg-surface ps-2 pe-0.5 text-xs text-ink-2" data-testid="gl-open-item-filter">
            {t('ledger.gl.openItemFilter', { key: openItemKey })}
            <Button variant="ghost" size="icon-xs" aria-label={t('ledger.gl.clearOpenItem')} onClick={() => setParam('openItemKey', null)}>
              <X aria-hidden />
            </Button>
          </span>
        ) : null}
      </div>
      {first ? (
        <div className="panel mb-3 p-3">
          <KeyValue
            columns={2}
            items={[
              { label: t('ledger.gl.opening'), value: <Money minor={opening ?? 0} currency={currency} data-testid="gl-opening" />, numeric: true },
              { label: t('ledger.gl.closing'), value: <Money minor={last?.runningBalanceMinor ?? 0} currency={currency} data-testid="gl-closing" />, numeric: true },
            ]}
          />
        </div>
      ) : null}
      <DataTable
        data-testid="gl-table"
        label={t('ledger.gl.tableLabel')}
        columns={columns}
        rows={rows}
        getRowId={(line) => line.postingId ?? `${line.journalId}-${line.lineNo}`}
        rowTestId={(line) => `gl-row-${line.postingId}`}
        loading={detail.isPending}
        error={detail.error}
        onRetry={() => void detail.refetch()}
        hasMore={detail.hasNextPage}
        onLoadMore={() => void detail.fetchNextPage()}
        loadingMore={detail.isFetchingNextPage}
        onRowActivate={(line) => line.journalId && void navigate(`/app/journals/${encodeURIComponent(line.journalId)}`)}
        empty={{ icon: BookOpen, title: t('ledger.gl.empty.title'), description: t('ledger.gl.empty.description') }}
      />
    </div>
  )
}
