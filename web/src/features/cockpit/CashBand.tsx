import { ArrowRight } from 'lucide-react'
import { Link } from 'react-router'
import { Money } from '@/components/kit'
import type { TileView } from '@/features/cockpit/tiles'
import { t } from '@/i18n'
import { toMinorBigInt } from '@/lib/money'
import { cn } from '@/lib/utils'

/** The three places the merchant's cash can be, in the order it travels back: courier, on its way, bank. */
export const CASH_KEYS = ['cash-at-banks', 'cash-at-couriers', 'in-transit'] as const
const FILL: Record<string, string> = { 'cash-at-banks': 'bg-mint', 'cash-at-couriers': 'bg-brass', 'in-transit': 'bg-white' }

/** Width of each part in tenths of a percent; negative balances (an overdraft) take no width. */
export function shares(amounts: readonly number[]): number[] {
  const positive = amounts.map((amount) => (amount > 0 ? toMinorBigInt(amount) : 0n))
  const total = positive.reduce((sum, amount) => sum + amount, 0n)
  return positive.map((amount) => (total === 0n ? 0 : Number((amount * 1000n) / total)))
}

/** The cockpit's opening picture: where the cash is, as one bar in proportion, with the exact figures under it. */
export function CashBand({ tiles }: { tiles: readonly TileView[] }) {
  const parts = shares(tiles.map((tile) => tile.amountMinor ?? 0))
  return (
    <section className="overflow-hidden rounded-3xl bg-forest p-5 text-white sm:p-8" aria-labelledby="cash-band-title">
      <h2 id="cash-band-title" className="text-lg font-medium">
        {t('cockpit.cash.title')}
      </h2>
      <div aria-hidden className="mt-5 flex h-5 gap-1">
        {tiles.map((tile, index) =>
          parts[index] > 0 ? <span key={tile.key} className={cn('min-w-1.5 rounded-md', FILL[tile.key])} style={{ flexGrow: parts[index], flexBasis: 0 }} /> : null,
        )}
      </div>
      <ul className="mt-6 grid gap-x-8 gap-y-5 md:grid-cols-3">
        {tiles.map((tile) => (
          <li key={tile.key}>
            <Link
              to={tile.to ?? '#'}
              data-testid={`cockpit-tile-${tile.key}`}
              className="group block rounded-xl outline-none focus-visible:ring-2 focus-visible:ring-brass focus-visible:ring-offset-4 focus-visible:ring-offset-forest"
            >
              <span className="flex items-center gap-2 text-sm text-forest-ink group-hover:text-white">
                <span aria-hidden className={cn('size-2.5 rounded-full', FILL[tile.key])} />
                {tile.label}
                <ArrowRight aria-hidden className="ms-auto size-4 transition-transform group-hover:translate-x-0.5 md:ms-0 rtl:rotate-180" />
              </span>
              <span className="mt-1.5 block text-[26px] leading-tight font-semibold tracking-tight sm:text-3xl">
                {tile.amountMinor === null ? (
                  t('cockpit.tile.unavailable')
                ) : (
                  <Money minor={tile.amountMinor} currency={tile.currency} className="text-white [&_span]:text-inherit" data-testid={`cockpit-tile-${tile.key}-amount`} />
                )}
              </span>
              {tile.hint ? <span className="mt-1.5 block text-[13px] text-pretty text-forest-ink">{tile.hint}</span> : null}
              {tile.count !== null ? (
                <span className="mt-0.5 block text-[13px] text-forest-ink" data-testid={`cockpit-tile-${tile.key}-items`}>
                  {t('cockpit.tile.items', { count: tile.count })}
                </span>
              ) : null}
            </Link>
          </li>
        ))}
      </ul>
    </section>
  )
}
