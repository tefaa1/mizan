import { MutationCache, QueryClient } from '@tanstack/react-query'
import { toast } from 'sonner'
import { installSessionSync, resyncSession } from '@/app/session-sync'
import { t } from '@/i18n'
import { isProblemError, toProblemError } from '@/lib/api'

declare module '@tanstack/react-query' {
  interface Register {
    mutationMeta: {
      /** The caller renders the error itself (inline form or dialog): skip the global toast. */
      silentError?: boolean
    }
  }
}

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 15_000,
      refetchOnWindowFocus: false,
      // 4xx answers will not change by asking again; network blips and 5xx get two more tries.
      retry: (failureCount, error) => !(isProblemError(error) && error.status >= 400 && error.status < 500) && failureCount < 2,
    },
    mutations: { retry: false },
  },
  mutationCache: new MutationCache({
    onError: (error, _variables, _context, mutation) => {
      const apiError = toProblemError(error)
      if (apiError.code === 'session_changed') {
        // Refused before anything changed: the tab showed another session than the cookie now carries.
        toast.warning(t('shell.sessionChanged.title'), { description: t('shell.sessionChanged.detail') })
        void resyncSession()
        return
      }
      if (mutation.meta?.silentError) return
      if (apiError.isUnauthorized) return // the session sync handles it (see session-sync.ts)
      toast.error(apiError.title, { description: apiError.detail })
    },
  }),
})

/**
 * Sessions are per browser, not per tab: the sync keeps this tab on the session the API has. A 401 on any
 * authenticated call ends in a check of /me; no session marks "me" as signed out, which makes RequireAuth
 * redirect to /login?next=<current page>; another session (switched in another tab) is installed instead.
 */
installSessionSync(queryClient)
