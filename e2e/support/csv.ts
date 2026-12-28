/**
 * CSV reading for downloaded files (evidence CSV, journal export) and the CSV-injection check of PRODUCT R1 step 10:
 * "no cell starts with an unescaped `=`, `+`, `-` or `@`". Pure functions, covered by `tests/helpers.spec.ts`.
 */

/** Characters that make a spreadsheet treat a cell as a formula (OWASP "CSV Injection": = + - @ tab CR). */
export const FORMULA_TRIGGERS: readonly string[] = ['=', '+', '-', '@', '\t', '\r']

/** The conventional escape: a leading apostrophe makes spreadsheets read the cell as text. */
export const ESCAPE_PREFIX = "'"

export type CsvOptions = {
  /** Field delimiter; by default the most frequent of `,` `;` and tab on the first line outside quotes. */
  delimiter?: string
}

/**
 * RFC 4180 parser: quoted fields with `""` escapes and embedded delimiters or line breaks, CRLF/LF/CR line endings,
 * an optional UTF-8 BOM. Returns rows of raw cell values (quotes removed). A trailing line break adds no empty row.
 */
export function parseCsv(text: string, options: CsvOptions = {}): string[][] {
  const source = text.startsWith('﻿') ? text.slice(1) : text
  const delimiter = options.delimiter ?? detectDelimiter(source)
  const rows: string[][] = []
  let row: string[] = []
  let cell = ''
  let quoted = false
  let i = 0
  while (i < source.length) {
    const ch = source[i]
    if (quoted) {
      if (ch === '"') {
        if (source[i + 1] === '"') {
          cell += '"'
          i += 2
          continue
        }
        quoted = false
        i += 1
        continue
      }
      cell += ch
      i += 1
      continue
    }
    if (ch === '"' && cell === '') {
      quoted = true
      i += 1
      continue
    }
    if (ch === delimiter) {
      row.push(cell)
      cell = ''
      i += 1
      continue
    }
    if (ch === '\r' || ch === '\n') {
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
      i += ch === '\r' && source[i + 1] === '\n' ? 2 : 1
      continue
    }
    cell += ch
    i += 1
  }
  if (quoted) throw new SyntaxError('CSV ends inside a quoted field')
  if (cell !== '' || row.length > 0) {
    row.push(cell)
    rows.push(row)
  }
  return rows
}

function detectDelimiter(source: string): string {
  const counts = new Map<string, number>([[',', 0], [';', 0], ['\t', 0]])
  let quoted = false
  for (const ch of source) {
    if (ch === '"') quoted = !quoted
    else if (!quoted && (ch === '\n' || ch === '\r')) break
    else if (!quoted && counts.has(ch)) counts.set(ch, (counts.get(ch) ?? 0) + 1)
  }
  let best = ','
  for (const [candidate, count] of counts) if (count > (counts.get(best) ?? 0)) best = candidate
  return best
}

export type UnsafeCell = {
  /** 1-based row number in the file (the header is row 1). */
  row: number
  /** 1-based column number. */
  column: number
  /** Header of the column when the file has one. */
  header: string | undefined
  value: string
}

/**
 * The cells a spreadsheet would run as a formula: those whose first character is `=`, `+`, `-` or `@` (or tab or
 * carriage return, which OWASP lists too) without the escaping apostrophe. CSV quoting is not escaping:
 * `"=HYPERLINK(...)"` is still a formula once opened. An empty result means the file is safe:
 * `expect(csvCellsSafe(text)).toEqual([])`.
 *
 * Strict on purpose: a plain negative number such as `-125.50` is reported too, because the product rule names the
 * characters, not formulas. If a module decides to export plain numbers unescaped, pass `allowPlainNumbers` and record
 * the decision.
 */
export function csvCellsSafe(text: string, options: CsvOptions & { allowPlainNumbers?: boolean } = {}): UnsafeCell[] {
  const rows = parseCsv(text, options)
  const header = rows[0]
  const unsafe: UnsafeCell[] = []
  rows.forEach((cells, rowIndex) => {
    cells.forEach((value, columnIndex) => {
      if (value === '' || value.startsWith(ESCAPE_PREFIX)) return
      if (!FORMULA_TRIGGERS.includes(value[0])) return
      if (options.allowPlainNumbers && /^[-+]?\d+(?:\.\d+)?$/.test(value)) return
      unsafe.push({ row: rowIndex + 1, column: columnIndex + 1, header: header?.[columnIndex], value })
    })
  })
  return unsafe
}

/** Rows as objects keyed by the header row (first row). Missing trailing cells are empty strings. */
export function csvRecords(text: string, options: CsvOptions = {}): Record<string, string>[] {
  const [header, ...rows] = parseCsv(text, options)
  if (!header) return []
  return rows.map((cells) => Object.fromEntries(header.map((name, index) => [name, cells[index] ?? ''])))
}
