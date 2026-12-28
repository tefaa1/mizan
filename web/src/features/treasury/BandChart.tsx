import { t } from '@/i18n'
import type { ForecastWeek } from './api-types'

/**
 * Closing balance band of the 13 weeks: P10-P90 area and the P50 line (figures in the table next to it, design.md:
 * every chart has its figures in text).
 */
export function BandChart({ weeks }: { weeks: ForecastWeek[] }) {
  const width = 640
  const height = 180
  const pad = 8
  const values = weeks.flatMap((w) => [w.closing.p10Minor, w.closing.p90Minor, 0])
  const min = Math.min(...values)
  const max = Math.max(...values)
  const span = max - min || 1
  const x = (i: number) => pad + (i * (width - 2 * pad)) / Math.max(1, weeks.length - 1)
  const y = (v: number) => pad + ((max - v) * (height - 2 * pad)) / span
  const upper = weeks.map((w, i) => `${x(i)},${y(w.closing.p90Minor)}`)
  const lower = weeks.map((w, i) => `${x(i)},${y(w.closing.p10Minor)}`).reverse()
  const median = weeks.map((w, i) => `${x(i)},${y(w.closing.p50Minor)}`).join(' ')
  return (
    <svg data-testid="treasury-forecast-chart" role="img" aria-label={t('treasury.forecast.chart')} viewBox={`0 0 ${width} ${height}`} className="h-44 w-full">
      <line x1={pad} x2={width - pad} y1={y(0)} y2={y(0)} className="stroke-line" strokeDasharray="4 4" />
      <polygon points={[...upper, ...lower].join(' ')} className="fill-money/15" />
      <polyline points={median} fill="none" className="stroke-money" strokeWidth={2} />
    </svg>
  )
}
