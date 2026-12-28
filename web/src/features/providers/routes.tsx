import { Truck } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Providers (settlement lane). Screens: 10 Providers and contracts.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'providers',
  routes: [
    { path: 'providers', permission: 'settlement:read', page: () => import('./ProvidersPage').then((m) => m.ProvidersPage) },
  ],
  nav: [
    {
      id: 'providers',
      section: 'settlement',
      order: 10,
      label: 'providers.nav.providers',
      to: '/app/providers',
      icon: Truck,
      permission: 'settlement:read',
      shortcut: 'g p',
      keywords: ['couriers', 'contracts', 'rate cards', 'fees'],
    },
  ],
})
