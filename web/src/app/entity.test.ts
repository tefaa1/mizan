// @vitest-environment jsdom
import { QueryClient } from '@tanstack/react-query'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ENTITY_STORAGE_KEY, selectEntity, sessionEntities, syncEntitySelection } from '@/app/entity'
import { apiGet, ENTITY_HEADER, setDefaultEntity } from '@/lib/api'

const EG01 = { id: 'e-eg01', code: 'EG01', nameEn: 'Sahra Botanicals Egypt', functionalCurrency: 'EGP' }
const SA01 = { id: 'e-sa01', code: 'SA01', nameEn: 'Sahra Botanicals KSA', functionalCurrency: 'SAR' }

afterEach(() => {
  sessionStorage.clear()
  setDefaultEntity(null)
  vi.unstubAllGlobals()
})

describe('entity switcher state', () => {
  it('reads me.entities leniently', () => {
    expect(sessionEntities({ entities: [EG01, { code: 'X' }, SA01] })).toEqual([EG01, SA01])
    expect(sessionEntities({})).toEqual([])
    expect(sessionEntities(null)).toEqual([])
  })

  it('sends the chosen entity as X-Mizan-Entity, keeps it per tab and refetches every query', async () => {
    const fetch = vi.fn(async () => new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json' } }))
    vi.stubGlobal('fetch', fetch)
    const queryClient = new QueryClient()
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')

    expect(syncEntitySelection('t1', [EG01, SA01])).toBeNull()
    selectEntity(queryClient, 't1', 'e-sa01')
    expect(invalidate).toHaveBeenCalledWith()
    expect(JSON.parse(sessionStorage.getItem(ENTITY_STORAGE_KEY) ?? '')).toEqual({ tenantId: 't1', entityId: 'e-sa01' })

    await apiGet('/api/treasury/cash-position')
    const headers = (fetch.mock.calls[0] as unknown as [string, RequestInit])[1].headers as Record<string, string>
    expect(headers[ENTITY_HEADER]).toBe('e-sa01')

    // A reload of the same tab restores it.
    setDefaultEntity(null)
    expect(syncEntitySelection('t1', [EG01, SA01])).toBe('e-sa01')
  })

  it('drops a choice made in another sandbox or outside the session scope', () => {
    sessionStorage.setItem(ENTITY_STORAGE_KEY, JSON.stringify({ tenantId: 'old', entityId: 'e-sa01' }))
    expect(syncEntitySelection('t2', [EG01, SA01])).toBeNull()
    expect(sessionStorage.getItem(ENTITY_STORAGE_KEY)).toBeNull()

    sessionStorage.setItem(ENTITY_STORAGE_KEY, JSON.stringify({ tenantId: 't2', entityId: 'e-sa01' }))
    expect(syncEntitySelection('t2', [EG01])).toBeNull()
  })
})
