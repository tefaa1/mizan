import { NavLink } from 'react-router'
import type { StatusTone } from '@/components/kit/status'
import { StatusChip } from '@/components/kit/StatusChip'
import { tOr } from '@/i18n'
import { cn } from '@/lib/utils'

const TONES: Record<string, StatusTone> = {
  VALID: 'positive',
  MATCHED: 'positive',
  FILED: 'positive',
  LOCKED: 'info',
  REVIEWED: 'progress',
  DRAFT: 'neutral',
  VALID_WITH_WARNINGS: 'caution',
  CANDIDATE: 'caution',
  MISMATCH: 'negative',
  MISSING: 'negative',
  INVALID: 'negative',
  REJECTED: 'negative',
  CANCELLED: 'neutral',
}

/** A status chip for e-invoice, evidence, tie-out and return states. */
export function TaxStatus({ state, testId }: { state: string | undefined | null; testId?: string }) {
  const s = state ?? 'NONE'
  return <StatusChip tone={TONES[s] ?? 'neutral'} label={tOr(`tax.status.${s}`, s)} state={s} data-testid={testId} />
}

/** The tabs of screen 34: received and sent documents, tie-out, coverage, KSA evidence. */
export function EInvoiceTabs() {
  const tabs = [
    ['/app/e-invoices', 'tax.tab.documents'],
    ['/app/e-invoices/tie-out', 'tax.tab.tieout'],
    ['/app/e-invoices/coverage', 'tax.tab.coverage'],
    ['/app/e-invoices/ksa', 'tax.tab.ksa'],
  ] as const
  return (
    <nav className="mb-4 flex gap-1 border-b border-line">
      {tabs.map(([to, label]) => (
        <NavLink
          key={to}
          to={to}
          end
          className={({ isActive }) => cn('px-3 py-1.5 text-[13px]', isActive ? 'border-b-2 border-ink font-medium text-ink' : 'text-ink-3')}
        >
          {tOr(label, label)}
        </NavLink>
      ))}
    </nav>
  )
}
