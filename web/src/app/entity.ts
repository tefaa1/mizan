import { type QueryClient, queryOptions, useQuery } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { api, setDefaultEntity } from '@/lib/api'

/**
 * The entity the session works in (SPEC 5.1: GET /api/entities/current; ledger tables are per legal entity). The shell
 * shows its name next to the business date. Read leniently until the platform lane ships the endpoint: name_en / name,
 * functional currency, zone. When the endpoint is missing the header falls back to the sandbox's tenant name.
 */
export type CurrentEntity = {
  id: string | null
  code: string | null
  name: string
  nameAr: string | null
  currency: string | null
  timeZone: string | null
}

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null
}

export function normalizeEntity(raw: unknown): CurrentEntity | null {
  if (!raw || typeof raw !== 'object') return null
  const record = raw as Record<string, unknown>
  const name = text(record.nameEn) ?? text(record.name) ?? text(record.displayName)
  if (!name) return null
  return {
    id: text(record.id),
    code: text(record.code),
    name,
    nameAr: text(record.nameAr),
    currency: text(record.functionalCurrency) ?? text(record.currency),
    timeZone: text(record.timeZone) ?? text(record.timezone),
  }
}

export const entityKeys = {
  current: ['entity', 'current'] as const,
}

export const currentEntityQuery = queryOptions({
  queryKey: entityKeys.current,
  queryFn: async ({ signal }) => normalizeEntity(await api.get<unknown>('/api/entities/current', { signal })),
  staleTime: 10 * 60_000,
  retry: false,
})

export function useCurrentEntity() {
  return useQuery(currentEntityQuery)
}

// ---------------------------------------------------------------------------------------------------------
// Entity switcher (r2c G9): the entities of the session (`GET /api/auth/me` `entities`), the one this tab works in
// (sent as `X-Mizan-Entity` on every call, kept in sessionStorage per tab), and the switch itself.

export type SessionEntity = components['schemas']['EntityInfo']

/** `me.entities` read leniently (the auth feature's `Me` type predates R2). Entries without an id are dropped. */
export function sessionEntities(me: unknown): SessionEntity[] {
  const raw = me && typeof me === 'object' ? (me as { entities?: unknown }).entities : undefined
  if (!Array.isArray(raw)) return []
  return raw.filter((entry): entry is SessionEntity => !!entry && typeof entry === 'object' && typeof (entry as SessionEntity).id === 'string')
}

export const ENTITY_STORAGE_KEY = 'mizan.entity'

type StoredEntity = { tenantId: string; entityId: string }

function readStored(): StoredEntity | null {
  try {
    const raw = sessionStorage.getItem(ENTITY_STORAGE_KEY)
    if (!raw) return null
    const value = JSON.parse(raw) as Partial<StoredEntity>
    return typeof value.tenantId === 'string' && typeof value.entityId === 'string' ? { tenantId: value.tenantId, entityId: value.entityId } : null
  } catch {
    return null
  }
}

function writeStored(value: StoredEntity | null): void {
  try {
    if (value) sessionStorage.setItem(ENTITY_STORAGE_KEY, JSON.stringify(value))
    else sessionStorage.removeItem(ENTITY_STORAGE_KEY)
  } catch {
    // Storage disabled: the choice lasts until reload.
  }
}

/**
 * Applies this tab's stored entity choice to the API client for a session (call during render, before any query of the
 * shell runs). A choice made in another sandbox, or for an entity outside the session's scope, is dropped and the
 * server's primary entity applies. Returns the entity id the client now sends (null = server default).
 */
export function syncEntitySelection(tenantId: string, entities: readonly SessionEntity[]): string | null {
  const stored = readStored()
  const valid = stored && stored.tenantId === tenantId && entities.some((entity) => entity.id === stored.entityId) ? stored.entityId : null
  if (!valid && stored) writeStored(null)
  setDefaultEntity(valid)
  return valid
}

/** Chooses the entity of this tab: stores it, sends it from now on, and refetches every query under the new entity. */
export function selectEntity(queryClient: QueryClient, tenantId: string, entityId: string): void {
  writeStored({ tenantId, entityId })
  setDefaultEntity(entityId)
  void queryClient.invalidateQueries()
}
