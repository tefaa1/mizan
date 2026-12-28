import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { NO_RUSH, readRushProgress, readRushSnapshot, readRushSummary, type RushView } from '@/features/proof/rush-model'
import { useEventStream } from '@/hooks/useEventStream'
import { apiPost } from '@/lib/api'

export const LIVE_INVARIANTS_KEY = ['proof', 'live-invariants']

export type Rush = RushView & { signedIn: boolean; starting: boolean; error: unknown; start: () => void }

type RushEvents = { 'rush.snapshot': unknown; 'rush.progress': unknown; 'rush.completed': unknown; 'rush.failed': unknown }

/** The rush of the visitor's own sandbox: started here, followed over SSE (a reload gets the snapshot). */
export function useRush(signedIn: boolean): Rush {
  const [view, setView] = useState<RushView>(NO_RUSH)
  const queryClient = useQueryClient()
  // The invariant gauges follow the rush: a progress event leaves a check under way alone, the end always checks afresh.
  const checkInvariants = (cancelRefetch: boolean) => void queryClient.invalidateQueries({ queryKey: LIVE_INVARIANTS_KEY }, { cancelRefetch })
  useEventStream<RushEvents>(
    ['rush'],
    {
      'rush.snapshot': (data) => setView(readRushSnapshot(data)),
      'rush.progress': (data) => {
        setView({ state: 'RUNNING', progress: readRushProgress(data), summary: null })
        checkInvariants(false)
      },
      'rush.completed': (data) => {
        setView({ state: 'COMPLETED', progress: null, summary: readRushSummary(data) })
        checkInvariants(true)
      },
      'rush.failed': () => setView({ state: 'FAILED', progress: null, summary: null }),
    },
    { enabled: signedIn && typeof EventSource !== 'undefined' },
  )
  const start = useMutation({
    mutationFn: () => apiPost<unknown>('/api/demo/month-end-rush'),
    // The first events may arrive before this answer does; they win.
    onSuccess: () => setView((current) => (current.state === 'NONE' || current.state === 'FAILED' ? { ...NO_RUSH, state: 'RUNNING' } : current)),
  })
  return { ...view, signedIn, starting: start.isPending, error: start.error, start: () => start.mutate() }
}
