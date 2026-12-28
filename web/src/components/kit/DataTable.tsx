import { type ColumnDef, tableFeatures, useTable } from '@tanstack/react-table'
import { useVirtualizer } from '@tanstack/react-virtual'
import { ArrowDown, ArrowUp, ArrowUpDown, type LucideIcon } from 'lucide-react'
import { type KeyboardEvent, type MouseEvent, type ReactNode, useEffect, useMemo, useRef, useState } from 'react'
import { nextRowIndex } from '@/components/kit/data-table-keys'
import { EmptyState } from '@/components/kit/EmptyState'
import { ProblemAlert } from '@/components/kit/ProblemAlert'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { Spinner } from '@/components/ui/spinner'
import { t } from '@/i18n'
import { formatNumber } from '@/lib/format'
import { cn } from '@/lib/utils'

export type DataTableColumn<T> = {
  id: string
  /** Column title (plain text: it is also the accessible name of the column). */
  header: string
  cell: (row: T, index: number) => ReactNode
  /** Amounts and counts: end-aligned, tabular, no wrapping. */
  numeric?: boolean
  align?: 'start' | 'center' | 'end'
  /** Fixed width in px; columns without one share the rest. */
  width?: number
  /** Floor in px for a column without a fixed width (default 160): below it the table scrolls sideways instead. */
  minWidth?: number
  /** Server-side sorting: the header becomes a button and `onSortChange` receives the column id. */
  sortable?: boolean
  className?: string
  headerClassName?: string
}

const FLEX_COLUMN_MIN = 160

/** Fixed columns at their width, flexible ones at their floor: a flexible column never collapses to nothing. */
function tableMinWidth(columns: readonly { width?: number; minWidth?: number }[]): number {
  return columns.reduce((sum, column) => sum + (column.width ?? column.minWidth ?? FLEX_COLUMN_MIN), 0)
}

export type DataTableSort = { columnId: string; direction: 'asc' | 'desc' }

export type DataTableEmpty = { title: string; description?: ReactNode; action?: ReactNode; icon?: LucideIcon }

export type DataTableProps<T> = {
  columns: readonly DataTableColumn<T>[]
  rows: readonly T[]
  getRowId: (row: T) => string
  /** Accessible name of the table ("Bank lines"). */
  label: string
  loading?: boolean
  error?: unknown
  onRetry?: () => void
  empty?: DataTableEmpty
  /** Cursor pagination: more rows exist after the loaded ones. */
  hasMore?: boolean
  onLoadMore?: () => void
  loadingMore?: boolean
  /** Total row count when the API knows it (offset pages); used for aria-rowcount and the footer. */
  totalCount?: number
  /** Enter on a focused row, or a click on it. */
  onRowActivate?: (row: T, index: number) => void
  /** The row whose detail is open (highlighted, aria-current). */
  selectedRowId?: string | null
  sort?: DataTableSort | null
  onSortChange?: (sort: DataTableSort | null) => void
  /** Totals row pinned to the bottom, keyed by column id. */
  totals?: Partial<Record<string, ReactNode>>
  /** Row height in px (compact 36 by default). */
  rowHeight?: number
  /** Height of the scroll area; rows beyond it are virtualized. */
  maxHeight?: number | string
  rowTestId?: (row: T) => string
  className?: string
  'data-testid'?: string
}

type ColumnMeta = { numeric: boolean; align: 'start' | 'center' | 'end' }

const features = tableFeatures({ columnMeta: {} as ColumnMeta })
type Features = typeof features

const SKELETON_ROWS = 8
const INTERACTIVE = 'a, button, input, select, textarea, label, [role="button"], [role="checkbox"], [role="menuitem"]'

function alignClass(align: 'start' | 'center' | 'end'): string {
  return align === 'end' ? 'text-end' : align === 'center' ? 'text-center' : 'text-start'
}

function nextSort(current: DataTableSort | null | undefined, columnId: string): DataTableSort | null {
  if (!current || current.columnId !== columnId) return { columnId, direction: 'asc' }
  if (current.direction === 'asc') return { columnId, direction: 'desc' }
  return null
}

/**
 * The kit's table for every list in the back office.
 *
 * - Real table semantics (<table>, <th scope="col">, aria-sort, aria-rowcount / aria-rowindex), so screen readers
 *   announce rows and columns even though only the rows in view are rendered (TanStack Virtual).
 * - Sticky header, numeric columns end-aligned with tabular figures, compact 36 px rows.
 * - Keyboard: rows are one tab stop (roving tabindex); ArrowDown/ArrowUp or J/K move, Home/End jump, PageUp/PageDown
 *   move a screen, Enter activates the row.
 * - Cursor pagination with an explicit "Load more" button; loading, empty and error states built in.
 */
export function DataTable<T>({
  columns,
  rows,
  getRowId,
  label,
  loading = false,
  error,
  onRetry,
  empty,
  hasMore = false,
  onLoadMore,
  loadingMore = false,
  totalCount,
  onRowActivate,
  selectedRowId,
  sort,
  onSortChange,
  totals,
  rowHeight = 36,
  maxHeight = 'min(68vh, 720px)',
  rowTestId,
  className,
  ...props
}: DataTableProps<T>) {
  const scrollRef = useRef<HTMLDivElement>(null)
  const bodyRef = useRef<HTMLTableSectionElement>(null)
  const focusPending = useRef(false)
  const [activeIndex, setActiveIndex] = useState(-1)

  const defs = useMemo<ColumnDef<Features, T, unknown>[]>(
    () =>
      columns.map((column) => ({
        id: column.id,
        header: column.header,
        cell: (context) => column.cell(context.row.original, context.row.index),
        meta: { numeric: column.numeric ?? false, align: column.align ?? (column.numeric ? 'end' : 'start') },
      })),
    [columns],
  )

  const table = useTable({
    features,
    columns: defs,
    data: rows as T[],
    getRowId: (row: T) => getRowId(row),
  })
  const tableRows = table.getRowModel().rows
  const headers = table.getHeaderGroups()[0]?.headers ?? []

  const initialHeight = typeof maxHeight === 'number' ? maxHeight : 480
  const virtualizer = useVirtualizer({
    count: tableRows.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => rowHeight,
    overscan: 10,
    paddingStart: rowHeight,
    scrollPaddingStart: rowHeight,
    initialRect: { width: 0, height: initialHeight },
  })
  const virtualRows = virtualizer.getVirtualItems()
  const paddingTop = virtualRows.length > 0 ? virtualRows[0].start - rowHeight : 0
  const paddingBottom = virtualRows.length > 0 ? virtualizer.getTotalSize() - virtualRows[virtualRows.length - 1].end : 0

  // Keep the active row inside the data when rows go away (a filter, a refetch).
  const current = activeIndex >= tableRows.length ? tableRows.length - 1 : activeIndex
  const tabStop = current >= 0 ? current : 0

  // Focus the active row once it is rendered (it may first need to be scrolled into the virtual window).
  useEffect(() => {
    if (!focusPending.current || current < 0) return
    const row = bodyRef.current?.querySelector<HTMLElement>(`tr[data-index="${current}"]`)
    if (row) {
      focusPending.current = false
      row.focus({ preventScroll: true })
    }
  })

  const moveTo = (index: number) => {
    focusPending.current = true
    setActiveIndex(index)
    virtualizer.scrollToIndex(index, { align: 'auto' })
  }

  const onKeyDown = (event: KeyboardEvent<HTMLTableSectionElement>) => {
    const target = event.target as HTMLElement
    if (target.tagName !== 'TR') return // keys inside a cell's own control belong to that control
    if (event.altKey || event.ctrlKey || event.metaKey) return
    const index = Number(target.dataset.index)
    if (event.key === 'Enter' && onRowActivate) {
      const row = tableRows[index]
      if (row) {
        event.preventDefault()
        onRowActivate(row.original, index)
      }
      return
    }
    const viewport = scrollRef.current?.clientHeight ?? 0
    const pageSize = Math.max(1, Math.floor(viewport / rowHeight) - 2)
    const next = nextRowIndex(event.key, Number.isNaN(index) ? current : index, tableRows.length, pageSize)
    if (next === null) return
    event.preventDefault()
    moveTo(next)
  }

  const onRowClick = (event: MouseEvent<HTMLTableRowElement>, index: number) => {
    setActiveIndex(index)
    if (!onRowActivate) return
    if ((event.target as HTMLElement).closest(INTERACTIVE)) return
    const row = tableRows[index]
    if (row) onRowActivate(row.original, index)
  }

  const showSkeleton = loading && rows.length === 0
  const showEmpty = !loading && !error && rows.length === 0
  const rowCount = totalCount ?? (hasMore ? undefined : rows.length)

  return (
    <div className={cn('panel flex min-w-0 flex-col overflow-hidden', className)} data-testid={props['data-testid']}>
      {error ? <ProblemAlert error={error} onRetry={onRetry} className="m-2" /> : null}
      <div ref={scrollRef} className="scroll-thin relative min-h-0 overflow-auto overscroll-contain" style={{ maxHeight }}>
        <table
          aria-label={label}
          aria-rowcount={rowCount === undefined ? -1 : rowCount + 1}
          aria-busy={loading || undefined}
          className="w-full table-fixed border-separate border-spacing-0 text-[13px]"
          style={{ minWidth: tableMinWidth(columns) }}
        >
          <colgroup>
            {columns.map((column) => (
              <col key={column.id} style={column.width ? { width: column.width } : undefined} />
            ))}
          </colgroup>
          <thead className="sticky top-0 z-10">
            <tr aria-rowindex={1}>
              {headers.map((header, columnIndex) => {
                const column = columns[columnIndex]
                const meta = header.column.columnDef.meta
                const align = meta?.align ?? 'start'
                const sorted = sort?.columnId === column.id ? sort.direction : null
                const sortable = Boolean(column.sortable && onSortChange)
                return (
                  <th
                    key={header.id}
                    scope="col"
                    aria-sort={sortable ? (sorted === 'asc' ? 'ascending' : sorted === 'desc' ? 'descending' : 'none') : undefined}
                    style={{ height: rowHeight }}
                    className={cn(
                      'border-b border-line-strong bg-subtle px-3 text-xs font-medium whitespace-nowrap text-ink-2',
                      alignClass(align),
                      column.headerClassName,
                    )}
                  >
                    {sortable ? (
                      <button
                        type="button"
                        onClick={() => onSortChange?.(nextSort(sort, column.id))}
                        className={cn(
                          'inline-flex max-w-full items-center gap-1 rounded-sm outline-none hover:text-ink focus-visible:ring-2 focus-visible:ring-ring/40',
                          align === 'end' && 'flex-row-reverse',
                        )}
                      >
                        <span className="truncate">
                          <table.FlexRender header={header} />
                        </span>
                        {sorted === 'asc' ? (
                          <ArrowUp aria-hidden className="size-3.5 shrink-0 text-ink" />
                        ) : sorted === 'desc' ? (
                          <ArrowDown aria-hidden className="size-3.5 shrink-0 text-ink" />
                        ) : (
                          <ArrowUpDown aria-hidden className="size-3.5 shrink-0 text-ink-3" />
                        )}
                      </button>
                    ) : (
                      <span className="block truncate">
                        <table.FlexRender header={header} />
                      </span>
                    )}
                  </th>
                )
              })}
            </tr>
          </thead>
          <tbody ref={bodyRef} onKeyDown={onKeyDown} data-active-row={current >= 0 ? current : undefined}>
            {showSkeleton
              ? Array.from({ length: SKELETON_ROWS }, (_, index) => (
                  <tr key={`skeleton-${index}`} aria-hidden>
                    {columns.map((column) => (
                      <td key={column.id} style={{ height: rowHeight }} className="border-b border-line px-3">
                        <Skeleton className={cn('h-3 bg-subtle', column.numeric ? 'ms-auto w-16' : 'w-3/4')} />
                      </td>
                    ))}
                  </tr>
                ))
              : null}
            {paddingTop > 0 ? (
              <tr aria-hidden data-spacer="top">
                <td colSpan={columns.length} style={{ height: paddingTop, padding: 0, border: 0 }} />
              </tr>
            ) : null}
            {virtualRows.map((virtualRow) => {
              const row = tableRows[virtualRow.index]
              if (!row) return null
              const index = virtualRow.index
              const selected = selectedRowId != null && row.id === selectedRowId
              return (
                <tr
                  key={row.id}
                  data-index={index}
                  data-row-id={row.id}
                  data-testid={rowTestId?.(row.original)}
                  aria-rowindex={index + 2}
                  aria-current={selected || undefined}
                  tabIndex={index === tabStop ? 0 : -1}
                  onClick={(event) => onRowClick(event, index)}
                  onFocus={(event) => {
                    if (event.target === event.currentTarget && index !== current) setActiveIndex(index)
                  }}
                  className={cn(
                    'group/row outline-none',
                    onRowActivate && 'cursor-pointer',
                    selected ? 'bg-money-subtle' : 'hover:bg-hover',
                    'focus-visible:bg-hover focus-visible:shadow-[inset_2px_0_0_var(--money)]',
                  )}
                >
                  {row.getAllCells().map((cell, columnIndex) => {
                    const column = columns[columnIndex]
                    const meta = cell.column.columnDef.meta
                    return (
                      <td
                        key={cell.id}
                        data-align={meta?.align}
                        style={{ height: rowHeight }}
                        className={cn(
                          'truncate border-b border-line px-3 text-ink',
                          alignClass(meta?.align ?? 'start'),
                          meta?.numeric && 'whitespace-nowrap tabular-nums',
                          column?.className,
                        )}
                      >
                        <table.FlexRender cell={cell} />
                      </td>
                    )
                  })}
                </tr>
              )
            })}
            {paddingBottom > 0 ? (
              <tr aria-hidden data-spacer="bottom">
                <td colSpan={columns.length} style={{ height: paddingBottom, padding: 0, border: 0 }} />
              </tr>
            ) : null}
          </tbody>
          {totals && rows.length > 0 ? (
            <tfoot className="sticky bottom-0 z-10">
              <tr>
                {columns.map((column) => (
                  <td
                    key={column.id}
                    style={{ height: rowHeight }}
                    className={cn(
                      'border-t border-line-strong bg-surface px-3 font-semibold whitespace-nowrap text-ink',
                      alignClass(column.align ?? (column.numeric ? 'end' : 'start')),
                      column.numeric && 'tabular-nums',
                    )}
                  >
                    {totals[column.id] ?? null}
                  </td>
                ))}
              </tr>
            </tfoot>
          ) : null}
        </table>
        {showSkeleton ? (
          <span role="status" className="sr-only">
            {t('kit.table.loading')}
          </span>
        ) : null}
        {showEmpty ? (
          <EmptyState
            variant="bare"
            icon={empty?.icon}
            title={empty?.title ?? t('kit.table.emptyTitle')}
            description={empty?.description}
            action={empty?.action}
          />
        ) : null}
      </div>
      {rows.length > 0 || hasMore ? (
        <div className="flex min-h-10 items-center justify-between gap-3 border-t border-line bg-surface px-3 py-1.5 text-xs text-ink-3">
          <span role="status" className="tabular-nums">
            {totalCount !== undefined
              ? t('kit.table.countOfTotal', { shown: formatNumber(rows.length), total: formatNumber(totalCount) })
              : t('kit.table.count', { count: rows.length })}
          </span>
          {hasMore && onLoadMore ? (
            <Button type="button" variant="outline" size="sm" onClick={onLoadMore} disabled={loadingMore} aria-busy={loadingMore || undefined}>
              {loadingMore ? <Spinner className="size-3.5" /> : null}
              {loadingMore ? t('kit.table.loadingMore') : t('kit.table.loadMore')}
            </Button>
          ) : null}
        </div>
      ) : null}
    </div>
  )
}
