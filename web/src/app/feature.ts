import type { LucideIcon } from 'lucide-react'
import type { ComponentType } from 'react'
import type { PermissionRule } from '@/app/permissions'
import type { RouteHandle } from '@/app/route-handle'
import type { MessageKey } from '@/i18n'

/**
 * How a feature plugs into the web shell. Each `src/features/<feature>/routes.tsx` exports one `FeatureModule`; the
 * central router (`@/app/router`) and the navigation (`@/app/nav`) read them all from `@/app/features`, so a lane edits
 * only its own folder: add a route here, a nav entry there, and the shell picks both up.
 */

/** Sidebar groups, in display order (labels in `@/i18n/messages`, `nav.section.*`). */
export const NAV_SECTION_IDS = [
  'overview',
  'onboarding',
  'commerce',
  'statements',
  'settlement',
  'banking',
  'payables',
  'disputes',
  'ledger',
  'close',
  'reports',
  'admin',
] as const

export type NavSectionId = (typeof NAV_SECTION_IDS)[number]

export type NavEntry = {
  /** Stable id; rendered as `data-testid="nav-<id>"`. */
  id: string
  section: NavSectionId
  /** Position inside the section (ascending). */
  order: number
  label: MessageKey
  to: string
  icon: LucideIcon
  /** Shown only when the session satisfies it (any of a list). The route carries the same rule as a guard. */
  permission?: PermissionRule
  /** Active only on an exact match (the cockpit at /app). */
  end?: boolean
  /** "Go to" key sequence, e.g. "g c". */
  shortcut?: string
  /** Extra English search words for the command palette. */
  keywords?: readonly string[]
  /** false: reachable from the command palette, not listed in the sidebar. Default true. */
  sidebar?: boolean
  /** Shown only while the installation has AI (`GET /api/meta/ai` is not off); rendered with `data-ai-admin`. */
  aiOnly?: boolean
}

/**
 * An entry of the employee and supplier portal (/portal): header links on wide screens, bottom bar on phones. No
 * sections: the portal is a handful of pages. Rendered as `data-testid="portal-nav-<id>"`.
 */
export type PortalNavEntry = {
  id: string
  order: number
  label: MessageKey
  /** Absolute path under /portal. */
  to: string
  icon: LucideIcon
  permission?: PermissionRule
  /** Active only on an exact match (the portal home). */
  end?: boolean
}

export type FeatureRoute = {
  /** Path relative to the mount point (`/app` for `routes` and `printRoutes`, `/portal` for `portalRoutes`, `/` for `publicRoutes`). */
  path?: string
  index?: boolean
  /** Guard: the page renders only when the session satisfies it; otherwise a "not part of your role" panel. */
  permission?: PermissionRule
  /** Lazy page: `page: () => import('./AccountsPage').then((m) => m.AccountsPage)`. */
  page: () => Promise<ComponentType>
  handle?: RouteHandle
  children?: FeatureRoute[]
}

export type FeatureModule = {
  id: string
  /** Back-office pages, rendered inside the shell under /app. */
  routes?: readonly FeatureRoute[]
  /** Print views under /app, rendered without the shell (they use the kit's PrintLayout). */
  printRoutes?: readonly FeatureRoute[]
  /** Public pages at the root (no session needed), e.g. /login. */
  publicRoutes?: readonly FeatureRoute[]
  nav?: readonly NavEntry[]
  /** Portal pages inside the PortalShell under /portal (portal sessions only); paths relative to /portal. */
  portalRoutes?: readonly FeatureRoute[]
  portalNav?: readonly PortalNavEntry[]
}

/** Identity helper that gives `routes.tsx` files type checking and editor completion. */
export function defineFeature(feature: FeatureModule): FeatureModule {
  return feature
}
