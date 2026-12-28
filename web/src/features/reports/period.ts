import { formatLocalDate, isLocalDate, UI_LOCALE } from '@/lib/format'

/** Helpers for period codes ("2026-11") and date ranges, shared by the reporting lane's screens. */

const MONTH_CODE = /^(\d{4})-(\d{2})$/

let monthFormatter: Intl.DateTimeFormat | undefined

/** "2026-11" -> "November 2026"; other codes (OPENING) come back unchanged. */
export function monthLabel(code: string): string {
  const match = MONTH_CODE.exec(code)
  if (!match) return code
  const month = Number(match[2])
  if (month < 1 || month > 12) return code
  monthFormatter ??= new Intl.DateTimeFormat(UI_LOCALE, { month: 'long', year: 'numeric', timeZone: 'UTC' })
  return monthFormatter.format(new Date(Date.UTC(Number(match[1]), month - 1, 1)))
}

/** "2026-11" -> {from: "2026-11-01", to: "2026-11-30"}; null for codes that are not months. */
export function periodRange(code: string | null | undefined): { from: string; to: string } | null {
  const match = code ? MONTH_CODE.exec(code) : null
  if (!match) return null
  const year = Number(match[1])
  const month = Number(match[2])
  if (month < 1 || month > 12) return null
  const last = new Date(Date.UTC(year, month, 0)).getUTCDate()
  return { from: `${match[1]}-${match[2]}-01`, to: `${match[1]}-${match[2]}-${String(last).padStart(2, '0')}` }
}

/** "1 Nov 2026 – 2 Dec 2026", or one side when the other is missing. */
export function rangeLabel(from: string | null | undefined, to: string | null | undefined): string {
  const start = isLocalDate(from) ? formatLocalDate(from) : null
  const end = isLocalDate(to) ? formatLocalDate(to) : null
  if (start && end) return `${start} – ${end}`
  return start ?? end ?? ''
}

/**
 * Test-id qualifier from a business key or code, the same rule as the R1 tour's `q()`: lower case, every run of other
 * characters becomes one dash ("journals_balanced" -> "journals-balanced", "SWF-2026 10" -> "swf-2026-10"). UUIDs pass
 * unchanged.
 */
export function testIdQualifier(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
}
