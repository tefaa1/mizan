// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { useState } from 'react'
import { afterEach, describe, expect, it } from 'vitest'
import { type CellValue, type MergedRegion, SpreadsheetGrid } from '@/components/kit/SpreadsheetGrid'

afterEach(cleanup)

const CELLS: CellValue[][] = [
  ['Swift Courier statement (simulated)', null, null, null],
  ['#', 'رقم الشحنة', 'COD', 'Fee'],
  [1, 'SWC-1', '1,250.00', '35.00'],
  [2, 'SWC-2', '845.50', '35.00'],
  ['Total', null, '2,095.50', '70.00'],
]

const MERGES: MergedRegion[] = [
  { row: 0, col: 0, rowSpan: 1, colSpan: 4 },
  { row: 4, col: 0, rowSpan: 1, colSpan: 2 },
]

/** The mapper's usage: controlled column selection and header rows. */
function Harness({ initialColumns = [] as number[], initialHeaders = [] as number[], multiple = true }) {
  const [columns, setColumns] = useState<number[]>(initialColumns)
  const [headers, setHeaders] = useState<number[]>(initialHeaders)
  return (
    <>
      <SpreadsheetGrid
        label="Raw cells"
        cells={CELLS}
        merges={MERGES}
        selectedColumns={columns}
        onSelectedColumnsChange={setColumns}
        headerRows={headers}
        onHeaderRowsChange={setHeaders}
        mappedColumns={{ 1: 'AWB' }}
        multiple={multiple}
      />
      <output data-testid="columns">{columns.join(',')}</output>
      <output data-testid="headers">{headers.join(',')}</output>
    </>
  )
}

const at = (row: number, col: number) => {
  const element = document.querySelector<HTMLElement>(`[data-pos="${row}:${col}"]`)
  if (!element) throw new Error(`no cell at ${row}:${col}`)
  return element
}
const columns = () => screen.getByTestId('columns').textContent
const headers = () => screen.getByTestId('headers').textContent

describe('SpreadsheetGrid', () => {
  it('renders merged regions once, with their spans, and skips the covered cells', () => {
    render(<Harness />)
    const grid = screen.getByRole('grid', { name: 'Raw cells' })
    expect(grid.getAttribute('aria-rowcount')).toBe('6')
    expect(grid.getAttribute('aria-colcount')).toBe('5')
    const title = at(0, 0)
    expect(title.getAttribute('colspan')).toBe('4')
    expect(title.getAttribute('data-merged')).toBe('1x4')
    expect(document.querySelector('[data-pos="0:1"]')).toBeNull()
    expect(at(4, 0).getAttribute('colspan')).toBe('2')
    expect(document.querySelector('[data-pos="4:1"]')).toBeNull()
    // Arabic and other text cells keep their own direction.
    expect(at(1, 1).getAttribute('dir')).toBe('auto')
  })

  it('labels columns with their letter and the mapped field', () => {
    render(<Harness />)
    expect(screen.getByRole('columnheader', { name: 'Column A' })).toBeTruthy()
    expect(screen.getByRole('columnheader', { name: 'Column B, mapped to AWB' })).toBeTruthy()
  })

  it('selects columns by clicking their letter (several, sorted), and marks the cells in them', () => {
    render(<Harness />)
    fireEvent.click(screen.getByRole('columnheader', { name: 'Column D' }))
    fireEvent.click(screen.getByRole('columnheader', { name: 'Column B, mapped to AWB' }))
    expect(columns()).toBe('1,3')
    expect(screen.getByRole('columnheader', { name: 'Column D' }).getAttribute('aria-selected')).toBe('true')
    expect(at(2, 1).getAttribute('aria-selected')).toBe('true')
    expect(at(2, 2).getAttribute('aria-selected')).toBe('false')
    // A merged cell is selected when any column it spans is.
    expect(at(0, 0).getAttribute('aria-selected')).toBe('true')
    fireEvent.click(screen.getByRole('columnheader', { name: 'Column D' }))
    expect(columns()).toBe('1')
  })

  it('replaces the selection in single-column mode', () => {
    render(<Harness multiple={false} />)
    fireEvent.click(screen.getByRole('columnheader', { name: 'Column A' }))
    fireEvent.click(screen.getByRole('columnheader', { name: 'Column C' }))
    expect(columns()).toBe('2')
  })

  it('marks header rows by clicking the row number', () => {
    render(<Harness />)
    fireEvent.click(screen.getByRole('rowheader', { name: 'Row 2' }))
    expect(headers()).toBe('1')
    expect(screen.getByRole('rowheader', { name: 'Row 2, header row' }).getAttribute('aria-selected')).toBe('true')
  })

  it('moves focus with the arrows, one stop per merged region', () => {
    render(<Harness />)
    at(2, 2).focus()
    fireEvent.keyDown(at(2, 2), { key: 'ArrowUp' })
    expect(document.activeElement).toBe(at(1, 2))
    fireEvent.keyDown(at(1, 2), { key: 'ArrowUp' })
    expect(document.activeElement).toBe(at(0, 0))
    fireEvent.keyDown(at(0, 0), { key: 'ArrowUp' })
    expect(document.activeElement).toBe(at(-1, 0))
    fireEvent.keyDown(at(-1, 0), { key: 'End' })
    expect(document.activeElement).toBe(at(-1, 3))
    expect(at(-1, 3).tabIndex).toBe(0)
    fireEvent.keyDown(at(-1, 3), { key: 'ArrowDown' })
    expect(document.activeElement).toBe(at(0, 0))
    fireEvent.keyDown(at(0, 0), { key: 'ArrowLeft' })
    expect(document.activeElement).toBe(at(0, -1))
  })

  it('selects with the keyboard: Space on a letter, Ctrl+Space and Shift+Space in a cell, Enter on a row number', () => {
    render(<Harness />)
    fireEvent.keyDown(at(-1, 2), { key: ' ' })
    expect(columns()).toBe('2')
    fireEvent.keyDown(at(3, 3), { key: ' ', ctrlKey: true })
    expect(columns()).toBe('2,3')
    fireEvent.keyDown(at(1, 0), { key: ' ', shiftKey: true })
    expect(headers()).toBe('1')
    fireEvent.keyDown(at(3, -1), { key: 'Enter' })
    expect(headers()).toBe('1,3')
    // A plain Space in a cell does nothing.
    fireEvent.keyDown(at(2, 0), { key: ' ' })
    expect(columns()).toBe('2,3')
  })
})
