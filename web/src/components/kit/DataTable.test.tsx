// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { type DataTableColumn, DataTable, type DataTableSort } from '@/components/kit/DataTable'
import { stubLayout } from '@/test/dom'

type Line = { id: string; name: string; amount: number }

const LINES: Line[] = Array.from({ length: 50 }, (_, index) => ({ id: `L${index}`, name: `Line ${index}`, amount: index * 100 }))

const COLUMNS: DataTableColumn<Line>[] = [
  { id: 'name', header: 'Name', cell: (line) => line.name, sortable: true },
  { id: 'amount', header: 'Amount', numeric: true, cell: (line) => <button type="button">{line.amount}</button> },
]

let restore: () => void
beforeAll(() => {
  // A 360 px viewport: rows of 36 px, so about 9 rows plus overscan are rendered.
  restore = stubLayout({ height: 360 })
})
afterAll(() => restore())
afterEach(cleanup)

function renderTable(props: Partial<Parameters<typeof DataTable<Line>>[0]> = {}) {
  return render(<DataTable<Line> label="Bank lines" columns={COLUMNS} rows={LINES} getRowId={(line) => line.id} maxHeight={360} {...props} />)
}

const activeIndex = () => (document.activeElement as HTMLElement | null)?.dataset.index

function row(index: number): HTMLElement {
  const element = document.querySelector<HTMLElement>(`tr[data-index="${index}"]`)
  if (!element) throw new Error(`row ${index} is not rendered`)
  return element
}

describe('DataTable', () => {
  it('renders a real table with row counts for screen readers and virtualizes long lists', () => {
    renderTable()
    const table = screen.getByRole('table', { name: 'Bank lines' })
    expect(table.getAttribute('aria-rowcount')).toBe('51')
    const rendered = table.querySelectorAll('tbody tr[data-index]')
    expect(rendered.length).toBeGreaterThan(5)
    expect(rendered.length).toBeLessThan(LINES.length)
    expect(row(0).getAttribute('aria-rowindex')).toBe('2')
  })

  it('never lets a flexible column collapse: the table scrolls sideways below the columns\' floors', () => {
    renderTable({
      columns: [
        { id: 'name', header: 'Name', width: 300, cell: (line) => line.name },
        { id: 'note', header: 'Note', cell: () => 'note' }, // flexible, default floor 160
        { id: 'amount', header: 'Amount', numeric: true, minWidth: 120, cell: (line) => line.amount },
      ],
    })
    expect(screen.getByRole('table').style.minWidth).toBe('580px')
  })

  it('is one tab stop: only the active row is focusable', () => {
    renderTable()
    expect(row(0).tabIndex).toBe(0)
    expect(row(1).tabIndex).toBe(-1)
  })

  it('moves between rows with the arrows, j / k, Home and PageDown', async () => {
    renderTable()
    row(0).focus()
    fireEvent.keyDown(row(0), { key: 'ArrowDown' })
    await waitFor(() => expect(activeIndex()).toBe('1'))
    fireEvent.keyDown(row(1), { key: 'j' })
    await waitFor(() => expect(activeIndex()).toBe('2'))
    fireEvent.keyDown(row(2), { key: 'k' })
    await waitFor(() => expect(activeIndex()).toBe('1'))
    expect(row(1).tabIndex).toBe(0)
    expect(row(0).tabIndex).toBe(-1)
    fireEvent.keyDown(row(1), { key: 'Home' })
    await waitFor(() => expect(activeIndex()).toBe('0'))
    // Page size: floor(360 / 36) - 2 = 8 rows.
    fireEvent.keyDown(row(0), { key: 'PageDown' })
    await waitFor(() => expect(activeIndex()).toBe('8'))
  })

  it('End scrolls the last row into the virtual window and focuses it', async () => {
    renderTable()
    row(0).focus()
    expect(document.querySelector('tr[data-index="49"]')).toBeNull()
    fireEvent.keyDown(row(0), { key: 'End' })
    await waitFor(() => expect(activeIndex()).toBe('49'))
    expect(row(49).getAttribute('aria-rowindex')).toBe('51')
  })

  it('activates a row with Enter or a click, but not from a control inside a cell', () => {
    const onRowActivate = vi.fn()
    renderTable({ onRowActivate })
    row(3).focus()
    fireEvent.keyDown(row(3), { key: 'Enter' })
    expect(onRowActivate).toHaveBeenLastCalledWith(LINES[3], 3)
    fireEvent.click(within(row(4)).getByText('Line 4'))
    expect(onRowActivate).toHaveBeenLastCalledWith(LINES[4], 4)
    onRowActivate.mockClear()
    const button = within(row(5)).getByRole('button', { name: '500' })
    fireEvent.click(button)
    fireEvent.keyDown(button, { key: 'ArrowDown' })
    fireEvent.keyDown(button, { key: 'Enter' })
    expect(onRowActivate).not.toHaveBeenCalled()
  })

  it('marks the selected row as current', () => {
    renderTable({ selectedRowId: 'L2' })
    expect(row(2).getAttribute('aria-current')).toBe('true')
    expect(row(1).getAttribute('aria-current')).toBeNull()
  })

  it('cycles sorting ascending, descending, none and reports aria-sort', () => {
    const onSortChange = vi.fn()
    const { rerender } = renderTable({ sort: null, onSortChange })
    const header = screen.getByRole('columnheader', { name: 'Name' })
    expect(header.getAttribute('aria-sort')).toBe('none')
    fireEvent.click(within(header).getByRole('button'))
    expect(onSortChange).toHaveBeenLastCalledWith({ columnId: 'name', direction: 'asc' })
    const asc: DataTableSort = { columnId: 'name', direction: 'asc' }
    rerender(<DataTable<Line> label="Bank lines" columns={COLUMNS} rows={LINES} getRowId={(line) => line.id} maxHeight={360} sort={asc} onSortChange={onSortChange} />)
    expect(screen.getByRole('columnheader', { name: 'Name' }).getAttribute('aria-sort')).toBe('ascending')
    fireEvent.click(within(screen.getByRole('columnheader', { name: 'Name' })).getByRole('button'))
    expect(onSortChange).toHaveBeenLastCalledWith({ columnId: 'name', direction: 'desc' })
  })

  it('shows the empty state, and Load more for cursor pages', () => {
    const onLoadMore = vi.fn()
    const { rerender } = renderTable({ rows: [], empty: { title: 'No bank lines yet' } })
    expect(screen.getByText('No bank lines yet')).toBeTruthy()
    rerender(
      <DataTable<Line> label="Bank lines" columns={COLUMNS} rows={LINES.slice(0, 3)} getRowId={(line) => line.id} maxHeight={360} hasMore onLoadMore={onLoadMore} />,
    )
    fireEvent.click(screen.getByRole('button', { name: 'Load more' }))
    expect(onLoadMore).toHaveBeenCalledOnce()
  })
})
