import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { clockQuery, type DemoClock, demoApi, demoKeys, isScreenQuery } from '@/features/demo/api'

export function useDemoClock() {
  return useQuery(clockQuery)
}

/** Advances the sandbox's business date; cached screens refetch because due dates, windows and aging move with it. */
export function useAdvanceClock() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (businessDays: number): Promise<DemoClock | null> => {
      const clock = await demoApi.advance(businessDays)
      return clock ?? queryClient.fetchQuery({ ...clockQuery, staleTime: 0 })
    },
    meta: { silentError: true },
    onSuccess: async (clock) => {
      if (clock) queryClient.setQueryData(demoKeys.clock, clock)
      await queryClient.invalidateQueries({ predicate: (query) => isScreenQuery(query.queryKey) })
    },
  })
}
