import { Link } from 'react-router'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'

/** Cards on the reports hub for the R2 report pages (daily flash r2b; payables reports r2a B13). */
export function MoreReports() {
  const { can } = useSession()
  const cards = [
    { id: 'daily-flash', testId: 'report-daily-flash', to: '/app/reports/daily-flash', label: t('reports.flash.title'), show: can('reports:read') },
    { id: 'ap-aging', testId: 'report-ap-aging', to: '/app/reports/ap-aging', label: t('reports.payables.ap-aging'), show: can('payables:read') },
    { id: 'advances-and-cash', testId: 'report-advances-and-cash', to: '/app/reports/advances-and-cash', label: t('reports.payables.advances-and-cash'), show: can('payables:read') },
    { id: 'withholding', testId: 'report-withholding', to: '/app/reports/withholding', label: t('reports.payables.withholding'), show: can('payables:read') },
    { id: 'statements', testId: 'report-financial-statements', to: '/app/financial-statements', label: t('statements.title'), show: can('reports:read') },
    { id: 'scorecards', testId: 'report-scorecards', to: '/app/scorecards', label: t('scorecards.title'), show: can('reports:read') },
  ].filter((card) => card.show)
  if (cards.length === 0) return null
  return (
    <ul className="grid grid-cols-2 gap-2 sm:grid-cols-3 xl:grid-cols-6" aria-label={t('reports.more')}>
      {cards.map((card) => (
        <li key={card.id}>
          <Link to={card.to} data-testid={card.testId} className="panel block p-3 text-[13px] font-medium text-ink hover:bg-hover">
            {card.label}
          </Link>
        </li>
      ))}
    </ul>
  )
}
