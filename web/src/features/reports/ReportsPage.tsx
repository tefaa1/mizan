import { Link, useSearchParams } from 'react-router'
import { PageHeader } from '@/components/kit'
import { useSession } from '@/features/auth/session'
import { AgingReport } from '@/features/reports/AgingReport'
import { MoreReports } from '@/features/reports/MoreReports'
import { isReportTab, REPORT_TABS, type ReportTab, reportHref } from '@/features/reports/links'
import { NativeSelect } from '@/features/reports/NativeSelect'
import { ReconciliationStatusReport } from '@/features/reports/ReconciliationStatusReport'
import { StatementOfAccountReport } from '@/features/reports/StatementOfAccountReport'
import { usePeriodOptions } from '@/features/reports/usePeriods'
import { WaterfallPanel } from '@/features/reports/WaterfallPanel'
import { type MessageKey, t } from '@/i18n'
import { cn } from '@/lib/utils'

const TAB_LABELS: Record<ReportTab, MessageKey> = {
  waterfall: 'reports.tab.waterfall',
  aging: 'reports.tab.aging',
  soa: 'reports.tab.statementOfAccount',
  reconciliation: 'reports.tab.reconciliation',
}

function WaterfallTab() {
  const [params, setParams] = useSearchParams()
  const { can } = useSession()
  const period = params.get('period') || null
  const { options } = usePeriodOptions(can('ledger:read'))
  const periodOptions = options.filter((option) => option.kind !== 'OPENING')
  const known = period === null || periodOptions.some((option) => option.code === period)

  return (
    <WaterfallPanel
      period={period}
      testId="reports-waterfall"
      toolbar={
        <label className="flex items-center gap-2 text-[13px] text-ink-2">
          {t('reports.waterfall.period')}
          <NativeSelect
            data-testid="reports-waterfall-period"
            value={period ?? ''}
            onChange={(event) => {
              const value = event.target.value
              setParams(
                (current) => {
                  const next = new URLSearchParams(current)
                  if (value) next.set('period', value)
                  else next.delete('period')
                  return next
                },
                { replace: true },
              )
            }}
            wrapperClassName="w-52"
          >
            <option value="">{t('reports.waterfall.toDate')}</option>
            {!known && period ? <option value={period}>{period}</option> : null}
            {periodOptions.map((option) => (
              <option key={option.code} value={option.code}>
                {option.label}
              </option>
            ))}
          </NativeSelect>
        </label>
      }
    />
  )
}

/**
 * Screen 20 (PRODUCT 10.4): the reports hub. COD waterfall by period with drill-down, cash at couriers by age in
 * business days, statements of account per courier (print view and CSV) and reconciliation status by source and
 * strategy. Each report is a link (`?tab=`), so a report can be bookmarked and shared.
 */
export function ReportsPage() {
  const [params] = useSearchParams()
  const raw = params.get('tab')
  const tab: ReportTab = isReportTab(raw) ? raw : 'waterfall'

  return (
    <div className="space-y-5" data-testid="reports-page">
      <PageHeader title={t('reports.hub.title')} description={t('reports.hub.summary')} className="mb-3" />
      <MoreReports />
      <nav aria-label={t('reports.hub.tabs')} className="scroll-thin -mx-1 overflow-x-auto">
        <ul className="flex min-w-max gap-1 border-b border-line px-1">
          {REPORT_TABS.map((value) => {
            const active = value === tab
            return (
              <li key={value}>
                <Link
                  to={reportHref(value)}
                  aria-current={active ? 'page' : undefined}
                  data-testid={`reports-tab-${value}`}
                  className={cn(
                    '-mb-px inline-flex h-9 items-center border-b-2 px-3 text-[13px] font-medium outline-none focus-visible:ring-2 focus-visible:ring-ring/40',
                    active ? 'border-money text-ink' : 'border-transparent text-ink-3 hover:text-ink',
                  )}
                >
                  {t(TAB_LABELS[value])}
                </Link>
              </li>
            )
          })}
        </ul>
      </nav>
      {tab === 'waterfall' ? <WaterfallTab /> : null}
      {tab === 'aging' ? <AgingReport /> : null}
      {tab === 'soa' ? <StatementOfAccountReport /> : null}
      {tab === 'reconciliation' ? <ReconciliationStatusReport /> : null}
    </div>
  )
}
