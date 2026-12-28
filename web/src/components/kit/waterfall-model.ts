import { type MinorAmount, toMinorBigInt } from '@/lib/money'

/**
 * The money waterfall (PRODUCT 1, design brief): a total, then the bands it breaks down into, stepping down until
 * nothing is left. For COD: collected -> fees -> remitted (a subtotal) -> banked -> unexplained.
 *
 * Rule: the bands must sum to the total. When they do not, the chart still draws what it was given and reports the
 * exact difference (BigInt, never a float), so an unexplained cent cannot hide in rounding.
 */
export type WaterfallTone = 'neutral' | 'money' | 'negative'

export type WaterfallStep =
  /** A part of the total: drawn as a floating bar that steps down by its amount (a negative amount steps up). */
  | { kind: 'band'; key: string; label: string; amountMinor: MinorAmount; tone?: WaterfallTone }
  /** What is left at this point, drawn as a full bar from zero (e.g. "Remitted" after the fees). */
  | { kind: 'subtotal'; key: string; label: string }

export type WaterfallBar = {
  key: string
  label: string
  kind: 'total' | 'band' | 'subtotal'
  tone: WaterfallTone | 'total' | 'subtotal'
  /** The amount the bar stands for (band amount, subtotal remainder, or the total). */
  amount: bigint
  /** Lower and upper edge of the bar on the value axis. */
  low: bigint
  high: bigint
  /** What is left of the total after this bar. */
  remainder: bigint
}

export type WaterfallModel = {
  bars: WaterfallBar[]
  total: bigint
  /** Sum of the bands. */
  bandsTotal: bigint
  /** total - bandsTotal: zero when the bands add up. */
  difference: bigint
  balanced: boolean
  /** Value axis bounds (min is below zero only when bands overshoot the total). */
  min: bigint
  max: bigint
}

export function computeWaterfall(totalLabel: string, totalMinor: MinorAmount, steps: readonly WaterfallStep[], totalKey = 'total'): WaterfallModel {
  const total = toMinorBigInt(totalMinor)
  const bars: WaterfallBar[] = [
    { key: totalKey, label: totalLabel, kind: 'total', tone: 'total', amount: total, low: total < 0n ? total : 0n, high: total < 0n ? 0n : total, remainder: total },
  ]
  let remainder = total
  let bandsTotal = 0n
  for (const step of steps) {
    if (step.kind === 'subtotal') {
      bars.push({
        key: step.key,
        label: step.label,
        kind: 'subtotal',
        tone: 'subtotal',
        amount: remainder,
        low: remainder < 0n ? remainder : 0n,
        high: remainder < 0n ? 0n : remainder,
        remainder,
      })
      continue
    }
    const amount = toMinorBigInt(step.amountMinor)
    const after = remainder - amount
    bars.push({
      key: step.key,
      label: step.label,
      kind: 'band',
      tone: step.tone ?? 'neutral',
      amount,
      low: after < remainder ? after : remainder,
      high: after < remainder ? remainder : after,
      remainder: after,
    })
    bandsTotal += amount
    remainder = after
  }
  let min = 0n
  let max = 0n
  for (const bar of bars) {
    if (bar.low < min) min = bar.low
    if (bar.high > max) max = bar.high
  }
  return { bars, total, bandsTotal, difference: total - bandsTotal, balanced: total === bandsTotal, min, max }
}

/** Position of a value on a 0..1 scale between min and max (as a float: drawing only, never arithmetic on money). */
export function scaleValue(value: bigint, min: bigint, max: bigint): number {
  const span = max - min
  if (span === 0n) return 0
  return Number(value - min) / Number(span)
}
