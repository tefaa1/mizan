import { describe, expect, it } from 'vitest'
import { buildMergeIndex, columnLetter, moveInGrid, toggleInSelection } from '@/components/kit/spreadsheet-model'

describe('columnLetter', () => {
  it('names columns like a spreadsheet', () => {
    expect([0, 1, 25, 26, 27, 51, 52, 701, 702].map(columnLetter)).toEqual(['A', 'B', 'Z', 'AA', 'AB', 'AZ', 'BA', 'ZZ', 'AAA'])
    expect(columnLetter(-1)).toBe('')
  })
})

describe('buildMergeIndex', () => {
  const index = buildMergeIndex(
    [
      { row: 0, col: 0, rowSpan: 1, colSpan: 4 }, // title across A:D
      { row: 2, col: 1, rowSpan: 2, colSpan: 2 }, // B3:C4
      { row: 2, col: 2, rowSpan: 1, colSpan: 2 }, // overlaps B3:C4: dropped
      { row: 4, col: 2, rowSpan: 3, colSpan: 3 }, // clipped to the grid (6 rows x 4 cols): C5:D6
      { row: 5, col: 3, rowSpan: 3, colSpan: 3 }, // clipped to a single cell: dropped
      { row: 1, col: 1, rowSpan: 1, colSpan: 1 }, // a single cell is not a merge
      { row: 9, col: 0, rowSpan: 2, colSpan: 2 }, // out of bounds
    ],
    6,
    4,
  )

  it('knows the top-left owner of every covered cell', () => {
    expect(index.regionAt(0, 0)).toEqual({ row: 0, col: 0, rowSpan: 1, colSpan: 4 })
    expect(index.ownerOf(0, 3)).toEqual({ row: 0, col: 0 })
    expect(index.isCovered(0, 3)).toBe(true)
    expect(index.isCovered(0, 0)).toBe(false)
    expect(index.ownerOf(3, 2)).toEqual({ row: 2, col: 1 })
    expect(index.ownerOf(1, 1)).toEqual({ row: 1, col: 1 })
  })

  it('clips regions to the grid and drops overlaps, single cells and out-of-bounds regions', () => {
    expect(index.regionAt(4, 2)).toEqual({ row: 4, col: 2, rowSpan: 2, colSpan: 2 })
    expect(index.isCovered(5, 3)).toBe(true)
    expect(index.ignored).toEqual([
      { row: 2, col: 2, rowSpan: 1, colSpan: 2 },
      { row: 5, col: 3, rowSpan: 3, colSpan: 3 },
      { row: 1, col: 1, rowSpan: 1, colSpan: 1 },
      { row: 9, col: 0, rowSpan: 2, colSpan: 2 },
    ])
  })
})

describe('moveInGrid', () => {
  const dims = { rows: 5, cols: 4 }
  const merges = buildMergeIndex(
    [
      { row: 0, col: 0, rowSpan: 1, colSpan: 4 },
      { row: 2, col: 1, rowSpan: 2, colSpan: 2 },
    ],
    dims.rows,
    dims.cols,
  )

  it('treats a merged region as one stop and leaves it past its span', () => {
    expect(moveInGrid({ row: 1, col: 0 }, 'ArrowUp', dims, merges)).toEqual({ row: 0, col: 0 })
    expect(moveInGrid({ row: 0, col: 0 }, 'ArrowDown', dims, merges)).toEqual({ row: 1, col: 0 })
    expect(moveInGrid({ row: 0, col: 0 }, 'ArrowRight', dims, merges)).toEqual({ row: 0, col: 0 })
    expect(moveInGrid({ row: 2, col: 0 }, 'ArrowRight', dims, merges)).toEqual({ row: 2, col: 1 })
    expect(moveInGrid({ row: 2, col: 1 }, 'ArrowRight', dims, merges)).toEqual({ row: 2, col: 3 })
    expect(moveInGrid({ row: 2, col: 1 }, 'ArrowDown', dims, merges)).toEqual({ row: 4, col: 1 })
    expect(moveInGrid({ row: 3, col: 3 }, 'ArrowLeft', dims, merges)).toEqual({ row: 2, col: 1 })
    expect(moveInGrid({ row: 1, col: 2 }, 'ArrowDown', dims, merges)).toEqual({ row: 2, col: 1 })
  })

  it('reaches the column letters above row 1 and the row numbers before column A', () => {
    expect(moveInGrid({ row: 1, col: 2 }, 'ArrowUp', dims, merges)).toEqual({ row: 0, col: 0 })
    expect(moveInGrid({ row: 0, col: 0 }, 'ArrowUp', dims, merges)).toEqual({ row: -1, col: 0 })
    expect(moveInGrid({ row: -1, col: 2 }, 'ArrowDown', dims, merges)).toEqual({ row: 0, col: 0 })
    expect(moveInGrid({ row: 4, col: 0 }, 'ArrowLeft', dims, merges)).toEqual({ row: 4, col: -1 })
    expect(moveInGrid({ row: 4, col: -1 }, 'ArrowRight', dims, merges)).toEqual({ row: 4, col: 0 })
    expect(moveInGrid({ row: 0, col: -1 }, 'ArrowUp', dims, merges)).toEqual({ row: 0, col: -1 })
    expect(moveInGrid({ row: -1, col: 0 }, 'ArrowLeft', dims, merges)).toEqual({ row: -1, col: 0 })
  })

  it('stops at the edges and supports Home, End, Ctrl+Home and Ctrl+End', () => {
    expect(moveInGrid({ row: 4, col: 3 }, 'ArrowDown', dims, merges)).toEqual({ row: 4, col: 3 })
    expect(moveInGrid({ row: 4, col: 3 }, 'ArrowRight', dims, merges)).toEqual({ row: 4, col: 3 })
    expect(moveInGrid({ row: 4, col: 2 }, 'Home', dims, merges)).toEqual({ row: 4, col: 0 })
    expect(moveInGrid({ row: 4, col: 0 }, 'End', dims, merges)).toEqual({ row: 4, col: 3 })
    expect(moveInGrid({ row: -1, col: 1 }, 'End', dims, merges)).toEqual({ row: -1, col: 3 })
    expect(moveInGrid({ row: 4, col: 3 }, 'Home', dims, merges, { ctrl: true })).toEqual({ row: 0, col: 0 })
    expect(moveInGrid({ row: 1, col: 1 }, 'End', dims, merges, { ctrl: true })).toEqual({ row: 4, col: 3 })
  })
})

describe('toggleInSelection', () => {
  it('adds and removes, sorted and unique', () => {
    expect(toggleInSelection([4, 1], 2)).toEqual([1, 2, 4])
    expect(toggleInSelection([1, 2, 4], 2)).toEqual([1, 4])
  })

  it('replaces the selection in single mode', () => {
    expect(toggleInSelection([1], 3, false)).toEqual([3])
    expect(toggleInSelection([3], 3, false)).toEqual([])
  })
})
