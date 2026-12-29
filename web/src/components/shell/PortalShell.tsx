import { LogOut } from 'lucide-react'
import { Navigate, NavLink, Outlet } from 'react-router'
import { PORTAL_NAV } from '@/app/features'
import { visiblePortalEntries } from '@/app/nav'
import { sessionEntities } from '@/app/entity'
import { usePortalMe } from '@/app/portal'
import { StepUpHost } from '@/components/kit/StepUpDialog'
import { Brand } from '@/components/shell/Brand'
import { SimulatedBadge } from '@/components/shell/DemoControls'
import { PersonaSwitcher } from '@/components/shell/PersonaSwitcher'
import { Button } from '@/components/ui/button'
import { useLogout } from '@/features/auth/hooks'
import { useSession } from '@/features/auth/session'
import { useDocumentTitle } from '@/hooks/use-document-title'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

/**
 * The employee and supplier portal (/portal, r2a 8): a light shell for portal sessions. Header with the party and
 * entity names, the "Simulated data" badge, persona switch and sign out; the features' `portalNav` as header links on
 * wide screens and a bottom bar on phones. Online only (PRODUCT 8.8): no service worker, offline store or install
 * prompt. Pages come from the features' `portalRoutes`.
 */
export function PortalShell() {
  useDocumentTitle(t('portalShell.title'))
  const { me, can } = useSession()
  const portalMe = usePortalMe()
  const logout = useLogout()
  const entries = visiblePortalEntries(PORTAL_NAV, can)
  const entity = sessionEntities(me)[0]
  const party = portalMe.data?.partyName ?? portalMe.data?.displayName ?? me.user.displayName

  return (
    <div className="flex min-h-svh flex-col bg-canvas text-ink" data-testid="portal-shell">
      <header className="sticky top-0 z-20 border-b border-line bg-surface">
        <div className="mx-auto flex h-14 max-w-5xl items-center gap-3 px-4">
          <Brand caption={t('portalShell.title')} arabic={false} className="max-sm:[&>span:last-child]:hidden" />
          <div className="min-w-0 flex-1 leading-tight" data-testid="portal-context">
            <span className="block truncate text-[13px] font-semibold text-ink" data-testid="portal-party-name">
              {party}
            </span>
            {entity?.nameEn ? (
              <span className="block truncate text-[11px] text-ink-3" data-testid="portal-entity-name">
                {t('portalShell.entity', { entity: entity.nameEn })}
              </span>
            ) : null}
          </div>
          <span className="max-sm:hidden">
            <SimulatedBadge />
          </span>
          <PersonaSwitcher />
          <Button
            variant="ghost"
            size="icon"
            onClick={() => logout.mutate()}
            disabled={logout.isPending}
            aria-label={t('portalShell.signOut')}
            data-testid="portal-sign-out"
          >
            <LogOut aria-hidden />
          </Button>
        </div>
        {entries.length > 0 ? (
          <nav aria-label={t('portalShell.nav')} className="mx-auto hidden max-w-5xl gap-1 px-4 pb-2 md:flex">
            {entries.map((entry) => (
              <NavLink
                key={entry.id}
                to={entry.to}
                end={entry.end}
                data-testid={`portal-nav-${entry.id}`}
                className={({ isActive }) =>
                  cn('inline-flex items-center gap-1.5 rounded-md px-2.5 py-1.5 text-[13px] text-ink-2 hover:bg-hover hover:text-ink', isActive && 'bg-forest font-medium text-white hover:bg-forest hover:text-white')
                }
              >
                <entry.icon aria-hidden className="size-4" />
                {t(entry.label)}
              </NavLink>
            ))}
          </nav>
        ) : null}
      </header>

      <main id="main-content" className="mx-auto w-full max-w-5xl flex-1 px-4 pt-5 pb-24 md:pb-12">
        <div className="mb-4 sm:hidden">
          <SimulatedBadge />
        </div>
        <Outlet />
      </main>

      {entries.length > 0 ? (
        <nav
          aria-label={t('portalShell.nav')}
          className="fixed inset-x-0 bottom-0 z-20 grid border-t border-line bg-surface pb-[env(safe-area-inset-bottom)] md:hidden"
          style={{ gridTemplateColumns: `repeat(${Math.min(entries.length, 5)}, minmax(0, 1fr))` }}
          data-testid="portal-bottom-nav"
        >
          {entries.slice(0, 5).map((entry) => (
            <NavLink
              key={entry.id}
              to={entry.to}
              end={entry.end}
              data-testid={`portal-tab-${entry.id}`}
              className={({ isActive }) => cn('flex flex-col items-center gap-0.5 py-2 text-[11px] text-ink-3', isActive && 'font-medium text-money')}
            >
              <entry.icon aria-hidden className="size-5" />
              <span className="truncate">{t(entry.label)}</span>
            </NavLink>
          ))}
        </nav>
      ) : null}
      <StepUpHost />
    </div>
  )
}

/** /portal itself: the first page of the portal user's own navigation. */
export function PortalHome() {
  const { can } = useSession()
  const first = visiblePortalEntries(PORTAL_NAV, can)[0]
  return first ? <Navigate to={first.to} replace /> : <PortalNotFound />
}

/** /portal with no page of any feature yet (and unknown portal paths): a short notice inside the shell. */
export function PortalNotFound() {
  return (
    <div className="py-12 text-center" data-testid="portal-not-found">
      <h1 className="text-lg font-semibold">{t('portalShell.notFound')}</h1>
    </div>
  )
}
