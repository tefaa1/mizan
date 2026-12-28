import { queryOptions } from '@tanstack/react-query'
import { authKeys } from '@/features/auth/api'
import { api } from '@/lib/api'
import { DEFAULT_TIME_ZONE, isLocalDate, toLocalDateString } from '@/lib/format'

/**
 * The sandbox's business clock (SPEC 3.5, ADR-008): GET /api/demo/clock -> {asOfDate, entityTimeZone, nextBusinessDay}.
 * Every screen works "as of" asOfDate; the header always shows it next to the "Simulated data" badge.
 * The Sanf port still answers {now, timezone, offsetSeconds}: that shape is read too, until the platform lane lands
 * the business-day clock.
 */
export type DemoClock = {
  /** Business date of the sandbox (LocalDate, "2026-12-02"). */
  asOfDate: string
  /** IANA zone of the primary entity ("Africa/Cairo"). */
  entityTimeZone: string
  /** The next business day on the entity calendar, when the API reports it. */
  nextBusinessDay: string | null
}

/** POST /api/demo/clock/advance accepts 1 to 30 business days (SANDBOX only, permission demo:clock). */
export const ADVANCE_MIN_BUSINESS_DAYS = 1
export const ADVANCE_MAX_BUSINESS_DAYS = 30

function zoneOf(value: unknown): string {
  if (typeof value !== 'string' || !value) return DEFAULT_TIME_ZONE
  try {
    new Intl.DateTimeFormat('en', { timeZone: value })
    return value
  } catch {
    return DEFAULT_TIME_ZONE
  }
}

/** Reads a clock answer (also SSE `clock.snapshot` / `clock.changed` payloads); null when it is not one. */
export function normalizeClock(raw: unknown): DemoClock | null {
  if (!raw || typeof raw !== 'object') return null
  const record = raw as Record<string, unknown>
  const entityTimeZone = zoneOf(record.entityTimeZone ?? record.timezone)
  if (isLocalDate(record.asOfDate)) {
    return {
      asOfDate: record.asOfDate,
      entityTimeZone,
      nextBusinessDay: isLocalDate(record.nextBusinessDay) ? record.nextBusinessDay : null,
    }
  }
  // Legacy (Sanf port): business "now" as an instant; its calendar day in the entity zone is the as-of date.
  if (typeof record.now === 'string' && !Number.isNaN(Date.parse(record.now))) {
    return { asOfDate: toLocalDateString(new Date(record.now), entityTimeZone), entityTimeZone, nextBusinessDay: null }
  }
  return null
}

export const demoApi = {
  clock: async (): Promise<DemoClock | null> => normalizeClock(await api.get<unknown>('/api/demo/clock')),
  /** Moves the business date forward on the entity calendar; answers the new clock (or nothing, then refetch). */
  advance: async (businessDays: number): Promise<DemoClock | null> =>
    normalizeClock(await api.post<unknown>('/api/demo/clock/advance', { businessDays })),
}

export const demoKeys = {
  clock: ['demo', 'clock'] as const,
}

export const clockQuery = queryOptions({
  queryKey: demoKeys.clock,
  queryFn: demoApi.clock,
  staleTime: 5 * 60_000,
  retry: false,
})

/** Cached screen data that follows the business clock: everything except the session and the clock itself. */
export function isScreenQuery(queryKey: readonly unknown[]): boolean {
  return queryKey[0] !== authKeys.all[0] && queryKey[0] !== demoKeys.clock[0]
}
