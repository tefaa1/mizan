import { describe, expect, it } from 'vitest'
import { ratioLabel, rowsOf, sumBy } from '@/features/scorecards/api'

describe('provider reports helpers', () => {
  it('shows ratios as k/n', () => {
    expect(ratioLabel({ k: 3, n: 40 })).toBe('3/40')
    expect(ratioLabel(undefined)).toBe('—')
  })

  it('types rows and sums them', () => {
    const rows = rowsOf<{ exposureMinor: number }>({ view: 'LEAKAGE', rows: [{ exposureMinor: 100 }, { exposureMinor: 250 }] })
    expect(sumBy(rows, (row) => row.exposureMinor)).toBe(350)
    expect(rowsOf(undefined)).toEqual([])
  })
})
