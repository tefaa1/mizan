import type { AllocationInput, ClaimDto, ClaimLineDto } from './api'

/**
 * Recovery allocation rules (docs/spec/disputes.md 9.7), mirrored for the form's preview:
 * - only held lines (not released) that the courier ACCEPTED or PARTIALly accepted take money;
 * - a line's outstanding amount is accepted - recovered;
 * - without explicit allocations the server allocates automatically only when the amount equals the outstanding total,
 *   each line getting exactly its outstanding amount; otherwise it answers 409 allocation_required.
 */

export type OutstandingLine = { line: ClaimLineDto; exceptionId: string; outstandingMinor: number }

export function outstandingLines(claim: Pick<ClaimDto, 'lines'>): OutstandingLine[] {
  return (claim.lines ?? []).flatMap((line) => {
    if (line.released || !line.exceptionId) return []
    if (line.decision !== 'ACCEPTED' && line.decision !== 'PARTIAL') return []
    const outstandingMinor = (line.acceptedMinor ?? 0) - (line.recoveredMinor ?? 0)
    return outstandingMinor > 0 ? [{ line, exceptionId: line.exceptionId, outstandingMinor }] : []
  })
}

export function outstandingTotal(lines: readonly OutstandingLine[]): number {
  return lines.reduce((sum, item) => sum + item.outstandingMinor, 0)
}

export type AllocationPlan =
  /** Nothing to preview yet (no amount typed). */
  | { mode: 'empty' }
  /** The amount equals the outstanding total: the server allocates each line its outstanding amount. */
  | { mode: 'auto'; allocations: AllocationInput[] }
  /** Any other amount: the user splits it; valid when every share fits its line and the shares add up. */
  | { mode: 'manual'; allocations: AllocationInput[]; allocatedMinor: number; remainingMinor: number; overLines: string[]; valid: boolean }
  /** A lump sum is split by the server in proportion and waits for approval (9.8). */
  | { mode: 'lumpSum' }

export function planAllocation(
  lines: readonly OutstandingLine[],
  amountMinor: number | null,
  kind: string,
  manual: Readonly<Record<string, number | null>>,
): AllocationPlan {
  if (kind === 'LUMP_SUM') return { mode: 'lumpSum' }
  if (amountMinor === null || amountMinor <= 0) return { mode: 'empty' }
  if (amountMinor === outstandingTotal(lines)) {
    return { mode: 'auto', allocations: lines.map((item) => ({ exceptionId: item.exceptionId, amountMinor: item.outstandingMinor })) }
  }
  const allocations: AllocationInput[] = []
  const overLines: string[] = []
  for (const item of lines) {
    const share = manual[item.exceptionId] ?? null
    if (share === null || share === 0) continue
    if (share < 0 || share > item.outstandingMinor) overLines.push(item.exceptionId)
    allocations.push({ exceptionId: item.exceptionId, amountMinor: share })
  }
  const allocatedMinor = allocations.reduce((sum, allocation) => sum + allocation.amountMinor, 0)
  const remainingMinor = amountMinor - allocatedMinor
  return {
    mode: 'manual',
    allocations,
    allocatedMinor,
    remainingMinor,
    overLines,
    valid: allocations.length > 0 && remainingMinor === 0 && overLines.length === 0,
  }
}
