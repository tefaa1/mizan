import type { ComponentProps } from 'react'
import { t } from '@/i18n'
import { type MinorAmount, type MoneySign, moneyParts, moneySpeech } from '@/lib/money'
import { cn } from '@/lib/utils'

export type MoneyProps = {
  /** Integer minor units, as the API sends them (`amountMinor`). */
  minor: MinorAmount
  /** ISO 4217 code (`currency`). */
  currency: string
  /** "auto" (default): minus for negatives. "always": also "+" for positives (deltas). "never": absolute value. */
  sign?: MoneySign
  /** Show the currency code (muted, before the amount). Default true; tables with a currency column turn it off. */
  showCurrency?: boolean
  /**
   * "plain" (default): ink. "money": money green for amounts worth emphasising (recovered, banked).
   * "auto": green when positive. Negative amounts are never coloured: the minus sign carries the meaning.
   */
  emphasis?: 'plain' | 'money' | 'auto'
  /** Strong weight for totals. */
  strong?: boolean
} & Omit<ComponentProps<'span'>, 'children'>

/**
 * An amount of money: exact (minor units, never a float), with the currency's own decimals, tabular figures, a real
 * minus sign for negatives, and screen-reader text that names the currency ("minus 1,250.00 Egyptian pounds").
 * `data-minor` and `data-currency` carry the exact value for tests and the Playwright tours.
 */
export function Money({ minor, currency, sign = 'auto', showCurrency = true, emphasis = 'plain', strong, className, ...props }: MoneyProps) {
  let parts: ReturnType<typeof moneyParts>
  try {
    parts = moneyParts(minor, currency, sign)
  } catch {
    // Not an integer of minor units: show what came, never a guessed amount.
    return (
      <span data-minor={String(minor)} data-currency={currency} className={cn('tabular-nums', className)} {...props}>
        {String(minor)}
      </span>
    )
  }
  const green = emphasis === 'money' || (emphasis === 'auto' && !parts.negative && !parts.zero)
  return (
    <span
      data-negative={parts.negative || undefined}
      data-minor={String(minor)}
      data-currency={currency}
      className={cn('inline-block whitespace-nowrap tabular-nums', strong && 'font-semibold', green && 'text-money', className)}
      {...props}
    >
      <span aria-hidden className="inline-flex items-baseline gap-1">
        {showCurrency ? <span className={cn('text-[0.85em] font-normal', green ? 'text-money/80' : 'text-ink-3')}>{parts.currency}</span> : null}
        <span>
          {parts.sign}
          {parts.digits}
        </span>
      </span>
      <span className="sr-only">{moneySpeech(minor, currency, t('kit.money.minus'))}</span>
    </span>
  )
}

export type MoneyCellProps = MoneyProps

/** Money in a table cell: right-aligned (end-aligned), tabular, currency code muted. */
export function MoneyCell({ className, ...props }: MoneyCellProps) {
  return <Money className={cn('block w-full text-end', className)} {...props} />
}
