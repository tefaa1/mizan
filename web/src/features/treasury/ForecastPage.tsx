import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { Drawer, EmptyState, Money, PageHeader, ProblemAlert } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { t, tOr } from '@/i18n'
import { isProblemError } from '@/lib/api'
import { currencyDigits } from '@/lib/money'
import { forecastQuery, outflowCategories, providerP50, providersOf, scenarioQuery, shortDate } from './api'
import type { Forecast, ForecastItem, ForecastWeek } from './api-types'
import { BandChart } from './BandChart'
import { TreasuryTabs } from './TreasuryTabs'

const cell = 'px-2 py-1.5 text-end tabular-nums whitespace-nowrap'

function category(code: string) {
  return tOr(`treasury.category.${code}`, code)
}

function Amount({ minor, currency, testId }: { minor: number; currency: string; testId?: string }) {
  return <Money data-testid={testId} minor={minor} currency={currency} showCurrency={false} />
}

/** The figures table: 13 weekly columns, bands, outflows by category, inflows by provider. */
function FiguresTable({ data, onWeek }: { data: Forecast; onWeek: (week: number) => void }) {
  const weeks = data.weeks
  const currency = data.currency
  const providers = providersOf(weeks)
  const categories = outflowCategories(weeks)
  const row = (label: string, value: (w: ForecastWeek) => number, testId?: (w: ForecastWeek) => string) => (
    <tr key={label} className="border-t border-line">
      <th scope="row" className="px-2 py-1.5 text-start font-normal whitespace-nowrap text-ink-2">
        {label}
      </th>
      {weeks.map((w) => (
        <td key={w.week} className={cell}>
          <Amount minor={value(w)} currency={currency} testId={testId?.(w)} />
        </td>
      ))}
    </tr>
  )
  return (
    <div className="panel overflow-x-auto">
      <table data-testid="treasury-figures" className="w-full text-[12px]">
        <thead>
          <tr>
            <th className="px-2 py-1.5 text-start text-xs font-medium text-ink-3">{t('treasury.forecast.row.week')}</th>
            {weeks.map((w) => (
              <th key={w.week} className="px-2 py-1.5 text-end text-xs font-medium">
                <button type="button" data-testid={`treasury-week-${w.week}`} onClick={() => onWeek(w.week)} className="underline-offset-2 hover:underline">
                  {`W${w.week}`}
                  <span className="block font-normal text-ink-3">{shortDate(w.start).replace(/ \d{4}$/, '')}</span>
                </button>
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {row(t('treasury.forecast.row.inflowP10'), (w) => w.inflows.p10Minor)}
          {row(t('treasury.forecast.row.inflowP50'), (w) => w.inflows.p50Minor, (w) => `treasury-week-${w.week}-inflow-p50`)}
          {row(t('treasury.forecast.row.inflowP90'), (w) => w.inflows.p90Minor)}
          {row(t('treasury.forecast.row.outflows'), (w) => -w.outflows.totalMinor)}
          {row(t('treasury.forecast.row.netP50'), (w) => w.net.p50Minor)}
          {row(t('treasury.forecast.row.closingP10'), (w) => w.closing.p10Minor)}
          {row(t('treasury.forecast.row.closingP50'), (w) => w.closing.p50Minor)}
          {row(t('treasury.forecast.row.closingP90'), (w) => w.closing.p90Minor)}
          <tr className="border-t border-line">
            <th scope="row" colSpan={weeks.length + 1} className="px-2 pt-3 pb-1 text-start text-xs font-medium text-ink-3">
              {t('treasury.forecast.byCategory')}
            </th>
          </tr>
          {categories.map((c) => (
            <tr key={c} className="border-t border-line">
              <th scope="row" className="px-2 py-1.5 text-start font-normal text-ink-2">
                {category(c)}
              </th>
              {weeks.map((w) => {
                const found = w.outflows.byCategory.find((x) => x.category === c)
                return (
                  <td key={w.week} className={cell}>
                    {found ? <Amount minor={-found.amountMinor} currency={currency} testId={`treasury-outflow-${c}-week-${w.week}`} /> : <span className="text-ink-4">{'—'}</span>}
                  </td>
                )
              })}
            </tr>
          ))}
          <tr className="border-t border-line">
            <th scope="row" colSpan={weeks.length + 1} className="px-2 pt-3 pb-1 text-start text-xs font-medium text-ink-3">
              {t('treasury.forecast.byProvider')}
            </th>
          </tr>
          {providers.map((p) => row(p.code, (w) => providerP50(w, p.id), (w) => `treasury-provider-${p.code}-week-${w.week}`))}
        </tbody>
      </table>
    </div>
  )
}

function ItemRows({ items, currency }: { items: ForecastItem[]; currency: string }) {
  return (
    <table className="w-full text-[13px]">
      <thead className="text-xs text-ink-3">
        <tr>
          <th className="py-1 text-start font-medium">{t('treasury.forecast.item.key')}</th>
          <th className="py-1 text-end font-medium">{t('treasury.forecast.item.amount')}</th>
          <th className="py-1 text-end font-medium">{t('treasury.forecast.item.dates')}</th>
        </tr>
      </thead>
      <tbody>
        {items.map((item) => (
          <tr key={`${item.source}:${item.key}`} data-testid={`treasury-item-${item.key}`} className="border-t border-line">
            <td className="py-1">
              <span className="font-mono text-xs">{item.key}</span>
              <span className="block text-xs text-ink-3">{item.providerCode ?? category(item.category)}</span>
            </td>
            <td className="py-1 text-end">
              <Money minor={item.amountMinor} currency={currency} showCurrency={false} />
            </td>
            <td className="py-1 text-end text-xs text-ink-2">{item.overdue ? '—' : `${shortDate(item.p10Date)} / ${shortDate(item.p50Date)} / ${shortDate(item.p90Date)}`}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

function WeekDrawer({ data, week, onClose }: { data: Forecast; week: number | null; onClose: () => void }) {
  const span = data.weeks.find((w) => w.week === week)
  const items = data.items.filter((i) => !i.overdue && i.p50Week === week)
  const overdue = week === 1 ? data.items.filter((i) => i.overdue) : []
  return (
    <Drawer
      open={week !== null}
      onOpenChange={(open) => (open ? undefined : onClose())}
      eyebrow={t('treasury.forecast.title')}
      title={span ? t('treasury.forecast.weekTitle', { week: span.week, start: shortDate(span.start), end: shortDate(span.end) }) : ''}
      data-testid="treasury-week-drawer"
    >
      <div className="space-y-4 p-4">
        <section>
          <h3 className="eyebrow mb-1">{t('treasury.forecast.weekItems')}</h3>
          {items.length === 0 ? <p className="text-[13px] text-ink-3">{t('treasury.forecast.noItems')}</p> : <ItemRows items={items} currency={data.currency} />}
        </section>
        {overdue.length > 0 ? (
          <section data-testid="treasury-overdue-group">
            <h3 className="eyebrow mb-1">{t('treasury.forecast.overdueGroup')}</h3>
            <ItemRows items={overdue} currency={data.currency} />
          </section>
        ) : null}
      </div>
    </Drawer>
  )
}

function ScenarioPanel({ data, runId }: { data: Forecast; runId: string | null }) {
  const providers = providersOf(data.weeks)
  const [provider, setProvider] = useState<string>(providers[0]?.id ?? '')
  const [days, setDays] = useState(5)
  const [asked, setAsked] = useState<{ provider: string; days: number } | null>(null)
  const query = useQuery({ ...scenarioQuery(runId, asked?.provider ?? '', asked?.days ?? 0), enabled: asked !== null })
  const scenario = query.data?.scenario ?? null
  return (
    <section className="panel space-y-3 p-4" aria-label={t('treasury.scenario.title')}>
      <h2 className="text-[15px] font-semibold">{t('treasury.scenario.title')}</h2>
      <div className="flex flex-wrap items-end gap-3 text-[13px]">
        <label className="flex flex-col gap-1">
          <span className="text-xs text-ink-3">{t('treasury.scenario.provider')}</span>
          <select data-testid="treasury-scenario-provider" value={provider} onChange={(e) => setProvider(e.target.value)} className="h-8 rounded-md border border-line bg-surface px-2">
            {providers.map((p) => (
              <option key={p.id} value={p.id}>
                {p.code}
              </option>
            ))}
          </select>
        </label>
        <label className="flex flex-col gap-1">
          <span className="text-xs text-ink-3">{t('treasury.scenario.days')}</span>
          <input
            data-testid="treasury-scenario-days"
            type="number"
            min={1}
            max={20}
            value={days}
            onChange={(e) => setDays(Math.max(1, Math.min(20, Number(e.target.value) || 1)))}
            className="h-8 w-20 rounded-md border border-line bg-surface px-2"
          />
        </label>
        <button
          type="button"
          data-testid="treasury-scenario-compare"
          disabled={!provider}
          onClick={() => setAsked({ provider, days })}
          className="h-8 rounded-md bg-ink px-3 font-medium text-surface disabled:opacity-50"
        >
          {t('treasury.scenario.compare')}
        </button>
        <p className="text-xs text-ink-3">{t('treasury.scenario.hint')}</p>
      </div>
      {query.isError ? <ProblemAlert error={query.error} /> : null}
      {query.isFetching && !scenario ? <Skeleton className="h-16 w-full" /> : null}
      {scenario ? (
        <div className="overflow-x-auto">
          <p className="mb-2 text-[13px] text-ink-2">{t('treasury.scenario.result', { provider: scenario.providerCode, days: scenario.delayBusinessDays, date: shortDate(scenario.asOf) })}</p>
          <table data-testid="treasury-scenario-table" className="w-full text-[12px]">
            <thead>
              <tr>
                <th className="px-2 py-1 text-start text-xs font-medium text-ink-3">{t('treasury.forecast.row.week')}</th>
                {scenario.base.weeks.map((w) => (
                  <th key={w.week} className="px-2 py-1 text-end text-xs font-medium">{`W${w.week}`}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {(['base', 'varied'] as const).map((side) => (
                <tr key={side} className="border-t border-line">
                  <th scope="row" className="px-2 py-1 text-start font-normal text-ink-2">
                    {t(side === 'base' ? 'treasury.scenario.base' : 'treasury.scenario.varied')}
                  </th>
                  {scenario[side].weeks.map((w) => (
                    <td key={w.week} className={cell}>
                      <Amount minor={providerP50(w, scenario.providerPartyId)} currency={data.currency} testId={`treasury-scenario-week-${w.week}-${side}`} />
                    </td>
                  ))}
                </tr>
              ))}
              <tr className="border-t border-line">
                <th scope="row" className="px-2 py-1 text-start font-normal text-ink-2">
                  {t('treasury.scenario.difference')}
                </th>
                {scenario.varied.weeks.map((w, i) => (
                  <td key={w.week} className={cell}>
                    <Amount
                      minor={providerP50(w, scenario.providerPartyId) - providerP50(scenario.base.weeks[i], scenario.providerPartyId)}
                      currency={data.currency}
                      testId={`treasury-scenario-week-${w.week}-difference`}
                    />
                  </td>
                ))}
              </tr>
            </tbody>
          </table>
        </div>
      ) : null}
    </section>
  )
}

/** Screen 37, Forecast (r2c 8.2): the latest snapshot or a chosen run, its week drawer and the scenario panel. */
export function ForecastPage() {
  const { runId = null } = useParams()
  const navigate = useNavigate()
  const query = useQuery(forecastQuery(runId))
  const [week, setWeek] = useState<number | null>(null)
  const data = query.data
  const notFound = query.isError && isProblemError(query.error) && query.error.status === 404
  return (
    <div>
      <PageHeader
        eyebrow={t('treasury.eyebrow')}
        title={t('treasury.forecast.title')}
        description={t('treasury.forecast.summary')}
        meta={
          data ? (
            <>
              <span data-testid="treasury-currency">{data.currency}</span>
              <span data-testid="treasury-run-as-of">{t('treasury.forecast.asOf', { date: shortDate(data.asOf), kind: t(data.kind === 'BACKTEST' ? 'treasury.kind.BACKTEST' : 'treasury.kind.SNAPSHOT') })}</span>
            </>
          ) : null
        }
        actions={
          data ? (
            <label className="flex items-center gap-2 text-[13px]">
              <span className="text-ink-3">{t('treasury.forecast.run')}</span>
              <select
                data-testid="treasury-run-picker"
                value={data.runId}
                onChange={(e) => void navigate(`/app/treasury/forecast/${e.target.value}`)}
                className="h-8 rounded-md border border-line bg-surface px-2"
              >
                {data.runs.map((r) => (
                  <option key={r.id} value={r.id}>
                    {t('treasury.forecast.runOption', { kind: t(r.kind === 'BACKTEST' ? 'treasury.kind.BACKTEST' : 'treasury.kind.SNAPSHOT'), date: shortDate(r.asOf) })}
                  </option>
                ))}
              </select>
            </label>
          ) : null
        }
      />
      <TreasuryTabs />
      {query.isPending ? (
        <Skeleton className="h-64 w-full" />
      ) : notFound ? (
        <EmptyState title={t('treasury.forecast.none')} description={t('treasury.forecast.noneHint')} />
      ) : query.isError ? (
        <ProblemAlert error={query.error} onRetry={() => void query.refetch()} />
      ) : data ? (
        <div className="space-y-4">
          <div className="panel p-5 sm:p-6">
            <BandChart weeks={data.weeks} digits={currencyDigits(data.currency)} />
            {data.run.inputs.overdue && data.run.inputs.overdue.count > 0 ? (
              <p data-testid="treasury-overdue" className="mt-2 text-xs text-caution">
                {t('treasury.forecast.overdue', { count: data.run.inputs.overdue.count })} · <Money minor={data.run.inputs.overdue.amountMinor} currency={data.currency} />
              </p>
            ) : null}
            {data.run.itemsTruncated ? <p className="mt-1 text-xs text-ink-3">{t('treasury.forecast.truncated')}</p> : null}
          </div>
          <FiguresTable data={data} onWeek={setWeek} />
          <ScenarioPanel data={data} runId={runId} />
          <WeekDrawer data={data} week={week} onClose={() => setWeek(null)} />
        </div>
      ) : null}
    </div>
  )
}
