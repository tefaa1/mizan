import { useQuery } from '@tanstack/react-query'
import { Printer } from 'lucide-react'
import { useMemo } from 'react'
import { Link, useSearchParams } from 'react-router'
import { EmptyState, PageHeader, ProblemAlert } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { periodsQuery } from '@/features/reports/api'
import { NativeSelect } from '@/features/reports/NativeSelect'
import { monthLabel } from '@/features/reports/period'
import { type CompareMode, financialStatementQuery, printHref, type StatementTab, TABS, tabStatement } from '@/features/statements/api'
import { StatementTable } from '@/features/statements/StatementTable'
import { t } from '@/i18n'
import { isProblemError } from '@/lib/api'
import { cn } from '@/lib/utils'

const COMPARES: readonly CompareMode[] = ['NONE', 'PRIOR_PERIOD', 'PRIOR_YEAR']

/**
 * Screen 36: P&L, balance sheet and cash flow (r2b 8). Tabs `pl`, `bs`, `cf`; period pickers from `GET /api/periods`;
 * comparative selector; print view link. FINANCE_OPS entities get "Available in Books mode" (the API answers 404).
 */
export function FinancialStatementsPage() {
  const [params, setParams] = useSearchParams()
  const { can } = useSession()
  const rawTab = params.get('tab')
  const tab: StatementTab = (TABS as readonly string[]).includes(rawTab ?? '') ? (rawTab as StatementTab) : 'pl'
  const statement = tabStatement(tab)
  const periods = useQuery({ ...periodsQuery, enabled: can('ledger:read') })
  const regular = useMemo(
    () => (periods.data ?? []).filter((p) => p.kind === 'REGULAR' && p.id && p.code).toSorted((a, b) => (b.startDate ?? '').localeCompare(a.startDate ?? '')),
    [periods.data],
  )
  const toPeriodId = params.get('to') || null
  const fromPeriodId = params.get('from') || toPeriodId
  const compare = (params.get('compare') as CompareMode | null) ?? 'NONE'
  const request = { statement, fromPeriodId, toPeriodId, compare }
  const query = useQuery(financialStatementQuery(request))
  const data = query.data

  function set(key: string, value: string | null) {
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )
  }

  const periodSelect = (key: 'from' | 'to', label: string, value: string | null) => (
    <label className="flex flex-col gap-1 text-[13px] text-ink-2">
      {label}
      <NativeSelect data-testid={`statements-${key}`} value={value ?? ''} onChange={(event) => set(key, event.target.value || null)} wrapperClassName="w-44">
        <option value="">{data?.columns?.[0] ? monthLabel(key === 'from' ? data.columns[0].fromPeriodCode : data.columns[0].toPeriodCode) : '—'}</option>
        {regular.map((p) => (
          <option key={p.id} value={p.id}>
            {monthLabel(p.code ?? '')}
          </option>
        ))}
      </NativeSelect>
    </label>
  )

  let body
  if (query.isPending) body = <Skeleton className="h-64 w-full bg-subtle" aria-hidden />
  else if (query.isError && isProblemError(query.error) && query.error.code === 'books_mode_required')
    body = <EmptyState title={t('statements.booksOnly')} description={t('statements.booksOnlyDetail')} data-testid="statements-books-only" />
  else if (query.isError || !data) body = <ProblemAlert error={query.error} title={t('statements.loadError')} onRetry={() => void query.refetch()} />
  else
    body = (
      <div className="space-y-3">
        {statement === 'BS' && data.openingBalanceClearingMinor ? (
          <div role="note" className="rounded-md border border-caution-line bg-caution-soft p-3 text-[13px]" data-testid="statements-partial-opening-tb">
            {t('statements.partialOpening')}
          </div>
        ) : null}
        {statement === 'BS' ? (
          <p className="text-[13px]" data-testid="statements-balanced" data-balanced={String(Boolean(data.balanced))}>
            {data.balanced ? t('statements.balanced') : t('statements.notBalanced')}
          </p>
        ) : null}
        {statement === 'CF' ? (
          <p className="text-[13px] text-ink-2" data-testid="statements-unreconciled" data-minor={data.unreconciledMinor ?? 0}>
            {t('statements.unreconciled')}: {data.unreconciledMinor ?? 0}
          </p>
        ) : null}
        {data.columns?.[0]?.frozen ? <p className="text-xs text-ink-3">{t('statements.frozen')}</p> : null}
        <div className="panel p-4">
          <StatementTable statement={data} drill />
        </div>
        {data.unmappedAccounts && data.unmappedAccounts.length > 0 ? (
          <p className="text-xs text-ink-3" data-testid="statements-unmapped">
            {t('statements.unmapped')}: {data.unmappedAccounts.map((a) => `${a.code} → ${a.reportedUnder}`).join(', ')}
          </p>
        ) : null}
      </div>
    )

  return (
    <div className="space-y-5" data-testid="statements-page">
      <PageHeader
        title={t('statements.title')}
        description={t('statements.summary')}
        actions={
          <Button size="sm" variant="outline" asChild>
            <Link to={printHref({ ...request, toPeriodId: toPeriodId ?? data?.columns?.[0]?.toPeriodId ?? null })} data-testid="statements-print">
              <Printer aria-hidden />
              {t('statements.print')}
            </Link>
          </Button>
        }
        className="mb-3"
      />
      <div role="tablist" className="flex gap-1 border-b border-line">
        {TABS.map((value) => (
          <button
            key={value}
            role="tab"
            type="button"
            aria-selected={tab === value}
            data-testid={`statements-tab-${value}`}
            onClick={() => set('tab', value)}
            className={cn('-mb-px border-b-2 px-3 py-1.5 text-[13px]', tab === value ? 'border-ink font-medium text-ink' : 'border-transparent text-ink-2 hover:text-ink')}
          >
            {t(`statements.tab.${value}`)}
          </button>
        ))}
      </div>
      <div className="flex flex-wrap items-end gap-3">
        {statement !== 'BS' ? periodSelect('from', t('statements.from'), fromPeriodId === toPeriodId ? null : fromPeriodId) : null}
        {periodSelect('to', statement === 'BS' ? t('statements.period') : t('statements.to'), toPeriodId)}
        {statement !== 'CF' ? (
          <label className="flex flex-col gap-1 text-[13px] text-ink-2">
            {t('statements.compare')}
            <NativeSelect data-testid="statements-compare" value={compare} onChange={(event) => set('compare', event.target.value)} wrapperClassName="w-52">
              {COMPARES.map((value) => (
                <option key={value} value={value}>
                  {t(`statements.compare.${value}`)}
                </option>
              ))}
            </NativeSelect>
          </label>
        ) : null}
      </div>
      {body}
    </div>
  )
}
