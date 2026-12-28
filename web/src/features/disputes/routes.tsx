import { ShieldAlert } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Disputes (disputes lane). Screens: 14 Exceptions, 15 Claim, 16 Evidence pack.
 * Routes mount under /app (print views under /app without the shell); nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'disputes',
  routes: [
    { path: 'exceptions', permission: 'disputes:read', page: () => import('./ExceptionsPage').then((m) => m.ExceptionsPage) },
    { path: 'claims/:id', permission: 'disputes:read', page: () => import('./ClaimPage').then((m) => m.ClaimPage), handle: { crumb: (match) => match.params.id ?? '' } },
  ],
  printRoutes: [
    { path: 'claims/:id/evidence', permission: 'disputes:read', page: () => import('./EvidencePackPage').then((m) => m.EvidencePackPage) },
  ],
  nav: [
    {
      id: 'exceptions',
      section: 'disputes',
      order: 10,
      label: 'disputes.nav.exceptions',
      to: '/app/exceptions',
      icon: ShieldAlert,
      permission: 'disputes:read',
      shortcut: 'g e',
      keywords: ['claims', 'leakage', 'recoveries'],
    },
  ],
})
