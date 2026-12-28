import { type ReactNode, useMemo } from 'react'
import { Navigate, Outlet, useLocation } from 'react-router'
import { FullPageError, FullPageLoader } from '@/components/shell/FullPageStatus'
import { useMe } from '@/features/auth/hooks'
import { createSession, SessionContext } from '@/features/auth/session'
import { type AppKind, appKindOf, homePathFor, type Me } from '@/features/auth/types'

function SessionProvider({ me, children }: { me: Me; children: ReactNode }) {
  const session = useMemo(() => createSession(me), [me])
  return <SessionContext value={session}>{children}</SessionContext>
}

/**
 * Guards an app. No session: go to /login and come back afterwards. A persona of the other app (a portal persona
 * opening /app) is sent to its own app.
 */
export function RequireAuth({ app }: { app: AppKind }) {
  const me = useMe()
  const location = useLocation()

  if (me.data) {
    if (appKindOf(me.data.user.app) !== app) return <Navigate to={homePathFor(me.data.user.app)} replace />
    return (
      <SessionProvider me={me.data}>
        <Outlet />
      </SessionProvider>
    )
  }
  if (me.data === null) {
    const next = `${location.pathname}${location.search}`
    return <Navigate to={`/login?next=${encodeURIComponent(next)}`} replace />
  }
  if (me.isError) return <FullPageError error={me.error} onRetry={() => void me.refetch()} />
  return <FullPageLoader />
}
