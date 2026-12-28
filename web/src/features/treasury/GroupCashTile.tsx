import { useQuery } from '@tanstack/react-query'
import { Money, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { testIdQualifier } from '@/features/reports/period'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'
import { cashPositionQuery, shortDate } from './api'
import type { CashGroup } from './api-types'

/** The group cash figures: each entity in its currency, the rate with its date and source, the converted total. */
export function GroupCashPanel({ group }: { group: CashGroup }) {
  return (
    <div className="space-y-2">
      <ul className="space-y-1.5">
        {group.entities.map((entity) => (
          <li key={entity.entityId} data-testid={`treasury-group-entity-${testIdQualifier(entity.code)}`} className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-0.5 text-[13px]">
            <span className="font-medium text-ink">{entity.code}</span>
            <Money minor={entity.cashMinor} currency={entity.currency} />
            <span data-testid={`treasury-group-rate-source-${testIdQualifier(entity.code)}`} className="text-xs text-ink-3">
              {entity.rateSource === 'SAME_CURRENCY'
                ? t('treasury.group.sameCurrency')
                : entity.rate !== null
                  ? `${t('treasury.group.rate', { base: entity.currency, rate: String(entity.rate), quote: group.currency })} · ${entity.rateSource ?? ''}, ${shortDate(entity.rateDate)}`
                  : '—'}
            </span>
            {entity.convertedMinor !== null && entity.currency !== group.currency ? <Money minor={entity.convertedMinor} currency={group.currency} className="text-ink-2" /> : null}
          </li>
        ))}
      </ul>
      {group.missingRates.length > 0 ? <p className="text-xs text-caution">{t('treasury.group.missing', { codes: group.missingRates.join(', ') })}</p> : null}
      <p className="flex items-baseline justify-between border-t border-line pt-2 text-[13px]">
        <span>{t('treasury.group.total', { currency: group.currency })}</span>
        <Money data-testid="treasury-group-total" minor={group.totalMinor ?? 0} currency={group.currency} strong />
      </p>
      <p className="text-xs text-ink-3">{t('treasury.group.noEliminations')}</p>
    </div>
  )
}

/** Cockpit tile (screen 2, mounted by the reporting lane for sessions holding treasury:read). */
export function GroupCashTile({ className }: { className?: string }) {
  const query = useQuery(cashPositionQuery)
  return (
    <section data-testid="treasury-group-tile" className={cn('panel space-y-2 p-4', className)} aria-label={t('treasury.group.title')}>
      <h2 className="eyebrow">{t('treasury.group.title')}</h2>
      {query.isPending ? <Skeleton className="h-16 w-full" /> : query.isError ? <ProblemAlert error={query.error} /> : <GroupCashPanel group={query.data.group} />}
    </section>
  )
}
