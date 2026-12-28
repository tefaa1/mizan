import { useQuery } from '@tanstack/react-query'
import { ChevronRight, TriangleAlert } from 'lucide-react'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { BusinessDate, EmptyState, Money, Num, PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { CASH_KEYS, CashBand } from '@/features/cockpit/CashBand'
import { type TileView, toTileViews } from '@/features/cockpit/tiles'
import { cockpitQuery } from '@/features/reports/api'
import { WaterfallPanel } from '@/features/reports/WaterfallPanel'
import { useSession } from '@/features/auth/session'
import { GroupCashTile } from '@/features/treasury/GroupCashTile'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

function TileFigure({ tile }: { tile: TileView }) {
  const amount =
    tile.amountMinor !== null ? (
      <Money minor={tile.amountMinor} currency={tile.currency} emphasis={tile.emphasis ?? 'plain'} data-testid={`cockpit-tile-${tile.key}-amount`} />
    ) : null
  const count = tile.count !== null ? <Num value={tile.count} data-testid={`cockpit-tile-${tile.key}-count`} /> : null
  if (tile.lead === 'count') {
    return (
      <>
        <span className="block text-2xl leading-tight font-semibold">{count ?? '—'}</span>
        {amount ? <span className="block text-[13px] text-ink-2">{amount}</span> : null}
      </>
    )
  }
  return (
    <>
      <span className="block text-xl leading-tight font-semibold sm:text-2xl">{amount ?? t('cockpit.tile.unavailable')}</span>
      {count !== null ? <span className="block text-[13px] text-ink-3">{t('cockpit.tile.items', { count: tile.count ?? 0 })}</span> : null}
    </>
  )
}

/** One figure of the cockpit; the whole tile links to the screen that explains it. */
function Tile({ tile }: { tile: TileView }) {
  const content: ReactNode = (
    <>
      <span className="flex items-start justify-between gap-2">
        <span className="text-sm font-medium text-ink-2">{tile.label}</span>
        {tile.attention ? (
          <span className="shrink-0 text-caution">
            <TriangleAlert aria-hidden className="size-4.5" />
            <span className="sr-only">{t('cockpit.tile.attention')}</span>
          </span>
        ) : null}
      </span>
      <span className="block space-y-0.5">
        <TileFigure tile={tile} />
      </span>
      {tile.hint ? <span className="block text-xs text-pretty text-ink-3">{tile.hint}</span> : null}
      {tile.to ? (
        <span className="mt-auto inline-flex items-center gap-0.5 text-xs text-ink-2 group-hover:text-ink">
          {t('cockpit.tile.open')}
          <ChevronRight aria-hidden className="size-3.5 rtl:rotate-180" />
        </span>
      ) : null}
    </>
  )
  const className = cn(
    'panel group flex min-h-36 flex-col gap-2 p-5 text-start transition-colors',
    tile.attention && 'border-caution-line bg-caution-subtle',
    tile.to && 'outline-none hover:border-line-strong focus-visible:ring-2 focus-visible:ring-ring/40',
  )
  return (
    <li className="flex">
      {tile.to ? (
        <Link to={tile.to} data-testid={`cockpit-tile-${tile.key}`} data-attention={tile.attention || undefined} className={cn(className, 'w-full')}>
          {content}
        </Link>
      ) : (
        <div data-testid={`cockpit-tile-${tile.key}`} data-attention={tile.attention || undefined} className={cn(className, 'w-full')}>
          {content}
        </div>
      )}
    </li>
  )
}

/**
 * Screen 2, the cockpit (PRODUCT 10.4): cash at banks, at couriers and in transit, the unexplained COD gap, claims
 * expiring, approvals waiting and what was recovered this month, then the COD waterfall to date with drill-down to
 * orders. Every figure is the API's (`GET /api/cockpit`, `GET /api/reports/waterfall`). Responsive: one column on a
 * phone, so the owner can read it there.
 */
export function CockpitPage() {
  const query = useQuery(cockpitQuery)
  const { can } = useSession()
  const cockpit = query.data
  const tiles = cockpit ? toTileViews(cockpit.tiles, cockpit.currency) : []

  const cash = tiles.filter((tile) => (CASH_KEYS as readonly string[]).includes(tile.key))
  const work = tiles.filter((tile) => !cash.includes(tile))

  let body: ReactNode
  if (query.isPending) {
    body = (
      <div className="space-y-4" aria-hidden>
        <Skeleton className="h-60 w-full rounded-3xl bg-hover" />
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
          {Array.from({ length: 4 }, (_, index) => (
            <Skeleton key={index} className="h-36 w-full rounded-2xl bg-hover" />
          ))}
        </div>
      </div>
    )
  } else if (query.isError || !cockpit) {
    body = <ProblemAlert error={query.error} title={t('cockpit.loadError')} onRetry={() => void query.refetch()} />
  } else if (tiles.length === 0) {
    body = <EmptyState title={t('cockpit.empty')} description={t('cockpit.emptyDetail')} />
  } else {
    body = (
      <div className="space-y-4" data-testid="cockpit-tiles" role="group" aria-label={t('cockpit.tilesLabel')}>
        {cash.length > 0 ? <CashBand tiles={cash} /> : null}
        {work.length > 0 ? (
          <ul className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
            {work.map((tile) => (
              <Tile key={tile.key} tile={tile} />
            ))}
          </ul>
        ) : null}
      </div>
    )
  }

  return (
    <div className="space-y-6" data-testid="cockpit-page">
      <PageHeader
        title={t('cockpit.home.title')}
        description={t('cockpit.home.summary')}
        meta={
          cockpit ? (
            <span className="text-[13px] text-ink-3" data-testid="cockpit-as-of">
              {t('cockpit.asOf')} <BusinessDate value={cockpit.asOfDate} />
            </span>
          ) : null
        }
        className="mb-3"
      />
      {body}
      {can('treasury:read') ? <GroupCashTile /> : null}
      <WaterfallPanel period={null} testId="cockpit-waterfall" flat className="panel p-5 sm:p-6" />
    </div>
  )
}
