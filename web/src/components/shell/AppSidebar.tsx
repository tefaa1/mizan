import { FlaskConical } from 'lucide-react'
import { Link, NavLink, useLocation } from 'react-router'
import type { NavEntry } from '@/app/feature'
import { NAV_ENTRIES } from '@/app/features'
import { activeEntry, APP_HOME, sidebarSections } from '@/app/nav'
import { Brand, BrandMark } from '@/components/shell/Brand'
import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarGroupContent,
  SidebarGroupLabel,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuButton,
  SidebarMenuItem,
  SidebarRail,
  useSidebar,
} from '@/components/ui/sidebar'
import { useAiInstalled } from '@/features/ai/public'
import { useSession } from '@/features/auth/session'
import { t } from '@/i18n'

/**
 * Back-office navigation, grouped by job (Overview, Onboarding, Commerce, ...). Built from the features' nav entries:
 * an entry shows only when the persona holds its permission, and empty groups drop out. Collapses to icons (mod+B).
 */
export function AppSidebar() {
  const { can } = useSession()
  const { pathname } = useLocation()
  const aiInstalled = useAiInstalled()
  const sections = sidebarSections(aiInstalled ? NAV_ENTRIES : NAV_ENTRIES.filter((entry) => !entry.aiOnly), can)
  const active = activeEntry(NAV_ENTRIES, pathname)

  return (
    <Sidebar collapsible="icon" aria-label={t('shell.nav.label')} data-testid="app-sidebar">
      <SidebarHeader className="h-16 justify-center px-3 group-data-[collapsible=icon]:px-2">
        <Link to={APP_HOME} className="flex min-w-0 items-center rounded-md outline-none focus-visible:ring-2 focus-visible:ring-ring/40">
          <span className="sr-only">{t('shell.brand.home')}</span>
          <Brand onDark caption={t('shell.brand.tagline')} className="group-data-[collapsible=icon]:hidden" />
          <BrandMark className="hidden size-7 group-data-[collapsible=icon]:grid" />
        </Link>
      </SidebarHeader>
      <SidebarContent className="gap-0 py-2">
        {sections.map((section) => (
          <SidebarGroup key={section.id} className="py-1" data-section={section.id}>
            <SidebarGroupLabel className="h-7 px-2 text-xs font-medium text-forest-ink/80">{t(section.label)}</SidebarGroupLabel>
            <SidebarGroupContent>
              <SidebarMenu>
                {section.entries.map((entry) => (
                  <SidebarNavItem key={entry.id} entry={entry} active={active?.id === entry.id} />
                ))}
              </SidebarMenu>
            </SidebarGroupContent>
          </SidebarGroup>
        ))}
      </SidebarContent>
      <SidebarFooter className="border-t border-sidebar-border px-3 py-2.5 group-data-[collapsible=icon]:hidden">
        <p className="flex items-start gap-1.5 text-[11px] leading-snug text-forest-ink">
          <FlaskConical aria-hidden className="mt-px size-3.5 shrink-0" />
          {t('shell.nav.footer')}
        </p>
      </SidebarFooter>
      <SidebarRail />
    </Sidebar>
  )
}

function SidebarNavItem({ entry, active }: { entry: NavEntry; active: boolean }) {
  const { isMobile, setOpenMobile } = useSidebar()
  const Icon = entry.icon
  const label = t(entry.label)
  return (
    <SidebarMenuItem>
      <SidebarMenuButton
        asChild
        isActive={active}
        tooltip={label}
        className="h-9 gap-2.5 text-forest-ink hover:text-white data-active:bg-brass data-active:font-semibold data-active:text-forest data-active:hover:bg-brass data-active:hover:text-forest"
      >
        <NavLink to={entry.to} end={entry.end} data-testid={`nav-${entry.id}`} data-ai-admin={entry.aiOnly ? '' : undefined} aria-current={active ? 'page' : undefined} onClick={() => isMobile && setOpenMobile(false)}>
          <Icon aria-hidden />
          <span>{label}</span>
        </NavLink>
      </SidebarMenuButton>
    </SidebarMenuItem>
  )
}
