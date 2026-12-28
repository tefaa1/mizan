/**
 * Pure model of the SpreadsheetGrid (the template mapper's view of a raw statement file): column letters, merged
 * regions and keyboard movement. Kept free of React so the rules are tested directly.
 */

export type CellValue = string | number | boolean | null | undefined

/** A merged region by its top-left cell (0-based) and its spans, as parsed from XLSX `!merges`. */
export type MergedRegion = { row: number; col: number; rowSpan: number; colSpan: number }

/** 0 -> "A", 25 -> "Z", 26 -> "AA", 701 -> "ZZ", 702 -> "AAA" (spreadsheet column names). */
export function columnLetter(index: number): string {
  let n = Math.floor(index)
  if (n < 0) return ''
  let name = ''
  while (n >= 0) {
    name = String.fromCharCode(65 + (n % 26)) + name
    n = Math.floor(n / 26) - 1
  }
  return name
}

export type MergeIndex = {
  /** The region whose top-left cell is (row, col), if any. */
  regionAt: (row: number, col: number) => MergedRegion | undefined
  /** The top-left cell of the region covering (row, col), or the cell itself. */
  ownerOf: (row: number, col: number) => { row: number; col: number }
  /** True when (row, col) is inside a region but not its top-left cell (not rendered). */
  isCovered: (row: number, col: number) => boolean
  /** Regions that were dropped: out of bounds, empty, or overlapping an earlier region. */
  ignored: MergedRegion[]
}

const key = (row: number, col: number) => `${row}:${col}`

/** Indexes merged regions, clipping them to the grid and dropping overlaps (first region wins). */
export function buildMergeIndex(merges: readonly MergedRegion[] | undefined, rowCount: number, colCount: number): MergeIndex {
  const regions = new Map<string, MergedRegion>()
  const owners = new Map<string, { row: number; col: number }>()
  const ignored: MergedRegion[] = []
  for (const merge of merges ?? []) {
    const row = Math.floor(merge.row)
    const col = Math.floor(merge.col)
    if (row < 0 || col < 0 || row >= rowCount || col >= colCount) {
      ignored.push(merge)
      continue
    }
    const rowSpan = Math.min(Math.floor(merge.rowSpan), rowCount - row)
    const colSpan = Math.min(Math.floor(merge.colSpan), colCount - col)
    if (rowSpan < 1 || colSpan < 1 || (rowSpan === 1 && colSpan === 1)) {
      ignored.push(merge)
      continue
    }
    let overlaps = false
    for (let r = row; r < row + rowSpan && !overlaps; r += 1) {
      for (let c = col; c < col + colSpan; c += 1) {
        if (owners.has(key(r, c))) {
          overlaps = true
          break
        }
      }
    }
    if (overlaps) {
      ignored.push(merge)
      continue
    }
    const region = { row, col, rowSpan, colSpan }
    regions.set(key(row, col), region)
    for (let r = row; r < row + rowSpan; r += 1) {
      for (let c = col; c < col + colSpan; c += 1) owners.set(key(r, c), { row, col })
    }
  }
  return {
    regionAt: (row, col) => regions.get(key(row, col)),
    ownerOf: (row, col) => owners.get(key(row, col)) ?? { row, col },
    isCovered: (row, col) => {
      const owner = owners.get(key(row, col))
      return owner !== undefined && (owner.row !== row || owner.col !== col)
    },
    ignored,
  }
}

/**
 * A focusable position: row -1 is the column-letter header, col -1 the row-number header. Data positions always name
 * the top-left cell of a merged region. The corner (-1, -1) is never a position.
 */
export type GridPosition = { row: number; col: number }

export type GridKey = 'ArrowUp' | 'ArrowDown' | 'ArrowLeft' | 'ArrowRight' | 'Home' | 'End'

/** Where a navigation key moves focus; merged regions are one stop, and movement leaves them past their span. */
export function moveInGrid(
  from: GridPosition,
  keyName: GridKey,
  dims: { rows: number; cols: number },
  merges: MergeIndex,
  options: { ctrl?: boolean } = {},
): GridPosition {
  const { rows, cols } = dims
  if (rows <= 0 || cols <= 0) return { row: -1, col: Math.max(0, Math.min(from.col, cols - 1)) }
  const resolve = (row: number, col: number): GridPosition => {
    if (row < 0 || col < 0) return { row, col }
    return merges.ownerOf(row, col)
  }
  const region = from.row >= 0 && from.col >= 0 ? merges.regionAt(from.row, from.col) : undefined
  const rowSpan = region?.rowSpan ?? 1
  const colSpan = region?.colSpan ?? 1

  if (options.ctrl && (keyName === 'Home' || keyName === 'End')) {
    return keyName === 'Home' ? resolve(0, 0) : resolve(rows - 1, cols - 1)
  }

  switch (keyName) {
    case 'ArrowRight': {
      const col = from.col + (from.col >= 0 ? colSpan : 1)
      if (col >= cols) return from
      return resolve(from.row, col)
    }
    case 'ArrowLeft': {
      if (from.col <= -1) return from
      if (from.col === 0) return from.row === -1 ? from : { row: from.row, col: -1 }
      return resolve(from.row, from.col - 1)
    }
    case 'ArrowDown': {
      const row = from.row + (from.row >= 0 ? rowSpan : 1)
      if (row >= rows) return from
      return resolve(row, from.col)
    }
    case 'ArrowUp': {
      if (from.row <= -1) return from
      if (from.row === 0) return from.col === -1 ? from : { row: -1, col: from.col }
      return resolve(from.row - 1, from.col)
    }
    case 'Home':
      return from.row === -1 ? { row: -1, col: 0 } : resolve(from.row, 0)
    case 'End':
      return from.row === -1 ? { row: -1, col: cols - 1 } : resolve(from.row, cols - 1)
    default:
      return from
  }
}

/** Adds or removes a value from a selection (single mode replaces it). Sorted, unique. */
export function toggleInSelection(selection: readonly number[], value: number, multiple = true): number[] {
  const has = selection.includes(value)
  if (!multiple) return has ? [] : [value]
  const next = has ? selection.filter((item) => item !== value) : [...selection, value]
  return [...new Set(next)].sort((a, b) => a - b)
}
