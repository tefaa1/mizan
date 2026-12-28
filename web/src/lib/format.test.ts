import { afterEach, describe, expect, it } from 'vitest'
import {
  DEFAULT_TIME_ZONE,
  formatBasisPoints,
  formatDate,
  formatDateTime,
  formatDuration,
  formatLocalDate,
  formatNumber,
  formatPercent,
  formatRelative,
  getDisplayTimeZone,
  humanize,
  initials,
  normalizeDigits,
  parseNumber,
  setDisplayTimeZone,
  shortId,
  toLocalDateString,
} from './format'

afterEach(() => setDisplayTimeZone(DEFAULT_TIME_ZONE))

describe('numbers and text', () => {
  it('normalises Arabic-Indic and Persian digits', () => {
    expect(normalizeDigits('٠١٢٣٤٥٦٧٨٩')).toBe('0123456789')
    expect(normalizeDigits('۱۲۳')).toBe('123')
    expect(normalizeDigits('زيت ١ لتر')).toBe('زيت 1 لتر')
  })

  it('formats numbers, percentages and basis points', () => {
    expect(formatNumber(1250)).toBe('1,250')
    expect(formatNumber(12.5)).toBe('12.5')
    expect(formatNumber(10n ** 15n)).toBe('1,000,000,000,000,000')
    expect(formatPercent(0.125)).toBe('12.5%')
    expect(formatBasisPoints(1400)).toBe('14%')
    expect(formatBasisPoints(125)).toBe('1.25%')
  })

  it('parses numbers leniently but strictly enough', () => {
    expect(parseNumber('1,250')).toBe(1250)
    expect(parseNumber('١٢٫٥')).toBe(12.5)
    expect(parseNumber('')).toBeNull()
    expect(parseNumber('12abc')).toBeNull()
  })

  it('derives initials, labels and short ids', () => {
    expect(initials('Laila Farouk')).toBe('LF')
    expect(initials('Nadia Helmy El-Sayed')).toBe('NE')
    expect(initials('Amir')).toBe('AM')
    expect(initials('  ')).toBe('?')
    expect(humanize('DOES_NOT_FOOT')).toBe('Does not foot')
    expect(humanize('golive.approved')).toBe('Golive approved')
    expect(shortId('0193a5c2-7f1e-7abc-9def-0123456789ab')).toBe('0193a5c2')
    expect(shortId(null)).toBe('—')
  })
})

describe('dates', () => {
  // 2026-12-02T07:41:00Z is 09:41 in Cairo (UTC+2 in December).
  const instant = '2026-12-02T07:41:00Z'

  it('renders instants in the entity time zone', () => {
    expect(getDisplayTimeZone()).toBe('Africa/Cairo')
    expect(formatDate(instant)).toBe('2 Dec 2026')
    expect(formatDateTime(instant)).toBe('2 Dec 2026, 09:41')
  })

  it('follows the entity time zone the shell sets, and ignores unknown zones', () => {
    setDisplayTimeZone('Asia/Riyadh')
    expect(formatDateTime(instant)).toBe('2 Dec 2026, 10:41')
    setDisplayTimeZone('Not/AZone')
    expect(getDisplayTimeZone()).toBe('Asia/Riyadh')
  })

  it('treats business dates (LocalDate strings) as calendar days', () => {
    expect(formatDate('2026-12-02')).toBe('2 Dec 2026')
    expect(formatDate('2026-12-02', { timeZone: 'America/Los_Angeles' })).toBe('2 Dec 2026')
    expect(formatLocalDate('2026-12-02', 'weekday')).toBe('Wed 2 Dec 2026')
    expect(formatLocalDate('2026-12-02', 'short')).toBe('2 Dec')
    expect(formatLocalDate('2026-12-02', 'long')).toBe('Wednesday 2 December 2026')
    expect(formatLocalDate(null)).toBe('—')
    expect(formatLocalDate('soon')).toBe('soon')
  })

  it('handles empty values', () => {
    expect(formatDate(null)).toBe('—')
    expect(formatDateTime(undefined)).toBe('—')
  })

  it('describes relative time', () => {
    const now = Date.parse(instant)
    expect(formatRelative(instant, now)).toBe('just now')
    expect(formatRelative(now + 50_000, now)).toBe('just now')
    expect(formatRelative(now + 5 * 60_000, now)).toBe('in 5 minutes')
    expect(formatRelative(now - 3 * 60_000, now)).toBe('3 minutes ago')
    expect(formatRelative(now - 86400_000, now)).toBe('yesterday')
  })

  it('formats durations compactly', () => {
    expect(formatDuration(20)).toBe('20 s')
    expect(formatDuration(2700)).toBe('45 min')
    expect(formatDuration(90061)).toBe('1 d 1 h')
    expect(formatDuration(-3600)).toBe('−1 h')
  })

  it('produces the LocalDate of an instant in the entity zone', () => {
    // 23:30 UTC on the 1st is already the 2nd in Cairo.
    expect(toLocalDateString(new Date('2026-12-01T23:30:00Z'))).toBe('2026-12-02')
  })
})
