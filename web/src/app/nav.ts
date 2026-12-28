import { matchPath } from 'react-router'
import { type FeatureModule, NAV_SECTION_IDS, type NavEntry, type NavSectionId, type PortalNavEntry } from '@/app/feature'
import { allows } from '@/app/permissions'
import type { MessageKey } from '@/i18n'

/**
 * Navigation is data. Every feature's routes.tsx contributes `nav` entries; the sidebar, the command palette, the
 * breadcrumbs, the "g x" shortcuts and the home redirect all read the same list, filtered by the session's permissions.
 */

export type NavSection = { id: NavSectionId; label: MessageKey; entries: NavEntry[] }

export const SECTION_LABELS: Record<NavSectionId, MessageKey> = {
  overview: 'nav.section.overview',
  onboarding: 'nav.section.onboarding',
  commerce: 'nav.section.commerce',
  statements: 'nav.section.statements',
  settlement: 'nav.section.settlement',
  banking: 'nav.section.banking',
  payables: 'nav.section.payables',
  disputes: 'nav.section.disputes',
  ledger: 'nav.section.ledger',
  close: 'nav.section.close',
  reports: 'nav.section.reports',
  admin: 'nav.section.admin',
}

/** The back office's home (the cockpit). */
export const APP_HOME = '/app'

/** All nav entries of all features, in section order then entry order. */
export function collectNavEntries(features: readonly FeatureModule[]): NavEntry[] {
  const sectionRank = (id: NavSectionId) => NAV_SECTION_IDS.indexOf(id)
  return features
    .flatMap((feature) => feature.nav ?? [])
    .toSorted((a, b) => sectionRank(a.section) - sectionRank(b.section) || a.order - b.order || a.id.localeCompare(b.id))
}

/** Entries the session may see (permission rules are "any of"; no rule means everyone). */
export function visibleEntries(entries: readonly NavEntry[], can: (permission: string) => boolean): NavEntry[] {
  return entries.filter((entry) => allows(can, entry.permission))
}

/** Sidebar groups with only the entries this session may see; palette-only entries and empty groups drop out. */
export function sidebarSections(entries: readonly NavEntry[], can: (permission: string) => boolean): NavSection[] {
  const visible = visibleEntries(entries, can).filter((entry) => entry.sidebar !== false)
  return NAV_SECTION_IDS.map((id) => ({
    id,
    label: SECTION_LABELS[id],
    entries: visible.filter((entry) => entry.section === id).toSorted((a, b) => a.order - b.order),
  })).filter((section) => section.entries.length > 0)
}

/** The entry a path belongs to: the longest `to` that matches (so /app/orders/42 is "Orders", not the cockpit). */
export function activeEntry(entries: readonly NavEntry[], pathname: string): NavEntry | undefined {
  let best: NavEntry | undefined
  for (const entry of entries) {
    const matches = matchPath({ path: entry.to, end: entry.end ?? false }, pathname) !== null
    if (matches && (!best || entry.to.length > best.to.length)) best = entry
  }
  return best
}

/**
 * Where "home" is for this session: the cockpit when the role may see it, else the first page of the sidebar
 * (the admin persona, who holds no read permission on business data, lands on Settings).
 */
export function homePathFor(entries: readonly NavEntry[], can: (permission: string) => boolean): string {
  const visible = visibleEntries(entries, can)
  if (visible.some((entry) => entry.to === APP_HOME)) return APP_HOME
  const first = sidebarSections(entries, can)[0]?.entries[0]
  return first?.to ?? APP_HOME
}

/** The portal entries of all features, in order. */
export function collectPortalNav(features: readonly FeatureModule[]): PortalNavEntry[] {
  return features.flatMap((feature) => feature.portalNav ?? []).toSorted((a, b) => a.order - b.order || a.id.localeCompare(b.id))
}

/** Portal entries the session may see. */
export function visiblePortalEntries(entries: readonly PortalNavEntry[], can: (permission: string) => boolean): PortalNavEntry[] {
  return entries.filter((entry) => allows(can, entry.permission))
}
