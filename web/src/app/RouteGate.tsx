import { Navigate, Outlet, useLocation } from 'react-router'
import { NAV_ENTRIES } from '@/app/features'
import { APP_HOME, homePathFor } from '@/app/nav'
import { allows, type PermissionRule } from '@/app/permissions'
import { NoAccess } from '@/components/shell/NoAccess'
import { useSession } from '@/features/auth/session'

/**
 * Guards a feature route with its permission rule (the nav already hides the link; this covers typed URLs and
 * persona switches). The back office's home is the exception: a role without the cockpit lands on its own first page.
 */
export function RouteGate({ permission }: { permission: PermissionRule }) {
  const { can } = useSession()
  const { pathname } = useLocation()
  if (allows(can, permission)) return <Outlet />
  if (pathname.replace(/\/$/, '') === APP_HOME) {
    const home = homePathFor(NAV_ENTRIES, can)
    if (home !== APP_HOME) return <Navigate to={home} replace />
  }
  return <NoAccess permission={permission} />
}
