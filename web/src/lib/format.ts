/**
 * Display formatting for Mizan (low level; features use the helpers re-exported by `@/i18n`).
 * - English-first UI (en-GB: "2 Dec 2026", 24-hour clock); Arabic data is rendered as data, never translated.
 * - Instants render in the entity's time zone (Africa/Cairo for the seed entity), set once by the shell from the
 *   demo clock (`setDisplayTimeZone`). Business dates (Java LocalDate, "2026-12-02") are calendar days and never shift.
 * - Money lives in `@/lib/money` (exact minor units).
 */

import { normalizeDigits } from '@/lib/money'

export { normalizeDigits }

export const DEFAULT_TIME_ZONE = 'Africa/Cairo'
export const UI_LOCALE = 'en-GB'

let displayTimeZone = DEFAULT_TIME_ZONE

/** The time zone instants are shown in: the current entity's (from GET /api/demo/clock `entityTimeZone`). */
export function getDisplayTimeZone(): string {
  return displayTimeZone
}

/** Called by the shell when the clock reports the entity's time zone; invalid zones are ignored. */
export function setDisplayTimeZone(timeZone: string | null | undefined): void {
  if (!timeZone) return
  try {
    new Intl.DateTimeFormat(UI_LOCALE, { timeZone })
    displayTimeZone = timeZone
  } catch {
    // Unknown zone: keep the previous one.
  }
}

const formatterCache = new Map<string, Intl.NumberFormat | Intl.DateTimeFormat | Intl.RelativeTimeFormat>()

function cached<T extends Intl.NumberFormat | Intl.DateTimeFormat | Intl.RelativeTimeFormat>(key: string, create: () => T): T {
  let formatter = formatterCache.get(key) as T | undefined
  if (!formatter) {
    formatter = create()
    formatterCache.set(key, formatter)
  }
  return formatter
}

// ---------------------------------------------------------------------------------------------------------
// Text

/** "Laila Farouk" -> "LF"; works for Arabic names too (first letter of the first and last words). */
export function initials(name: string): string {
  const words = name.trim().split(/\s+/).filter(Boolean)
  if (words.length === 0) return '?'
  const letters = words.length === 1 ? [...words[0]].slice(0, 2) : [[...words[0]][0], [...words[words.length - 1]][0]]
  return letters.join('').toUpperCase()
}

/** "DOES_NOT_FOOT" -> "Does not foot", "golive.approved" -> "Golive approved". */
export function humanize(value: string): string {
  const spaced = value.replace(/[_.-]+/g, ' ').trim().toLowerCase()
  return spaced.charAt(0).toUpperCase() + spaced.slice(1)
}

/** First 8 hex digits of a UUID, for dense tables (the full id stays in a title or tooltip). */
export function shortId(id: string | null | undefined): string {
  if (!id) return '—'
  return id.replace(/-/g, '').slice(0, 8)
}

// ---------------------------------------------------------------------------------------------------------
// Numbers

export function formatNumber(value: number | bigint, options: { maximumFractionDigits?: number; minimumFractionDigits?: number } = {}): string {
  const max = options.maximumFractionDigits ?? 3
  const min = options.minimumFractionDigits ?? 0
  return cached(`num:${min}:${max}`, () => new Intl.NumberFormat(UI_LOCALE, { minimumFractionDigits: min, maximumFractionDigits: max })).format(value)
}

/** 0.125 -> "12.5%". */
export function formatPercent(ratio: number, maximumFractionDigits = 1): string {
  return cached(`pct:${maximumFractionDigits}`, () => new Intl.NumberFormat(UI_LOCALE, { style: 'percent', maximumFractionDigits })).format(ratio)
}

/** Basis points as a percentage: 1400 -> "14%", 125 -> "1.25%". */
export function formatBasisPoints(bp: number): string {
  return formatPercent(bp / 10_000, 2)
}

/** Parses a typed number ("1,250", "١٢٫٥"); null when empty or invalid. */
export function parseNumber(input: string): number | null {
  const cleaned = normalizeDigits(input).replace(/[\s,  ]/g, '')
  if (!cleaned || !/^-?(\d+\.?\d*|\.\d+)$/.test(cleaned)) return null
  const value = Number(cleaned)
  return Number.isFinite(value) ? value : null
}

// ---------------------------------------------------------------------------------------------------------
// Dates

export type DateInput = string | number | Date

const LOCAL_DATE = /^\d{4}-\d{2}-\d{2}$/

export function isLocalDate(value: unknown): value is string {
  return typeof value === 'string' && LOCAL_DATE.test(value)
}

/** A bare "YYYY-MM-DD" is a calendar day, not an instant: format it in UTC so it never shifts. */
function zoneFor(input: DateInput, timeZone: string): string {
  return isLocalDate(input) ? 'UTC' : timeZone
}

export function toDate(input: DateInput): Date {
  if (input instanceof Date) return input
  if (isLocalDate(input)) return new Date(`${input}T00:00:00Z`)
  return new Date(input)
}

function isValid(date: Date): boolean {
  return !Number.isNaN(date.getTime())
}

type DateOptions = { timeZone?: string }

/** "2 Dec 2026" */
export function formatDate(input: DateInput | null | undefined, options: DateOptions = {}): string {
  if (input === null || input === undefined || input === '') return '—'
  const date = toDate(input)
  if (!isValid(date)) return String(input)
  const timeZone = zoneFor(input, options.timeZone ?? displayTimeZone)
  return cached(`date:${timeZone}`, () => new Intl.DateTimeFormat(UI_LOCALE, { day: 'numeric', month: 'short', year: 'numeric', timeZone })).format(date)
}

/** "2 Dec 2026, 09:41" (24-hour clock, entity zone). */
export function formatDateTime(input: DateInput | null | undefined, options: DateOptions & { seconds?: boolean } = {}): string {
  if (input === null || input === undefined || input === '') return '—'
  const date = toDate(input)
  if (!isValid(date)) return String(input)
  const timeZone = options.timeZone ?? displayTimeZone
  const seconds = options.seconds ?? false
  return cached(`datetime:${timeZone}:${seconds}`, () =>
    new Intl.DateTimeFormat(UI_LOCALE, {
      day: 'numeric',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      second: seconds ? '2-digit' : undefined,
      hourCycle: 'h23',
      timeZone,
    }),
  ).format(date)
}

/** "09:41" */
export function formatTime(input: DateInput | null | undefined, options: DateOptions & { seconds?: boolean } = {}): string {
  if (input === null || input === undefined || input === '') return '—'
  const date = toDate(input)
  if (!isValid(date)) return String(input)
  const timeZone = options.timeZone ?? displayTimeZone
  const seconds = options.seconds ?? false
  return cached(`time:${timeZone}:${seconds}`, () =>
    new Intl.DateTimeFormat(UI_LOCALE, { hour: '2-digit', minute: '2-digit', second: seconds ? '2-digit' : undefined, hourCycle: 'h23', timeZone }),
  ).format(date)
}

export type LocalDateStyle = 'short' | 'medium' | 'long' | 'weekday'

/**
 * A business date (LocalDate "2026-12-02"):
 * - short   "2 Dec"
 * - medium  "2 Dec 2026"
 * - weekday "Wed 2 Dec 2026"
 * - long    "Wednesday 2 December 2026"
 */
export function formatLocalDate(value: string | null | undefined, style: LocalDateStyle = 'medium'): string {
  if (!value) return '—'
  if (!isLocalDate(value)) return value
  const date = toDate(value)
  if (!isValid(date)) return value
  const options: Record<LocalDateStyle, Intl.DateTimeFormatOptions> = {
    short: { day: 'numeric', month: 'short' },
    medium: { day: 'numeric', month: 'short', year: 'numeric' },
    weekday: { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' },
    long: { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' },
  }
  // en-GB puts a comma after the weekday ("Wed, 2 Dec 2026"); ledgers read better without it.
  return cached(`localdate:${style}`, () => new Intl.DateTimeFormat(UI_LOCALE, { ...options[style], timeZone: 'UTC' }))
    .format(date)
    .replace(',', '')
}

const RELATIVE_STEPS: ReadonlyArray<[limitSeconds: number, unit: Intl.RelativeTimeFormatUnit, secondsPerUnit: number]> = [
  [45 * 60, 'minute', 60],
  [22 * 3600, 'hour', 3600],
  [26 * 86400, 'day', 86400],
  [320 * 86400, 'month', 30 * 86400],
  [Number.POSITIVE_INFINITY, 'year', 365 * 86400],
]

/** "just now", "3 minutes ago", "in 2 hours", "yesterday" (real time: audit and job timestamps). */
export function formatRelative(input: DateInput | null | undefined, now: number = Date.now()): string {
  if (input === null || input === undefined || input === '') return '—'
  const date = toDate(input)
  if (!isValid(date)) return String(input)
  const deltaSeconds = (date.getTime() - now) / 1000
  const abs = Math.abs(deltaSeconds)
  // Server timestamps can run slightly ahead of this browser's clock: anything within a minute ahead counts as now.
  if (deltaSeconds > -45 && deltaSeconds < 60) return 'just now'
  const formatter = cached('relative', () => new Intl.RelativeTimeFormat('en', { numeric: 'auto', style: 'long' }))
  for (const [limit, unit, perUnit] of RELATIVE_STEPS) {
    if (abs < limit) return formatter.format(Math.round(deltaSeconds / perUnit), unit)
  }
  return formatDate(date)
}

/** Compact durations: 90061 -> "1 d 1 h", 2700 -> "45 min", 20 -> "20 s". */
export function formatDuration(totalSeconds: number): string {
  const sign = totalSeconds < 0 ? '−' : ''
  let rest = Math.round(Math.abs(totalSeconds))
  if (rest < 60) return `${sign}${rest} s`
  const days = Math.floor(rest / 86400)
  rest -= days * 86400
  const hours = Math.floor(rest / 3600)
  rest -= hours * 3600
  const minutes = Math.floor(rest / 60)
  const parts: string[] = []
  if (days) parts.push(`${days} d`)
  if (hours) parts.push(`${hours} h`)
  if (minutes && !days) parts.push(`${minutes} min`)
  return `${sign}${parts.join(' ') || '0 min'}`
}

/** "YYYY-MM-DD" for an instant as seen in a time zone (default: the entity's). */
export function toLocalDateString(date: Date, timeZone: string = displayTimeZone): string {
  return cached(`ymd:${timeZone}`, () => new Intl.DateTimeFormat('en-CA', { year: 'numeric', month: '2-digit', day: '2-digit', timeZone })).format(date)
}
