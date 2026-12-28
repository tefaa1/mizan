import { useQuery } from '@tanstack/react-query'
import { PieChart } from 'lucide-react'
import { useMemo, useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { Drawer, EmptyState, Money, PageHeader, ProblemAlert, StatusChip, type StatusTone } from '@/components/kit'
import { Skeleton } from '@/components/ui/skeleton'
import { clockQuery } from '@/features/demo/api'
import { t } from '@/i18n'
import { marginsQuery, orderMarginQuery } from './api'
import {
  contributionBars,
  cubeRows,
  type CubeRow,
  DIMENSIONS,
  type Dimension,
  isSubtotal,
  keyLabel,
  type MarginFilters,
  marginPercent,
  MODES,
  type Mode,
  num,
  orderComponents,
  orderLines,
  PRESETS,
  type Provenance,
  PROVENANCES,
  rowTestId,
} from './model'


const PROVENANCE_TONE: Record<Provenance, StatusTone> = { ACTUAL: 'positive', ESTIMATED: 'caution', ALLOCATED: 'info' }

function minusDays(iso: string, days: number): string {
  const date = new Date(`${iso}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() - days)
  return date.toISOString().slice(0, 10)
}

/** Screen 38, profitability explorer (`/app/profitability`, E3) with the order drawer (`/app/profitability/orders/:orderKey`, E4). */
export function ProfitabilityPage() {
  const clock = useQuery(clockQuery)
  const [wallClockToday] = useState(() => new Date().toISOString().slice(0, 10))
  const today = clock.data?.asOfDate ?? wallClockToday
  const [range, setRange] = useState<{ from: string; to: string } | null>(null)
  const [dateBasis, setDateBasis] = useState<'ORDER' | 'OUTCOME'>('ORDER')
  const [dims, setDims] = useState<Dimension[]>(['provider', 'paymentMethod'])
  const [mode, setMode] = useState<Mode>('GROUP')
  const [provenance, setProvenance] = useState<Provenance[]>([...PROVENANCES])
  const filters: MarginFilters = {
    from: range?.from ?? minusDays(today, 92),
    to: range?.to ?? today,
    dateBasis,
    dims,
    mode,
    provenance,
  }
  const query = useQuery({ ...marginsQuery(filters), enabled: clock.isFetched })
  const rows = useMemo(() => cubeRows(query.data), [query.data])
  const { orderKey = '' } = useParams()
  const navigate = useNavigate()

  const toggleDim = (dim: Dimension) =>
    setDims((current) => (current.includes(dim) ? current.filter((d) => d !== dim) : current.length >= 3 ? current : [...current, dim]))
  const toggleProvenance = (value: Provenance) =>
    setProvenance((current) => (current.includes(value) ? current.filter((p) => p !== value) : [...current, value]))

  const currency = query.data?.currency ?? 'EGP'
  const totals = query.data?.totals ?? {}
  const estimated = num(totals.estimatedMinor)

  return (
    <div>
      <PageHeader title={t('profitability.title')} description={t('profitability.summary')} />
      <div data-testid="profitability-filters" className="mb-4 flex flex-wrap items-end gap-3 text-[13px]">
        <label className="flex flex-col gap-1">
          {t('profitability.from')}
          <input type="date" className="rounded border border-line px-2 py-1" value={filters.from} onChange={(e) => setRange({ from: e.target.value, to: filters.to })} data-testid="profitability-from" />
        </label>
        <label className="flex flex-col gap-1">
          {t('profitability.to')}
          <input type="date" className="rounded border border-line px-2 py-1" value={filters.to} onChange={(e) => setRange({ from: filters.from, to: e.target.value })} data-testid="profitability-to" />
        </label>
        <label className="flex flex-col gap-1">
          {t('profitability.dateBasis')}
          <select className="rounded border border-line px-2 py-1" value={dateBasis} onChange={(e) => setDateBasis(e.target.value as 'ORDER' | 'OUTCOME')} data-testid="profitability-date-basis">
            <option value="ORDER">{t('profitability.dateBasis.ORDER')}</option>
            <option value="OUTCOME">{t('profitability.dateBasis.OUTCOME')}</option>
          </select>
        </label>
        <label className="flex flex-col gap-1">
          {t('profitability.mode')}
          <select className="rounded border border-line px-2 py-1" value={mode} onChange={(e) => setMode(e.target.value as Mode)} data-testid="profitability-mode">
            {MODES.map((m) => (
              <option key={m} value={m}>
                {m}
              </option>
            ))}
          </select>
        </label>
        <div className="flex gap-2">
          {PRESETS.map((preset) => (
            <button key={preset.id} type="button" className="rounded border border-line px-2 py-1 hover:bg-subtle" onClick={() => setDims(preset.dims)} data-testid={`profitability-preset-${preset.id}`}>
              {t(`profitability.preset.${preset.id}`)}
            </button>
          ))}
        </div>
      </div>
      <div className="mb-2 flex flex-wrap items-center gap-2 text-[13px]" data-testid="profitability-dims">
        <span className="text-ink-3">{t('profitability.dims')}</span>
        {DIMENSIONS.map((dim) => (
          <button
            key={dim}
            type="button"
            aria-pressed={dims.includes(dim)}
            className={`rounded-full border px-2 py-0.5 ${dims.includes(dim) ? 'border-ink bg-subtle font-medium' : 'border-line text-ink-3'}`}
            onClick={() => toggleDim(dim)}
            data-testid={`profitability-dim-${dim}`}
          >
            {dims.includes(dim) ? `${dims.indexOf(dim) + 1}. ` : ''}
            {t(`profitability.dim.${dim}`)}
          </button>
        ))}
      </div>
      <div className="mb-4 flex flex-wrap items-center gap-3 text-[13px]">
        <span className="text-ink-3">{t('profitability.provenance')}</span>
        {PROVENANCES.map((value) => (
          <label key={value} className="flex items-center gap-1">
            <input type="checkbox" checked={provenance.includes(value)} onChange={() => toggleProvenance(value)} data-testid={`profitability-provenance-${value}`} />
            {t(`profitability.provenance.${value}`)}
          </label>
        ))}
      </div>
      {estimated > 0 ? (
        <p role="status" className="mb-3 rounded border border-line bg-subtle px-3 py-2 text-[13px]" data-testid="profitability-estimated-banner">
          {t('profitability.estimatedBanner')} <Money minor={estimated} currency={currency} />
        </p>
      ) : null}
      {dims.length === 0 ? (
        <EmptyState icon={PieChart} title={t('profitability.pickDimension')} />
      ) : query.isPending ? (
        <Skeleton className="h-48 w-full bg-subtle" aria-hidden />
      ) : query.isError ? (
        <ProblemAlert error={query.error} title={t('profitability.loadError')} onRetry={() => void query.refetch()} />
      ) : rows.length === 0 ? (
        <EmptyState icon={PieChart} title={t('profitability.empty')} />
      ) : (
        <>
          <MarginTable rows={rows} dims={dims} currency={currency} />
          <Bars rows={rows} dims={dims} currency={currency} />
        </>
      )}
      <OrderDrawer orderKey={decodeURIComponent(orderKey)} onClose={() => void navigate('/app/profitability')} />
    </div>
  )
}

const TABLE_MEASURES = ['revenueMinor', 'returnsMinor', 'cogsMinor', 'shippingFeeMinor', 'returnFeeMinor', 'codFeeMinor', 'paymentFeeMinor', 'adSpendMinor', 'contributionMinor'] as const

export function MarginTable({ rows, dims, currency }: { rows: CubeRow[]; dims: readonly string[]; currency: string }) {
  return (
    <div tabIndex={0} role="region" aria-label={t('profitability.title')} className="panel overflow-x-auto">
      <table className="w-full text-[13px]" data-testid="profitability-table">
        <thead className="bg-subtle text-ink-3">
          <tr>
            {dims.map((dim) => (
              <th key={dim} className="px-2 py-1.5 text-start font-medium">
                {t(`profitability.dim.${dim as (typeof DIMENSIONS)[number]}`)}
              </th>
            ))}
            <th className="px-2 py-1.5 text-end font-medium">{t('profitability.col.orders')}</th>
            {TABLE_MEASURES.map((m) => (
              <th key={m} className="px-2 py-1.5 text-end font-medium">
                {t(`profitability.col.${m}`)}
              </th>
            ))}
            <th className="px-2 py-1.5 text-end font-medium">{t('profitability.col.margin')}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={rowTestId(row, dims)} data-testid={rowTestId(row, dims)} data-subtotal={isSubtotal(row) || undefined} className={isSubtotal(row) ? 'bg-subtle font-semibold' : 'border-t border-line'}>
              {dims.map((dim) => (
                <td key={dim} className="px-2 py-1">
                  {keyLabel(row, dim)}
                </td>
              ))}
              <td className="px-2 py-1 text-end tabular-nums">{num(row.measures.orders)}</td>
              {TABLE_MEASURES.map((m) => (
                <td key={m} className="px-2 py-1 text-end">
                  <Money minor={num(row.measures[m])} currency={currency} showCurrency={false} />
                </td>
              ))}
              <td className="px-2 py-1 text-end tabular-nums" data-testid="profitability-row-margin">
                {marginPercent(row.measures.marginBp) ?? '—'}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function Bars({ rows, dims, currency }: { rows: CubeRow[]; dims: readonly string[]; currency: string }) {
  const bars = contributionBars(rows, dims)
  const max = Math.max(1, ...bars.map((bar) => Math.abs(bar.minor)))
  return (
    <figure className="mt-4 space-y-1 text-[13px]" data-testid="profitability-bars">
      <figcaption className="text-ink-3">{t('profitability.barsCaption')}</figcaption>
      {bars.map((bar) => (
        <div key={bar.label} className="flex items-center gap-2">
          <span className="w-32 truncate">{bar.label}</span>
          <span className={`h-3 rounded ${bar.minor < 0 ? 'bg-negative' : 'bg-money'}`} style={{ width: `${(Math.abs(bar.minor) / max) * 60}%` }} aria-hidden />
          <Money minor={bar.minor} currency={currency} />
        </div>
      ))}
    </figure>
  )
}

function OrderDrawer({ orderKey, onClose }: { orderKey: string; onClose: () => void }) {
  const query = useQuery(orderMarginQuery(orderKey))
  const detail = query.data
  const lines = orderLines(detail)
  const components = orderComponents(lines)
  const currency = detail?.currency ?? 'EGP'
  return (
    <Drawer open={orderKey !== ''} onOpenChange={(open) => (open ? undefined : onClose())} title={detail?.orderNumber ?? orderKey} eyebrow={t('profitability.order.eyebrow')} size="lg" data-testid="profitability-order-drawer">
      <div className="space-y-4 px-5 py-4 text-[13px]">
        {query.isError ? <ProblemAlert error={query.error} title={t('profitability.loadError')} /> : null}
        {detail ? (
          <>
            <dl className="grid grid-cols-2 gap-x-4 gap-y-1">
              <dt className="text-ink-3">{t('profitability.dim.channel')}</dt>
              <dd>{detail.channel}</dd>
              <dt className="text-ink-3">{t('profitability.dim.paymentMethod')}</dt>
              <dd>{`${detail.paymentMethod ?? ''} (${detail.paymentClass ?? ''})`}</dd>
              <dt className="text-ink-3">{t('profitability.dim.provider')}</dt>
              <dd>{[detail.provider?.code, detail.carrier?.code].filter(Boolean).join(' / ') || '—'}</dd>
              <dt className="text-ink-3">{t('profitability.dim.outcome')}</dt>
              <dd data-testid="profitability-order-outcome">{detail.outcome}</dd>
            </dl>
            <table className="w-full">
              <tbody>
                {components.map((c) => (
                  <tr key={c.component} data-testid={`profitability-order-component-${c.component}`} className="border-t border-line">
                    <td className="py-1">{t(`profitability.component.${c.component}`)}</td>
                    <td className="py-1">
                      <StatusChip tone={PROVENANCE_TONE[c.provenance]} label={t(`profitability.provenance.${c.provenance}`)} state={c.provenance} data-testid={`profitability-order-provenance-${c.component}`} />
                    </td>
                    <td className="py-1 text-end">
                      <Money minor={c.amountMinor} currency={currency} />
                    </td>
                  </tr>
                ))}
                <tr className="border-t border-line font-semibold">
                  <td className="py-1">{t('profitability.col.contributionMinor')}</td>
                  <td className="py-1">{marginPercent(typeof detail.totals?.marginBp === 'number' ? detail.totals.marginBp : null) ?? ''}</td>
                  <td className="py-1 text-end" data-testid="profitability-order-total">
                    <Money minor={detail.totalMarginMinor ?? 0} currency={currency} />
                  </td>
                </tr>
              </tbody>
            </table>
            {lines.map((line) => (
              <section key={line.lineKey} className="rounded border border-line p-2" data-testid={`profitability-order-line-${line.sku ?? line.lineKey}`}>
                <p className="font-medium">{`${line.sku ?? '—'} × ${line.qty}`}</p>
                <ul className="mt-1 space-y-0.5 text-ink-3">
                  {line.components.map((c) => (
                    <li key={c.component} className="flex justify-between gap-2">
                      <span>
                        {`${t(`profitability.component.${c.component}`)} · ${c.provenance}`}
                        {c.sources.length > 0 ? ` · ${c.sources.map((s) => s.ref).join(', ')}` : ''}
                      </span>
                      <Money minor={c.amountMinor} currency={currency} />
                    </li>
                  ))}
                </ul>
              </section>
            ))}
            {detail.orderId ? (
              <a className="text-[13px] underline" href={`/app/orders/${detail.orderId}`}>
                {t('profitability.order.moneyJourney')}
              </a>
            ) : null}
          </>
        ) : (
          <Skeleton className="h-32 w-full bg-subtle" aria-hidden />
        )}
      </div>
    </Drawer>
  )
}

