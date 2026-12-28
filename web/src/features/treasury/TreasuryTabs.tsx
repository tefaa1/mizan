import { NavLink } from 'react-router'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

const TABS = [
  { to: '/app/treasury', label: 'treasury.tabs.position', id: 'position', end: true },
  { to: '/app/treasury/forecast', label: 'treasury.tabs.forecast', id: 'forecast', end: false },
  { to: '/app/treasury/accuracy', label: 'treasury.tabs.accuracy', id: 'accuracy', end: true },
] as const

/** Position, forecast and accuracy of screen 37. */
export function TreasuryTabs() {
  return (
    <nav className="mb-4 flex gap-1 border-b border-line" aria-label={t('treasury.title')}>
      {TABS.map((tab) => (
        <NavLink
          key={tab.id}
          to={tab.to}
          end={tab.end}
          data-testid={`treasury-tab-${tab.id}`}
          className={({ isActive }) => cn('-mb-px border-b-2 px-3 py-2 text-[13px]', isActive ? 'border-ink font-medium text-ink' : 'border-transparent text-ink-3 hover:text-ink')}
        >
          {t(tab.label)}
        </NavLink>
      ))}
    </nav>
  )
}
