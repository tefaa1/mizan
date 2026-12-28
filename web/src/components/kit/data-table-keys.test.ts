import { describe, expect, it } from 'vitest'
import { nextRowIndex } from '@/components/kit/data-table-keys'

describe('nextRowIndex (DataTable keyboard model)', () => {
  it('moves one row with the arrows and j / k, clamped to the data', () => {
    expect(nextRowIndex('ArrowDown', 0, 10, 5)).toBe(1)
    expect(nextRowIndex('j', 3, 10, 5)).toBe(4)
    expect(nextRowIndex('ArrowUp', 3, 10, 5)).toBe(2)
    expect(nextRowIndex('k', 0, 10, 5)).toBe(0)
    expect(nextRowIndex('ArrowDown', 9, 10, 5)).toBe(9)
  })

  it('jumps to the first and last row', () => {
    expect(nextRowIndex('Home', 7, 10, 5)).toBe(0)
    expect(nextRowIndex('End', 2, 10, 5)).toBe(9)
  })

  it('moves a page with PageDown / PageUp', () => {
    expect(nextRowIndex('PageDown', 0, 100, 8)).toBe(8)
    expect(nextRowIndex('PageDown', 95, 100, 8)).toBe(99)
    expect(nextRowIndex('PageUp', 20, 100, 8)).toBe(12)
    expect(nextRowIndex('PageUp', 3, 100, 8)).toBe(0)
  })

  it('starts at the first row when nothing is active yet', () => {
    expect(nextRowIndex('ArrowDown', -1, 10, 5)).toBe(0)
    expect(nextRowIndex('ArrowUp', -1, 10, 5)).toBe(0)
    expect(nextRowIndex('PageDown', -1, 10, 5)).toBe(4)
  })

  it('ignores other keys and empty tables', () => {
    expect(nextRowIndex('a', 0, 10, 5)).toBeNull()
    expect(nextRowIndex('Enter', 0, 10, 5)).toBeNull()
    expect(nextRowIndex('ArrowDown', 0, 0, 5)).toBeNull()
  })
})
