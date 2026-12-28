import { FlaskConical, Search } from 'lucide-react'
import { Link, NavLink, useLocation } from 'react-router'
import type { NavEntry } from '@/app/feature'
import { NAV_ENTRIES } from '@/app/features'
import { activeEntry, APP_HOME, sidebarSections } from '@/app/nav'
import { KbdHint } from '@/components/kit/KbdHint'
import { Brand, BrandMark } from '@/components/shell/Brand'
import { useShellActions } from '@/components/shell/shell-actions'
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
  const { openCommandPalette } = useShellActions()
  const { pathname } = useLocation()
  const aiInstalled = useAiInstalled()
  const sections = sidebarSections(aiInstalled ? NAV_ENTRIES : NAV_ENTRIES.filter((entry) => !entry.aiOnly), can)
  const active = activeEntry(NAV_ENTRIES, pathname)

  return (
    <Sidebar collapsible="icon" aria-label={t('shell.nav.label')} data-testid="app-sidebar">
      <SidebarHeader className="h-13 justify-center border-b border-sidebar-border px-3 group-data-[collapsible=icon]:px-2">
        <Link to={APP_HOME} className="flex min-w-0 items-center rounded-md outline-none focus-visible:ring-2 focus-visible:ring-ring/40">
          <span className="sr-only">{t('shell.brand.home')}</span>
          <Brand caption={t('shell.brand.tagline')} className="group-data-[collapsible=icon]:hidden" />
          <BrandMark className="hidden size-7 group-data-[collapsible=icon]:grid" />
        </Link>
      </SidebarHeader>
      <SidebarContent className="gap-0 py-2">
        <SidebarGroup className="py-1">
          <SidebarMenu>
            <SidebarMenuItem>
              <SidebarMenuButton
                tooltip={t('shell.header.search')}
                onClick={openCommandPalette}
                className="border border-sidebar-border bg-surface text-ink-3 hover:text-ink"
                data-testid="sidebar-search"
              >
                <Search aria-hidden />
                <span className="flex-1">{t('shell.header.search')}</span>
                <KbdHint keys="mod+k" className="group-data-[collapsible=icon]:hidden" />
              </SidebarMenuButton>
            </SidebarMenuItem>
          </SidebarMenu>
        </SidebarGroup>
        {sections.map((section) => (
          <SidebarGroup key={section.id} className="py-1" data-section={section.id}>
            <SidebarGroupLabel className="eyebrow h-6 text-[10.5px]">{t(section.label)}</SidebarGroupLabel>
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
        <p className="flex items-start gap-1.5 text-[11px] leading-snug text-ink-3">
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
        className="text-ink-2 hover:text-ink data-active:bg-money-subtle data-active:font-medium data-active:text-money data-active:shadow-[inset_2px_0_0_var(--money)] rtl:data-active:shadow-[inset_-2px_0_0_var(--money)]"
      >
        <NavLink to={entry.to} end={entry.end} data-testid={`nav-${entry.id}`} data-ai-admin={entry.aiOnly ? '' : undefined} aria-current={active ? 'page' : undefined} onClick={() => isMobile && setOpenMobile(false)}>
          <Icon aria-hidden />
          <span>{label}</span>
        </NavLink>
      </SidebarMenuButton>
    </SidebarMenuItem>
  )
}
