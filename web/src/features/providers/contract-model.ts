import type { ContractTerms, RateCardRow } from './api'

/** Test-id qualifier of a business key (SPEC 7). */
export function testIdQualifier(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
}

export type RateGrid = {
  feeType: RateCardRow['feeType']
  service: string
  /** Zones in the contract's order (the `zones` map), then any zone only the rate card names. */
  zones: string[]
  /** Weight bands, ascending by upper bound in grams. */
  bands: number[]
  cell: (zone: string, maxGrams: number) => number | undefined
}

/** The (feeType, service) pairs a rate card prices, DELIVERY first. */
export function rateSheets(terms: Pick<ContractTerms, 'rateCard'> | undefined): { feeType: RateCardRow['feeType']; service: string }[] {
  const seen = new Map<string, { feeType: RateCardRow['feeType']; service: string }>()
  for (const row of terms?.rateCard ?? []) seen.set(`${row.feeType}|${row.service}`, { feeType: row.feeType, service: row.service })
  return [...seen.values()].sort((a, b) => (a.feeType === 'DELIVERY' ? -1 : 0) - (b.feeType === 'DELIVERY' ? -1 : 0) || a.feeType.localeCompare(b.feeType) || a.service.localeCompare(b.service))
}

/** A zone x weight-band grid of one rate sheet (docs/spec/generator.md 4: first band >= the weight applies). */
export function rateGrid(terms: Pick<ContractTerms, 'rateCard' | 'zones'>, feeType: RateCardRow['feeType'], service: string): RateGrid {
  const rows = (terms.rateCard ?? []).filter((row) => row.feeType === feeType && row.service === service)
  const zoneOrder = Object.keys(terms.zones ?? {})
  const zones = [...zoneOrder.filter((zone) => rows.some((row) => row.zone === zone)), ...[...new Set(rows.map((row) => row.zone))].filter((zone) => !zoneOrder.includes(zone))]
  const bands = [...new Set(rows.map((row) => row.maxGrams))].sort((a, b) => a - b)
  const index = new Map(rows.map((row) => [`${row.zone}|${row.maxGrams}`, row.amountMinor]))
  return { feeType, service, zones, bands, cell: (zone, maxGrams) => index.get(`${zone}|${maxGrams}`) }
}

/** A new rate card with one cell changed (other rows and their order untouched). */
export function withRate(rateCard: readonly RateCardRow[], key: Pick<RateCardRow, 'zone' | 'maxGrams' | 'feeType' | 'service'>, amountMinor: number): RateCardRow[] {
  return rateCard.map((row) =>
    row.zone === key.zone && row.maxGrams === key.maxGrams && row.feeType === key.feeType && row.service === key.service ? { ...row, amountMinor } : row,
  )
}

/** "<= 1 kg", "<= 1.5 kg", "<= 500 g". */
export function bandLabel(maxGrams: number): string {
  return maxGrams >= 1000 ? `≤ ${maxGrams / 1000} kg` : `≤ ${maxGrams} g`
}

/** Exception types in a stable order: the contract's DEFAULT liability last. */
export function liabilityTypes(terms: Pick<ContractTerms, 'liability'> | undefined): string[] {
  const types = Object.keys(terms?.liability ?? {})
  return [...types.filter((type) => type !== 'DEFAULT').sort(), ...types.filter((type) => type === 'DEFAULT')]
}

/** Differences between two versions' terms, as dotted paths ("codFee.rateBp", "rateCard[CAIRO,1000,DELIVERY]"). */
export function changedTerms(before: ContractTerms, after: ContractTerms): string[] {
  const changes: string[] = []
  const walk = (a: unknown, b: unknown, path: string) => {
    if (Array.isArray(a) || Array.isArray(b)) {
      if (JSON.stringify(a) !== JSON.stringify(b)) changes.push(path)
      return
    }
    if (a && b && typeof a === 'object' && typeof b === 'object') {
      for (const key of new Set([...Object.keys(a), ...Object.keys(b)])) walk((a as Record<string, unknown>)[key], (b as Record<string, unknown>)[key], path ? `${path}.${key}` : key)
      return
    }
    if (a !== b) changes.push(path)
  }
  const { rateCard: rateA = [], ...restA } = before
  const { rateCard: rateB = [], ...restB } = after
  walk(restA, restB, '')
  const key = (row: RateCardRow) => `${row.zone},${row.maxGrams},${row.feeType},${row.service}`
  const mapA = new Map(rateA.map((row) => [key(row), row.amountMinor]))
  for (const row of rateB) if (mapA.get(key(row)) !== row.amountMinor) changes.push(`rateCard[${key(row)}]`)
  return changes
}
