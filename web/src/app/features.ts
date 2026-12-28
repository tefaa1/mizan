import { Component } from 'lucide-react'
import { defineFeature, type FeatureModule } from '@/app/feature'
import { collectNavEntries, collectPortalNav } from '@/app/nav'
import { feature as ai } from '@/features/ai/routes'
import { feature as approvals } from '@/features/approvals/routes'
import { feature as audit } from '@/features/audit/routes'
import { feature as auth } from '@/features/auth/routes'
import { feature as banking } from '@/features/banking/routes'
import { feature as cockpit } from '@/features/cockpit/routes'
import { feature as commerce } from '@/features/commerce/routes'
import { feature as demo } from '@/features/demo/routes'
import { feature as disputes } from '@/features/disputes/routes'
import { feature as exports } from '@/features/exports/routes'
import { feature as golive } from '@/features/golive/routes'
import { feature as intake } from '@/features/intake/routes'
import { feature as integrations } from '@/features/integrations/routes'
import { feature as jobs } from '@/features/jobs/routes'
import { feature as landing } from '@/features/landing/routes'
import { feature as ledger } from '@/features/ledger/routes'
import { feature as postingrules } from '@/features/postingrules/routes'
import { feature as proof } from '@/features/proof/routes'
import { feature as providers } from '@/features/providers/routes'
import { feature as reports } from '@/features/reports/routes'
import { feature as settings } from '@/features/settings/routes'
import { feature as users } from '@/features/users/routes'
import { feature as payables } from '@/features/payables/routes'
import { feature as portal } from '@/features/portal/routes'
import { feature as refunds } from '@/features/refunds/routes'
import { feature as scorecards } from '@/features/scorecards/routes'
import { feature as tax } from '@/features/tax/routes'
import { feature as close } from '@/features/close/routes'
import { feature as statements } from '@/features/statements/routes'
import { feature as treasury } from '@/features/treasury/routes'
import { feature as profitability } from '@/features/profitability/routes'

/** Shell pages that belong to no feature: the UI kit reference at /app/kit (palette only). */
const shell = defineFeature({
  id: 'shell',
  routes: [{ path: 'kit', page: () => import('@/pages/KitPage').then((m) => m.KitPage) }],
  nav: [
    {
      id: 'kit',
      section: 'admin',
      order: 99,
      label: 'nav.kit',
      to: '/app/kit',
      icon: Component,
      sidebar: false,
      keywords: ['components', 'design system', 'ui'],
    },
  ],
})

/**
 * Every feature module of the web app. A lane adds its pages and nav entries in its own `routes.tsx`; only a new
 * feature folder needs a line here.
 */
export const FEATURES: readonly FeatureModule[] = [
  landing,
  auth,
  demo,
  cockpit,
  approvals,
  golive,
  commerce,
  intake,
  providers,
  banking,
  disputes,
  ledger,
  postingrules,
  reports,
  exports,
  proof,
  settings,
  users,
  audit,
  integrations,
  jobs,
  payables,
  portal,
  refunds,
  scorecards,
  tax,
  close,
  statements,
  treasury,
  profitability,
  ai,
  shell,
]

/** All nav entries, sorted by section and order (filter with `visibleEntries` / `sidebarSections`). */
export const NAV_ENTRIES = collectNavEntries(FEATURES)

/** All portal entries (header links on wide screens, bottom bar on phones). */
export const PORTAL_NAV = collectPortalNav(FEATURES)
