import { NavLink } from 'react-router'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

const TABS = [
  { to: '/app/bills', label: 'payables.tabs.bills', id: 'bills', end: true },
  { to: '/app/payment-runs', label: 'payables.tabs.runs', id: 'runs', end: false },
] as const

/** Bills and payment runs (B1, B5). */
export function PayablesTabs() {
  return (
    <nav className="mb-4 flex gap-1 border-b border-line" aria-label={t('payables.title')}>
      {TABS.map((tab) => (
        <NavLink
          key={tab.id}
          to={tab.to}
          end={tab.end}
          data-testid={`payables-tab-${tab.id}`}
          className={({ isActive }) => cn('-mb-px border-b-2 px-3 py-2 text-[13px]', isActive ? 'border-ink font-medium text-ink' : 'border-transparent text-ink-3 hover:text-ink')}
        >
          {t(tab.label)}
        </NavLink>
      ))}
    </nav>
  )
}
