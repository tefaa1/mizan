import type { CockpitTile } from '@/features/reports/api-types'
import { reportHref } from '@/features/reports/links'
import { type MessageKey, t } from '@/i18n'
import { humanize } from '@/lib/format'

/**
 * The cockpit's tiles (screen 2). The API computes every figure (the tour compares the tiles with the report API);
 * this file only names, orders and links the keys it knows. Unknown keys render after the known ones with the API's
 * label, so a new tile shows up without a release.
 */

type TileSpec = {
  label: MessageKey
  hint: MessageKey
  /** Where the tile leads (the screen that explains the figure). */
  to: string
  /** The figure the tile leads with when the API sends both. */
  lead: 'amount' | 'count'
  /** Money green when the amount is the point (banked, recovered). */
  emphasis?: 'money'
  /** A non-zero figure needs attention (caution tone and icon). */
  attention?: boolean
}

export const TILE_SPECS: Readonly<Record<string, TileSpec>> = {
  'cash-at-banks': { label: 'cockpit.tile.cashAtBanks', hint: 'cockpit.tile.cashAtBanksHint', to: '/app/money-accounts', lead: 'amount', emphasis: 'money' },
  'cash-at-couriers': { label: 'cockpit.tile.cashAtCouriers', hint: 'cockpit.tile.cashAtCouriersHint', to: reportHref('aging'), lead: 'amount' },
  'in-transit': { label: 'cockpit.tile.cashInTransit', hint: 'cockpit.tile.cashInTransitHint', to: '/app/reconciliation', lead: 'amount' },
  'unexplained-cod-gap': {
    label: 'cockpit.tile.unexplainedGap',
    hint: 'cockpit.tile.unexplainedGapHint',
    to: reportHref('waterfall'),
    lead: 'amount',
    attention: true,
  },
  'claims-expiring': { label: 'cockpit.tile.claimsExpiring', hint: 'cockpit.tile.claimsExpiringHint', to: '/app/exceptions', lead: 'count', attention: true },
  'pending-approvals': { label: 'cockpit.tile.pendingApprovals', hint: 'cockpit.tile.pendingApprovalsHint', to: '/app/approvals', lead: 'count', attention: true },
  'recovered-this-month': { label: 'cockpit.tile.recovered', hint: 'cockpit.tile.recoveredHint', to: '/app/exceptions', lead: 'amount', emphasis: 'money' },
}

export const TILE_ORDER = Object.keys(TILE_SPECS)

export type TileView = {
  key: string
  label: string
  /** The API's own hint wins over ours. */
  hint: string | null
  to: string | null
  amountMinor: number | null
  count: number | null
  currency: string
  lead: 'amount' | 'count'
  emphasis: 'money' | undefined
  attention: boolean
}

function isFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

/** API tiles -> what the screen shows, known keys first in their fixed order. */
export function toTileViews(tiles: readonly CockpitTile[], currency: string): TileView[] {
  const rank = (key: string) => {
    const index = TILE_ORDER.indexOf(key)
    return index === -1 ? TILE_ORDER.length : index
  }
  return tiles
    .map((tile, position) => ({ tile, position }))
    .toSorted((a, b) => rank(a.tile.key) - rank(b.tile.key) || a.position - b.position)
    .map(({ tile }) => {
      const spec = TILE_SPECS[tile.key]
      const amountMinor = isFiniteNumber(tile.amountMinor) ? tile.amountMinor : null
      const count = isFiniteNumber(tile.count) ? tile.count : null
      const lead = spec?.lead ?? (amountMinor === null && count !== null ? 'count' : 'amount')
      return {
        key: tile.key,
        label: spec ? t(spec.label) : tile.label || humanize(tile.key),
        hint: tile.hint ?? (spec ? t(spec.hint) : null),
        to: spec?.to ?? null,
        amountMinor,
        count,
        currency: tile.currency || currency,
        lead: lead === 'amount' && amountMinor === null && count !== null ? 'count' : lead,
        emphasis: spec?.emphasis,
        attention: Boolean(spec?.attention) && ((amountMinor ?? 0) !== 0 || (count ?? 0) !== 0),
      }
    })
}
