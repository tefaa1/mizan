import { LayoutDashboard } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Cockpit (reporting lane). Screens: 2 Cockpit.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'cockpit',
  routes: [
    { index: true, permission: 'reports:read', page: () => import('./CockpitPage').then((m) => m.CockpitPage) },
  ],
  nav: [
    {
      id: 'cockpit',
      section: 'overview',
      order: 10,
      label: 'cockpit.nav.cockpit',
      to: '/app',
      end: true,
      icon: LayoutDashboard,
      permission: 'reports:read',
      shortcut: 'g c',
      keywords: ['home', 'dashboard', 'cash position'],
    },
  ],
})
