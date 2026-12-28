import { describe, expect, it } from 'vitest'
import { NAV_SECTION_IDS } from '@/app/feature'
import { FEATURES, NAV_ENTRIES, PORTAL_NAV } from '@/app/features'
import { activeEntry, APP_HOME, collectNavEntries, collectPortalNav, homePathFor, sidebarSections, visibleEntries, visiblePortalEntries } from '@/app/nav'
import { allows, describeRule, PERMISSIONS } from '@/app/permissions'
import { hasMessage } from '@/i18n'
import { canOf } from '@/test/personas'

const sidebarIds = (persona: Parameters<typeof canOf>[0]) =>
  sidebarSections(NAV_ENTRIES, canOf(persona)).map((section) => [section.id, section.entries.map((entry) => entry.id)])

describe('navigation config', () => {
  it('has unique ids, known sections, labels in the catalog and permissions from SPEC 3.4', () => {
    const ids = NAV_ENTRIES.map((entry) => entry.id)
    expect(new Set(ids).size).toBe(ids.length)
    for (const entry of NAV_ENTRIES) {
      expect(NAV_SECTION_IDS, entry.id).toContain(entry.section)
      expect(hasMessage(entry.label), entry.label).toBe(true)
      expect(entry.to.startsWith('/app'), entry.to).toBe(true)
      const rules = entry.permission === undefined ? [] : typeof entry.permission === 'string' ? [entry.permission] : entry.permission
      for (const rule of rules) expect(PERMISSIONS, `${entry.id}: ${rule}`).toContain(rule)
    }
  })

  it('every nav entry points at a route of its feature with the same permission', () => {
    for (const feature of FEATURES) {
      for (const entry of feature.nav ?? []) {
        const path = entry.to === APP_HOME ? undefined : entry.to.slice(APP_HOME.length + 1)
        const route = (feature.routes ?? []).find((candidate) => (path === undefined ? candidate.index : candidate.path === path))
        expect(route, `${feature.id}/${entry.id}`).toBeDefined()
        expect(route?.permission, `${feature.id}/${entry.id}`).toEqual(entry.permission)
      }
    }
  })

  it('every feature route under /app is guarded (only the shell kit and demo guide are open to all)', () => {
    const open = FEATURES.flatMap((feature) => (feature.routes ?? []).filter((route) => !route.permission).map((route) => `${feature.id}:${route.path}`))
    expect(open.toSorted()).toEqual(['demo:demo', 'shell:kit'])
  })

  it('sorts entries by section, then order', () => {
    const sorted = collectNavEntries(FEATURES.toReversed())
    expect(sorted.map((entry) => entry.id)).toEqual(NAV_ENTRIES.map((entry) => entry.id))
    expect(NAV_ENTRIES[0].id).toBe('cockpit')
  })
})

describe('permission filter', () => {
  it('shows the owner every business group plus the audit log and users, but not settings or integrations', () => {
    expect(sidebarIds('owner')).toEqual([
      ['overview', ['cockpit', 'approvals']],
      ['onboarding', ['go-live']],
      ['commerce', ['orders']],
      ['statements', ['imports']],
      ['settlement', ['providers']],
      ['banking', ['workbench', 'money-accounts', 'reconciliation', 'treasury']],
      ['payables', ['bills', 'payment-runs', 'spend', 'bank-changes', 'e-invoices']],
      ['disputes', ['exceptions']],
      ['ledger', ['accounts', 'journals', 'trial-balance', 'posting-rules']],
      ['close', ['close', 'recurring-journals', 'vat-returns']],
      ['reports', ['reports', 'scorecards', 'financial-statements', 'profitability']],
      ['admin', ['ai', 'users', 'audit']],
    ])
  })

  it('hides the audit log and exports from the analyst', () => {
    const ids = visibleEntries(NAV_ENTRIES, canOf('analyst')).map((entry) => entry.id)
    expect(ids).toContain('cockpit')
    expect(ids).not.toContain('audit')
    expect(ids).not.toContain('exports')
    expect(sidebarIds('analyst').at(-1)).toEqual(['admin', ['ai']])
  })

  it('marks the AI entry so that the shell hides it while the AI mode is off', () => {
    expect(NAV_ENTRIES.filter((entry) => entry.aiOnly).map((entry) => entry.id)).toEqual(['ai'])
  })

  it('gives the admin only the admin group (and palette-only pages)', () => {
    expect(sidebarIds('admin')).toEqual([['admin', ['settings', 'ai', 'users', 'audit', 'integrations']]])
    const paletteOnly = visibleEntries(NAV_ENTRIES, canOf('admin')).filter((entry) => entry.sidebar === false)
    expect(paletteOnly.map((entry) => entry.id).toSorted()).toEqual(['demo-guide', 'jobs', 'kit'])
  })

  it('lands each persona on a page it may open', () => {
    expect(homePathFor(NAV_ENTRIES, canOf('owner'))).toBe('/app')
    expect(homePathFor(NAV_ENTRIES, canOf('treasurer'))).toBe('/app')
    expect(homePathFor(NAV_ENTRIES, canOf('admin'))).toBe('/app/settings')
    expect(homePathFor(NAV_ENTRIES, () => false)).toBe('/app')
  })

  it('treats a list of permissions as "any of"', () => {
    expect(allows(canOf('owner'), ['admin:users', 'grants:approve'])).toBe(true)
    expect(allows(canOf('analyst'), ['admin:users', 'grants:approve'])).toBe(false)
    expect(allows(canOf('analyst'), undefined)).toBe(true)
    expect(describeRule(['admin:users', 'grants:approve'])).toBe('admin:users or grants:approve')
  })

  it('finds the nav entry of a deep link (longest match; the cockpit only on /app itself)', () => {
    expect(activeEntry(NAV_ENTRIES, '/app')?.id).toBe('cockpit')
    expect(activeEntry(NAV_ENTRIES, '/app/orders/SB-104233')?.id).toBe('orders')
    expect(activeEntry(NAV_ENTRIES, '/app/journals/JE-1')?.id).toBe('journals')
    expect(activeEntry(NAV_ENTRIES, '/app/unknown')).toBeUndefined()
  })
})

describe('R2 shell registrations', () => {
  it('places Payables after Banking and Close and tax between Ledger and Reports', () => {
    const order = [...NAV_SECTION_IDS]
    expect(order.indexOf('payables')).toBe(order.indexOf('banking') + 1)
    expect(order.indexOf('disputes')).toBe(order.indexOf('payables') + 1)
    expect(order.indexOf('close')).toBe(order.indexOf('ledger') + 1)
    expect(order.indexOf('reports')).toBe(order.indexOf('close') + 1)
  })

  it('portal entries live under /portal, have catalog labels, known permissions and a portal route of their feature', () => {
    const ids = PORTAL_NAV.map((entry) => entry.id)
    expect(new Set(ids).size).toBe(ids.length)
    for (const feature of FEATURES) {
      for (const entry of feature.portalNav ?? []) {
        expect(entry.to === '/portal' || entry.to.startsWith('/portal/'), entry.to).toBe(true)
        expect(hasMessage(entry.label), entry.label).toBe(true)
        const rules = entry.permission === undefined ? [] : typeof entry.permission === 'string' ? [entry.permission] : entry.permission
        for (const rule of rules) expect(PERMISSIONS, `${entry.id}: ${rule}`).toContain(rule)
        const path = entry.to === '/portal' ? undefined : entry.to.slice('/portal/'.length)
        const route = (feature.portalRoutes ?? []).find((candidate) => (path === undefined ? candidate.index : candidate.path === path))
        expect(route, `${feature.id}/${entry.id}`).toBeDefined()
      }
    }
  })

  it('sorts and filters portal entries', () => {
    const icon = (() => null) as never
    const features = [
      { id: 'b', portalNav: [{ id: 'bills', order: 20, label: 'portalShell.title', to: '/portal/bills', icon, permission: 'portal:supplier' }] },
      { id: 'a', portalNav: [{ id: 'home', order: 10, label: 'portalShell.title', to: '/portal', icon, end: true }] },
    ] as const
    const entries = collectPortalNav(features)
    expect(entries.map((entry) => entry.id)).toEqual(['home', 'bills'])
    expect(visiblePortalEntries(entries, (permission) => permission === 'portal:spend').map((entry) => entry.id)).toEqual(['home'])
  })
})
