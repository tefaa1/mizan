import type { QueryClient } from '@tanstack/react-query'
import { type DemoClock, demoKeys, isScreenQuery, normalizeClock } from '@/features/demo/api'
import { setEntityTimeZone } from '@/i18n'

/**
 * Topics the web shell keeps one SSE connection open for (GET /api/events?topics=...). The hub sends
 * `<topic>.snapshot` for each topic on connect, then `ready`, then live events; comment lines keep it alive.
 * Business modules add their topic here and their event names to `shellEventHandlers`.
 */
export const SHELL_TOPICS = ['clock'] as const

/** Event name -> cache update. Screens refetch what they show, so most handlers only invalidate. */
export function shellEventHandlers(queryClient: QueryClient) {
  const applyClock = (payload: unknown, { refreshScreens }: { refreshScreens: boolean }) => {
    const clock = normalizeClock(payload)
    if (!clock) return
    const previous = queryClient.getQueryData<DemoClock | null>(demoKeys.clock)
    queryClient.setQueryData(demoKeys.clock, clock)
    setEntityTimeZone(clock.entityTimeZone)
    // The business date moved in another tab (or for another persona of this sandbox): due dates, windows and aging
    // moved with it, so refresh what is on screen. The tab that advanced it already did.
    if (refreshScreens && previous && previous.asOfDate !== clock.asOfDate) {
      void queryClient.invalidateQueries({ predicate: (query) => isScreenQuery(query.queryKey) })
    }
  }
  return {
    ready: () => undefined,
    'clock.snapshot': (payload: unknown) => applyClock(payload, { refreshScreens: false }),
    'clock.changed': (payload: unknown) => applyClock(payload, { refreshScreens: true }),
  }
}
