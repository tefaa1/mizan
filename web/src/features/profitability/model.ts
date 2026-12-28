import type { components } from '@/api/schema'

/**
 * Typed views over the generated profitability DTOs (r2c 6.2 E3 `MarginCubeDto`, E4 `OrderMarginDto`). The backend
 * sends cube rows and order lines as JSON objects (`{[key: string]: unknown}` in the generated schema); the members are
 * documented on `MarginReport` / `OrderMarginDetail` and read here through narrow accessors.
 */
export type MarginReport = components['schemas']['MarginReport']
/**
 * PRF added these members to `OrderMarginDetail` (r2c 6.2); they are optional here until the integrator regenerates
 * `src/api/openapi.json` and `schema.d.ts` from the backend, after which the intersection is a no-op.
 */
type OrderDetailAdditions = {
  paymentMethod?: string
  paymentClass?: string
  region?: string
  orderDate?: string
  outcomeDate?: string
  provider?: { id?: string; code?: string } | null
  carrier?: { id?: string; code?: string } | null
  totals?: { [key: string]: unknown }
  provenanceSummary?: { [key: string]: unknown }
}
export type OrderMarginDetail = components['schemas']['OrderMarginDetail'] & OrderDetailAdditions

export const DIMENSIONS = ['channel', 'provider', 'carrier', 'sku', 'region', 'paymentMethod', 'paymentClass', 'outcome', 'month'] as const
export type Dimension = (typeof DIMENSIONS)[number]
export const MODES = ['GROUP', 'ROLLUP', 'CUBE'] as const
export type Mode = (typeof MODES)[number]
export const PROVENANCES = ['ACTUAL', 'ESTIMATED', 'ALLOCATED'] as const
export type Provenance = (typeof PROVENANCES)[number]

export const COMPONENTS = [
  'REVENUE',
  'RETURNS',
  'COGS',
  'SHIPPING_FEE',
  'RETURN_FEE',
  'COD_FEE',
  'PAYMENT_FEE',
  'PLATFORM_FEE',
  'MARKETPLACE_FEE',
  'CHARGEBACK',
  'AD_SPEND',
  'OTHER',
] as const
export type Component = (typeof COMPONENTS)[number]

/** `SHIPPING_FEE` -> `shippingFeeMinor` (the measure names of the cube). */
export function measureOf(component: Component): string {
  const camel = component.toLowerCase().replace(/_([a-z])/g, (_m, c: string) => c.toUpperCase())
  return `${camel}Minor`
}

export type PartyKey = { id: string; code: string | null }
export type KeyValue = string | PartyKey | null

export type CubeRow = {
  keys: Record<string, KeyValue>
  grouping: Record<string, boolean>
  measures: Record<string, number | null>
}

export function num(value: unknown): number {
  return typeof value === 'number' ? value : 0
}

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? (value as Record<string, unknown>) : {}
}

function keyValue(value: unknown): KeyValue {
  if (typeof value === 'string') return value
  const record = asRecord(value)
  if (typeof record.id === 'string') return { id: record.id, code: typeof record.code === 'string' ? record.code : null }
  return null
}

export function toCubeRow(raw: Record<string, unknown>): CubeRow {
  const keys: Record<string, KeyValue> = {}
  for (const [dim, value] of Object.entries(asRecord(raw.keys))) keys[dim] = keyValue(value)
  const grouping: Record<string, boolean> = {}
  for (const [dim, value] of Object.entries(asRecord(raw.grouping))) grouping[dim] = value === true
  const measures: Record<string, number | null> = {}
  for (const [name, value] of Object.entries(raw)) {
    if (name === 'keys' || name === 'grouping') continue
    measures[name] = typeof value === 'number' ? value : null
  }
  return { keys, grouping, measures }
}

export function cubeRows(report: MarginReport | undefined): CubeRow[] {
  return (report?.rows ?? []).map(toCubeRow)
}

/** Label of a key cell: party code, plain value, "All" on a subtotal, "(none)" when the value is null. */
export function keyLabel(row: CubeRow, dim: string): string {
  if (row.grouping[dim]) return 'All'
  const value = row.keys[dim]
  if (value === null || value === undefined) return '(none)'
  return typeof value === 'string' ? value : (value.code ?? value.id)
}

/** `profitability-row-{keys}`: the key labels joined by `|` (e.g. `NILE|COD`, `All|All` for the grand total). */
export function rowTestId(row: CubeRow, dims: readonly string[]): string {
  return `profitability-row-${dims.map((dim) => keyLabel(row, dim)).join('|')}`
}

export function isSubtotal(row: CubeRow): boolean {
  return Object.values(row.grouping).some(Boolean)
}

/** Margin in percent with two decimals from basis points; null stays null. */
export function marginPercent(bp: number | null | undefined): string | null {
  if (bp === null || bp === undefined) return null
  return `${(bp / 100).toFixed(2)}%`
}

export type Preset = { id: 'cod-prepaid' | 'courier-method'; dims: Dimension[] }
export const PRESETS: readonly Preset[] = [
  { id: 'cod-prepaid', dims: ['paymentClass'] },
  { id: 'courier-method', dims: ['provider', 'paymentMethod'] },
]

export type MarginFilters = {
  from: string
  to: string
  dateBasis: 'ORDER' | 'OUTCOME'
  dims: Dimension[]
  mode: Mode
  provenance: Provenance[]
}

/** The query of `GET /api/profitability/margins` (arrays repeat the parameter). */
export function marginQueryParams(filters: MarginFilters): Record<string, string | readonly string[]> {
  const query: Record<string, string | readonly string[]> = {
    from: filters.from,
    to: filters.to,
    dateBasis: filters.dateBasis,
    dims: filters.dims.join(','),
    mode: filters.mode,
  }
  if (filters.provenance.length > 0 && filters.provenance.length < PROVENANCES.length) query.provenance = filters.provenance
  return query
}

/** The bar data: contribution per first-dimension value (detail rows of that dimension only). */
export function contributionBars(rows: CubeRow[], dims: readonly string[]): { label: string; minor: number }[] {
  const first = dims[0]
  if (!first) return []
  const bars = new Map<string, number>()
  for (const row of rows) {
    if (row.grouping[first]) continue
    if (dims.slice(1).some((dim) => !row.grouping[dim]) && dims.length > 1 && rows.some((r) => !r.grouping[first] && dims.slice(1).every((d) => r.grouping[d]))) continue
    const label = keyLabel(row, first)
    bars.set(label, (bars.get(label) ?? 0) + num(row.measures.contributionMinor))
  }
  return [...bars.entries()].map(([label, minor]) => ({ label, minor }))
}

export type OrderComponent = { component: Component; provenance: Provenance; amountMinor: number; sources: { type: string; ref: string; amountMinor: number }[] }
export type OrderLine = { lineKey: string; sku: string | null; qty: number; deliveredQty: number; contributionMinor: number; components: OrderComponent[] }

export function orderLines(detail: OrderMarginDetail | undefined): OrderLine[] {
  return (detail?.lines ?? []).map((raw) => ({
    lineKey: String(raw.lineKey ?? ''),
    sku: typeof raw.sku === 'string' ? raw.sku : null,
    qty: num(raw.qty),
    deliveredQty: num(raw.deliveredQty),
    contributionMinor: num(raw.contributionMinor),
    components: (Array.isArray(raw.components) ? raw.components : []).map((c) => {
      const record = asRecord(c)
      return {
        component: String(record.component) as Component,
        provenance: String(record.provenance) as Provenance,
        amountMinor: num(record.amountMinor),
        sources: (Array.isArray(record.sources) ? record.sources : []).map((s) => {
          const source = asRecord(s)
          return { type: String(source.type ?? ''), ref: String(source.ref ?? ''), amountMinor: num(source.amountMinor) }
        }),
      }
    }),
  }))
}

/** Per component of the whole order: the summed amount and its provenance (ESTIMATED wins over ACTUAL). */
export function orderComponents(lines: OrderLine[]): { component: Component; provenance: Provenance; amountMinor: number }[] {
  const out = new Map<Component, { provenance: Provenance; amountMinor: number }>()
  for (const line of lines) {
    for (const c of line.components) {
      const current = out.get(c.component)
      const provenance: Provenance = current?.provenance === 'ESTIMATED' || c.provenance === 'ESTIMATED' ? 'ESTIMATED' : c.provenance
      out.set(c.component, { provenance, amountMinor: (current?.amountMinor ?? 0) + c.amountMinor })
    }
  }
  return COMPONENTS.filter((c) => out.has(c)).map((c) => ({ component: c, ...(out.get(c) as { provenance: Provenance; amountMinor: number }) }))
}
