/**
 * Business-day arithmetic on the seed's EG calendar (SPEC 2.2 and 6.5), so a tour can say what the API should answer
 * ("2026-12-02 plus 10 business days") without hard-coding the result. Dates are ISO `YYYY-MM-DD` strings and the
 * arithmetic runs in UTC, so no time zone or DST can shift a day.
 */

export type BusinessCalendar = {
  code: string
  /** ISO weekdays that are weekend days (1 = Monday .. 7 = Sunday). */
  weekendIsoDays: readonly number[]
  holidays: ReadonlySet<string>
}

/**
 * Egypt: weekend Friday and Saturday; public holidays 2026-2027 exactly as seeded (SPEC 6.5: "verify per client", the
 * lunar dates are estimates). Keep in sync with the seed calendar; the generator uses the same list.
 */
export const EG_CALENDAR: BusinessCalendar = {
  code: 'EG',
  weekendIsoDays: [5, 6],
  holidays: new Set([
    ...['01-07', '01-25', '03-20', '03-21', '03-22', '04-12', '04-13', '04-25', '05-01', '05-26', '05-27', '05-28', '05-29',
      '06-16', '06-30', '07-23', '08-25', '10-06'].map((day) => `2026-${day}`),
    ...['01-07', '01-25', '03-09', '03-10', '03-11', '04-25', '05-01', '05-02', '05-16', '05-17', '05-18', '05-19', '06-06',
      '06-30', '07-23', '08-15', '10-06'].map((day) => `2027-${day}`),
  ]),
}

const ISO_DATE = /^(\d{4})-(\d{2})-(\d{2})$/
const DAY_MS = 86_400_000

function toUtcMillis(date: string): number {
  const match = ISO_DATE.exec(date)
  if (!match) throw new RangeError(`Not an ISO date (YYYY-MM-DD): ${date}`)
  const millis = Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]))
  if (new Date(millis).toISOString().slice(0, 10) !== date) throw new RangeError(`Not a calendar date: ${date}`)
  return millis
}

function fromUtcMillis(millis: number): string {
  return new Date(millis).toISOString().slice(0, 10)
}

/** ISO weekday of a date: 1 = Monday .. 7 = Sunday. */
export function isoWeekday(date: string): number {
  const day = new Date(toUtcMillis(date)).getUTCDay()
  return day === 0 ? 7 : day
}

export function isBusinessDay(date: string, calendar: BusinessCalendar = EG_CALENDAR): boolean {
  return !calendar.weekendIsoDays.includes(isoWeekday(date)) && !calendar.holidays.has(date)
}

/** `n` business days after `date` (before it when `n` is negative), like `platform_add_business_days`. */
export function addBusinessDays(date: string, n: number, calendar: BusinessCalendar = EG_CALENDAR): string {
  if (!Number.isInteger(n)) throw new RangeError(`Business days must be an integer: ${n}`)
  let millis = toUtcMillis(date)
  const step = n >= 0 ? 1 : -1
  let remaining = Math.abs(n)
  while (remaining > 0) {
    millis += step * DAY_MS
    if (isBusinessDay(fromUtcMillis(millis), calendar)) remaining -= 1
  }
  return fromUtcMillis(millis)
}

/**
 * Business days in (from, to], negative when `to` is before `from`, like `platform_business_days_between`
 * (exclusive of `from`, inclusive of `to`).
 */
export function businessDaysBetween(from: string, to: string, calendar: BusinessCalendar = EG_CALENDAR): number {
  const start = toUtcMillis(from)
  const end = toUtcMillis(to)
  if (end === start) return 0
  const [low, high, sign] = end > start ? [start, end, 1] : [end, start, -1]
  let count = 0
  for (let millis = low + DAY_MS; millis <= high; millis += DAY_MS) {
    if (isBusinessDay(fromUtcMillis(millis), calendar)) count += 1
  }
  return sign * count
}
