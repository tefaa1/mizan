import { describe, expect, it } from 'vitest'
import { computeWaterfall, scaleValue, type WaterfallStep } from '@/components/kit/waterfall-model'

// Swift Courier, November (simulated): collected EGP 1,284,350.00.
const COD: WaterfallStep[] = [
  { kind: 'band', key: 'fees', label: 'Fees', amountMinor: 5_894_000 },
  { kind: 'subtotal', key: 'remitted', label: 'Remitted' },
  { kind: 'band', key: 'banked', label: 'Banked', amountMinor: 120_213_000, tone: 'money' },
  { kind: 'band', key: 'unexplained', label: 'Unexplained', amountMinor: 2_328_000, tone: 'negative' },
]

describe('computeWaterfall', () => {
  it('steps down from the total band by band and checks that the bands add up', () => {
    const model = computeWaterfall('Collected', 128_435_000, COD)
    expect(model.balanced).toBe(true)
    expect(model.bandsTotal).toBe(128_435_000n)
    expect(model.difference).toBe(0n)
    expect(model.bars.map((bar) => [bar.key, bar.kind, bar.low, bar.high, bar.remainder])).toEqual([
      ['total', 'total', 0n, 128_435_000n, 128_435_000n],
      ['fees', 'band', 122_541_000n, 128_435_000n, 122_541_000n],
      ['remitted', 'subtotal', 0n, 122_541_000n, 122_541_000n],
      ['banked', 'band', 2_328_000n, 122_541_000n, 2_328_000n],
      ['unexplained', 'band', 0n, 2_328_000n, 0n],
    ])
    expect(model.bars[2].amount).toBe(122_541_000n)
    expect(model.min).toBe(0n)
    expect(model.max).toBe(128_435_000n)
  })

  it('reports the exact difference when the bands do not add up, to the piastre', () => {
    const model = computeWaterfall('Collected', 31_520_200, [
      { kind: 'band', key: 'fees', label: 'Fees', amountMinor: 1_120_000 },
      { kind: 'band', key: 'banked', label: 'Banked', amountMinor: 30_400_050 },
    ])
    expect(model.balanced).toBe(false)
    expect(model.bandsTotal).toBe(31_520_050n)
    expect(model.difference).toBe(150n)
    expect(model.bars.at(-1)?.remainder).toBe(150n)
  })

  it('handles a negative band (it steps up) and overshooting bands (the axis goes below zero)', () => {
    const model = computeWaterfall('Collected', 1_000, [
      { kind: 'band', key: 'refund', label: 'Fee refund', amountMinor: -200 },
      { kind: 'band', key: 'banked', label: 'Banked', amountMinor: 1_500 },
    ])
    expect(model.bars[1]).toMatchObject({ low: 1_000n, high: 1_200n, remainder: 1_200n })
    expect(model.bars[2]).toMatchObject({ low: -300n, high: 1_200n, remainder: -300n })
    expect(model.min).toBe(-300n)
    expect(model.max).toBe(1_200n)
    expect(model.difference).toBe(-300n)
  })

  it('keeps amounts beyond Number.MAX_SAFE_INTEGER exact', () => {
    const huge = 9_007_199_254_740_993n
    const model = computeWaterfall('Total', huge, [
      { kind: 'band', key: 'a', label: 'A', amountMinor: huge - 1n },
      { kind: 'band', key: 'b', label: 'B', amountMinor: '1' },
    ])
    expect(model.balanced).toBe(true)
    expect(model.bandsTotal).toBe(huge)
  })

  it('rejects fractional minor units instead of rounding them', () => {
    expect(() => computeWaterfall('Total', 10.5, [])).toThrow(RangeError)
  })
})

describe('scaleValue', () => {
  it('maps a value between min and max to 0..1', () => {
    expect(scaleValue(0n, 0n, 200n)).toBe(0)
    expect(scaleValue(50n, 0n, 200n)).toBe(0.25)
    expect(scaleValue(-100n, -100n, 100n)).toBe(0)
    expect(scaleValue(5n, 5n, 5n)).toBe(0)
  })
})
