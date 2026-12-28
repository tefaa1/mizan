import { useQuery } from '@tanstack/react-query'
import { Printer } from 'lucide-react'
import { Fragment, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { BusinessDate, EmptyState, Money, PageHeader, ProblemAlert } from '@/components/kit'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { testIdQualifier } from '@/features/reports/period'
import { type LeakageRow, type ProviderView, providerReportQuery, ratioLabel, rowsOf, type ScorecardRow, type TieoutRow } from '@/features/scorecards/api'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

const TABS = [
  { key: 'scorecard', view: 'SCORECARD' },
  { key: 'leakage', view: 'LEAKAGE' },
  { key: 'balance-tieout', view: 'BALANCE_TIEOUT' },
] as const satisfies readonly { key: string; view: ProviderView }[]

type TabKey = (typeof TABS)[number]['key']

function M({ minor, currency }: { minor: number; currency: string }) {
  return <Money minor={minor} currency={currency} showCurrency={false} />
}

function Table({ head, children, testId }: { head: readonly string[]; children: ReactNode; testId: string }) {
  return (
    <div className="panel overflow-x-auto">
      <table className="w-full border-collapse text-[13px]" data-testid={testId}>
        <thead>
          <tr className="border-b border-line text-ink-3">
            {head.map((label, index) => (
              <th key={label} className={cn('px-3 py-2 font-medium', index < 2 ? 'text-start' : 'text-end')}>
                {label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="tabular-nums">{children}</tbody>
      </table>
    </div>
  )
}

function ScorecardTable({ rows }: { rows: ScorecardRow[] }) {
  return (
    <Table
      testId="scorecards-scorecard"
      head={[t('scorecards.col.provider'), t('scorecards.col.period'), t('scorecards.col.delivered'), t('scorecards.col.rto'), t('scorecards.col.fees'), t('scorecards.col.feePerParcel'), t('scorecards.col.overcharged'), t('scorecards.col.lagP50'), t('scorecards.col.lagP90'), t('scorecards.col.claimable'), t('scorecards.col.recovered')]}
    >
      {rows.map((row) => (
        <tr key={`${row.providerCode}-${row.period}`} className="border-b border-line/60" data-testid={`scorecard-row-${testIdQualifier(row.providerCode)}`}>
          <td className="px-3 py-1.5 text-start font-medium">{row.providerCode}</td>
          <td className="px-3 py-1.5 text-start">{row.period}</td>
          <td className="px-3 py-1.5 text-end">{ratioLabel({ k: row.parcelsDelivered, n: row.parcelsShipped })}</td>
          <td className="px-3 py-1.5 text-end" data-testid={`scorecard-rto-${testIdQualifier(row.providerCode)}`}>{ratioLabel(row.rto)}</td>
          <td className="px-3 py-1.5 text-end"><M minor={row.feesMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.feePerParcelMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end">{ratioLabel(row.overcharged)}</td>
          <td className="px-3 py-1.5 text-end">{row.p50LagBusinessDays ?? '—'}</td>
          <td className="px-3 py-1.5 text-end">{row.p90LagBusinessDays ?? '—'}</td>
          <td className="px-3 py-1.5 text-end"><M minor={row.claimableMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.recoveredMinor} currency={row.currency} /></td>
        </tr>
      ))}
    </Table>
  )
}

export function LeakageTable({ rows }: { rows: LeakageRow[] }) {
  return (
    <Table
      testId="scorecards-leakage"
      head={[t('scorecards.col.provider'), t('scorecards.col.period'), t('scorecards.col.exceptions'), t('scorecards.col.exposure'), t('scorecards.col.claimable'), t('scorecards.col.claimed'), t('scorecards.col.expired'), t('scorecards.col.recovered'), t('scorecards.col.writtenOff')]}
    >
      {rows.map((row) => (
        <tr key={`${row.providerCode}-${row.period}`} className="border-b border-line/60" data-testid={`leakage-row-${testIdQualifier(row.providerCode)}`}>
          <td className="px-3 py-1.5 text-start font-medium">{row.providerCode}</td>
          <td className="px-3 py-1.5 text-start">{row.period}</td>
          <td className="px-3 py-1.5 text-end">{row.exceptionCount}</td>
          <td className="px-3 py-1.5 text-end"><M minor={row.exposureMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.claimableMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.claimedMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.expiredMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.recoveredMinor} currency={row.currency} /></td>
          <td className="px-3 py-1.5 text-end"><M minor={row.writtenOffMinor} currency={row.currency} /></td>
        </tr>
      ))}
    </Table>
  )
}

function TieoutTable({ rows }: { rows: TieoutRow[] }) {
  return (
    <Table
      testId="scorecards-tieout"
      head={[t('scorecards.col.provider'), t('scorecards.col.asOf'), t('scorecards.col.reported'), t('scorecards.col.book'), t('scorecards.col.difference'), t('scorecards.col.tolerance'), t('scorecards.col.awbDifferences')]}
    >
      {rows.map((row) => {
        const q = testIdQualifier(row.providerCode)
        return (
          <Fragment key={row.statementId}>
            <tr className={cn('border-b border-line/60', row.flagged && 'bg-caution-soft')} data-testid={`tieout-row-${q}`} data-flagged={String(row.flagged)}>
              <td className="px-3 py-1.5 text-start font-medium">
                {row.providerCode}
                {row.flagged ? (
                  <span className="ms-2 rounded-sm border border-caution-line px-1 text-[11px] text-caution" data-testid={`tieout-flagged-${q}`}>
                    {t('scorecards.flagged')}
                  </span>
                ) : null}
              </td>
              <td className="px-3 py-1.5 text-start"><BusinessDate value={row.asOfDate} /></td>
              <td className="px-3 py-1.5 text-end"><M minor={row.reportedMinor} currency={row.currency} /></td>
              <td className="px-3 py-1.5 text-end"><M minor={row.bookMinor} currency={row.currency} /></td>
              <td className="px-3 py-1.5 text-end" data-testid={`tieout-difference-${q}`} data-minor={row.differenceMinor}><M minor={row.differenceMinor} currency={row.currency} /></td>
              <td className="px-3 py-1.5 text-end"><M minor={row.toleranceMinor} currency={row.currency} /></td>
              <td className="px-3 py-1.5 text-end">{row.awbDifferences}</td>
            </tr>
            {row.differences.map((d) => (
              <tr key={`${row.statementId}-${d.awb}`} className="border-b border-line/40 text-ink-2" data-testid={`tieout-awb-${q}-${testIdQualifier(d.awb ?? '')}`}>
                <td className="px-3 py-1 ps-8 text-start" colSpan={2}>
                  {d.awb} {d.orderNumber ? `· ${d.orderNumber}` : ''} · {t(`scorecards.reason.${d.kind}`)}
                </td>
                <td className="px-3 py-1 text-end"><M minor={d.reportedMinor} currency={row.currency} /></td>
                <td className="px-3 py-1 text-end"><M minor={d.bookMinor} currency={row.currency} /></td>
                <td className="px-3 py-1 text-end"><M minor={d.differenceMinor} currency={row.currency} /></td>
                <td colSpan={2} />
              </tr>
            ))}
          </Fragment>
        )
      })}
    </Table>
  )
}

/** Screen 32 (r2a 8): courier scorecard, leakage report and courier balance tie-out (RP1 views). */
export function ScorecardsPage() {
  const [params, setParams] = useSearchParams()
  const raw = params.get('tab')
  const tab = TABS.find((item) => item.key === raw) ?? TABS[0]
  const query = useQuery(providerReportQuery(tab.view))
  const select = (key: TabKey) =>
    setParams(
      (current) => {
        const next = new URLSearchParams(current)
        next.set('tab', key)
        return next
      },
      { replace: true },
    )

  let body: ReactNode
  if (query.isPending) body = <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
  else if (query.isError) body = <ProblemAlert error={query.error} title={t('scorecards.loadError')} onRetry={() => void query.refetch()} />
  else if ((query.data.rows ?? []).length === 0) body = <EmptyState title={t('scorecards.empty')} description={t('scorecards.emptyDetail')} />
  else if (tab.view === 'SCORECARD') body = <ScorecardTable rows={rowsOf<ScorecardRow>(query.data)} />
  else if (tab.view === 'LEAKAGE') body = <LeakageTable rows={rowsOf<LeakageRow>(query.data)} />
  else body = <TieoutTable rows={rowsOf<TieoutRow>(query.data)} />

  return (
    <div className="space-y-5" data-testid="scorecards-page">
      <PageHeader
        title={t('scorecards.title')}
        description={t('scorecards.summary')}
        actions={
          <Button size="sm" variant="outline" asChild>
            <Link to="/app/print/reports/leakage" data-testid="scorecards-print-leakage">
              <Printer aria-hidden />
              {t('scorecards.printLeakage')}
            </Link>
          </Button>
        }
        className="mb-3"
      />
      <div role="tablist" className="flex gap-1 border-b border-line">
        {TABS.map((item) => (
          <button
            key={item.key}
            role="tab"
            type="button"
            aria-selected={tab.key === item.key}
            data-testid={`scorecards-tab-${item.key}`}
            onClick={() => select(item.key)}
            className={cn('-mb-px border-b-2 px-3 py-1.5 text-[13px]', tab.key === item.key ? 'border-ink font-medium text-ink' : 'border-transparent text-ink-2 hover:text-ink')}
          >
            {t(`scorecards.tab.${item.key}`)}
          </button>
        ))}
      </div>
      {body}
    </div>
  )
}
