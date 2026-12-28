import type { components } from '@/api/schema'

/**
 * Landed-cost tab model (r2c 8.3 row 3). Reads COM's `GET /api/products?include=costs&costSource=LANDED` (r2c 6.3:
 * `costHistory[{effectiveFrom, revision, unitCostMinor, source, consignmentRef, components}]`); `costHistory` is
 * optional here until the integrator regenerates the OpenAPI types with COM's addition.
 */
export type ProductDto = components['schemas']['ProductDto'] & {
  costHistory?: { effectiveFrom?: string; revision?: number; unitCostMinor?: number; source?: string; consignmentRef?: string | null; components?: unknown }[]
}
export type ProductPage = { items?: ProductDto[] }

export type LandedRow = {
  sku: string
  consignmentRef: string
  effectiveFrom: string
  previousCostMinor: number
  onHandQty: number
  consignmentQty: number
  allocations: { component: string; allocatedMinor: number; bills: string[] }[]
  newCostMinor: number
  currency: string
}

function record(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? (value as Record<string, unknown>) : {}
}

const n = (value: unknown) => (typeof value === 'number' ? value : 0)

/** The latest LANDED row per SKU and consignment (greatest effectiveFrom, then revision), sorted by consignment, SKU. */
export function landedRows(page: ProductPage | undefined): LandedRow[] {
  const rows: LandedRow[] = []
  for (const product of page?.items ?? []) {
    const latest = new Map<string, NonNullable<ProductDto['costHistory']>[number]>()
    for (const entry of product.costHistory ?? []) {
      if (entry.source !== 'LANDED' || !entry.consignmentRef) continue
      const current = latest.get(entry.consignmentRef)
      const newer =
        !current ||
        (entry.effectiveFrom ?? '') > (current.effectiveFrom ?? '') ||
        ((entry.effectiveFrom ?? '') === (current.effectiveFrom ?? '') && n(entry.revision) > n(current.revision))
      if (newer) latest.set(entry.consignmentRef, entry)
    }
    for (const [consignmentRef, entry] of latest) {
      const c = record(entry.components)
      const base = record(c.base)
      const goods = record(c.goods)
      rows.push({
        sku: product.sku,
        consignmentRef,
        effectiveFrom: entry.effectiveFrom ?? '',
        previousCostMinor: n(base.previousCostMinor),
        onHandQty: n(base.onHandQty),
        consignmentQty: n(goods.qty),
        allocations: (Array.isArray(c.allocations) ? c.allocations : []).map((a) => {
          const alloc = record(a)
          return {
            component: String(alloc.component ?? ''),
            allocatedMinor: n(alloc.allocatedMinor),
            bills: (Array.isArray(alloc.bills) ? alloc.bills : []).map((b) => String(record(b).billNumber ?? '')),
          }
        }),
        newCostMinor: n(entry.unitCostMinor),
        currency: product.costCurrency ?? 'EGP',
      })
    }
  }
  return rows.sort((a, b) => a.consignmentRef.localeCompare(b.consignmentRef) || a.sku.localeCompare(b.sku))
}
