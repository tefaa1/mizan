import { queryOptions, useMutation, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiGetWithVersion, apiPut } from '@/lib/api'

/** GET /api/entities/current (platform.md 18), generated types. */
export type CurrentEntity = components['schemas']['CurrentEntityDto']
export type LegalEntity = components['schemas']['LegalEntity']
export type Calendar = components['schemas']['Calendar']
export type Holiday = components['schemas']['Holiday']
export type HolidayInput = components['schemas']['HolidayInput']
export type ApprovalPolicy = components['schemas']['ApprovalPolicySummary']
export type EntitySettingsUpdate = components['schemas']['EntitySettingsUpdate']

export const settingsKeys = {
  entity: ['settings', 'entity'] as const,
}

/** The entity with its ETag version (`If-Match` of the settings update). */
export const currentEntitySettingsQuery = queryOptions({
  queryKey: settingsKeys.entity,
  queryFn: ({ signal }) => apiGetWithVersion<CurrentEntity>('/api/entities/current', { signal }),
})

/** ISO weekday numbers (1 = Monday .. 7 = Sunday, V4) in calendar order. */
export const ISO_WEEKDAYS = [1, 2, 3, 4, 5, 6, 7] as const

export type ApprovalLevel = { level: number; permission: string; maxAmountMinor: number | null }
export type ApprovalRules = { levels: ApprovalLevel[]; autoApproveCeilingMinor: number | null }

function num(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

/** Reads `{"levels":[{level, permission, maxAmountMinor}], "autoApproveCeilingMinor"}` leniently (platform.md 11). */
export function approvalRules(rules: unknown): ApprovalRules {
  const record = rules && typeof rules === 'object' ? (rules as Record<string, unknown>) : {}
  const levels = Array.isArray(record.levels)
    ? record.levels.flatMap((item, index): ApprovalLevel[] => {
        if (!item || typeof item !== 'object') return []
        const level = item as Record<string, unknown>
        return [{ level: num(level.level) ?? index + 1, permission: typeof level.permission === 'string' ? level.permission : '', maxAmountMinor: num(level.maxAmountMinor) }]
      })
    : []
  return { levels: levels.sort((a, b) => a.level - b.level), autoApproveCeilingMinor: num(record.autoApproveCeilingMinor) }
}

/** Holidays after the business date: the only ones the settings update may change (earlier ones are immutable). */
export function futureHolidays(holidays: readonly Holiday[], businessDate: string | undefined): Holiday[] {
  return holidays.filter((holiday) => !businessDate || (holiday.date ?? '') > businessDate)
}

export type SaveHolidaysInput = { entityId: string; version: string | undefined; holidays: HolidayInput[] }

/** PUT /api/entities/{id}/settings with the new list of future holidays (If-Match = the entity's version). */
export function useSaveHolidays() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ entityId, version, holidays }: SaveHolidaysInput) =>
      apiPut<CurrentEntity>(`/api/entities/${encodeURIComponent(entityId)}/settings`, { holidays } satisfies EntitySettingsUpdate, { ifMatch: version }),
    meta: { silentError: true },
    onSettled: () => Promise.all([queryClient.invalidateQueries({ queryKey: settingsKeys.entity }), queryClient.invalidateQueries({ queryKey: ['entity'] })]),
  })
}
