import type { CellValue, MergedRegion } from '@/components/kit/SpreadsheetGrid'
import { columnLetter } from '@/components/kit/spreadsheet-model'
import type { CellType, ImportFileGrid } from '@/features/intake/api'

/**
 * The mapper's view of `GET /api/import-files/{id}/grid`: the API sends sparse rows (1-based Excel row numbers, cells
 * by column letter, blanks omitted) and merged regions as A1 ranges; the kit's SpreadsheetGrid wants a dense 0-based
 * array and 0-based regions. Index 0 is always Excel row 1 (the mapper asks for the grid from row 1), so a grid row
 * index plus one is the row number the DSL and the user see.
 */
export type GridModel = {
  sheet: string | null
  /** Dense raw texts (as printed); numbers stay strings unless they print exactly as a JavaScript number. */
  cells: CellValue[][]
  /** Canonical texts (NFKC, bidi marks stripped, Arabic-Indic digits as ASCII), same shape as `cells`. */
  canonical: (string | null)[][]
  types: (CellType | null)[][]
  merges: MergedRegion[]
  /** Rows in the sheet (may exceed the rows sent when `truncated`). */
  rowCount: number
  colCount: number
  truncated: boolean
}

/** "A" -> 0, "AB" -> 27; -1 for anything that is not 1-3 capital letters. */
export function columnIndex(letters: string): number {
  if (!/^[A-Z]{1,3}$/.test(letters)) return -1
  return letters.split('').reduce((index, char) => index * 26 + (char.charCodeAt(0) - 64), 0) - 1
}

export { columnLetter }

/** "B12" -> {row: 12, col: 1} (row 1-based as printed, column 0-based); null when not an A1 reference. */
export function parseCellRef(ref: string): { row: number; col: number } | null {
  const match = /^([A-Z]{1,3})([1-9][0-9]{0,6})$/.exec(ref.trim().toUpperCase())
  if (!match) return null
  return { row: Number(match[2]), col: columnIndex(match[1]) }
}

export function isCellRef(ref: string): boolean {
  return /^[A-Z]{1,3}[1-9][0-9]{0,6}$/.test(ref)
}

/** Grid position (0-based row and column) to an A1 reference. */
export function cellRefOf(row: number, col: number): string {
  return `${columnLetter(col)}${row + 1}`
}

/** "B1:E1" -> the 0-based region; a single cell "B1" is a 1x1 region. */
export function parseRange(range: string): MergedRegion | null {
  const [from, to = from] = range.split(':')
  const start = parseCellRef(from)
  const end = parseCellRef(to)
  if (!start || !end) return null
  const row = Math.min(start.row, end.row) - 1
  const col = Math.min(start.col, end.col)
  return { row, col, rowSpan: Math.abs(end.row - start.row) + 1, colSpan: Math.abs(end.col - start.col) + 1 }
}

/** A text that prints exactly as a JavaScript number ("12", "1250.5") becomes a number cell; "1,250.00" stays text. */
function displayValue(value: string, type: CellType | null): CellValue {
  if (type === 'NUMBER' && value.trim() !== '' && String(Number(value)) === value) return Number(value)
  return value
}

export function toGridModel(grid: ImportFileGrid): GridModel {
  const rows = grid.rows ?? []
  const lastRow = rows.reduce((max, row) => Math.max(max, row.row ?? 0), 0)
  let colCount = 0
  for (const row of rows) {
    for (const cell of row.cells ?? []) colCount = Math.max(colCount, columnIndex(cell.column ?? '') + 1)
  }
  const merges = (grid.mergedRegions ?? []).map(parseRange).filter((region): region is MergedRegion => region !== null)
  for (const region of merges) colCount = Math.max(colCount, region.col + region.colSpan)
  const height = Math.max(lastRow, ...merges.map((region) => region.row + region.rowSpan), 0)
  const cells: CellValue[][] = Array.from({ length: height }, () => Array.from({ length: colCount }, () => null))
  const canonical: (string | null)[][] = Array.from({ length: height }, () => Array.from({ length: colCount }, () => null))
  const types: (CellType | null)[][] = Array.from({ length: height }, () => Array.from({ length: colCount }, () => null))
  for (const row of rows) {
    const index = (row.row ?? 0) - 1
    if (index < 0 || index >= height) continue
    for (const cell of row.cells ?? []) {
      const col = columnIndex(cell.column ?? '')
      if (col < 0) continue
      const type = cell.type ?? null
      cells[index][col] = displayValue(cell.value ?? '', type)
      canonical[index][col] = cell.canonical ?? cell.value ?? null
      types[index][col] = type
    }
  }
  return {
    sheet: grid.sheet ?? null,
    cells,
    canonical,
    types,
    merges,
    rowCount: Math.max(grid.rowCount ?? height, height),
    colCount,
    truncated: !!grid.truncated,
  }
}

/** The merged region a cell belongs to, if any. */
export function regionAt(model: GridModel, row: number, col: number): MergedRegion | undefined {
  return model.merges.find((region) => row >= region.row && row < region.row + region.rowSpan && col >= region.col && col < region.col + region.colSpan)
}

/** Raw text of a cell as printed; a covered cell of a merged region reads its region's top-left text. */
export function cellText(model: GridModel, row: number, col: number): string {
  const region = regionAt(model, row, col)
  const value = region ? model.cells[region.row]?.[region.col] : model.cells[row]?.[col]
  return value === null || value === undefined ? '' : String(value)
}

export function canonicalText(model: GridModel, row: number, col: number): string {
  const region = regionAt(model, row, col)
  const value = region ? model.canonical[region.row]?.[region.col] : model.canonical[row]?.[col]
  return value ?? ''
}

export function cellType(model: GridModel, row: number, col: number): CellType | null {
  return model.types[row]?.[col] ?? null
}

/**
 * The header path of a column over the header rows, the way the DSL binds by header (intake.md 6.2): one text per
 * header row, a merged parent's text for every column it spans, and a region that spans both header rows counted
 * once (Nile V2's "مبلغ التحصيل" is a one-text path). Blank parts are left out.
 */
export function headerPath(model: GridModel, headerRows: readonly number[], col: number): string[] {
  const path: string[] = []
  let previous: MergedRegion | undefined
  for (const row of [...headerRows].sort((a, b) => a - b)) {
    const region = regionAt(model, row, col)
    if (region && region === previous) continue
    previous = region
    const text = cellText(model, row, col).trim()
    if (text) path.push(text)
  }
  return path
}

/** The comparison form of a header text: what `ArabicText.normalizeForMatch` roughly does, for client-side lookups. */
export function normalizeForMatch(text: string): string {
  return text
    .normalize('NFKC')
    .replace(/[‎‏‪-‮⁦-⁩ـ]/g, '')
    .replace(/[ً-ْ]/g, '')
    .replace(/[آأإ]/g, 'ا')
    .replace(/ة/g, 'ه')
    .replace(/ى/g, 'ي')
    .replace(/[٠-٩]/g, (digit) => String(digit.charCodeAt(0) - 0x0660))
    .replace(/[۰-۹]/g, (digit) => String(digit.charCodeAt(0) - 0x06f0))
    .replace(/\s+/g, ' ')
    .trim()
    .toLowerCase()
}

/** The column whose header path matches `path` (normalized), or -1. */
export function findColumnByHeader(model: GridModel, headerRows: readonly number[], path: readonly string[]): number {
  const wanted = path.map(normalizeForMatch).join('\u001f')
  for (let col = 0; col < model.colCount; col++) {
    if (headerPath(model, headerRows, col).map(normalizeForMatch).join('\u001f') === wanted) return col
  }
  return -1
}

export type ColumnSample = { row: number; text: string; canonical: string; type: CellType | null }

/** Non-blank cells of a column from `fromRow` (0-based) down, at most `limit`. */
export function columnSamples(model: GridModel, col: number, fromRow: number, limit = Number.POSITIVE_INFINITY): ColumnSample[] {
  const samples: ColumnSample[] = []
  for (let row = Math.max(0, fromRow); row < model.cells.length && samples.length < limit; row++) {
    const text = cellText(model, row, col).trim()
    if (!text) continue
    samples.push({ row, text, canonical: canonicalText(model, row, col).trim(), type: cellType(model, row, col) })
  }
  return samples
}

/** Distinct printed values of a column (for value maps), most frequent first. */
export function distinctValues(model: GridModel, col: number, fromRow: number, exclude: ReadonlySet<string> = new Set()): { value: string; count: number }[] {
  const counts = new Map<string, number>()
  for (const sample of columnSamples(model, col, fromRow)) {
    if (exclude.has(normalizeForMatch(sample.text))) continue
    counts.set(sample.text, (counts.get(sample.text) ?? 0) + 1)
  }
  return [...counts.entries()].map(([value, count]) => ({ value, count })).sort((a, b) => b.count - a.count || a.value.localeCompare(b.value))
}

/** The value of an A1 reference in a grid, or '' when the cell is blank or outside the rows sent. */
export function valueAt(model: GridModel | undefined, ref: string): string {
  if (!model) return ''
  const parsed = parseCellRef(ref)
  if (!parsed) return ''
  return cellText(model, parsed.row - 1, parsed.col)
}

/** LABELED_VALUE preview: the value column of the first row whose label column reads `label`. */
export function labeledValue(model: GridModel | undefined, label: string, labelColumn: string, valueColumn: string): string {
  if (!model || !label.trim()) return ''
  const labelCol = columnIndex(labelColumn)
  const valueCol = columnIndex(valueColumn)
  if (labelCol < 0 || valueCol < 0) return ''
  const wanted = normalizeForMatch(label)
  for (let row = 0; row < model.cells.length; row++) {
    if (normalizeForMatch(cellText(model, row, labelCol)) === wanted) return cellText(model, row, valueCol)
  }
  return ''
}

/** Rows (0-based) that are blank in every column. */
export function isBlankRow(model: GridModel, row: number): boolean {
  for (let col = 0; col < model.colCount; col++) if (cellText(model, row, col).trim()) return false
  return true
}

/** A footer label in column A below the data (TOTAL, الإجمالي...), as the baseline looks for it (intake.md 7, step 5). */
export function detectFooterLabel(model: GridModel, dataFirstRow: number): { row: number; label: string } | null {
  const FOOTER = /^(total|totals|grand total|الإجمالي|إجمالي|الاجمالي|اجمالي|المجموع)$/i
  for (let row = model.cells.length - 1; row >= dataFirstRow; row--) {
    const text = cellText(model, row, 0).trim()
    if (!text) continue
    if (FOOTER.test(text)) return { row, label: text }
  }
  return null
}

/** The workbook's sheets in order, hidden ones flagged; empty for CSV and MT940 (one unnamed sheet). */
export function sheetNames(grid: ImportFileGrid | undefined): { name: string; hidden: boolean }[] {
  return (grid?.sheets ?? [])
    .filter((sheet) => !!sheet.name)
    .toSorted((a, b) => (a.position ?? 0) - (b.position ?? 0))
    .map((sheet) => ({ name: sheet.name ?? '', hidden: !!sheet.hidden }))
}
