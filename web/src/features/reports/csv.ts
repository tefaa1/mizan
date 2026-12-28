import { currencyDigits, type MinorAmount, minorToDecimalString } from '@/lib/money'

/**
 * CSV cells a spreadsheet cannot run as formulas, the browser twin of `app.mizan.platform.text.CsvSafe` (PRODUCT 8.9,
 * OWASP "CSV injection"): text that starts (after leading spaces) with = + - @, a tab or a CR, or with an LF, gets a
 * leading apostrophe; amounts are written plainly at the currency's scale (`-150.00`); cells holding a comma, a
 * double quote, a CR or an LF are quoted with inner quotes doubled; rows end with CRLF; a BOM lets Excel read Arabic.
 */

export const CSV_BOM = '﻿'
export const CSV_EOL = '\r\n'

function startsLikeFormula(value: string): boolean {
  let index = 0
  while (index < value.length && value[index] === ' ') index += 1
  if (index === value.length) return false
  const first = value[index]
  return first === '=' || first === '+' || first === '-' || first === '@' || first === '\t' || first === '\r' || (index === 0 && first === '\n')
}

function quoteIfNeeded(value: string): string {
  return /[,"\r\n]/.test(value) ? `"${value.replaceAll('"', '""')}"` : value
}

/** A text cell (anything from a file, a courier or a user): formula-safe and quoted when needed. */
export function csvText(value: string | null | undefined): string {
  if (value === null || value === undefined || value === '') return ''
  return quoteIfNeeded(startsLikeFormula(value) ? `'${value}` : value)
}

/** An amount in minor units, written plainly at the currency's scale: (-15000, EGP) -> `-150.00`. */
export function csvAmount(minor: MinorAmount, currency: string): string {
  return minorToDecimalString(minor, currencyDigits(currency))
}

/** A row of cells already rendered by {@link csvText} / {@link csvAmount}. */
export function csvRow(cells: readonly string[]): string {
  return `${cells.join(',')}${CSV_EOL}`
}

/** A whole file: BOM (default on, for spreadsheets) plus the rows. */
export function csvFile(rows: readonly (readonly string[])[], { bom = true }: { bom?: boolean } = {}): string {
  return `${bom ? CSV_BOM : ''}${rows.map(csvRow).join('')}`
}

/**
 * True when a rendered cell, read back as a spreadsheet reads it, cannot start a formula (the check the tours run on
 * every CSV): empty, apostrophe-led, a plain signed number when `allowNumbers`, or not formula-like.
 */
export function isFormulaSafe(renderedCell: string, allowNumbers: boolean): boolean {
  const cell =
    renderedCell.length >= 2 && renderedCell.startsWith('"') && renderedCell.endsWith('"')
      ? renderedCell.slice(1, -1).replaceAll('""', '"')
      : renderedCell
  if (cell === '' || cell.startsWith("'")) return true
  if (allowNumbers && /^-?\d+(\.\d+)?$/.test(cell)) return true
  return !startsLikeFormula(cell)
}

/** Offers `content` as a file download (CSV built in the browser from data already on screen). */
export function downloadText(fileName: string, content: string, type = 'text/csv;charset=utf-8'): void {
  const url = URL.createObjectURL(new Blob([content], { type }))
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.rel = 'noopener'
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 0)
}
