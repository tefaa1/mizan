import type { WaterfallStep } from '@/components/kit'
import type { ShipmentDrillFilter, WaterfallBand, WaterfallReport } from '@/features/reports/api-types'
import { type MessageKey, t } from '@/i18n'
import { monthLabel, periodRange, rangeLabel } from '@/features/reports/period'
import { formatLocalDate, humanize, isLocalDate } from '@/lib/format'

/**
 * Waterfall report -> the kit's Waterfall. The API decides the bands and their order (they sum to the total, a tested
 * invariant); the screen only names and colours the keys it knows and never computes an amount. Unknown keys keep the
 * API's label, so a new band shows up without a release.
 */

type Tone = 'neutral' | 'money' | 'negative'

type BandSpec = {
  label: MessageKey
  tone: Tone
  /** Shipments behind the band (GET /api/shipments filters); null: the band is not made of shipments (fees). */
  drill: ShipmentDrillFilter | null
}

const BANDS: Readonly<Record<string, BandSpec>> = {
  fees: { label: 'reports.band.fees', tone: 'neutral', drill: null },
  'refusal-fees': { label: 'reports.band.refusalFees', tone: 'neutral', drill: null },
  'in-transit': { label: 'reports.band.inTransit', tone: 'neutral', drill: { moneyState: 'REMITTED' } },
  remitted: { label: 'reports.band.inTransit', tone: 'neutral', drill: { moneyState: 'REMITTED' } },
  banked: { label: 'reports.band.banked', tone: 'money', drill: { moneyState: 'BANKED' } },
  'at-courier': { label: 'reports.band.atCourier', tone: 'neutral', drill: { moneyState: 'DELIVERED' } },
  exchanges: { label: 'reports.band.exchanges', tone: 'neutral', drill: { kind: 'EXCHANGE' } },
  'return-pickups': { label: 'reports.band.returnPickups', tone: 'neutral', drill: { kind: 'RETURN_PICKUP' } },
  'cash-collections': { label: 'reports.band.cashCollections', tone: 'neutral', drill: { kind: 'CASH_COLLECTION' } },
  claimed: { label: 'reports.band.claimed', tone: 'neutral', drill: { moneyState: 'CLAIMED' } },
  recovered: { label: 'reports.band.recovered', tone: 'money', drill: { moneyState: 'RECOVERED' } },
  'written-off': { label: 'reports.band.writtenOff', tone: 'negative', drill: { moneyState: 'WRITTEN_OFF' } },
  expired: { label: 'reports.band.expired', tone: 'negative', drill: { moneyState: 'EXPIRED' } },
  unexplained: { label: 'reports.band.unexplained', tone: 'negative', drill: { moneyState: 'OVERDUE' } },
}

export const TOTAL_BAR_KEY = 'total'

export function bandLabel(band: Pick<WaterfallBand, 'key' | 'label'>): string {
  const spec = BANDS[band.key]
  if (band.label && !spec) return band.label
  return spec ? t(spec.label) : humanize(band.key)
}

/** The shipment filter behind a band: the screen's default for the band key (the API sends no filter). */
export function bandDrillFilter(band: WaterfallBand): ShipmentDrillFilter | null {
  return BANDS[band.key]?.drill ?? null
}

/**
 * Band keys as bar keys: kept as they are (the tours find `[data-bar="exchanges"]`); a repeated key gets a suffix so
 * React keys stay unique.
 */
function uniqueKeys(bands: readonly WaterfallBand[]): string[] {
  const seen = new Map<string, number>()
  return bands.map((band) => {
    const key = band.key === TOTAL_BAR_KEY ? `${TOTAL_BAR_KEY}-band` : band.key
    const count = seen.get(key) ?? 0
    seen.set(key, count + 1)
    return count === 0 ? key : `${key}-${count + 1}`
  })
}

export type WaterfallFigure = {
  currency: string
  total: { key: string; label: string; amountMinor: number }
  steps: WaterfallStep[]
  /** Bands with their bar key and drill-down filter, in API order. */
  bands: { key: string; band: WaterfallBand; label: string; drill: ShipmentDrillFilter | null }[]
  empty: boolean
}

export function toWaterfallFigure(report: WaterfallReport): WaterfallFigure {
  const keys = uniqueKeys(report.bands)
  const bands = report.bands.map((band, index) => ({ key: keys[index], band, label: bandLabel(band), drill: bandDrillFilter(band) }))
  return {
    currency: report.currency,
    total: { key: TOTAL_BAR_KEY, label: report.totalLabel || t('reports.waterfall.total'), amountMinor: report.totalMinor },
    steps: bands.map(({ key, band, label }) => ({
      kind: 'band' as const,
      key,
      label,
      amountMinor: band.amountMinor,
      tone: BANDS[band.key]?.tone ?? 'neutral',
    })),
    bands,
    empty: report.totalMinor === 0 && report.bands.every((band) => band.amountMinor === 0),
  }
}

/** Caption of the figure, from what the API says the waterfall covers. */
export function waterfallTitle(report: WaterfallReport): string {
  if (report.period && periodRange(report.period)) return t('reports.waterfall.titlePeriod', { period: monthLabel(report.period) })
  if (report.period) return t('reports.waterfall.titlePeriod', { period: report.period })
  if (isLocalDate(report.from) && isLocalDate(report.to)) return t('reports.waterfall.titleRange', { range: rangeLabel(report.from, report.to) })
  if (isLocalDate(report.to)) return t('reports.waterfall.titleToDate', { date: formatLocalDate(report.to) })
  return t('reports.waterfall.titleToDateOpen')
}
