import { Stamp } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Approvals (platform lane). Screens: 3 Approvals.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'approvals',
  routes: [
    { path: 'approvals', permission: 'approvals:read', page: () => import('./ApprovalsPage').then((m) => m.ApprovalsPage) },
  ],
  nav: [
    {
      id: 'approvals',
      section: 'overview',
      order: 20,
      label: 'approvals.nav.approvals',
      to: '/app/approvals',
      icon: Stamp,
      permission: 'approvals:read',
      shortcut: 'g a',
      keywords: ['inbox', 'decisions', 'four eyes'],
    },
  ],
})
