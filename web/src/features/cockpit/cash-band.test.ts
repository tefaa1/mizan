import { describe, expect, it } from 'vitest'
import { shares } from '@/features/cockpit/CashBand'

describe('cash band shares', () => {
  it('splits the bar in proportion and gives an overdraft or an empty position no width', () => {
    expect(shares([50, 25, 25])).toEqual([500, 250, 250])
    expect(shares([-100, 30, 10])).toEqual([0, 750, 250])
    expect(shares([0, 0, 0])).toEqual([0, 0, 0])
  })
})
