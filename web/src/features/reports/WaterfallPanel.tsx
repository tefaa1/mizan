import { useQuery } from '@tanstack/react-query'
import { ChartNoAxesColumn, ChevronRight } from 'lucide-react'
import { type ReactNode, useId, useState } from 'react'
import { EmptyState, ProblemAlert, Waterfall } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { useSession } from '@/features/auth/session'
import { type DrillQuery, waterfallQuery } from '@/features/reports/api'
import type { ShipmentDrillFilter, WaterfallReport } from '@/features/reports/api-types'
import { periodRange, testIdQualifier } from '@/features/reports/period'
import { ShipmentsDrillDown } from '@/features/reports/ShipmentsDrillDown'
import { toWaterfallFigure, waterfallTitle } from '@/features/reports/waterfall'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

type WaterfallPanelProps = {
  /** Period code ("2026-11"), or null for the API's to-date waterfall. */
  period: string | null
  /**
   * Test id of the section around the figure (`reports-waterfall`, `cockpit-waterfall`). The tours look for
   * `figure[data-balanced]` and `[data-bar="<band>"]` inside it; drill-down controls are `<testId>-drill-<band>`.
   */
  testId: string
  /** Controls next to the heading (the period picker on the Reports screen). */
  toolbar?: ReactNode
  /** The caller already draws the panel (cockpit): no second frame around the figure. */
  flat?: boolean
  className?: string
}

/** Shipment filter of a band, plus the period's pickup dates when a month is shown (to date: no date filter). */
function drillQueryOf(report: WaterfallReport, filter: ShipmentDrillFilter): DrillQuery {
  const range = report.period ? periodRange(report.period) : null
  return { ...filter, from: range?.from ?? null, to: range?.to ?? null }
}

/**
 * The COD waterfall of SPEC 5.8 with drill-down to orders, shared by the cockpit (to date) and the Reports screen
 * (any period). Amounts come from the API as they are: the bands are never recomputed here.
 */
export function WaterfallPanel({ period, testId, toolbar, flat = false, className }: WaterfallPanelProps) {
  const headingId = useId()
  const { can } = useSession()
  const query = useQuery(waterfallQuery(period))
  // The band whose shipments are listed; kept while the drawer closes so its content does not blank out.
  const [drill, setDrill] = useState<{ key: string; open: boolean } | null>(null)

  const report = query.data
  const figure = report ? toWaterfallFigure(report) : null
  const canDrill = can('commerce:read')
  const drillable = figure ? figure.bands.filter((band) => band.drill !== null) : []
  const opened = drill ? (drillable.find((band) => band.key === drill.key) ?? null) : null

  let body: ReactNode
  if (query.isPending) {
    body = <Skeleton className="h-64 w-full bg-subtle" aria-hidden />
  } else if (query.isError || !report || !figure) {
    body = <ProblemAlert error={query.error} title={t('reports.waterfall.loadError')} onRetry={() => void query.refetch()} />
  } else if (figure.empty) {
    body = <EmptyState icon={ChartNoAxesColumn} title={t('reports.waterfall.empty')} description={t('reports.waterfall.emptyDetail')} />
  } else {
    body = (
      <>
        <Waterfall title={waterfallTitle(report)} currency={figure.currency} total={figure.total} steps={figure.steps} className={flat ? 'border-0 p-0 shadow-none' : 'p-5 sm:p-6'} />
        {canDrill && drillable.length > 0 ? (
          <nav aria-label={t('reports.waterfall.drill.label')} className="space-y-1.5">
            <p className="text-xs text-ink-3">{t('reports.waterfall.drill.hint')}</p>
            <ul className="flex flex-wrap gap-1.5">
              {drillable.map((band) => (
                <li key={band.key}>
                  <button
                    type="button"
                    data-testid={`${testId}-drill-${testIdQualifier(band.key)}`}
                    onClick={() => setDrill({ key: band.key, open: true })}
                    className="inline-flex h-7 items-center gap-1 rounded-md border border-line bg-surface px-2 text-xs text-ink-2 outline-none hover:bg-hover hover:text-ink focus-visible:ring-2 focus-visible:ring-ring/40"
                  >
                    {t('reports.waterfall.drill.button', { band: band.label })}
                    <ChevronRight aria-hidden className="size-3.5 rtl:rotate-180" />
                  </button>
                </li>
              ))}
            </ul>
          </nav>
        ) : null}
      </>
    )
  }

  return (
    <section aria-labelledby={headingId} data-testid={testId} className={cn('space-y-3', className)}>
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="min-w-0 space-y-0.5">
          <h2 id={headingId} className="text-lg font-semibold tracking-tight text-ink">
            {t('reports.waterfall.heading')}
          </h2>
          <p className="max-w-2xl text-[13px] text-pretty text-ink-3">{t('reports.waterfall.summary')}</p>
        </div>
        {toolbar}
      </div>
      {body}
      {report && opened?.drill ? (
        <ShipmentsDrillDown
          open={drill?.open ?? false}
          onOpenChange={(open) => setDrill((current) => (current ? { ...current, open } : current))}
          bandLabel={opened.label}
          query={drillQueryOf(report, opened.drill)}
          testId={`${testId}-drawer`}
        />
      ) : null}
    </section>
  )
}
