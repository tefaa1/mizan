import type { DeclaredTotal, SettlementLine, TotalCheck } from '@/features/intake/api'

/** Declared and computed totals of a statement as rows for the totals table. */
export function totalChecks(declared: Record<string, unknown> | undefined, computed: Record<string, unknown> | undefined): TotalCheck[] {
  const keys = [...new Set([...Object.keys(declared ?? {}), ...Object.keys(computed ?? {})])]
  return keys.map((key) => {
    const d = typeof declared?.[key] === 'number' ? (declared[key] as number) : undefined
    const c = typeof computed?.[key] === 'number' ? (computed[key] as number) : undefined
    return { total: key as DeclaredTotal, declared: d, computed: c, matches: d === undefined || c === undefined || d === c }
  })
}

/** Fees whose charged amount is above the expected one (the contract's rate card), line by line. */
export function overcharges(lines: readonly SettlementLine[]): { line: SettlementLine; feeType: string; expected: number; charged: number }[] {
  const out: { line: SettlementLine; feeType: string; expected: number; charged: number }[] = []
  for (const line of lines) {
    for (const [feeType, fee] of Object.entries(line.fees ?? {})) {
      if (fee?.expectedMinor === undefined || fee.expectedMinor === null || fee.chargedMinor === undefined) continue
      if (fee.chargedMinor > fee.expectedMinor) out.push({ line, feeType, expected: fee.expectedMinor, charged: fee.chargedMinor })
    }
  }
  return out
}
