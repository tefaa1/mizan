import { TriangleAlert } from 'lucide-react'
import { type CSSProperties, useId } from 'react'
import { computeWaterfall, scaleValue, type WaterfallBar, type WaterfallStep } from '@/components/kit/waterfall-model'
import { usePrefersReducedMotion } from '@/hooks/use-reduced-motion'
import { t } from '@/i18n'
import { formatMoney, type MinorAmount } from '@/lib/money'
import { cn } from '@/lib/utils'

export type { WaterfallStep }

export type WaterfallProps = {
  /** Caption ("COD money, 1 to 2 December 2026"). */
  title: string
  currency: string
  total: { key?: string; label: string; amountMinor: MinorAmount }
  steps: readonly WaterfallStep[]
  /** Bars grow in on mount (default true); always off when the system asks for reduced motion. */
  animate?: boolean
  /** Height of the plot area in px (default 220). */
  height?: number
  className?: string
  'data-testid'?: string
}

/** Bar fills by tone. The negative tone is hatched as well as coloured, so it reads in greyscale and print too. */
const FILL: Record<Exclude<WaterfallBar['tone'], 'negative'>, string> = {
  total: 'var(--chart-2)',
  subtotal: 'var(--chart-3)',
  neutral: 'var(--chart-4)',
  money: 'var(--money)',
}

const HATCH: CSSProperties = {
  backgroundImage: 'repeating-linear-gradient(135deg, var(--negative) 0 2px, var(--negative-subtle) 2px 5px)',
  boxShadow: 'inset 0 0 0 1px var(--negative)',
}

const percent = (value: number) => `${(value * 100).toFixed(3)}%`

/**
 * The money waterfall: a total and the bands it breaks into (collected -> fees -> remitted -> banked -> unexplained).
 * Exact amounts (minor units, BigInt), bands checked against the total, the unexplained band hatched as well as
 * coloured, a screen-reader table of the figures, and no animation under prefers-reduced-motion.
 *
 * Drawn with HTML boxes on a percentage scale rather than a scaled SVG, so the figures keep their text size at any
 * width. Bars are aria-hidden; the table below carries the same numbers, and shows on screen when the chart is narrower
 * than 32rem, where the labels on the bars are hidden rather than truncated.
 */
export function Waterfall({ title, currency, total, steps, animate = true, height = 220, className, ...props }: WaterfallProps) {
  const captionId = useId()
  const reducedMotion = usePrefersReducedMotion()
  const animated = animate && !reducedMotion
  const model = computeWaterfall(total.label, total.amountMinor, steps, total.key)
  // Position from the top of the plot (0 = highest value, 1 = lowest).
  const fromTop = (value: bigint) => 1 - scaleValue(value, model.min, model.max)
  const zero = fromTop(0n)
  const amount = (value: bigint) => formatMoney(value < 0n ? -value : value, currency, { display: 'none' })

  return (
    <figure className={cn('panel @container space-y-3 p-4', className)} aria-labelledby={captionId} data-testid={props['data-testid']} data-balanced={model.balanced}>
      <figcaption id={captionId} className="flex flex-wrap items-baseline justify-between gap-2">
        <span className="text-base font-semibold text-ink">{title}</span>
        <span className="text-xs text-ink-3">{t('kit.waterfall.amountsIn', { currency: currency.toUpperCase() })}</span>
      </figcaption>
      {model.balanced ? null : (
        <p role="alert" className="flex items-start gap-2 rounded-md border border-caution-line bg-caution-subtle px-3 py-2 text-[13px] text-ink">
          <TriangleAlert aria-hidden className="mt-0.5 size-4 shrink-0 text-caution" />
          <span>
            <span className="font-semibold text-caution">{t('kit.waterfall.imbalanceTitle')}</span>{' '}
            {t('kit.waterfall.imbalanceDetail', {
              total: formatMoney(model.total, currency),
              bands: formatMoney(model.bandsTotal, currency),
              difference: formatMoney(model.difference, currency, { sign: 'always' }),
            })}
          </span>
        </p>
      )}
      <div
        aria-hidden
        data-animated={animated}
        className="grid pt-5"
        style={{ gridTemplateColumns: `repeat(${Math.max(1, model.bars.length)}, minmax(0, 1fr))` }}
      >
        {model.bars.map((bar, index) => {
          const top = fromTop(bar.high)
          const size = Math.max(fromTop(bar.low) - top, 0.004)
          const next = model.bars[index + 1]
          const hatched = bar.tone === 'negative'
          return (
            <div key={bar.key} className="min-w-0" data-bar={bar.key} data-kind={bar.kind}>
              <div className="relative" style={{ height }}>
                {model.min < 0n ? <div className="absolute inset-x-0 border-t border-line-strong" style={{ top: percent(zero) }} /> : null}
                {next ? (
                  <div
                    className="absolute border-t border-dashed border-ink-3"
                    style={{ top: percent(fromTop(bar.remainder)), left: '86%', right: '-14%' }}
                  />
                ) : null}
                <div
                  data-hatched={hatched || undefined}
                  className={cn('absolute inset-x-[14%] rounded-[4px]', animated && 'mizan-bar-grow')}
                  style={{
                    top: percent(top),
                    height: percent(size),
                    ...(hatched ? HATCH : { backgroundColor: FILL[bar.tone as keyof typeof FILL] }),
                    ...(animated ? { animationDelay: `${index * 70}ms` } : null),
                  }}
                />
                <span
                  className="absolute inset-x-0 truncate px-0.5 text-center text-xs leading-4 font-medium text-ink tabular-nums @max-lg:hidden"
                  style={{ top: `calc(${percent(top)} - 1.125rem)` }}
                >
                  {bar.kind === 'band' && bar.amount < 0n ? '+' : ''}
                  {amount(bar.amount)}
                </span>
              </div>
              <div
                className={cn(
                  'border-t border-line-strong px-0.5 pt-1.5 text-center text-xs leading-tight text-balance',
                  bar.kind === 'band' ? 'text-ink-2' : 'font-semibold text-ink',
                )}
              >
                {bar.label}
              </div>
            </div>
          )
        })}
      </div>
      {/* The figures: for screen readers always, and on screen too when the chart is too narrow for labels on the bars
          (a truncated amount would be a wrong amount). */}
      <table className="sr-only text-xs @max-lg:not-sr-only @max-lg:w-full">
        <caption className="sr-only">{title}</caption>
        <thead className="@max-lg:sr-only">
          <tr>
            <th scope="col">{t('kit.waterfall.step')}</th>
            <th scope="col">{t('kit.waterfall.amount')}</th>
          </tr>
        </thead>
        <tbody>
          {model.bars.map((bar) => (
            <tr key={bar.key} className="border-t border-line first:border-t-0">
              <th scope="row" className={cn('py-1 text-start', bar.kind === 'band' ? 'font-normal text-ink-2' : 'font-semibold text-ink')}>
                {bar.label}
              </th>
              <td className="py-1 text-end whitespace-nowrap tabular-nums">{formatMoney(bar.amount, currency)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </figure>
  )
}
