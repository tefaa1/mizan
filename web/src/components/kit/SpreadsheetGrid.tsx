import { type KeyboardEvent, useId, useMemo, useRef, useState } from 'react'
import {
  buildMergeIndex,
  type CellValue,
  columnLetter,
  type GridKey,
  type GridPosition,
  type MergedRegion,
  moveInGrid,
  toggleInSelection,
} from '@/components/kit/spreadsheet-model'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

export type { CellValue, MergedRegion }

export type SpreadsheetGridProps = {
  /** Raw cells, row by row, exactly as parsed (strings stay strings: Arabic headers, Arabic-Indic digits). */
  cells: readonly (readonly CellValue[])[]
  merges?: readonly MergedRegion[]
  /** Accessible name ("Raw cells of nile-express-week-48.xlsx"). */
  label: string
  /** Selected columns (0-based). Controlled. */
  selectedColumns?: readonly number[]
  onSelectedColumnsChange?: (columns: number[]) => void
  /** Rows marked as header rows (0-based). Controlled. */
  headerRows?: readonly number[]
  onHeaderRowsChange?: (rows: number[]) => void
  /** Columns already mapped to a template field: index -> field label ("AWB", "COD amount"). */
  mappedColumns?: Readonly<Record<number, string>>
  /** Allow several selected columns (default true). */
  multiple?: boolean
  maxHeight?: number | string
  className?: string
  'data-testid'?: string
}

const NAV_KEYS = new Set<string>(['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Home', 'End'])

function display(value: CellValue): string {
  if (value === null || value === undefined) return ''
  if (typeof value === 'boolean') return value ? 'TRUE' : 'FALSE'
  return String(value)
}

/**
 * The raw cells of an imported file, the way a spreadsheet shows them: column letters, row numbers, merged regions.
 * The mapper uses it to pick columns and header rows by mouse or keyboard:
 * - arrows move between cells and headers (a merged region is one stop), Home/End, Ctrl+Home/Ctrl+End;
 * - Space or Enter on a column letter (or Ctrl+Space in a cell) selects the column;
 * - Space or Enter on a row number (or Shift+Space in a cell) marks the row as a header row.
 * Mapped columns carry their field label in the header; selection is aria-selected, not colour alone.
 */
export function SpreadsheetGrid({
  cells,
  merges,
  label,
  selectedColumns = [],
  onSelectedColumnsChange,
  headerRows = [],
  onHeaderRowsChange,
  mappedColumns = {},
  multiple = true,
  maxHeight = 420,
  className,
  ...props
}: SpreadsheetGridProps) {
  const instructionsId = useId()
  const gridRef = useRef<HTMLTableElement>(null)
  const rowCount = cells.length
  const colCount = cells.reduce((max, row) => Math.max(max, row.length), 0)
  const mergeIndex = useMemo(() => buildMergeIndex(merges, rowCount, colCount), [merges, rowCount, colCount])
  const [active, setActive] = useState<GridPosition>({ row: rowCount > 0 ? 0 : -1, col: 0 })

  const selected = new Set(selectedColumns)
  const headers = new Set(headerRows)
  const isActive = (row: number, col: number) => active.row === row && active.col === col

  const focusPosition = (position: GridPosition) => {
    setActive(position)
    // Every cell is rendered (no virtualization), so the target exists now; tabIndex catches up on the next render.
    gridRef.current?.querySelector<HTMLElement>(`[data-pos="${position.row}:${position.col}"]`)?.focus()
  }

  const toggleColumn = (col: number) => {
    if (col < 0 || !onSelectedColumnsChange) return
    onSelectedColumnsChange(toggleInSelection(selectedColumns, col, multiple))
  }

  const toggleHeaderRow = (row: number) => {
    if (row < 0 || !onHeaderRowsChange) return
    onHeaderRowsChange(toggleInSelection(headerRows, row, true))
  }

  const onKeyDown = (event: KeyboardEvent<HTMLTableElement>) => {
    const target = (event.target as HTMLElement).closest<HTMLElement>('[data-pos]')
    if (!target) return
    const [row, col] = (target.dataset.pos ?? '0:0').split(':').map(Number)
    const position = { row, col }
    if (NAV_KEYS.has(event.key)) {
      event.preventDefault()
      focusPosition(moveInGrid(position, event.key as GridKey, { rows: rowCount, cols: colCount }, mergeIndex, { ctrl: event.ctrlKey || event.metaKey }))
      return
    }
    if (event.key !== ' ' && event.key !== 'Enter') return
    if (row === -1) {
      event.preventDefault()
      toggleColumn(col)
    } else if (col === -1) {
      event.preventDefault()
      toggleHeaderRow(row)
    } else if (event.key === ' ' && (event.ctrlKey || event.metaKey)) {
      event.preventDefault()
      toggleColumn(col)
    } else if (event.key === ' ' && event.shiftKey) {
      event.preventDefault()
      toggleHeaderRow(row)
    }
  }

  const columns = Array.from({ length: colCount }, (_, col) => col)

  return (
    <div className={cn('panel min-w-0 overflow-hidden', className)} data-testid={props['data-testid']}>
      <div className="scroll-thin overflow-auto overscroll-contain" style={{ maxHeight }}>
        <table
          ref={gridRef}
          role="grid"
          aria-label={label}
          aria-describedby={instructionsId}
          aria-rowcount={rowCount + 1}
          aria-colcount={colCount + 1}
          aria-multiselectable={multiple || undefined}
          onKeyDown={onKeyDown}
          className="border-separate border-spacing-0 font-mono text-xs"
        >
          <thead className="sticky top-0 z-10">
            <tr role="row" aria-rowindex={1}>
              <th
                role="columnheader"
                aria-colindex={1}
                aria-label={t('kit.spreadsheet.rowNumbers')}
                className="sticky start-0 z-20 h-8 min-w-11 border-e border-b border-line-strong bg-subtle"
              />
              {columns.map((col) => {
                const letter = columnLetter(col)
                const mapped = mappedColumns[col]
                const isSelected = selected.has(col)
                return (
                  <th
                    key={col}
                    role="columnheader"
                    scope="col"
                    aria-colindex={col + 2}
                    aria-selected={isSelected}
                    aria-label={mapped ? t('kit.spreadsheet.columnMapped', { letter, field: mapped }) : t('kit.spreadsheet.column', { letter })}
                    data-pos={`-1:${col}`}
                    data-mapped={mapped ? true : undefined}
                    tabIndex={isActive(-1, col) ? 0 : -1}
                    onClick={() => {
                      setActive({ row: -1, col })
                      toggleColumn(col)
                    }}
                    className={cn(
                      'h-8 min-w-24 cursor-pointer border-e border-b border-line-strong px-2 text-start align-middle font-sans font-medium select-none',
                      'outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-inset',
                      isSelected ? 'bg-money text-white' : 'bg-subtle text-ink-2 hover:bg-hover',
                    )}
                  >
                    <span className="flex items-center justify-between gap-2">
                      <span aria-hidden>{letter}</span>
                      {mapped ? (
                        <span
                          aria-hidden
                          className={cn(
                            'truncate rounded-sm border px-1 text-[10px] leading-4 font-semibold',
                            isSelected ? 'border-white/60 text-white' : 'border-ink-3 bg-surface text-ink',
                          )}
                        >
                          {mapped}
                        </span>
                      ) : null}
                    </span>
                  </th>
                )
              })}
            </tr>
          </thead>
          <tbody>
            {cells.map((rowCells, row) => {
              const isHeader = headers.has(row)
              return (
                <tr key={row} role="row" aria-rowindex={row + 2} data-header-row={isHeader || undefined}>
                  <th
                    role="rowheader"
                    scope="row"
                    aria-colindex={1}
                    aria-selected={isHeader}
                    aria-label={isHeader ? t('kit.spreadsheet.rowHeader', { number: row + 1 }) : t('kit.spreadsheet.row', { number: row + 1 })}
                    data-pos={`${row}:-1`}
                    tabIndex={isActive(row, -1) ? 0 : -1}
                    onClick={() => {
                      setActive({ row, col: -1 })
                      toggleHeaderRow(row)
                    }}
                    className={cn(
                      'sticky start-0 z-1 h-7 min-w-11 cursor-pointer border-e border-b border-line-strong px-1.5 text-end font-sans text-[11px] tabular-nums select-none',
                      'outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-inset',
                      isHeader ? 'bg-ink text-white' : 'bg-subtle text-ink-3 hover:bg-hover',
                    )}
                  >
                    <span aria-hidden className="inline-flex items-center gap-1">
                      {isHeader ? <span className="text-[9px] font-semibold tracking-wide uppercase">{t('kit.spreadsheet.headerTag')}</span> : null}
                      {row + 1}
                    </span>
                  </th>
                  {columns.map((col) => {
                    if (mergeIndex.isCovered(row, col)) return null
                    const region = mergeIndex.regionAt(row, col)
                    const spannedColumns = region ? Array.from({ length: region.colSpan }, (_, offset) => col + offset) : [col]
                    const inSelected = spannedColumns.some((c) => selected.has(c))
                    const inMapped = spannedColumns.some((c) => mappedColumns[c] !== undefined)
                    const text = display(rowCells[col])
                    return (
                      <td
                        key={col}
                        role="gridcell"
                        aria-colindex={col + 2}
                        aria-selected={inSelected}
                        colSpan={region?.colSpan}
                        rowSpan={region?.rowSpan}
                        data-pos={`${row}:${col}`}
                        data-merged={region ? `${region.rowSpan}x${region.colSpan}` : undefined}
                        tabIndex={isActive(row, col) ? 0 : -1}
                        onClick={() => setActive({ row, col })}
                        dir="auto"
                        title={text.length > 24 ? text : undefined}
                        className={cn(
                          'h-7 max-w-64 truncate border-e border-b border-line px-2 align-middle whitespace-nowrap',
                          'outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-inset',
                          typeof rowCells[col] === 'number' ? 'text-end tabular-nums' : 'text-start',
                          region && 'bg-surface text-center',
                          isHeader && 'font-sans font-semibold text-ink',
                          inSelected ? 'bg-money-subtle text-ink' : inMapped ? 'bg-subtle text-ink' : isHeader ? 'bg-subtle' : 'text-ink-2',
                        )}
                      >
                        {text}
                      </td>
                    )
                  })}
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>
      <p id={instructionsId} className="border-t border-line px-3 py-1.5 text-[11px] text-ink-3">
        {t('kit.spreadsheet.instructions')}
      </p>
    </div>
  )
}
