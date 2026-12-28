import { describe, expect, it } from 'vitest'
import { axisTicks } from './BandChart'

describe('forecast chart scale', () => {
  it('uses round steps that cover the data and always include zero', () => {
    expect(axisTicks(0, 900)).toEqual([0, 250, 500, 750, 1000])
    expect(axisTicks(-300, 700)).toEqual([-500, -250, 0, 250, 500, 750])
    expect(axisTicks(0, 0)).toContain(0)
  })
})
