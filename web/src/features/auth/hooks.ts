import { type QueryClient, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useLocation, useNavigate } from 'react-router'
import { toast } from 'sonner'
import { announceSessionChange, sessionTransition } from '@/app/session-sync'
import { authApi, authKeys, meQuery, personasQuery } from '@/features/auth/api'
import { homePathFor, isMe, type Me, safeNextPath } from '@/features/auth/types'
import { t } from '@/i18n'
import { isProblemError, ProblemError, toProblemError } from '@/lib/api'

export function useMe() {
  return useQuery(meQuery)
}

export function usePersonas() {
  return useQuery(personasQuery)
}

/**
 * Installs a new session. Everything cached under the previous persona or sandbox is reset, so screens
 * that stay mounted refetch with the new permissions and data instead of showing the old answers. The
 * other tabs share the cookie, so they are told to follow.
 */
function beginSession(queryClient: QueryClient, me: Me) {
  queryClient.setQueryData(authKeys.me, me)
  void queryClient.resetQueries({ predicate: (query) => query.queryKey[0] !== authKeys.all[0] })
  announceSessionChange()
}

async function resolveSession(queryClient: QueryClient, result: unknown): Promise<Me> {
  if (isMe(result)) return result
  const me = await queryClient.fetchQuery({ ...meQuery, staleTime: 0 })
  if (!me) throw new ProblemError({ status: 500, title: t('auth.session.noneTitle'), detail: t('auth.session.noneDetail') })
  return me
}

/**
 * Mutation callbacks that bracket a session change made by this tab: the cross-tab session sync waits
 * until the new session is installed (onSuccess runs before onSettled), so it never mistakes this tab's
 * own change for one made elsewhere.
 */
const sessionChange = {
  onMutate: () => sessionTransition.begin(),
  onSettled: () => sessionTransition.end(),
}

/** `scenario` (r2b 9.1): which SEED tenant a new sandbox is cloned from; ignored when switching persona inside one. */
type LoginVariables = { persona: string; next?: string | null; scenario?: string }

/**
 * One-click persona login. With a sandbox session already open the backend keeps the same sandbox
 * (switching persona keeps the data); otherwise it clones a fresh sandbox from the seed.
 */
export function usePersonaLogin() {
  const queryClient = useQueryClient()
  const navigate = useNavigate()
  return useMutation({
    mutationFn: async ({ persona, scenario }: LoginVariables) => resolveSession(queryClient, await authApi.demoLogin(persona, scenario)),
    meta: { silentError: true },
    ...sessionChange,
    onSuccess: (me, { next }) => {
      beginSession(queryClient, me)
      void navigate(safeNextPath(next, me.user.app), { replace: true })
    },
  })
}

/**
 * Persona switch from inside a shell: same sandbox, and the same screen when the new persona uses the
 * same app ("this order, seen by the accountant"). Pages the new role may not open show a no-access panel.
 */
export function useSwitchPersona() {
  const login = usePersonaLogin()
  const location = useLocation()
  const switchTo = (personaKey: string) => {
    if (login.isPending) return
    login.mutate(
      { persona: personaKey, next: `${location.pathname}${location.search}` },
      {
        onSuccess: (me) => toast.success(t('shell.persona.switched', { name: me.user.displayName }), { description: t('shell.persona.switchedDetail', { title: me.user.title }) }),
        onError: (error) => toast.error(t('shell.persona.failed'), { description: toProblemError(error).userMessage }),
      },
    )
  }
  return { switchTo, isPending: login.isPending, pendingKey: login.isPending ? login.variables?.persona : undefined }
}

export function useLogout() {
  const queryClient = useQueryClient()
  const navigate = useNavigate()
  return useMutation({
    mutationFn: async () => {
      try {
        await authApi.logout()
      } catch (error) {
        // Already signed out (expired cookie): that is the outcome we wanted.
        if (!(isProblemError(error) && error.status === 401)) throw error
      }
    },
    ...sessionChange,
    onSuccess: () => {
      queryClient.clear()
      queryClient.setQueryData(authKeys.me, null)
      announceSessionChange()
      void navigate('/login', { replace: true })
    },
  })
}

/** Replaces the sandbox with a fresh clone of the seed (same persona) and lands on the persona's home. */
export function useResetDemo() {
  const queryClient = useQueryClient()
  const navigate = useNavigate()
  return useMutation({
    mutationFn: async () => resolveSession(queryClient, await authApi.resetDemo()),
    meta: { silentError: true },
    ...sessionChange,
    onSuccess: (me) => {
      beginSession(queryClient, me)
      toast.success(t('shell.reset.done'), { description: t('shell.reset.doneDetail') })
      void navigate(homePathFor(me.user.app), { replace: true })
    },
  })
}
