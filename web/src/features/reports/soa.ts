import type { StatementOfAccount } from '@/features/reports/api-types'
import { csvAmount, csvFile, csvText } from '@/features/reports/csv'
import { t, tOr } from '@/i18n'
import { humanize } from '@/lib/format'

/** Helpers of the statement of account (screen, print view, CSV). */

export function documentTypeLabel(type: string | null | undefined): string {
  if (!type) return ''
  return tOr(`reports.doc.${type}`, humanize(type))
}

/** The party's name for headings: English name, else Arabic name, else code. */
export function partyName(soa: Pick<StatementOfAccount, 'partyNameEn' | 'partyNameAr' | 'partyCode' | 'partyId'>): string {
  return soa.partyNameEn || soa.partyNameAr || soa.partyCode || soa.partyId
}

/** "soa-SWIFT-2026-11-01-2026-11-30.csv" */
export function statementFileName(soa: StatementOfAccount, extension = 'csv'): string {
  const party = (soa.partyCode || soa.partyId).replace(/[^A-Za-z0-9_-]+/g, '-')
  return `soa-${party}-${soa.from}-${soa.to}.${extension}`
}

/**
 * The statement as CSV: an opening row, one row per line, a closing row. Text cells are formula-escaped (descriptions
 * come from courier files); amounts are plain decimals at the currency's scale.
 */
export function statementCsv(soa: StatementOfAccount): string {
  const money = (minor: number) => csvAmount(minor, soa.currency)
  const header = [
    t('reports.csv.date'),
    t('reports.csv.documentType'),
    t('reports.csv.documentRef'),
    t('reports.csv.description'),
    t('reports.csv.debit'),
    t('reports.csv.credit'),
    t('reports.csv.balance'),
    t('reports.csv.currency'),
  ].map(csvText)
  const rows: string[][] = [header]
  rows.push([csvText(soa.from), csvText(t('reports.csv.opening')), '', '', '', '', money(soa.openingBalanceMinor), csvText(soa.currency)])
  for (const line of soa.lines) {
    rows.push([
      csvText(line.date),
      csvText(documentTypeLabel(line.documentType)),
      csvText(line.documentRef),
      csvText(line.description),
      money(line.debitMinor),
      money(line.creditMinor),
      money(line.balanceMinor),
      csvText(soa.currency),
    ])
  }
  rows.push([csvText(soa.to), csvText(t('reports.csv.closing')), '', '', '', '', money(soa.closingBalanceMinor), csvText(soa.currency)])
  return csvFile(rows)
}

/** Totals of debits and credits: the API's when it sends them, else summed from the lines (integers, exact). */
export function statementTotals(soa: StatementOfAccount): { debitMinor: number; creditMinor: number } {
  return {
    debitMinor: soa.totalDebitMinor ?? soa.lines.reduce((sum, line) => sum + line.debitMinor, 0),
    creditMinor: soa.totalCreditMinor ?? soa.lines.reduce((sum, line) => sum + line.creditMinor, 0),
  }
}
