import { t } from '@/i18n'
import type { ForecastWeek } from './api-types'

const compact = new Intl.NumberFormat('en-GB', { notation: 'compact', maximumFractionDigits: 1 })
const dayMonth = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', timeZone: 'UTC' })

/** Round axis values around the data (always including zero): about four steps of 1, 2, 2.5 or 5 times a power of ten. */
export function axisTicks(min: number, max: number): number[] {
  const low = Math.min(0, min)
  const high = Math.max(0, max)
  const rough = (high - low || 1) / 4
  const power = 10 ** Math.floor(Math.log10(rough))
  const step = ([1, 2, 2.5, 5, 10].find((factor) => factor * power >= rough) ?? 10) * power
  const ticks: number[] = []
  for (let i = Math.floor(low / step); i <= Math.ceil(high / step); i += 1) ticks.push(i * step || 0)
  return ticks
}

/**
 * Closing balance band of the 13 weeks: P10-P90 area and the P50 line over a labelled scale. The exact figures are in
 * the table next to it (design.md: every chart has its figures in text).
 */
export function BandChart({ weeks, digits = 2 }: { weeks: ForecastWeek[]; digits?: number }) {
  const unit = 10 ** digits
  const values = weeks.flatMap((week) => [week.closing.p10Minor, week.closing.p50Minor, week.closing.p90Minor])
  const ticks = axisTicks(Math.min(...values, 0) / unit, Math.max(...values, 0) / unit)
  const bottom = ticks[0]
  const top = ticks[ticks.length - 1]
  const x = (index: number) => ((index + 0.5) * 100) / Math.max(1, weeks.length)
  const y = (value: number) => ((top - value) * 100) / (top - bottom || 1)
  const points = (pick: (week: ForecastWeek) => number) => weeks.map((week, index) => `${x(index)},${y(pick(week) / unit)}`)
  const upper = points((week) => week.closing.p90Minor)
  const lower = points((week) => week.closing.p10Minor).reverse()
  const median = points((week) => week.closing.p50Minor)
  return (
    <figure>
      <figcaption className="mb-4 flex flex-wrap items-center gap-x-5 gap-y-1 text-[13px] text-ink-2">
        <span className="me-auto text-base font-semibold text-ink">{t('treasury.forecast.chartTitle')}</span>
        <span className="flex items-center gap-1.5">
          <span aria-hidden className="h-0.5 w-4 rounded bg-money" />
          {t('treasury.forecast.chartMedian')}
        </span>
        <span className="flex items-center gap-1.5">
          <span aria-hidden className="h-3 w-4 rounded-sm bg-money/20" />
          {t('treasury.forecast.chartBand')}
        </span>
      </figcaption>
      <div className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-3">
        <div aria-hidden className="relative h-64 w-12 text-end text-xs text-ink-3">
          {ticks.map((tick) => (
            <span key={tick} className="absolute end-0 -translate-y-1/2" style={{ top: `${y(tick)}%` }}>
              {compact.format(tick).replace('-', '−')}
            </span>
          ))}
        </div>
        <div className="relative h-64">
          <svg
            data-testid="treasury-forecast-chart"
            role="img"
            aria-label={t('treasury.forecast.chart')}
            viewBox="0 0 100 100"
            preserveAspectRatio="none"
            className="absolute inset-0 size-full overflow-visible"
          >
            {ticks.map((tick) => (
              <line key={tick} x1={0} x2={100} y1={y(tick)} y2={y(tick)} className={tick === 0 ? 'stroke-ink-3' : 'stroke-line'} vectorEffect="non-scaling-stroke" />
            ))}
            <polygon points={[...upper, ...lower].join(' ')} className="fill-money/20" />
            <polyline points={median.join(' ')} fill="none" className="stroke-money" strokeWidth={2.5} strokeLinejoin="round" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
          </svg>
          {weeks.map((week, index) => (
            <span
              key={week.week}
              aria-hidden
              className="absolute size-2.5 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-surface bg-money"
              style={{ left: `${x(index)}%`, top: `${y(week.closing.p50Minor / unit)}%` }}
            />
          ))}
        </div>
        <span />
        <ol aria-hidden className="mt-2 grid text-center text-xs text-ink-3" style={{ gridTemplateColumns: `repeat(${Math.max(1, weeks.length)}, minmax(0, 1fr))` }}>
          {weeks.map((week, index) => (
            <li key={week.week} className={index % 3 === 0 ? 'whitespace-nowrap' : 'whitespace-nowrap max-md:invisible'}>
              {dayMonth.format(new Date(`${week.start}T00:00:00Z`))}
            </li>
          ))}
        </ol>
      </div>
    </figure>
  )
}
