import { Plug } from 'lucide-react'
import { defineFeature } from '@/app/feature'

/**
 * Integrations (platform lane). Screens: 26 Integrations.
 * Routes mount under /app; nav entries appear for sessions holding their permission.
 * The central router and nav read this file: add routes and entries here, never in src/app.
 */
export const feature = defineFeature({
  id: 'integrations',
  routes: [
    { path: 'integrations', permission: 'admin:connectors', page: () => import('./IntegrationsPage').then((m) => m.IntegrationsPage) },
  ],
  nav: [
    {
      id: 'integrations',
      section: 'admin',
      order: 40,
      label: 'integrations.nav.integrations',
      to: '/app/integrations',
      icon: Plug,
      permission: 'admin:connectors',
      keywords: ['connectors', 'webhooks', 'outbox'],
    },
  ],
})
