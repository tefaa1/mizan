import { Search } from 'lucide-react'
import { Fragment } from 'react'
import { Link, useLocation, useMatches } from 'react-router'
import { NAV_ENTRIES } from '@/app/features'
import { activeEntry, SECTION_LABELS } from '@/app/nav'
import type { RouteHandle } from '@/app/route-handle'
import { KbdHint } from '@/components/kit/KbdHint'
import { BusinessContext, DemoButtons, SimulatedBadge } from '@/components/shell/DemoControls'
import { EntitySwitcher } from '@/components/shell/EntitySwitcher'
import { LiveStatus } from '@/components/shell/LiveStatus'
import { PersonaSwitcher } from '@/components/shell/PersonaSwitcher'
import { useShellActions } from '@/components/shell/shell-actions'
import { UserMenu } from '@/components/shell/UserMenu'
import { Breadcrumb, BreadcrumbItem, BreadcrumbLink, BreadcrumbList, BreadcrumbPage, BreadcrumbSeparator } from '@/components/ui/breadcrumb'
import { Button } from '@/components/ui/button'
import { Separator } from '@/components/ui/separator'
import { SidebarTrigger } from '@/components/ui/sidebar'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'
import { cn } from '@/lib/utils'

/**
 * Sticky header of the back office, two rows: where you are (breadcrumbs), search, live status, persona and account;
 * then the business context every screen works in (entity, business date, "Simulated data") with the demo controls.
 */
export function AppHeader() {
  const { me } = useSession()
  const { openCommandPalette } = useShellActions()
  return (
    <header className="sticky top-0 z-20 shrink-0 border-b border-line bg-surface" data-testid="app-header">
      <div className="flex h-14 items-center gap-2 px-3 md:px-6">
        <SidebarTrigger className="-ms-1 text-ink-2" aria-label={t('shell.nav.collapse')} />
        <Separator orientation="vertical" className="my-auto h-5! max-sm:hidden" />
        <Breadcrumbs />
        <div className="ms-auto flex shrink-0 items-center gap-2">
          <Button
            variant="outline"
            size="sm"
            onClick={openCommandPalette}
            data-testid="open-command-palette"
            className="h-8 w-52 rounded-full border-line bg-subtle justify-between gap-2 px-3 font-normal text-ink-3 max-lg:w-auto"
          >
            <span className="flex items-center gap-2">
              <Search aria-hidden />
              <span className="max-lg:sr-only">{t('shell.header.searchShort')}</span>
            </span>
            <KbdHint keys="mod+k" className="max-md:hidden" />
          </Button>
          {/* The event stream belongs to the session that opened it: reopen it after a reset or a persona switch. */}
          <LiveStatus key={`${me.tenant.id}:${me.user.id}`} />
          <Separator orientation="vertical" className="my-auto h-6! max-sm:hidden" />
          <PersonaSwitcher />
          <UserMenu />
        </div>
      </div>
      <div
        className="flex h-9 items-center gap-2 border-t sm:gap-3 border-line bg-surface px-3 text-xs md:px-6"
        role="region"
        aria-label={t('shell.header.context')}
        data-testid="business-context"
      >
        <EntitySwitcher />
        <BusinessContext />
        <SimulatedBadge />
        <div className="ms-auto flex shrink-0 items-center gap-1.5">
          <DemoButtons />
        </div>
      </div>
    </header>
  )
}

type Crumb = { label: string; to?: string }

function useBreadcrumbs(): Crumb[] {
  const { pathname } = useLocation()
  const matches = useMatches()
  const entry = activeEntry(NAV_ENTRIES, pathname)
  const crumbs: Crumb[] = entry ? [{ label: t(SECTION_LABELS[entry.section]) }, { label: t(entry.label), to: entry.to }] : []
  const covered = entry ? entry.to.length : 0
  for (const match of matches) {
    const crumb = (match.handle as RouteHandle | undefined)?.crumb
    if (!crumb || match.pathname.replace(/\/$/, '').length <= covered) continue
    const label = typeof crumb === 'function' ? crumb(match) : crumb
    if (label) crumbs.push({ label, to: match.pathname })
  }
  return crumbs
}

function Breadcrumbs() {
  const crumbs = useBreadcrumbs()
  if (crumbs.length === 0) return <div className="flex-1" />
  return (
    <Breadcrumb className="min-w-0 flex-1 max-sm:invisible" data-testid="breadcrumbs">
      <BreadcrumbList className="flex-nowrap text-[13px]">
        {crumbs.map((crumb, index) => {
          const last = index === crumbs.length - 1
          return (
            <Fragment key={`${crumb.label}-${index}`}>
              {index > 0 ? <BreadcrumbSeparator className="max-md:hidden rtl:[&>svg]:rotate-180" /> : null}
              <BreadcrumbItem className={cn('min-w-0', !last && 'hidden md:inline-flex')}>
                {last ? (
                  <BreadcrumbPage className="truncate font-medium text-ink">{crumb.label}</BreadcrumbPage>
                ) : crumb.to ? (
                  <BreadcrumbLink asChild>
                    <Link to={crumb.to} className="truncate text-ink-2 hover:text-ink">
                      {crumb.label}
                    </Link>
                  </BreadcrumbLink>
                ) : (
                  <span className="truncate text-ink-3">{crumb.label}</span>
                )}
              </BreadcrumbItem>
            </Fragment>
          )
        })}
      </BreadcrumbList>
    </Breadcrumb>
  )
}
