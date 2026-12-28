import { queryOptions } from '@tanstack/react-query'
import type { Me, Persona } from '@/features/auth/types'
import { api, isApiError } from '@/lib/api'

function asPersonaList(value: unknown): Persona[] {
  if (Array.isArray(value)) return value as Persona[]
  if (value && typeof value === 'object') {
    const record = value as { personas?: unknown; items?: unknown }
    if (Array.isArray(record.personas)) return record.personas as Persona[]
    if (Array.isArray(record.items)) return record.items as Persona[]
  }
  return []
}

export const authApi = {
  personas: async (): Promise<Persona[]> => asPersonaList(await api.get<unknown>('/api/auth/personas', { notifyOnUnauthorized: false })),

  /** The current session, or null when nobody is signed in (401 is a normal answer here). */
  me: async (): Promise<Me | null> => {
    try {
      return await api.get<Me>('/api/auth/me', { notifyOnUnauthorized: false })
    } catch (error) {
      if (isApiError(error) && error.status === 401) return null
      throw error
    }
  },

  /** Starts (or, with a sandbox session already open, switches persona inside) a sandbox. */
  demoLogin: (persona: string, scenario?: string) =>
    api.post<Me | undefined>('/api/auth/demo-login', scenario ? { persona, scenario } : { persona }, { notifyOnUnauthorized: false, expectSession: false }),

  /** Signs out whoever is signed in now, even if another tab changed the session meanwhile. */
  logout: () => api.post<void>('/api/auth/logout', undefined, { notifyOnUnauthorized: false, expectSession: false }),

  /**
   * Fresh sandbox clone for the same persona; the old one is deleted and the cookie re-issued. Refused
   * (409 session_changed) when another tab changed the session: it must not delete a sandbox this tab
   * does not show.
   */
  resetDemo: () => api.post<Me | undefined>('/api/demo/reset'),
}

export const authKeys = {
  all: ['auth'] as const,
  me: ['auth', 'me'] as const,
  personas: ['auth', 'personas'] as const,
}

export const meQuery = queryOptions({
  queryKey: authKeys.me,
  queryFn: authApi.me,
  staleTime: 5 * 60_000,
  retry: (failureCount, error) => !(isApiError(error) && error.status > 0 && error.status < 500) && failureCount < 2,
})

export const personasQuery = queryOptions({
  queryKey: authKeys.personas,
  queryFn: authApi.personas,
  staleTime: 10 * 60_000,
})
